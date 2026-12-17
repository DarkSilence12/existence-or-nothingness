package he.skill.memory;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.mob.WardenEntity;
import net.minecraft.entity.boss.WitherEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母的连续记录器。
 *
 * <p>驾驭鬼母之后，她一直记，不停止：
 * <ul>
 *   <li>每秒采一次：8 个区块（128 格）内有谁、各自在哪；</li>
 *   <li>这段范围里掉落的驾驭物，记下因果 id 和位置；</li>
 *   <li>摸过的容器里有什么，也只在这段范围里查；</li>
 *   <li>每 60 秒封一段，段与段首尾相接，每人留最近 64 段。</li>
 * </ul>
 *
 * <p>不复制地形：入侵时直接回真实地形，记忆只叠一层东西。
 * 所以这里不做任何方块快照，封段成本只有一次列表拷贝。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryRecorder {

	/** 每段时长：60 秒。 */
	public static final int SEGMENT_TICKS = 20 * 60;

	/** 记录半径：8 个区块。 */
	public static final double RADIUS = 128.0;

	/** 采样间隔：1 秒。 */
	private static final int SAMPLE_TICKS = 20;

	/** 行动轨迹采样：每 2 tick 一个点（10Hz），回放时插值。 */
	public static final int TRACK_TICKS = 2;

	public static final int ACTION_SWING = 1;
	public static final int ACTION_USE = 2;
	public static final int ACTION_ATTACK = 3;
	public static final int ACTION_BREAK = 4;

	/** 单人一段最多 1200 个轨迹点；10Hz 下 60 秒只需要 600 个。 */
	private static final int MAX_TRACK_FRAMES = 1200;
	private static final int MAX_TOTAL_TRACK_FRAMES = 12000;
	private static final int MAX_TRACKS = 32;
	private static final int MAX_GEAR_FRAMES = 24;
	private static final int MAX_ACTIONS = 256;

	/** 生物轨迹：一段最多 24 只，每只 300 个点（5Hz），避免刷怪塔把时间线写爆。 */
	private static final int MAX_ENTITY_TRACKS = 24;
	private static final int MAX_ENTITY_FRAMES = 300;
	private static final int MOB_TRACK_TICKS = 4;

	/** 一段最多记多少件东西，防止农场把时间线写成几十兆。 */
	public static final int MAX_OBJECTS_PER_SEGMENT = 256;

	/** 单件物品 NBT 的上限；箱子套箱子这种超大 NBT 直接跳过。 */
	private static final int MAX_SNBT_LENGTH = 8192;

	/** 调试开关：没驾驭鬼母也能录。 */
	private static final Set<UUID> DEBUG = new HashSet<>();

	private static final Map<UUID, Open> OPEN = new HashMap<>();

	private MemoryRecorder() {
	}

	private static final class Open {
		UUID owner;
		ServerWorld world;
		RegistryKey<World> key;
		MemorySegment segment;
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(MemoryRecorder::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				close(handler.player.getUuid());
			}
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> flushAll());

		// 这些事件只补「动作」和「发生了什么」；不改变原来的交互结果。
		UseItemCallback.EVENT.register((player, world, hand) -> {
			if (player instanceof ServerPlayerEntity serverPlayer) {
				ItemStack stack = serverPlayer.getStackInHand(hand);
				recordAction(serverPlayer, ACTION_USE, hand);
				recordEvent(serverPlayer, "使用了 " + stack.getName().getString());
			}
			return TypedActionResult.pass(player.getStackInHand(hand));
		});
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (player instanceof ServerPlayerEntity serverPlayer) {
				recordAction(serverPlayer, ACTION_USE, hand);
				BlockState state = world.getBlockState(hitResult.getBlockPos());
				BlockEntity blockEntity = world.getBlockEntity(hitResult.getBlockPos());
				recordEvent(serverPlayer, (blockEntity instanceof Inventory ? "打开了容器 " : "使用了 ")
						+ state.getBlock().getName().getString());
			}
			return ActionResult.PASS;
		});
		AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (player instanceof ServerPlayerEntity serverPlayer) {
				recordAction(serverPlayer, ACTION_ATTACK, hand);
				recordEvent(serverPlayer, "攻击了 " + entity.getName().getString());
			}
			return ActionResult.PASS;
		});
		AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
			if (player instanceof ServerPlayerEntity serverPlayer) {
				recordAction(serverPlayer, ACTION_ATTACK, hand);
			}
			return ActionResult.PASS;
		});
		PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
			if (player instanceof ServerPlayerEntity serverPlayer) {
				recordAction(serverPlayer, ACTION_BREAK, Hand.MAIN_HAND);
				recordEvent(serverPlayer, "破坏了 " + state.getBlock().getName().getString());
			}
		});
		ServerLivingEntityEvents.AFTER_DEATH.register(MemoryRecorder::recordDeath);
	}

	/** 驾驭鬼母就录；调试名单里的人不驾驭也录。 */
	public static boolean isEnabled(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		if (DEBUG.contains(player.getUuid())) {
			return true;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ExistenceOrNothingness.GUIMU_GHOST);
		} catch (Throwable ignored) {
			return false;
		}
	}

	/** @return 切换后的状态 */
	public static boolean toggleDebug(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		UUID uuid = player.getUuid();
		if (DEBUG.remove(uuid)) {
			close(uuid);
			return false;
		}
		DEBUG.add(uuid);
		return true;
	}

	public static boolean isDebug(ServerPlayerEntity player) {
		return player != null && DEBUG.contains(player.getUuid());
	}

	private static void tick(MinecraftServer server) {
		if (server.getTicks() % TRACK_TICKS == 0) {
			recordTrackTick(server);
		}
		if (server.getTicks() % MOB_TRACK_TICKS == 0) {
			recordMobTick(server);
		}
		if (server.getTicks() % SAMPLE_TICKS != 0) {
			return;
		}
		CausalLedger.scanInventories(server);
		if (server.getTicks() % 6000 == 0) {
			CausalLedger.prune();
			CausalLedger.saveIfDirty();
			MemoryTimeline.saveIfDirty();
			// 容器册子跟着 64 分钟的时间线走：更老的坐标已经不可能再被哪一段用到。
			ContainerBook.pruneAll(server);
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			UUID uuid = player.getUuid();
			Open open = OPEN.get(uuid);
			if (MemoryInvasion.isInside(player)) {
				// 进了别人的记忆就不再记自己；别的玩家照常记
				if (open != null) {
					close(uuid);
				}
				continue;
			}
			if (!isEnabled(player)) {
				if (open != null) {
					close(uuid);
				}
				continue;
			}
			ServerWorld world = player.getServerWorld();
			if (open == null || open.key != world.getRegistryKey()) {
				close(uuid);
				open = open(uuid, player, world);
			}
			sample(open, player, world);
			if (world.getTime() - open.segment.startTick >= SEGMENT_TICKS) {
				close(uuid);
			}
		}
	}

	/**
	 * 10Hz 轨迹：记录这一段里所有参与者的位置、朝向、姿态和动作。
	 *
	 * <p>只记参与者，不记路过的陌生人；其他人离开 128 格后不再补点，
	 * 回放会停在最后一个点。
	 */
	private static void recordTrackTick(MinecraftServer server) {
		if (OPEN.isEmpty()) {
			return;
		}
		for (Open open : new ArrayList<>(OPEN.values())) {
			ServerPlayerEntity owner = server.getPlayerManager().getPlayer(open.owner);
			if (owner == null || owner.getServerWorld() != open.world) {
				continue;
			}
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				if (player.getServerWorld() != open.world || MemoryInvasion.isInside(player)) {
					continue;
				}
				if (!owner.getUuid().equals(player.getUuid())
						&& player.squaredDistanceTo(owner) > RADIUS * RADIUS) {
					continue;
				}
				appendTrack(open.segment, player);
			}
		}
	}

	/** 5Hz 记录附近的生物/鬼；只记轨迹，不记录它们的 AI 或伤害。 */
	private static void recordMobTick(MinecraftServer server) {
		if (OPEN.isEmpty()) {
			return;
		}
		for (Open open : new ArrayList<>(OPEN.values())) {
			ServerPlayerEntity owner = server.getPlayerManager().getPlayer(open.owner);
			if (owner == null || owner.getServerWorld() != open.world
					|| MemoryInvasion.isInside(owner)) {
				continue;
			}
			Box box = new Box(owner.getX() - RADIUS, owner.getY() - 64, owner.getZ() - RADIUS,
					owner.getX() + RADIUS, owner.getY() + 64, owner.getZ() + RADIUS);
			int entityTracks = countEntityTracks(open.segment);
			for (MobEntity entity : open.world.getEntitiesByClass(MobEntity.class, box,
					MemoryRecorder::recordableMob)) {
				boolean known = open.segment.track(entity.getUuid().toString()) != null;
				if (!known && entityTracks >= MAX_ENTITY_TRACKS) {
					continue;
				}
				if (appendEntityTrack(open.segment, entity) && !known) {
					entityTracks++;
				}
			}
		}
	}

	private static boolean recordableMob(MobEntity entity) {
		if (entity == null || !entity.isAlive() || entity.isRemoved()
				|| entity instanceof EnderDragonEntity
				|| entity instanceof WitherEntity
				|| entity instanceof WardenEntity) {
			return false;
		}
		if (entity.getCustomName() != null
				&& entity.getCustomName().getString().startsWith("〔本体〕")) {
			return false;
		}
		if (!(entity instanceof LivingEntity)) {
			return false;
		}
		return true;
	}

	private static int countEntityTracks(MemorySegment segment) {
		int count = 0;
		for (MemorySegment.Track track : segment.tracks) {
			if (track.kind == 1) {
				count++;
			}
		}
		return count;
	}

	private static boolean appendEntityTrack(MemorySegment segment, MobEntity entity) {
		if (segment == null || entity == null) {
			return false;
		}
		int total = 0;
		for (MemorySegment.Track track : segment.tracks) {
			total += track.frames.size();
		}
		if (total >= MAX_TOTAL_TRACK_FRAMES) {
			return false;
		}
		String key = entity.getUuid().toString();
		MemorySegment.Track track = segment.track(key);
		boolean created = false;
		if (track == null) {
			if (countEntityTracks(segment) >= MAX_ENTITY_TRACKS
					|| segment.tracks.size() >= MAX_TRACKS) {
				return false;
			}
			String type = Registries.ENTITY_TYPE.getId(entity.getType()).toString();
			track = segment.entityTrackOrCreate(key, type, entitySnbt(entity));
			created = true;
		}
		if (track == null || track.frames.size() >= MAX_ENTITY_FRAMES) {
			return false;
		}
		int t = (int) Math.max(0L, entity.getWorld().getTime() - segment.startTick);
		t = Math.min(t, SEGMENT_TICKS);
		MemorySegment.Frame frame = new MemorySegment.Frame();
		frame.t = t;
		frame.x = (float) (entity.getX() - segment.x);
		frame.y = (float) (entity.getY() - segment.y);
		frame.z = (float) (entity.getZ() - segment.z);
		frame.yaw = entity.getYaw();
		frame.pitch = entity.getPitch();
		frame.flags = entity.isInvisible() ? MemorySegment.FLAG_INVISIBLE : 0;
		track.frames.add(frame);
		return created;
	}

	/** 生物 NBT 去掉会和新实体冲突的 UUID、坐标、运动和人质数据。 */
	private static String entitySnbt(MobEntity entity) {
		try {
			NbtCompound nbt = new NbtCompound();
			entity.writeNbt(nbt);
			nbt.remove("UUID");
			nbt.remove("Pos");
			nbt.remove("Motion");
			nbt.remove("Rotation");
			nbt.remove("Passengers");
			nbt.remove("Leash");
			nbt.remove("FallDistance");
			nbt.remove("PortalCooldown");
			nbt.remove("HurtTime");
			nbt.remove("DeathTime");
			nbt.remove("Health");
			nbt.remove("Fuse");
			String value = nbt.toString();
			return value.length() > MAX_SNBT_LENGTH ? "" : value;
		} catch (RuntimeException ignored) {
			return "";
		}
	}

	private static void appendTrack(MemorySegment segment, ServerPlayerEntity player) {		if (segment == null || player == null) {
			return;
		}
		int total = 0;
		for (MemorySegment.Track track : segment.tracks) {
			total += track.frames.size();
		}
		if (total >= MAX_TOTAL_TRACK_FRAMES) {
			return;
		}
		MemorySegment.Track track = segment.track(player.getUuid().toString());
		if (track == null) {
			if (segment.tracks.size() >= MAX_TRACKS) {
				return;
			}
			track = segment.trackOrCreate(player.getUuid(), player.getName().getString());
		}
		if (track == null || track.frames.size() >= MAX_TRACK_FRAMES) {
			return;
		}
		int t = (int) Math.max(0L, player.getServerWorld().getTime() - segment.startTick);
		t = Math.min(t, SEGMENT_TICKS);
		MemorySegment.Frame frame = new MemorySegment.Frame();
		frame.t = t;
		frame.x = (float) (player.getX() - segment.x);
		frame.y = (float) (player.getY() - segment.y);
		frame.z = (float) (player.getZ() - segment.z);
		frame.yaw = player.getYaw();
		frame.pitch = player.getPitch();
		frame.flags = flags(player);
		track.frames.add(frame);
		appendGear(track, t, player);
	}

	private static int flags(ServerPlayerEntity player) {
		int flags = 0;
		if (player.isSneaking()) {
			flags |= MemorySegment.FLAG_SNEAK;
		}
		if (player.isSprinting()) {
			flags |= MemorySegment.FLAG_SPRINT;
		}
		if (player.isSwimming()) {
			flags |= MemorySegment.FLAG_SWIM;
		}
		if (player.isFallFlying()) {
			flags |= MemorySegment.FLAG_GLIDE;
		}
		if (player.isUsingItem()) {
			flags |= MemorySegment.FLAG_USING;
		}
		if (player.isOnGround()) {
			flags |= MemorySegment.FLAG_ON_GROUND;
		}
		EntityPose pose = player.getPose();
		if (pose == EntityPose.CROUCHING) {
			flags |= MemorySegment.FLAG_SNEAK;
		} else if (pose == EntityPose.SWIMMING) {
			flags |= MemorySegment.FLAG_SWIM;
		} else if (pose == EntityPose.FALL_FLYING) {
			flags |= MemorySegment.FLAG_GLIDE;
		} else if (pose == EntityPose.SLEEPING) {
			flags |= MemorySegment.FLAG_SLEEP;
		}
		if (player.isInvisible()) {
			flags |= MemorySegment.FLAG_INVISIBLE;
		}
		return flags;
	}

	private static void appendGear(MemorySegment.Track track, int t, ServerPlayerEntity player) {
		if (!track.gear.isEmpty() && t % 20 != 0) {
			return;
		}
		String main = snbt(player.getEquippedStack(EquipmentSlot.MAINHAND));
		String off = snbt(player.getEquippedStack(EquipmentSlot.OFFHAND));
		String head = snbt(player.getEquippedStack(EquipmentSlot.HEAD));
		String chest = snbt(player.getEquippedStack(EquipmentSlot.CHEST));
		String legs = snbt(player.getEquippedStack(EquipmentSlot.LEGS));
		String feet = snbt(player.getEquippedStack(EquipmentSlot.FEET));
		if (!track.gear.isEmpty()) {
			MemorySegment.Gear last = track.gear.get(track.gear.size() - 1);
			if (main.equals(last.main) && off.equals(last.off) && head.equals(last.head)
					&& chest.equals(last.chest) && legs.equals(last.legs) && feet.equals(last.feet)) {
				return;
			}
		}
		MemorySegment.Gear gear = new MemorySegment.Gear();
		gear.t = t;
		gear.main = main;
		gear.off = off;
		gear.head = head;
		gear.chest = chest;
		gear.legs = legs;
		gear.feet = feet;
		if (track.gear.size() >= MAX_GEAR_FRAMES) {
			track.gear.remove(track.gear.size() - 1);
		}
		track.gear.add(gear);
	}

	private static String snbt(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "";
		}
		String value = stack.writeNbt(new NbtCompound()).toString();
		return value.length() > MAX_SNBT_LENGTH ? "" : value;
	}

	/** 由交互事件补一个动作点；只影响回放动画，不参与结算。 */
	public static void recordAction(ServerPlayerEntity player, int type, Hand hand) {
		if (player == null || player.getServerWorld() == null || MemoryInvasion.isInside(player)) {
			return;
		}
		RegistryKey<World> worldKey = player.getServerWorld().getRegistryKey();
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.key != worldKey) {
				continue;
			}
			ServerPlayerEntity owner = open.world.getServer() == null ? null
					: open.world.getServer().getPlayerManager().getPlayer(open.owner);
			if (owner == null || owner.getServerWorld() != open.world) {
				continue;
			}
			if (!owner.getUuid().equals(player.getUuid())
					&& player.squaredDistanceTo(owner) > RADIUS * RADIUS) {
				continue;
			}
			if (open.segment.track(player.getUuid().toString()) == null
					&& open.segment.tracks.size() >= MAX_TRACKS) {
				continue;
			}
			MemorySegment.Track track = open.segment.trackOrCreate(player.getUuid(),
					player.getName().getString());
			if (track == null || track.actions.size() >= MAX_ACTIONS) {
				continue;
			}
			MemorySegment.Action action = new MemorySegment.Action();
			action.t = (int) Math.max(0L, player.getServerWorld().getTime() - open.segment.startTick);
			action.type = type;
			action.hand = hand == Hand.OFF_HAND ? 1 : 0;
			track.actions.add(action);
		}
	}

	/** 把一句“发生了什么”写进当前这一段；同一件事在多个鬼母的时间线里各记一份。 */
	public static void recordEvent(ServerPlayerEntity player, String text) {
		if (player == null || text == null || text.isEmpty()
				|| player.getServerWorld() == null || MemoryInvasion.isInside(player)) {
			return;
		}
		RegistryKey<World> worldKey = player.getServerWorld().getRegistryKey();
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.key != worldKey) {
				continue;
			}
			ServerPlayerEntity owner = open.world.getServer() == null ? null
					: open.world.getServer().getPlayerManager().getPlayer(open.owner);
			if (owner == null || owner.getServerWorld() != open.world) {
				continue;
			}
			if (!owner.getUuid().equals(player.getUuid())
					&& player.squaredDistanceTo(owner) > RADIUS * RADIUS) {
				continue;
			}
			open.segment.addEvent((int) Math.max(0L,
					player.getServerWorld().getTime() - open.segment.startTick), text);
		}
	}

	private static void recordDeath(LivingEntity entity, DamageSource source) {
		if (entity == null || entity.getWorld().isClient()) {
			return;
		}
		String name = entity.getName().getString();
		String text = name + " 死了";
		try {
			if (source != null) {
				text += "（" + source.getName() + "）";
			}
		} catch (RuntimeException ignored) {
			// 某些自定义伤害没有可读名字
		}
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.world != entity.getWorld()) {
				continue;
			}
			ServerPlayerEntity owner = open.world.getServer() == null ? null
					: open.world.getServer().getPlayerManager().getPlayer(open.owner);
			if (owner == null) {
				continue;
			}
			boolean relevant = entity instanceof ServerPlayerEntity dead
					&& (open.owner.equals(dead.getUuid()) || open.segment.hasParticipant(dead.getUuid()));
			if (!relevant && entity.squaredDistanceTo(owner) > RADIUS * RADIUS) {
				continue;
			}
			open.segment.addEvent((int) Math.max(0L,
					entity.getWorld().getTime() - open.segment.startTick), text);
		}
	}

	private static Open open(UUID owner, ServerPlayerEntity player, ServerWorld world) {
		MemorySegment segment = new MemorySegment();
		segment.owner = owner == null ? "" : owner.toString();
		segment.dimension = world.getRegistryKey().getValue().toString();
		segment.x = player.getBlockX();
		segment.y = player.getBlockY();
		segment.z = player.getBlockZ();
		segment.startTick = world.getTime();
		segment.endTick = world.getTime();
		segment.startEpoch = System.currentTimeMillis();
		// 开段时抓一次中心附近的三维方块；之后地形变化只影响高度图，不再补快照。
		segment.volume.capture(world, segment.x, segment.y, segment.z);
		// 容器内容也按“记录时”抓一次：不能只等玩家摸过才记，
		// 否则目标没开过的箱子在记忆里永远是空的。
		scanVolumeContainers(segment, player, world);

		Open open = new Open();
		open.owner = owner;
		open.world = world;
		open.key = world.getRegistryKey();
		open.segment = segment;
		OPEN.put(owner, open);
		return open;
	}

	private static void sample(Open open, ServerPlayerEntity player, ServerWorld world) {
		MemorySegment segment = open.segment;
		segment.endTick = world.getTime();
		// 地表高度图：每秒 256 个点，16 秒扫完一圈
		segment.terrain.sample(world, segment.x, segment.y, segment.z, 256);

		// 先记自己，再记加载范围内所有玩家
		observeParticipant(segment, player);
		double radiusSq = RADIUS * RADIUS;
		for (ServerPlayerEntity other : world.getPlayers()) {
			if (other != player && !MemoryInvasion.isInside(other)
					&& other.squaredDistanceTo(player) <= radiusSq) {
				observeParticipant(segment, other);
			}
		}
		// 参与者身上正在带着的鬼眼、已经嵌进鬼槽的鬼，也要在记忆里留一份。
		recordParticipantGhosts(segment, world, open.owner);

		// 掉落物只扫地面附近，避免整根世界高度；这一段已经记满 256 件就直接跳过查询。
		if (segment.objects.size() < MAX_OBJECTS_PER_SEGMENT) {
			Box box = new Box(player.getX() - RADIUS, player.getY() - 32, player.getZ() - RADIUS,
					player.getX() + RADIUS, player.getY() + 32, player.getZ() + RADIUS);
			for (ItemEntity entity : world.getEntitiesByClass(ItemEntity.class, box,
					item -> !item.getStack().isEmpty() && !CausalLedger.isMemoryCopy(item.getStack()))) {
			if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
				break;
			}
			ItemStack stack = entity.getStack();
			UUID ownerId = groundOwner(entity, player);
			// 鬼眼按类型认；普通掉落物按实体 UUID 认，不再往物品上写随机标签。
			String ghostType = CausalLedger.ghostTypeOf(stack);
			String causalId = ghostType.isEmpty()
					? CausalLedger.groundId(segment.dimension, entity)
					: CausalLedger.ghostId(ownerId, ghostType);
			if (causalId.isEmpty()) {
				continue;
			}
			MemorySegment.StoredObject existing = segment.object(causalId);
			if (existing != null) {
				// 同一件东西掉在两个人的范围里：两个人都算它的主人。
				existing.addOwner(ownerId);
				continue;
			}
			MemorySegment.StoredObject object = stored(stack, causalId,
					entity.getX() - segment.x, entity.getY() - segment.y, entity.getZ() - segment.z,
					relativeTick(segment, world));
			if (object == null) {
				continue;
			}
			object.addOwner(ownerId);
			object.source = "ground";
			ServerPlayerEntity observer = player;
			if (world.getServer() != null && !ownerId.equals(player.getUuid())) {
				ServerPlayerEntity ownerPlayer = world.getServer().getPlayerManager().getPlayer(ownerId);
				if (ownerPlayer != null && ownerPlayer.getServerWorld() == world) {
					observer = ownerPlayer;
				}
			}
			CausalLedger.observe(observer, causalId, stack, segment.dimension,
					entity.getX(), entity.getY(), entity.getZ());
			segment.objects.add(object);
			}
		}
		// 地上那件已经被捡走/合并掉的，记下它消失的时间；
		// 同时看看是哪个参与者捡进了背包，把归属补给他。
		syncGroundRemovals(segment, world);

		// 摸过的容器：每 5 秒最多翻 3 个，只翻这一段还没翻过的
		if (world.getTime() % 100 == 0) {
			scanContainers(segment, player, world);
		}
	}

	/**
	 * 开段时扫描三维快照范围内的容器方块。
	 *
	 * <p>只扫描快照覆盖的 4×4 个区块，不碰 128 格半径外的容器；
	 * 这样记忆里能重建的容器一定有记录时的内容，不会出现“箱子在、里面空的”。
	 */
	private static void scanVolumeContainers(MemorySegment segment, ServerPlayerEntity owner,
			ServerWorld world) {
		if (segment == null || owner == null || world == null) {
			return;
		}
		int half = MemoryVolume.SIZE_XZ / 2;
		int halfY = MemoryVolume.SIZE_Y / 2;
		int minX = segment.x - half;
		int maxX = segment.x + half - 1;
		int minZ = segment.z - half;
		int maxZ = segment.z + half - 1;
		int minY = segment.y - halfY;
		int maxY = segment.y + halfY - 1;
		int minChunkX = minX >> 4;
		int maxChunkX = maxX >> 4;
		int minChunkZ = minZ >> 4;
		int maxChunkZ = maxZ >> 4;
		for (int cx = minChunkX; cx <= maxChunkX; cx++) {
			for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
				if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
					return;
				}
				if (!world.isChunkLoaded(cx, cz)) {
					continue;
				}
				var chunk = world.getChunk(cx, cz);
				for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
					if (!(blockEntity instanceof Inventory inventory)) {
						continue;
					}
					BlockPos pos = blockEntity.getPos();
					if (pos.getX() < minX || pos.getX() > maxX
							|| pos.getZ() < minZ || pos.getZ() > maxZ
							|| pos.getY() < minY || pos.getY() > maxY) {
						continue;
					}
					String key = world.getRegistryKey().getValue() + "@"
							+ pos.getX() + "," + pos.getY() + "," + pos.getZ();
					addContainerContents(segment, owner, pos, key, inventory, world);
				}
			}
		}
	}

	/**
	 * 只查「这一段里的参与者各自册子里」、当前这一段没查过、并且就在记录范围内的容器。
	 *
	 * <p>不再把所有玩家的容器册子合并成一张全量表：每个人摸过的箱子只归他自己，
	 * 这样目标玩家越多也不会把扫描量摊到所有人头上。
	 */
	private static void scanContainers(MemorySegment segment, ServerPlayerEntity player, ServerWorld world) {
		if (world.getServer() == null) {
			return;
		}
		// 两套预算分开：每轮最多新发现 3 只容器，另外最多同步 3 只已知容器的移除。
		// 以前已知容器也占「新发现」名额，列表前部三只旧箱子会把后面的新箱子永远饿死。
		int scanned = 0;
		int synced = 0;
		for (MemorySegment.Participant participant : new ArrayList<>(segment.participants)) {
			if (scanned >= 3 && synced >= 3) {
				return;
			}
			ServerPlayerEntity owner;
			try {
				owner = world.getServer().getPlayerManager().getPlayer(UUID.fromString(participant.uuid));
			} catch (RuntimeException ignored) {
				continue;
			}
			if (owner == null || owner.getServerWorld() != world) {
				continue;
			}
			for (ContainerBook.Ref ref : ContainerBook.list(owner.getUuid())) {
				if (scanned >= 3 && synced >= 3) {
					return;
				}
				if (!ref.dimension.equals(segment.dimension) || ref.ender) {
					continue;
				}
				if (Math.abs(ref.x - player.getX()) > RADIUS
						|| Math.abs(ref.z - player.getZ()) > RADIUS
						|| Math.abs(ref.y - player.getY()) > 64) {
					continue;
				}
				if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
					continue;
				}
				String key = participant.uuid + "|" + ref.key();
				// 第一次扫到才把内容记成物件；之后只核对“哪些已经不在了”，
				// 免得目标拿走一半后，剩下那一半又生成第二份复制品。
				boolean first = !segment.scannedContainers.contains(key);
				if (first) {
					if (scanned >= 3) {
						continue;
					}
				} else if (synced >= 3) {
					continue;
				}
				BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
				if (!(blockEntity instanceof Inventory inventory)) {
					continue;
				}
				if (first) {
					segment.scannedContainers.add(key);
					// 对象名额满了就不再新增内容，但下面的移除同步必须继续跑，
					// 否则记忆箱会一直显示目标后来已经拿走的东西。
					if (segment.objects.size() < MAX_OBJECTS_PER_SEGMENT) {
						addContainerContents(segment, owner,
								new BlockPos(ref.x, ref.y, ref.z), ref.key(), inventory, world);
					}
					scanned++;
				}
				syncContainerRemovals(segment, owner,
						new BlockPos(ref.x, ref.y, ref.z), ref.key(), inventory, world);
				synced++;
			}
		}
	}

	/**
	 * 玩家打开容器的那一刻，先把里面还没被拿走的东西记进正在录的段。
	 *
	 * <p>必须赶在 GUI 打开、玩家开始拿东西之前——否则等 5 秒一次的定时扫描，
	 * 箱子可能已经被掏空，记忆里就没有“可以提前拿走”的那份了。
	 */
	public static void onContainerOpened(ServerPlayerEntity player, BlockPos pos, Inventory inventory) {
		if (player == null || pos == null || inventory == null
				|| MemoryInvasion.isInside(player)) {
			return;
		}
		ServerWorld world = player.getServerWorld();
		if (world == null || world.getServer() == null) {
			return;
		}
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.world != world) {
				continue;
			}
			ServerPlayerEntity owner = world.getServer().getPlayerManager().getPlayer(open.owner);
			if (owner == null || owner.getServerWorld() != world) {
				continue;
			}
			try {
				if (!player.getUuid().equals(open.owner)
						&& player.squaredDistanceTo(owner) > RADIUS * RADIUS) {
					continue;
				}
			} catch (RuntimeException ignored) {
				continue;
			}
			if (Math.abs(pos.getX() - player.getX()) > RADIUS
					|| Math.abs(pos.getZ() - player.getZ()) > RADIUS
					|| Math.abs(pos.getY() - player.getY()) > 64) {
				continue;
			}
			MemorySegment segment = open.segment;
			String key = world.getRegistryKey().getValue() + "@"
					+ pos.getX() + "," + pos.getY() + "," + pos.getZ();
			String scanKey = player.getUuid() + "|" + key;
			// 不能因为定时扫描先扫过就跳过；也不能因为“这一段里开过一次”就跳过。
			// 箱子可能是空的时被扫过，后来才被放进面包；每次打开都重新核对当前内容，
			// 由 addContainerContents 对同一槽位做更新，不会生成第二份复制品。
			segment.scannedContainers.add(scanKey);
			segment.openedContainers.add(scanKey);
			// 对象名额满只挡“新增内容”，移除同步必须照跑，
			// 否则地面杂物占满 256 件后，这只箱子会一直显示已被拿走的东西。
			if (segment.objects.size() < MAX_OBJECTS_PER_SEGMENT) {
				addContainerContents(segment, player, pos, key, inventory, world);
			}
			syncContainerRemovals(segment, player, pos, key, inventory, world);
		}
	}

	/**
	 * 玩家关掉容器界面时，补一次移除核对。
	 *
	 * <p>打开时已经记下了箱子里有什么；关屏时再对一次，目标在界面里拿走的
	 * 东西就能记在“关屏那个 tick”，不用等 5 秒一次的定时扫描。
	 */
	public static void onContainerClosed(ServerPlayerEntity player, ServerWorld world,
			BlockPos pos, Inventory inventory) {
		if (player == null || world == null || pos == null || inventory == null
				|| MemoryInvasion.isInside(player) || world.getServer() == null) {
			return;
		}
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.world != world) {
				continue;
			}
			ServerPlayerEntity owner = world.getServer().getPlayerManager().getPlayer(open.owner);
			if (owner == null || owner.getServerWorld() != world) {
				continue;
			}
			try {
				if (!player.getUuid().equals(open.owner)
						&& player.squaredDistanceTo(owner) > RADIUS * RADIUS) {
					continue;
				}
			} catch (RuntimeException ignored) {
				continue;
			}
			if (Math.abs(pos.getX() - player.getX()) > RADIUS
					|| Math.abs(pos.getZ() - player.getZ()) > RADIUS
					|| Math.abs(pos.getY() - player.getY()) > 64) {
				continue;
			}
			String key = world.getRegistryKey().getValue() + "@"
					+ pos.getX() + "," + pos.getY() + "," + pos.getZ();
			open.segment.scannedContainers.add(player.getUuid() + "|" + key);
			syncContainerRemovals(open.segment, player, pos, key, inventory, world);
		}
	}

	/**
	 * 目标在现实里合成了东西：把被吃掉的材料从记忆里扣掉，并把成品记成一件新物件。
	 *
	 * <p>以前只给鬼眼建链，普通材料→成品完全断线：记忆箱里还摆着已经被合成的木板，
	 * 地上又凭空多出木棍。这里按“每个合成格消耗 1 件”扣材料，再按合成时刻
	 * 在目标脚下放成品；结算时由 {@code craftedInto} 把材料单换成成品单。
	 */
	public static void recordCraft(ServerPlayerEntity player, Inventory input, ItemStack output) {
		if (player == null || input == null || output == null || output.isEmpty()
				|| OPEN.isEmpty() || MemoryInvasion.isInside(player)) {
			return;
		}
		ServerWorld world = player.getServerWorld();
		if (world == null) {
			return;
		}
		List<CausalLedger.Part> parts = new ArrayList<>();
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getStack(i);
			if (stack.isEmpty() || CausalLedger.isMemoryCopy(stack)) {
				continue;
			}
			CausalLedger.Part part = new CausalLedger.Part();
			part.kind = CausalLedger.kindOf(stack);
			ItemStack one = stack.copy();
			one.setCount(1);
			part.itemSnbt = one.writeNbt(new NbtCompound()).toString();
			part.amount = 1;
			parts.add(part);
		}
		if (parts.isEmpty()) {
			return;
		}
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.world != world || open.segment == null) {
				continue;
			}
			UUID owner = open.owner;
			if (!owner.equals(player.getUuid())
					&& !open.segment.hasParticipant(player.getUuid())) {
				continue;
			}
			MemorySegment segment = open.segment;
			if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
				continue;
			}
			int now = relativeTick(segment, world);
			String craftId = CausalLedger.recordCraftEvent(player, parts, output);
			if (craftId.isEmpty()) {
				continue;
			}
			MemorySegment.StoredObject product = stored(output, craftId,
					player.getX() - segment.x, player.getY() - segment.y,
					player.getZ() - segment.z, now);
			if (product == null) {
				continue;
			}
			for (CausalLedger.Part part : parts) {
				consumeBatch(segment, player, part.kind, part.amount, now, craftId);
			}
			product.source = "craft";
			product.addOwner(player.getUuid());
			segment.objects.add(product);
		}
	}

	/**
	 * 从这段记忆里扣掉一批被合成的材料，并把它指向成品。
	 *
	 * <p>优先扣容器里的批次（那才是记忆里看得到的东西），其次扣上一次合成的成品，
	 * 最后才扣地面掉落物；同一来源取最晚记录的那批，尽量贴近合成发生的位置。
	 */
	private static void consumeBatch(MemorySegment segment, ServerPlayerEntity player, String kind,
			int amount, int t, String craftId) {
		if (segment == null || kind == null || kind.isEmpty() || amount <= 0) {
			return;
		}
		MemorySegment.StoredObject best = null;
		long bestRank = Long.MIN_VALUE;
		for (MemorySegment.StoredObject object : segment.objects) {
			if (object.causalId == null || object.causalId.isEmpty()) {
				continue;
			}
			if (!"container".equals(object.source) && !"craft".equals(object.source)
					&& !"ground".equals(object.source)) {
				continue;
			}
			if (object.craftedInto != null && !object.craftedInto.isEmpty()) {
				continue;
			}
			if (!object.owns(player.getUuid())) {
				continue;
			}
			if (object.countAt(t) <= 0) {
				continue;
			}
			ItemStack stack = parseSnbt(object.itemSnbt);
			if (stack.isEmpty() || !kind.equals(CausalLedger.kindOf(stack))) {
				continue;
			}
			long rank = sourceRank(object.source) * 1_000_000L + object.t;
			if (rank > bestRank) {
				bestRank = rank;
				best = object;
			}
		}
		if (best == null) {
			return;
		}
		int take = Math.min(amount, best.countAt(t));
		if (take <= 0) {
			return;
		}
		best.addChange(t, -take);
		if ("container".equals(best.source)) {
			// 容器批次用 remaining 记“上一次实际看到的数量”，
			// 这里同步成扣减后的值，下一次同步才不会把同一次消耗再算一遍。
			best.remaining = best.countAt(t);
		}
		if (best.countAt(t) <= 0) {
			best.craftedInto = craftId;
			best.removedAt = Math.max(1, t);
		}
	}

	private static int sourceRank(String source) {
		if ("container".equals(source)) {
			return 3;
		}
		if ("craft".equals(source)) {
			return 2;
		}
		return 1;
	}
	private static void addContainerContents(MemorySegment segment, ServerPlayerEntity owner,
			BlockPos pos, String key, Inventory inventory, ServerWorld world) {
		for (int i = 0; i < inventory.size(); i++) {
			if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
				return;
			}
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || CausalLedger.isMemoryCopy(stack)) {
				continue;
			}
			String kind = CausalLedger.kindOf(stack);
			MemorySegment.StoredObject existing = containerObject(segment, key, i, kind);
			if (existing != null) {
				// 同一槽位、同一种东西只是数量变了：更新剩余量，不新建第二个物件。
				// 这一步是“目标拿走一部分后，记忆里还剩一部分”的基础。
				int before = existing.remaining < 0
						? countObjectStack(existing) : existing.remaining;
				int actual = stack.getCount();
				if (existing.initialCount < 0) {
					existing.initialCount = before;
				}
				if (actual != before) {
					existing.addChange(relativeTick(segment, world), actual - before);
				}
				existing.itemSnbt = stack.writeNbt(new NbtCompound()).toString();
				existing.remaining = actual;
				existing.removedAt = actual <= 0 ? Math.max(1, relativeTick(segment, world)) : 0;
				existing.addOwner(owner.getUuid());
				continue;
			}
			// 容器里的东西一律按「容器 + 槽位 + 种类」认；数量单独记。
			// 鬼眼也走容器 id，不能和背包里的同类鬼眼撞 id。
			String causalId = CausalLedger.containerId(segment.dimension, pos, i, stack);
			if (causalId.isEmpty()) {
				continue;
			}
			MemorySegment.StoredObject object = stored(stack, causalId,
					pos.getX() - segment.x, pos.getY() - segment.y, pos.getZ() - segment.z,
					relativeTick(segment, world));
			if (object == null) {
				continue;
			}
			object.addOwner(owner.getUuid());
			object.source = "container";
			object.containerKey = key;
			object.sourceSlot = i;
			CausalLedger.observe(owner, causalId, stack, segment.dimension,
					pos.getX(), pos.getY(), pos.getZ());
			segment.objects.add(object);
		}
	}

	private static MemorySegment.StoredObject containerObject(MemorySegment segment,
			String key, int slot, String kind) {
		MemorySegment.StoredObject fallback = null;
		int sameKind = 0;
		for (MemorySegment.StoredObject object : segment.objects) {
			if (!"container".equals(object.source) || !key.equals(object.containerKey)) {
				continue;
			}
			if (object.sourceSlot == slot && object.itemSnbt.isEmpty()) {
				// 这一格被拿空后又被放回同一种东西：沿用原来的批次，
				// 否则同一 causalId 会生成第二份物件。
				return object;
			}
			if (object.itemSnbt.isEmpty()) {
				continue;
			}
			try {
				ItemStack stack = ItemStack.fromNbt(StringNbtReader.parse(object.itemSnbt));
				if (stack.isEmpty() || !kind.equals(CausalLedger.kindOf(stack))) {
					continue;
				}
			} catch (Exception ignored) {
				continue;
			}
			if (object.sourceSlot == slot) {
				return object;
			}
			fallback = object;
			sameKind++;
		}
		// 目标把这一堆挪了槽：同一种东西只剩一个批次时，跟着槽位走，不新建第二份。
		// 有两堆以上就分不清了，交给调用方按新槽位建批次，避免把两堆都算到一批上。
		if (sameKind == 1 && fallback != null) {
			fallback.sourceSlot = slot;
			return fallback;
		}
		return null;
	}

	/**
	 * 对照容器当前内容，给已经不在了的物件记一个 {@code removedAt}。
	 *
	 * <p>这不是“实时交集”：物件仍然会从记录时开始摆在记忆箱里，只是到了它
	 * 被目标拿走的那个 tick 才从箱子里消失。施术者在那之前伸手，还是能提前拿走。
	 */
	private static void syncContainerRemovals(MemorySegment segment, ServerPlayerEntity owner,
			BlockPos pos, String key, Inventory inventory, ServerWorld world) {
		if (segment == null || owner == null || pos == null || key == null || inventory == null) {
			return;
		}
		int now = relativeTick(segment, world);
		for (MemorySegment.StoredObject object : segment.objects) {
			if (!key.equals(object.containerKey)) {
				continue;
			}
			int actual = countContainerObject(inventory, object);
			int before = object.remaining < 0 ? countObjectStack(object) : object.remaining;
			if (actual != before) {
				object.addChange(now, actual - before);
				if (actual < before) {
					object.targetRemoved += before - actual;
				}
			}
			object.remaining = actual;
			if (actual <= 0) {
				if (object.removedAt == 0) {
					object.removedAt = Math.max(1, now);
				}
			} else {
				// 又放回去了：取消整件消失；数量仍按实际剩余显示。
				object.removedAt = 0;
			}
		}
	}

	/** 容器里这个批次现在还剩多少；优先按原槽位，挪槽后只有唯一同类堆才认。 */
	private static int countContainerObject(Inventory inventory, MemorySegment.StoredObject object) {
		if (inventory == null || object == null || object.itemSnbt.isEmpty()) {
			return 0;
		}
		ItemStack template;
		try {
			template = ItemStack.fromNbt(StringNbtReader.parse(object.itemSnbt));
		} catch (Exception ignored) {
			return 0;
		}
		if (template.isEmpty()) {
			return 0;
		}
		String kind = CausalLedger.kindOf(template);
		if (object.sourceSlot >= 0 && object.sourceSlot < inventory.size()) {
			ItemStack atSlot = inventory.getStack(object.sourceSlot);
			if (!atSlot.isEmpty() && kind.equals(CausalLedger.kindOf(atSlot))) {
				return atSlot.getCount();
			}
		}
		int stacks = 0;
		int total = 0;
		int foundSlot = -1;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && !CausalLedger.isMemoryCopy(stack)
					&& kind.equals(CausalLedger.kindOf(stack))) {
				stacks++;
				total += stack.getCount();
				foundSlot = i;
			}
		}
		// 只有一堆同类时才认为“挪了个槽”；两堆以上分不清，宁可当这个批次已被拿走，
		// 也不能把两堆都算到同一批次上，造成记忆里凭空多出一倍。
		if (stacks == 1) {
			object.sourceSlot = foundSlot;
			return total;
		}
		return 0;
	}

	private static int countObjectStack(MemorySegment.StoredObject object) {
		if (object == null || object.itemSnbt.isEmpty()) {
			return 0;
		}
		try {
			return ItemStack.fromNbt(StringNbtReader.parse(object.itemSnbt)).getCount();
		} catch (Exception ignored) {
			return 0;
		}
	}

	private static MemorySegment.StoredObject stored(ItemStack stack, String causalId,
			double x, double y, double z, int t) {
		String snbt = stack.writeNbt(new NbtCompound()).toString();
		if (snbt.length() > MAX_SNBT_LENGTH) {
			return null;
		}
		MemorySegment.StoredObject object = new MemorySegment.StoredObject();
		object.causalId = causalId;
		object.itemSnbt = snbt;
		object.x = x;
		object.y = y;
		object.z = z;
		object.t = Math.max(0, t);
		object.initialCount = stack.getCount();
		object.remaining = stack.getCount();
		return object;
	}

	/** 这段记忆里的相对 tick；回放按这个时间把东西一件件放出来。 */
	private static int relativeTick(MemorySegment segment, ServerWorld world) {
		if (segment == null || world == null) {
			return 0;
		}
		long t = world.getTime() - segment.startTick;
		return (int) Math.max(0L, Math.min(20L * 120L, t));
	}

	/** 掉落物归丢它的人；读不到主人（自然掉落 / 老数据）就算给记录者。 */
	private static UUID groundOwner(ItemEntity entity, ServerPlayerEntity recorder) {
		try {
			var owner = entity.getOwner();
			return owner == null ? recorder.getUuid() : owner.getUuid();
		} catch (Throwable ignored) {
			return recorder.getUuid();
		}
	}

	/**
	 * 对照地面实体，给被捡走的东西记消失时间，并把归属补给捡它的人。
	 */
	private static void syncGroundRemovals(MemorySegment segment, ServerWorld world) {
		if (segment == null || world == null) {
			return;
		}
		int now = relativeTick(segment, world);
		for (MemorySegment.StoredObject object : new ArrayList<>(segment.objects)) {
			if (!"ground".equals(object.source)) {
				continue;
			}
			UUID id = groundEntityId(object.causalId);
			if (id == null) {
				continue;
			}
			int bx = (int) Math.floor(segment.x + object.x);
			int bz = (int) Math.floor(segment.z + object.z);
			if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
				continue;
			}
			Entity entity = world.getEntity(id);
			boolean present = entity instanceof ItemEntity item && !item.isRemoved();
			if (present) {
				ItemEntity item = (ItemEntity) entity;
				int actual = item.getStack().isEmpty() ? 0 : item.getStack().getCount();
				int before = object.remaining < 0 ? countObjectStack(object) : object.remaining;
				if (actual < before) {
					object.targetRemoved += before - actual;
				}
				if (actual != before) {
					object.addChange(now, actual - before);
				}
				object.remaining = actual;
				object.removedAt = actual <= 0 ? Math.max(1, now) : 0;
				continue;
			}
			if (object.removedAt == 0) {
				int before = object.remaining < 0 ? countObjectStack(object) : object.remaining;
				if (before > 0) {
					object.targetRemoved += before;
					object.addChange(now, -before);
				}
				object.remaining = 0;
				object.removedAt = Math.max(1, now);
				addOwnerIfHolding(segment, world, object);
			}
		}
	}

	private static UUID groundEntityId(String causalId) {
		if (causalId == null) {
			return null;
		}
		int hash = causalId.lastIndexOf('#');
		if (hash < 0 || hash + 1 >= causalId.length()) {
			return null;
		}
		try {
			return UUID.fromString(causalId.substring(hash + 1));
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	/** 谁背包里已经有这件东西了，就把谁补成主人。 */
	private static void addOwnerIfHolding(MemorySegment segment, ServerWorld world,
			MemorySegment.StoredObject object) {
		if (segment == null || world == null || world.getServer() == null) {
			return;
		}
		ItemStack template = parseSnbt(object.itemSnbt);
		if (template.isEmpty()) {
			return;
		}
		String itemId = Registries.ITEM.getId(template.getItem()).toString();
		for (MemorySegment.Participant participant : segment.participants) {
			ServerPlayerEntity player;
			try {
				player = world.getServer().getPlayerManager()
						.getPlayer(UUID.fromString(participant.uuid));
			} catch (RuntimeException ignored) {
				continue;
			}
			if (player == null || player.getServerWorld() != world) {
				continue;
			}
			var inventory = player.getInventory();
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (!stack.isEmpty() && !CausalLedger.isMemoryCopy(stack)
						&& itemId.equals(Registries.ITEM.getId(stack.getItem()).toString())) {
					object.addOwner(player.getUuid());
					break;
				}
			}
		}
	}

	private static ItemStack parseSnbt(String snbt) {
		try {
			return ItemStack.fromNbt(net.minecraft.nbt.StringNbtReader.parse(snbt));
		} catch (Exception ignored) {
			return ItemStack.EMPTY;
		}
	}

	private static void observeParticipant(MemorySegment segment, ServerPlayerEntity player) {
		String uuid = player.getUuid().toString();
		for (MemorySegment.Participant participant : segment.participants) {
			if (uuid.equals(participant.uuid)) {
				participant.x = player.getX();
				participant.y = player.getY();
				participant.z = player.getZ();
				participant.name = player.getName().getString();
				return;
			}
		}
		if (segment.participants.size() < 32) {
			segment.participants.add(new MemorySegment.Participant(
					player.getUuid(), player.getName().getString(),
					player.getX(), player.getY(), player.getZ()));
		}
	}

	/** 记录参与者身上的鬼眼和鬼槽；普通背包物品不记，避免整包东西都变成唯一物。 */
	private static void recordParticipantGhosts(MemorySegment segment, ServerWorld world, UUID owner) {
		if (world.getServer() == null) {
			return;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		for (MemorySegment.Participant participant : segment.participants) {
			if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
				return;
			}
			ServerPlayerEntity player;
			try {
				player = world.getServer().getPlayerManager()
						.getPlayer(UUID.fromString(participant.uuid));
			} catch (RuntimeException ignored) {
				continue;
			}
			if (player == null || player.getServerWorld() != world) {
				continue;
			}
			// 鬼槽也要记进这段记忆：入侵别人的记忆时，右键他的回放影子才能夺他的鬼。
			// 进自己的记忆时由 MemoryInvasion 的归属过滤挡掉，不会在脚边刷出来。
			var inventory = player.getInventory();
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (CausalLedger.isUniqueGhostItem(stack)) {
					addHeldObject(segment, player, stack, participant);
				}
			}
			if (api == null) {
				continue;
			}
			for (int slot = 0; slot < 10; slot++) {
				try {
					ItemStack stack = api.getGhostSlotItem(player, slot);
					if (stack == null || stack.isEmpty()) {
						continue;
					}
					String type = api.getGhostType(stack);
					if (type == null || type.isEmpty()) {
						continue;
					}
					// 槽位 id 本身就是稳定的，不再往读出来的物品副本上写标签。
					String causalId = CausalLedger.ghostSlotId(player.getUuid(), slot, type);
					addObjectWithId(segment, player, stack, causalId, participant, "ghost_slot", "");
				} catch (Throwable ignored) {
					// 未解锁槽位
				}
			}
		}
	}

	private static void addHeldObject(MemorySegment segment, ServerPlayerEntity player,
			ItemStack stack, MemorySegment.Participant participant) {
		if (stack == null || stack.isEmpty() || CausalLedger.isMemoryCopy(stack)) {
			return;
		}
		String type = CausalLedger.ghostTypeOf(stack);
		if (type.isEmpty()) {
			return;
		}
		String causalId = CausalLedger.ghostId(player.getUuid(), type);
		if (causalId.isEmpty()) {
			return;
		}
		addObjectWithId(segment, player, stack, causalId, participant, "inventory", "");
	}

	private static void addObjectWithId(MemorySegment segment, ServerPlayerEntity player,
			ItemStack stack, String causalId, MemorySegment.Participant participant,
			String source, String containerKey) {
		if (causalId.isEmpty()) {
			return;
		}
		MemorySegment.StoredObject existing = segment.object(causalId);
		if (existing != null) {
			// 同一件东西被两个人拿着/摸到：只增归属，不重复存 NBT。
			existing.addOwner(player.getUuid());
			if (existing.containerKey.isEmpty() && containerKey != null && !containerKey.isEmpty()) {
				existing.containerKey = containerKey;
			}
			return;
		}
		if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
			return;
		}
		MemorySegment.StoredObject object = stored(stack, causalId,
				participant.x - segment.x, participant.y - segment.y, participant.z - segment.z,
				relativeTick(segment, player.getServerWorld()));
		if (object == null) {
			return;
		}
		object.addOwner(player.getUuid());
		object.source = source;
		object.containerKey = containerKey == null ? "" : containerKey;
		CausalLedger.observe(player, causalId, stack, segment.dimension,
				participant.x, participant.y, participant.z);
		segment.objects.add(object);
	}

	private static void close(UUID owner) {
		Open open = OPEN.remove(owner);
		if (open == null) {
			return;
		}
		MinecraftServer server = open.world.getServer();
		if (server != null) {
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(owner);
			if (player != null && player.getServerWorld() == open.world) {
				appendTrack(open.segment, player);
				// 封段前再核对一次容器：目标在最后几秒拿走的东西也要记下 removedAt。
				scanContainers(open.segment, player, open.world);
			}
		}
		// 不再在段尾把参与者的整个背包快照塞进记忆。
		// 背包里的东西是「已经拿到的」，不是记忆场景里的物件；
		// 一旦当成可拾取物铺出来，进记忆就会看到自己的整包东西掉在地上。
		MemoryTimeline.add(owner, open.segment);
	}

	/** 进记忆前收尾当前段，别把记忆里的路记回自己的时间线。 */
	public static void suspend(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		if (MemoryInvasion.isInside(player)) {
			close(player.getUuid());
			return;
		}
		Open open = OPEN.get(player.getUuid());
		if (open != null && open.key == player.getServerWorld().getRegistryKey()) {
			// 先把这一秒内刚丢下的东西补采一次，再封段。
			ServerWorld world = player.getServerWorld();
			sample(open, player, world);
			// 刚塞进箱子就进门的情况：不等 5 秒轮询，封段前补翻一次。
			scanContainers(open.segment, player, world);
		}
		close(player.getUuid());
	}

	public static void flushAll() {
		for (UUID owner : new HashSet<>(OPEN.keySet())) {
			close(owner);
		}
		MemoryTimeline.save();
		CausalLedger.save();
	}
}
