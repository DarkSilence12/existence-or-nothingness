package he.skill.memory;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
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
import net.minecraft.entity.player.PlayerInventory;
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
import java.util.LinkedHashMap;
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

	/**
	 * 记录半径（水平 X/Z，8 个区块）。1.19.64 起与 {@link MemoryVolume#RADIUS} 同源，
	 * 不再在录制侧另写一份 128；垂直半高统一引用 {@link MemoryVolume#RADIUS_Y}（=64）。
	 */
	public static final double RADIUS = MemoryVolume.memoryRadiusDouble();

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

		// 1.19.77：掉落物一加载就记，不再只等每秒采样。
		// 旧链路里「丢出→1 秒内又被捡走/合并」的掉落物从未被 sample 看到，
		// 记忆里自然没有它，退出时也无从追溯；这里用实体加载事件补首帧。
		ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
			if (!(entity instanceof ItemEntity item) || OPEN.isEmpty()) {
				return;
			}
			try {
				for (Open open : new ArrayList<>(OPEN.values())) {
					if (open.world != world || open.segment == null) {
						continue;
					}
					ServerPlayerEntity observer = world.getServer() == null ? null
							: world.getServer().getPlayerManager().getPlayer(open.owner);
					recordGroundEntity(open.segment, observer, world, item);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 掉落物加载即记失败", t);
			}
		});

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
		// 分帧体积采集每 tick 推进固定预算：必须放在 SAMPLE_TICKS 早退之前，
		// 否则采集帧会被 20 tick 采样节奏卡住，无法在段长内采完。
		try {
			MemoryVolume.tickCaptures();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 分帧体积采集推进异常", t);
		}
		// 账本增量淘汰所需的全局 tick 时钟（最后触碰 tick）。
		try {
			CausalLedger.onServerTick(server.getTicks());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 账本 tick 时钟刷新异常", t);
		}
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
		// P3-10：落盘节流 6000 tick = 5 分钟，崩服最多丢 5 分钟；改成 600 tick（30 秒），
		// 配合封段即脏，崩溃窗口压到半分钟内。
		if (server.getTicks() % 600 == 0) {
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
				// 封段即请求落盘：新段不该等到下一个 30 秒节流点才写盘。
				try {
					MemoryTimeline.saveIfDirty();
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] 封段即时保存请求失败 owner={}", uuid, t);
				}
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
			// 垂直半高与快照体积同源（MemoryVolume.RADIUS_Y=64），不再写死 64。
			Box box = new Box(owner.getX() - RADIUS, owner.getY() - MemoryVolume.RADIUS_Y,
					owner.getZ() - RADIUS, owner.getX() + RADIUS,
					owner.getY() + MemoryVolume.RADIUS_Y, owner.getZ() + RADIUS);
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

		// 掉落物查询盒：水平用录制半径，垂直半高与快照同源 RADIUS_Y（1.19.64 起不再写死 32）。
		// 注：旧版这里刻意用 ±32 的“地面近距采集窗”，本体裁决统一为 RADIUS_Y=64；
		// 超出快照体积的对象仍会在入段时由 addObject→markMissingIfOutOfRange 置 missing，不会误回放。
		// 这一段已经记满 256 件就直接跳过查询。
		// 1.19.77：查询盒以「段中心」为准，不再跟着记录者走。段中心是固定的，
		// 玩家跑远后原来中心附近的地面物仍属于这段记忆；旧写法用 player 坐标，
		// 跑出 128 格后中心那批东西就再也扫不到，回放里直接缺失。
		scanGround(segment, player, world);
		// 地上那件已经被捡走/合并掉的，记下它消失的时间；
		// 同时看看是哪个参与者捡进了背包，把归属补给他。
		syncGroundRemovals(segment, world);

		// 摸过的容器：每 5 秒最多翻 3 个，只翻这一段还没翻过的
		if (world.getTime() % 100 == 0) {
			scanContainers(segment, player, world);
		}
	}

	/**
	 * 1.19.77：扫描并记录段中心 128 格内的地面掉落物。
	 *
	 * <p>与旧内联循环相比只改了查询中心（段中心而非玩家当前位置）并补充全程日志；
	 * 段对象上限仍是 {@link #MAX_OBJECTS_PER_SEGMENT}，到顶会明确打出一条 capped。
	 */
	private static void scanGround(MemorySegment segment, ServerPlayerEntity player, ServerWorld world) {
		if (segment == null || world == null) {
			return;
		}
		if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
			TraceLog.log("ground scan skip segment=%s reason=object-cap objects=%d",
					segment.id, segment.objects.size());
			return;
		}
		Box box = new Box(segment.x - RADIUS, segment.y - MemoryVolume.RADIUS_Y, segment.z - RADIUS,
				segment.x + RADIUS, segment.y + MemoryVolume.RADIUS_Y, segment.z + RADIUS);
		int scanned = 0;
		int added = 0;
		for (ItemEntity entity : world.getEntitiesByClass(ItemEntity.class, box,
				item -> !item.getStack().isEmpty() && !CausalLedger.isMemoryCopy(item.getStack()))) {
			scanned++;
			if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
				TraceLog.log("ground scan capped segment=%s scanned=%d added=%d reason=object-cap",
						segment.id, scanned, added);
				break;
			}
			if (recordGroundEntity(segment, player, world, entity)) {
				added++;
			}
		}
		TraceLog.log("ground scan segment=%s center=%d,%d,%d scanned=%d added=%d objects=%d",
				segment.id, segment.x, segment.y, segment.z, scanned, added, segment.objects.size());
	}

	/**
	 * 记一只掉落物；返回是否新建了段对象。采样与实体加载事件共用这一条路径。
	 */
	private static boolean recordGroundEntity(MemorySegment segment, ServerPlayerEntity player,
			ServerWorld world, ItemEntity entity) {
		if (segment == null || world == null || entity == null || entity.isRemoved()) {
			return false;
		}
		ItemStack stack = entity.getStack();
		if (stack.isEmpty() || CausalLedger.isMemoryCopy(stack)) {
			return false;
		}
		double dx = entity.getX() - segment.x;
		double dy = entity.getY() - segment.y;
		double dz = entity.getZ() - segment.z;
		if (Math.abs(dx) > RADIUS || Math.abs(dz) > RADIUS || Math.abs(dy) > MemoryVolume.RADIUS_Y) {
			return false;
		}
		UUID observerId = player == null ? null : player.getUuid();
		UUID droppedBy = groundOwner(entity);
		UUID ownerId = droppedBy != null ? droppedBy : observerId;
		String ghostOrigin = droppedBy == null ? "" : droppedBy.toString();
		String ghostType = CausalLedger.ghostTypeOf(stack);
		String causalId = CausalLedger.groundId(segment.dimension, entity);
		if (causalId.isEmpty()) {
			return false;
		}
		MemorySegment.StoredObject existing = segment.object(causalId);
		if (existing != null) {
			if (ownerId != null) {
				existing.addOwner(ownerId);
			}
			existing.ghostType = ghostType;
			existing.ghostOrigin = ghostOrigin;
			return false;
		}
		MemorySegment.StoredObject object = stored(stack, causalId, dx, dy, dz,
				relativeTick(segment, world));
		if (object == null) {
			TraceLog.log("ground record skip segment=%s id=%s reason=stored-null kind=%s",
					segment.id, causalId, CausalLedger.kindOf(stack));
			return false;
		}
		if (ownerId != null) {
			object.addOwner(ownerId);
		}
		object.source = "ground";
		object.ghostType = ghostType;
		object.ghostOrigin = ghostOrigin;
		// v11.1：记下采样时的真实数量，后续合并/拾取只走 changes，不再依赖 -1 反解 SNBT。
		object.initialCount = stack.getCount();
		object.remaining = stack.getCount();
		// observer 一律用记录参与者：observe 写的是「谁在何时何地见过它」，
		// 丢出者只通过 ghostOrigin 溯源，不挂到 Record 归属上。
		if (player != null) {
			CausalLedger.observe(player, causalId, stack, segment.dimension,
					entity.getX(), entity.getY(), entity.getZ());
		}
		addObject(segment, object);
		TraceLog.log("ground record segment=%s id=%s kind=%s count=%d pos=%.2f,%.2f,%.2f owner=%s",
				segment.id, causalId, CausalLedger.kindOf(stack), stack.getCount(),
				entity.getX(), entity.getY(), entity.getZ(), ownerId);
		return true;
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
		// 段开启快照里双箱两半会各被 BlockEntity 枚举到一次（还可能跨 chunk 边界），
		// 用规范化 keyPos 字符串在整次扫描内去重，保证一只双箱只记一份 54 槽。
		Set<String> seenViews = new HashSet<>();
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
					if (!(blockEntity instanceof Inventory)) {
						continue;
					}
					BlockPos pos = blockEntity.getPos();
					if (pos.getX() < minX || pos.getX() > maxX
							|| pos.getZ() < minZ || pos.getZ() > maxZ
							|| pos.getY() < minY || pos.getY() > maxY) {
						continue;
					}
					// 非开箱路径也走 A 的统一规范化视图：双箱任一半都解析成较小坐标半箱在前的
					// 54 槽 DoubleInventory，keyPos 恒为较小半箱；单箱/木桶/潜影盒/末影箱返回自身。
					// 非容器方块实体 resolveView 返回 null，安静跳过；潜影盒等仍只记外层、不递归。
					ContainerBook.ContainerView view = ContainerBook.resolveView(world, pos);
					if (view == null) {
						continue;
					}
					String key = world.getRegistryKey().getValue() + "@"
							+ view.keyPos.getX() + "," + view.keyPos.getY() + "," + view.keyPos.getZ();
					if (!seenViews.add(key)) {
						// 双箱另一半已在本次扫描记过：按规范化 keyPos 去重，不丢内容也不重复落盘。
						continue;
					}
					addContainerContents(segment, owner, view.keyPos, key, view.inventory, world);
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
		// 同一次定时扫描内，同一参与者册子里双箱两半（或旧版按半箱坐标落的 Ref）
		// 规范化到同一 keyPos 后只处理一次；key 含 participant 前缀，不同参与者仍各自归属。
		Set<String> seenViews = new HashSet<>();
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
				// 垂直过滤与快照同源：> MemoryVolume.RADIUS_Y（64），不再写死 64。
				if (Math.abs(ref.x - player.getX()) > RADIUS
						|| Math.abs(ref.z - player.getZ()) > RADIUS
						|| Math.abs(ref.y - player.getY()) > MemoryVolume.RADIUS_Y) {
					continue;
				}
				if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
					continue;
				}
				// 非开箱路径同样走 A 的统一规范化视图：双箱任一半 Ref 都解析成较小半箱在前的
				// 54 槽 DoubleInventory；旧版按半箱坐标落的 Ref 也在此归一到 view.keyPos，
				// 与开箱路径（ContainerBook 用 view.keyPos 登记并调 onContainerOpened）同 key。
				BlockPos refPos = new BlockPos(ref.x, ref.y, ref.z);
				ContainerBook.ContainerView view = ContainerBook.resolveView(world, refPos);
				if (view == null) {
					continue;
				}
				String normalizedRefKey = world.getRegistryKey().getValue() + "@"
						+ view.keyPos.getX() + "," + view.keyPos.getY() + "," + view.keyPos.getZ();
				String key = participant.uuid + "|" + normalizedRefKey;
				if (!seenViews.add(key)) {
					continue;
				}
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
				if (first) {
					segment.scannedContainers.add(key);
					// 对象名额满了就不再新增内容，但下面的移除同步必须继续跑，
					// 否则记忆箱会一直显示目标后来已经拿走的东西。
					if (segment.objects.size() < MAX_OBJECTS_PER_SEGMENT) {
						addContainerContents(segment, owner,
								view.keyPos, normalizedRefKey, view.inventory, world);
					}
					scanned++;
				} else if (segment.objects.size() < MAX_OBJECTS_PER_SEGMENT) {
					// v17 (1.20.5)：已知容器也做一次内容同步。
					// 以前 first=false 只核对「哪些已经不在了」，于是漏斗/其他玩家往箱子里
					// 存东西、目标之后不再开箱时，整条录制链没有任何捕获点。
					// addContainerContents 对同槽同种类幂等（只更新数量/补新槽，不重复建件），
					// 目标取走造成的减少仍由下面的 syncContainerRemovals 记 removedAt；
					// 先同步内容再核对移除，两者看到的是同一个实际数量，不会互相误记。
					int before = segment.objects.size();
					addContainerContents(segment, owner,
							view.keyPos, normalizedRefKey, view.inventory, world);
					if (segment.objects.size() != before) {
						TraceLog.log("container rescan segment=%s key=%s objects=%d->%d",
								segment.id, normalizedRefKey, before, segment.objects.size());
					}
				}
				syncContainerRemovals(segment, owner,
						view.keyPos, normalizedRefKey, view.inventory, world);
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
			// 垂直过滤与快照同源：> MemoryVolume.RADIUS_Y（64），不再写死 64。
			if (Math.abs(pos.getX() - player.getX()) > RADIUS
					|| Math.abs(pos.getZ() - player.getZ()) > RADIUS
					|| Math.abs(pos.getY() - player.getY()) > MemoryVolume.RADIUS_Y) {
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
	 * 玩家关掉容器界面时，先按当前内容补一次登记，再做一次移除核对。
	 *
	 * <p>打开时已经记下了箱子里有什么；关屏时再对一次，目标在界面里拿走的
	 * 东西就能记在“关屏那个 tick”，不用等 5 秒一次的定时扫描。
	 *
	 * <p>v14（1.20.2）：关屏登记是「记录期间存进去的东西」唯一的捕获点——
	 * 开箱那一刻箱子可能是空的，界面里存入的物品没有任何其他事件会触发
	 * addContainerContents（定时扫描对已扫过的容器只做移除同步）。
	 * 关屏这一刻正是玩家最终放置后的稳定快照。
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
			// 垂直过滤与快照同源：> MemoryVolume.RADIUS_Y（64），不再写死 64。
			if (Math.abs(pos.getX() - player.getX()) > RADIUS
					|| Math.abs(pos.getZ() - player.getZ()) > RADIUS
					|| Math.abs(pos.getY() - player.getY()) > MemoryVolume.RADIUS_Y) {
				continue;
			}
			String key = world.getRegistryKey().getValue() + "@"
					+ pos.getX() + "," + pos.getY() + "," + pos.getZ();
			open.segment.scannedContainers.add(player.getUuid() + "|" + key);
			// v14（1.20.2）：存进去的东西也要记。此前这里只做移除核对，
			// 「记录期间放新箱子→往里存东西」整批漏记：开箱时箱子是空的，
			// addContainerContents 什么也没记；定时扫描对已在 scannedContainers
			// 里的容器只做移除同步；存款从头到尾进不了段，记忆里的箱子永远是空的。
			// 先按当前内容补登记再做移除核对；addContainerContents 对同槽同种类
			// 幂等（更新数量、不新建第二份复制品），反复开关箱不会重复物件。
			int objectsBefore = open.segment.objects.size();
			// v15（1.20.6）：先把本次从容器里拿走的量归因给关屏玩家，并续 carried 批次。
			// 必须在 addContainerContents 之前算 before：它会把 remaining 刷成关屏时的现值，
			// 之后再算就拿不到「拿走了多少」，容器物品会永远停在原槽，无法追溯进背包/合成链。
			attributeContainerPickups(open.segment, player, key, inventory, world);
			if (open.segment.objects.size() < MAX_OBJECTS_PER_SEGMENT) {
				addContainerContents(open.segment, player, pos, key, inventory, world);
			}
			TraceLog.log("container close capture segment=%s key=%s objects=%d->%d",
					open.segment.id, key, objectsBefore, open.segment.objects.size());
			syncContainerRemovals(open.segment, player, pos, key, inventory, world);
		}
		// 1.19.66 拾取后位置迁移写回（只在关屏事件点，不做每 tick 扫描）。
		// 账本是全局单例、与具体录制段无关，故放在 OPEN 段循环之外只执行一次，不受上面各段
		// 距离/owner 过滤影响：即使当前没有 active 段，只要账本里有该玩家的待追溯拾取记录也要写。
		// 坐标统一走 ContainerBook 规范化 keyPos（双箱取较小半箱），与 segment.dimension 及定时扫描同口径；
		// 唯一生产调用方 ContainerBook.onScreenClosed 传入的 open.pos 本就是 view.keyPos，这里再 resolve 一次兜底。
		// 写回只是附加追溯证据，包一层 RuntimeException：任何意外都不能影响正常关屏与上面的 removedAt 同步。
		try {
			ContainerBook.ContainerView closedView = ContainerBook.resolveView(world, pos);
			BlockPos closedPos = closedView != null ? closedView.keyPos : pos;
			Inventory closedInventory = closedView != null ? closedView.inventory : inventory;
			String containerKey = world.getRegistryKey().getValue() + "@"
					+ closedPos.getX() + "," + closedPos.getY() + "," + closedPos.getZ();
			recordMovedToContainer(player, containerKey, closedInventory);
		} catch (RuntimeException ignored) {
			// 本次写回失败就放弃，不阻断关屏；下次关屏/结算仍可由其他证据兜底。
		}
	}

	/**
	 * 关普通容器屏时，把「目标捡过、kind 已知、尚未定位新位置」的账本记录按 pickedKind 定位到本容器槽位。
	 *
	 * <p><b>为什么在关屏时写回：</b>开屏与界面操作过程中容器内容持续变化，只有关屏这一刻能拿到
	 * 玩家最终放置后的稳定快照；写回只挂在开/关界面事件点（{@link #onContainerClosed} 末尾），
	 * 不新增任何每 tick 扫描。
	 *
	 * <p><b>为什么只扫本玩家的待追溯记录：</b>{@link CausalLedger#pendingPickupRecords(UUID)} 已在账本侧
	 * 按 {@code pickedBy==who && pickedKind 非空 && movedWhere 为空} 过滤，条数很小（只含该玩家捡过且
	 * 未定位新位置的批次）；不扫其他玩家、不扫全量账本，避免把别人的拾取记录误写到本容器。
	 *
	 * <p>一个 kind 只取<b>最早命中槽</b>（跳过空槽与记忆副本）：同一 kind 多槽时无法区分目标放进了
	 * 哪一槽，取最早槽是确定性的保守选择，避免多槽误写；A 结算侧还会按槽位 kind 再校验、并以
	 * pickedCount 封顶，kind 不符即 0，不会错扣他物。找不到就不写，movedWhere 保持空，由 A 的缺口原因
	 * 说明「目标拾取后位置改变/已转移，未能定位新位置」。
	 *
	 * @param containerKey 已规范化的 {@code <dim>@x,y,z}（不含 {@code container:} 前缀与 {@code #slot} 后缀）
	 * @param inventory    关屏时的容器视图（单箱 27 槽 / 双箱 DoubleInventory 54 槽，槽号即真实 0..53）
	 */
	private static void recordMovedToContainer(ServerPlayerEntity player, String containerKey,
			Inventory inventory) {
		if (player == null || containerKey == null || containerKey.isEmpty() || inventory == null) {
			return;
		}
		List<CausalLedger.Record> pending = CausalLedger.pendingPickupRecords(player.getUuid());
		if (pending == null || pending.isEmpty()) {
			return;
		}
		for (CausalLedger.Record record : pending) {
			if (record == null || record.causalId == null || record.causalId.isEmpty()) {
				continue;
			}
			String kind = record.pickedKind;
			if (kind == null || kind.isEmpty() || "0".equals(kind)) {
				continue;
			}
			int slot = findEarliestKindSlot(inventory, kind);
			if (slot < 0) {
				// 本容器没有该 kind：不写，保持 movedWhere 为空（可能仍在身上/已转移到别处）。
				continue;
			}
			// 格式严格对齐契约：container:<dim>@x,y,z#slot。
			// 注意与 causalId 的 container:<dim>@x,y,z#slot#<kind> 不同：movedWhere 不带 kind 后缀，
			// 由 A 结算侧按此格式解析并校验槽位 kind。
			CausalLedger.noteMoved(record.causalId, "container:" + containerKey + "#" + slot);
		}
	}

	/**
	 * 末影箱关屏写回（1.19.66，由 A 组 ContainerBook.onScreenClosed 在「末影箱已打开」标记命中时调用）。
	 *
	 * <p>签名固定为 {@code public static void onEnderChestClosed(ServerPlayerEntity player)}，
	 * A 组按此签名接线，C 组不得改名/改参。末影箱不经过 {@link #onContainerClosed}：
	 * ContainerBook 不为末影箱建 OPEN_CONTAINERS 会话（开箱分支只记册子 Ref），故单独提供入口。
	 *
	 * <p>口径与普通容器完全一致：遍历本玩家 {@link CausalLedger#pendingPickupRecords(UUID)}，
	 * 在 {@code player.getEnderChestInventory()}（27 槽）按 pickedKind 取最早命中槽，
	 * 命中写 {@code ender:<slot>}；找不到不写。同样只在关屏事件点执行，无每 tick 扫描。
	 */
	public static void onEnderChestClosed(ServerPlayerEntity player) {
		if (player == null || MemoryInvasion.isInside(player)) {
			return;
		}
		Inventory ender = player.getEnderChestInventory();
		if (ender == null) {
			return;
		}
		List<CausalLedger.Record> pending = CausalLedger.pendingPickupRecords(player.getUuid());
		if (pending == null || pending.isEmpty()) {
			return;
		}
		for (CausalLedger.Record record : pending) {
			if (record == null || record.causalId == null || record.causalId.isEmpty()) {
				continue;
			}
			String kind = record.pickedKind;
			if (kind == null || kind.isEmpty() || "0".equals(kind)) {
				continue;
			}
			int slot = findEarliestKindSlot(ender, kind);
			if (slot < 0) {
				continue;
			}
			CausalLedger.noteMoved(record.causalId, "ender:" + slot);
		}
	}

	/**
	 * 在给定 inventory 中按 kind 找最早的真实槽位（跳过空槽与记忆副本）；找不到返回 -1。
	 *
	 * <p>普通容器（双箱 54 槽）与末影箱（27 槽）共用；槽号即 {@code inventory.getStack(i)} 的
	 * 下标 0..size-1，与 A 结算侧重建的槽位口径一致。只做事件点 O(size) 线性扫描，不缓存、不轮询。
	 */
	private static int findEarliestKindSlot(Inventory inventory, String kind) {
		if (inventory == null || kind == null || kind.isEmpty() || "0".equals(kind)) {
			return -1;
		}
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack == null || stack.isEmpty() || CausalLedger.isMemoryCopy(stack)) {
				continue;
			}
			if (kind.equals(CausalLedger.kindOf(stack))) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * 目标在现实里的工作台/2×2 合成了东西：把被吃掉的材料从记忆里扣掉，并把成品记成一件新物件。
	 *
	 * <p>1.19.64 T11/N10 入口，1.19.71 改为统一走 {@link #recordCraftParts}：
	 * <ol>
	 *   <li>Mixin 在 HEAD/TAIL 各取一次输入格数量，rawConsumed[i]=before[i]-after[i]
	 *       （长度=input.size()，按槽位下标）；这里只保留差值 &gt;0 的格，换算成材料清单；</li>
	 *   <li>{@link #recordCraftParts} 先按段内批次确定每个材料的父单据，再落<b>一条</b> Craft，
	 *       然后扣批次、挂 craftLinks、建成品物件；同一成品多次合成 = 多次调用 = 多条单据。</li>
	 * </ol>
	 * 工作台与熔炉/酿造/切石/锻造共用这一条链，禁止各自再落第二张孤儿单据。
	 *
	 * @param consumed 每输入格实测差值，长度必须等于 input.size()；null 或长度不符时退回每格 1 件
	 */
	public static void recordCraft(ServerPlayerEntity player, Inventory input, ItemStack output,
			int[] consumed) {
		recordCraft(player, input, output, consumed, "");
	}

	/**
	 * 带配方 id 的合成入口。recipeId 只作溯源证据，不参与材料扣减。
	 */
	public static void recordCraft(ServerPlayerEntity player, Inventory input, ItemStack output,
			int[] consumed, String recipeId) {
		if (player == null || input == null || output == null || output.isEmpty()
				|| OPEN.isEmpty() || MemoryInvasion.isInside(player)) {
			TraceLog.log("workbench recordCraft skip player=%s input=%s outputEmpty=%s open=%d inside=%s",
					player == null ? "null" : player.getName().getString(),
					input == null ? "null" : input.size(), output == null || output.isEmpty(),
					OPEN.size(), player != null && MemoryInvasion.isInside(player));
			return;
		}
		ServerWorld world = player.getServerWorld();
		if (world == null) {
			TraceLog.log("workbench recordCraft skip player=%s reason=no-world", player.getName().getString());
			return;
		}
		TraceLog.log("workbench recordCraft entry player=%s output=%s input=%d consumed=%s",
				player.getName().getString(), CausalLedger.kindOf(output), input.size(),
				consumed == null ? "null" : consumed.length);
		// 1.19.71：按实测消耗直接构造材料清单，再走通用入口；批次选择、父链与多批续扣
		// 都在 recordCraftParts 里统一处理，工作台与站点共用同一条链。
		boolean measured = consumed != null && consumed.length == input.size();
		List<CausalLedger.Part> materials = new ArrayList<>();
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getStack(i);
			if (stack.isEmpty() || CausalLedger.isMemoryCopy(stack)) {
				continue;
			}
			int used = measured ? Math.max(0, consumed[i]) : 1;
			// 实测为 0（配方返还的桶、未参与配方的格）不进材料清单。
			if (measured && used <= 0) {
				continue;
			}
			CausalLedger.Part part = CausalLedger.partOf(stack, used);
			if (part != null) {
				materials.add(part);
			}
		}
		if (materials.isEmpty()) {
			TraceLog.log("workbench recordCraft skip player=%s reason=no-materials output=%s",
					player.getName().getString(), CausalLedger.kindOf(output));
			return;
		}
		recordCraftParts(player, world, materials, output, recipeId,
				player.getX(), player.getY(), player.getZ());
	}

	/**
	 * 三参兼容重载：无实测消耗数组时按旧语义（每格 1 件）委托四参版。
	 * 现网唯一调用方 CraftingResultSlotMixin 已改走四参；保留重载供潜在外部调用/反射兼容。
	 */
	public static void recordCraft(ServerPlayerEntity player, Inventory input, ItemStack output) {
		recordCraft(player, input, output, null);
	}

	/**
	 * 1.19.71 通用合成入口：工作台、熔炉/烟熏/高炉、酿造、切石机、锻造都走这里。
	 *
	 * <p>顺序是刻意固定的：<b>先</b>按段内批次确定每块材料的父单据（{@link CausalLedger.Part#parentCraftId}），
	 * <b>再</b>落唯一一条 Craft，<b>最后</b>才扣批次并挂 craftLinks。这样账本里的父边和段里实际
	 * 被消耗的批次是同一份证据，不会出现“账本说来自 A 单据、段里却扣了 B 批次”的错位。
	 *
	 * <p>父单据只认两种证据：
	 * <ul>
	 *   <li>被选中的批次本身就是上一次合成的成品（source=craft）；</li>
	 *   <li>否则留空——<b>不</b>按种类、时间或位置猜父单据；链断了就在结算时如实记缺口。</li>
	 * </ul>
	 *
	 * @param x/y/z 成品在现实里的位置（工作台用玩家坐标，站点用方块中心）
	 */
	public static void recordCraftParts(ServerPlayerEntity player, ServerWorld world,
			List<CausalLedger.Part> materials, ItemStack output, double x, double y, double z) {
		recordCraftParts(player, world, materials, output, "", x, y, z);
	}

	/**
	 * 带配方 id 的合成入段入口；配方字段只用于记忆时间线的合成来源显示，不参与结算。
	 */
	public static void recordCraftParts(ServerPlayerEntity player, ServerWorld world,
			List<CausalLedger.Part> materials, ItemStack output, String recipeId,
			double x, double y, double z) {
		if (player == null || world == null || materials == null || materials.isEmpty()
				|| output == null || output.isEmpty()
				|| OPEN.isEmpty() || MemoryInvasion.isInside(player)) {
			TraceLog.log("MemoryRecorder.recordCraftParts skip player=%s world=%s materials=%d outputEmpty=%s open=%d inside=%s",
					player == null ? "null" : player.getName().getString(), world == null ? "null" : world.getRegistryKey().getValue(),
					materials == null ? -1 : materials.size(), output == null || output.isEmpty(),
					OPEN.size(), player != null && MemoryInvasion.isInside(player));
			return;
		}
		List<Open> targets = activeTargets(player, world);
		if (targets.isEmpty()) {
			TraceLog.log("MemoryRecorder.recordCraftParts skip player=%s reason=no-active-target world=%s",
					player.getName().getString(), world.getRegistryKey().getValue());
			return;
		}
		TraceLog.log("MemoryRecorder.recordCraftParts entry player=%s targets=%d materials=[%s]",
				player.getName().getString(), targets.size(), CausalLedger.traceParts(materials));

		// 同一合成里多个格子是同一种材料时按 kind 汇总，避免同一批次被重复挂链/重复扣。
		Map<String, Integer> totalByKind = new LinkedHashMap<>();
		Map<String, String> snbtByKind = new LinkedHashMap<>();
		for (CausalLedger.Part part : materials) {
			if (part == null || part.kind == null || part.kind.isEmpty() || part.amount <= 0) {
				continue;
			}
			totalByKind.merge(part.kind, part.amount, Integer::sum);
			snbtByKind.putIfAbsent(part.kind, part.itemSnbt);
		}
		if (totalByKind.isEmpty()) {
			TraceLog.log("MemoryRecorder.recordCraftParts skip reason=no-valid-material player=%s",
					player.getName().getString());
			return;
		}
		TraceLog.log("MemoryRecorder.recordCraftParts totals player=%s totals=%s snbtByKind=%d",
				player.getName().getString(), totalByKind, snbtByKind.size());

		// 1.19.71：先确认至少一个目标段能装下成品对象，再落账本单据。
		// 否则段满/成品 NBT 超长时会出现“账本已写 Craft、段内却没有 craftLinks/成品”的半断状态。
		boolean canStoreProduct = false;
		for (Open open : targets) {
			if (open.segment == null || open.segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
				continue;
			}
			int now = relativeTick(open.segment, world);
			// 用空 causalId 探针，只检查 NBT 长度与对象构造是否可行；真正落段时再写 craftId。
			boolean stored = stored(output, "", x - open.segment.x, y - open.segment.y,
					z - open.segment.z, now, recipeId) != null;
			// 材料也要能在本段内完整扣到，否则 craftLinks 会缺料；这里只做诊断日志，
			// 不阻断落账：材料可能来自未入段的背包/合成格，账本仍要保留这条 craft（Part 完整、
			// 只是没有父批次证据），否则会把“有成品、无材料证据”的链整条丢掉。
			boolean consumable = canConsumeAll(open.segment, player, totalByKind, now);
			TraceLog.log("MemoryRecorder.recordCraftParts probe segment=%s objects=%d/%d stored=%s consumable=%s",
					open.segment.id, open.segment.objects.size(), MAX_OBJECTS_PER_SEGMENT, stored, consumable);
			if (stored) {
				canStoreProduct = true;
				break;
			}
			TraceLog.log("MemoryRecorder.recordCraftParts probe segment=%s skip reason=cannot-store-product",
					open.segment.id);
		}
		if (!canStoreProduct) {
			TraceLog.log("MemoryRecorder.recordCraftParts skip player=%s reason=no-segment-can-store",
					player.getName().getString());
			return;
		}

		// 1.19.71 B-2：父链必须按段确定。只有所有目标段对同一 kind 选出的父单据完全一致，
		// 才写进账本；任一目标段没有父批次或选出的父 id 不同，这一 kind 就留空——不把 A 段的
		// parent 写进 B 段账本，也不按种类跨段猜。
		Map<String, String> parentByKind = commonParentByKind(targets, player, totalByKind.keySet(), world);
		Map<String, String> sourceByKind = commonSourceByKind(targets, player, totalByKind.keySet(), world);
		TraceLog.log("MemoryRecorder.recordCraftParts sourceByKind=%s",
				CausalLedger.traceParents(sourceByKind));

		String craftId = CausalLedger.recordCraftParts(player, materials, output, parentByKind,
				sourceByKind, recipeId, x, y, z);
		if (craftId == null || craftId.isEmpty()) {
			TraceLog.log("MemoryRecorder.recordCraftParts skip reason=ledger-rejected player=%s",
					player.getName().getString());
			return;
		}
		TraceLog.log("MemoryRecorder.recordCraftParts ledger craftId=%s parentByKind=%s",
				craftId, CausalLedger.traceParents(parentByKind));

		for (Open open : targets) {
			MemorySegment segment = open.segment;
			if (segment == null || segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
				TraceLog.log("MemoryRecorder.recordCraftParts segment=%s craftId=%s skip reason=%s",
						segment == null ? "null" : segment.id, craftId,
						segment == null ? "segment-null" : "segment-full");
				continue;
			}
			int now = relativeTick(segment, world);
			MemorySegment.StoredObject product = stored(output, craftId,
					x - segment.x, y - segment.y, z - segment.z, now, recipeId);
			if (product == null) {
				TraceLog.log("MemoryRecorder.recordCraftParts segment=%s craftId=%s skip reason=product-not-stored",
						segment.id, craftId);
				continue;
			}
			// 同一 craftId 已在段内落过对象：不重复扣批次、不重复建对象（幂等保护）。
			if (segment.object(craftId) != null) {
				TraceLog.log("MemoryRecorder.recordCraftParts duplicate segment=%s craftId=%s reason=object-exists",
						segment.id, craftId);
				continue;
			}
			for (String kind : totalByKind.keySet()) {
				// 每个段只在自己段内挑本次实际要扣的批次，父链是否写账本由 commonParentByKind 决定。
				MemorySegment.StoredObject preferred = pickBatch(segment, player, kind, now, null);
				consumeBatches(segment, player, kind, totalByKind.get(kind), now, craftId,
						snbtByKind.get(kind), preferred);
			}
			product.source = "craft";
			product.addOwner(player.getUuid());
			addObject(segment, product);
			TraceLog.log("MemoryRecorder.recordCraftParts segment=%s craftId=%s productId=%s objects=%d",
					segment.id, craftId, product.causalId, segment.objects.size());
		}
	}

	/**
	 * 站点录制专用：把“这次实际被消耗的那一格原料”补成段内容器批次。
	 *
	 * <p>炉子/酿造台的原料在方块实体里，玩家从背包放进去时通常没有对应的段内对象；
	 * 如果不补这一批，recordCraftParts 会落下一张没有 craftLinks 的孤儿单据，退出追溯时
	 * 只能按成品在目标背包里找，找不到就整单失败。补批次后：
	 * <ul>
	 *   <li>本次消耗有精确的 container causalId（坐标+槽位+kind）；</li>
	 *   <li>craftLinks 能把成品挂到这块原料；</li>
	 *   <li>结算时 container 分支还能回到原方块实体槽位精确扣减。</li>
	 * </ul>
	 *
	 * <p>只在段内现有可扣量不足时补，不覆盖已有的 ground/craft/container 批次。
	 */
	public static void seedStationMaterial(ServerPlayerEntity player, ServerWorld world,
			CausalLedger.Part part, BlockPos pos, int slot, ItemStack stack) {
		if (player == null || world == null || part == null || pos == null || slot < 0
				|| stack == null || stack.isEmpty() || part.amount <= 0
				|| OPEN.isEmpty() || MemoryInvasion.isInside(player)) {
			return;
		}
		for (Open open : activeTargets(player, world)) {
			MemorySegment segment = open.segment;
			if (segment == null) {
				continue;
			}
			String causalId = CausalLedger.containerId(segment.dimension, pos, slot, stack);
			if (causalId.isEmpty()) {
				continue;
			}
			int now = relativeTick(segment, world);
			MemorySegment.StoredObject existing = segment.object(causalId);
			int current = existing == null ? 0 : existing.countAt(now);
			if (existing != null && current >= part.amount) {
				continue;
			}
			int delta = part.amount - Math.min(current, part.amount);
			if (existing != null) {
				// 同一槽位上一批已被扣空：把它当成这次新放入的同种原料重新起量；
				// 仍有不足则只补差额，避免把槽里真实剩余重复相加。
				existing.initialCount = Math.max(0, current) + delta;
				existing.remaining = existing.initialCount;
				existing.changes.clear();
				existing.t = now;
				existing.missing = false;
				existing.addOwner(player.getUuid());
				TraceLog.log("seedStationMaterial extend segment=%s causalId=%s kind=%s add=%d total=%d",
						segment.id, causalId, part.kind, delta, existing.initialCount);
				continue;
			}
			ItemStack one = parseSnbt(part.itemSnbt);
			if (one.isEmpty()) {
				continue;
			}
			MemorySegment.StoredObject object = stored(one, causalId,
					pos.getX() + 0.5 - segment.x, pos.getY() + 0.5 - segment.y,
					pos.getZ() + 0.5 - segment.z, now);
			if (object == null) {
				continue;
			}
			object.initialCount = part.amount;
			object.remaining = part.amount;
			object.source = "station";
			object.sourceSlot = slot;
			object.containerKey = "pos:" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
			object.addOwner(player.getUuid());
			addObject(segment, object);
			TraceLog.log("seedStationMaterial add segment=%s causalId=%s kind=%s amount=%d slot=%d",
					segment.id, causalId, part.kind, part.amount, slot);
		}
	}

	/** 同世界、且玩家是段主人或参与者的 active 段；没有就不落单据。 */
	private static List<Open> activeTargets(ServerPlayerEntity player, ServerWorld world) {
		List<Open> targets = new ArrayList<>();
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.world != world || open.segment == null) {
				continue;
			}
			if (open.owner.equals(player.getUuid())
					|| open.segment.hasParticipant(player.getUuid())) {
				targets.add(open);
			}
		}
		return targets;
	}

	/** 账本淘汰/过期后清掉段内坏链；覆盖当前 OPEN 段与已封存时间线。返回清掉的引用数。 */
	public static int dropCraftLinks(String craftId) {
		if (craftId == null || craftId.isEmpty()) {
			return 0;
		}
		int cleared = 0;
		for (Open open : OPEN.values()) {
			if (open != null && open.segment != null) {
				cleared += open.segment.dropCraftLink(craftId);
			}
		}
		cleared += MemoryTimeline.dropCraftLink(craftId);
		TraceLog.log("dropCraftLinks craftId=%s cleared=%d", craftId, cleared);
		return cleared;
	}

	/** 该段在本 tick 是否能为每个 kind 扣满总量（与 pickBatch 用同一套资格判定）。 */
	private static boolean canConsumeAll(MemorySegment segment, ServerPlayerEntity player,
			Map<String, Integer> totals, int t) {
		for (Map.Entry<String, Integer> entry : totals.entrySet()) {
			if (availableAmount(segment, player, entry.getKey(), t) < entry.getValue()) {
				return false;
			}
		}
		return true;
	}

	/** 段内本 tick 可扣的某 kind 总量（只算归属玩家、非空、kind 匹配的批次）。 */
	private static int availableAmount(MemorySegment segment, ServerPlayerEntity player, String kind, int t) {
		if (segment == null || player == null || kind == null || kind.isEmpty()) {
			return 0;
		}
		int total = 0;
		for (MemorySegment.StoredObject object : segment.objects) {
			int count = eligibleCount(object, player, kind, t, null);
			if (count > 0) {
				total += count;
			}
		}
		return total;
	}

	/**
	 * 批次资格判定：返回该批次本 tick 可扣数量，-1 表示不合格（来源/归属/数量/种类不匹配）。
	 * pickBatch、availableAmount 共用，避免两套规则漂移。
	 */
	private static int eligibleCount(MemorySegment.StoredObject object, ServerPlayerEntity player,
			String kind, int t, Set<String> exclude) {
		if (object == null || object.causalId == null || object.causalId.isEmpty()) {
			return -1;
		}
		if (exclude != null && exclude.contains(object.causalId)) {
			return -1;
		}
		if (!"container".equals(object.source) && !"craft".equals(object.source)
				&& !"ground".equals(object.source) && !"station".equals(object.source)
				&& !"carried".equals(object.source)) {
			return -1;
		}
		// v12：已归并进别的地面实体的批次不再代表独立的货，数量由合并目标承载，
		// 否则同一批原木会被备料选中两次（合并方 4 + 被合并方 1×3）。
		if (object.mergedAway) {
			return -1;
		}
		UUID playerId = player.getUuid();
		boolean heldByPlayer = object.owns(playerId)
				|| (object.pickedBy != null && object.pickedBy.equals(playerId.toString()));
		if (!heldByPlayer) {
			return -1;
		}
		int count = object.countAt(t);
		if (count <= 0) {
			return -1;
		}
		ItemStack stack = parseSnbt(object.itemSnbt);
		if (stack.isEmpty() || !kind.equals(CausalLedger.kindOf(stack))) {
			return -1;
		}
		return count;
	}

	/**
	 * 父链的保守合并：同一 kind 在每个目标段都选到父批次，且父单据 id 完全一致，才写账本；
	 * 任一段没选到、或选到不同父单据，这一 kind 就留空。
	 *
	 * <p>1.19.71 B-2：绝不把 A 段选出的 parent 写进 B 段账本；宁可缺父链记缺口，也不跨段猜。
	 */
	private static Map<String, String> commonParentByKind(List<Open> targets, ServerPlayerEntity player,
			Set<String> kinds, ServerWorld world) {
		Map<String, String> result = new LinkedHashMap<>();
		if (targets.isEmpty()) {
			return result;
		}
		for (String kind : kinds) {
			String agreed = null;
			boolean consistent = true;
			String blankReason = "";
			for (Open open : targets) {
				MemorySegment segment = open.segment;
				if (segment == null) {
					consistent = false;
					blankReason = "segment-null";
					break;
				}
				int now = relativeTick(segment, world);
				MemorySegment.StoredObject batch = pickBatch(segment, player, kind, now, null);
				String parent = producerCraftId(batch);
				TraceLog.log("parent kind=%s segment=%s batch=%s parentCraftId=%s",
						kind, segment.id, batch == null ? "null" : batch.causalId, parent);
				if (parent.isEmpty()) {
					consistent = false;
					// 批次在段里、但 Craft 已被淘汰：这是“父单据缺失”，不是“没有父批次”。
					blankReason = batch != null && "craft".equals(batch.source)
							? "parent-missing"
							: "no-parent-batch-in-segment";
					break;
				}
				if (agreed == null) {
					agreed = parent;
				} else if (!agreed.equals(parent)) {
					consistent = false;
					blankReason = "cross-segment-parent-mismatch";
					break;
				}
			}
			if (consistent && agreed != null && !agreed.isEmpty()) {
				result.put(kind, agreed);
				TraceLog.log("parent chosen kind=%s parentCraftId=%s segments=%d", kind, agreed, targets.size());
			} else {
				TraceLog.log("parent blank kind=%s reason=%s segments=%d", kind,
						blankReason.isEmpty() ? "no-parent" : blankReason, targets.size());
			}
		}
		return result;
	}

	/** 批次本身是合成成品时，返回那张合成单据 id；其余来源（容器/地面）没有可解析父边，返回空。 */
	private static String producerCraftId(MemorySegment.StoredObject batch) {
		if (batch == null) {
			return "";
		}
		if (!"craft".equals(batch.source) || batch.causalId == null || batch.causalId.isEmpty()) {
			return "";
		}
		// 批次还在段里不等于单据还在账本：A 被 2048/120 分钟淘汰后，source=craft 的旧批次
		// 仍可能被 pickBatch 选中。只有 Craft 还存在才允许把 A 写成 parent，否则返回空。
		if (CausalLedger.craft(batch.causalId) == null) {
			TraceLog.log("producerCraftId parent-missing batch=%s reason=evicted-or-ttl", batch.causalId);
			return "";
		}
		return batch.causalId;
	}

	/**
	 * 1.19.95：所有目标段对同一 kind 选出的“实际扣料批次”完全一致时，把这个批次 id 写进
	 * {@link CausalLedger.Part#sourceCausalId}。容器/地面来源没有父合成单据，但仍然必须能被
	 * 结算定位；如果各段选择不同，宁可不写，避免把 A 段容器写进 B 段账本。
	 */
	private static Map<String, String> commonSourceByKind(List<Open> targets, ServerPlayerEntity player,
			Set<String> kinds, ServerWorld world) {
		Map<String, String> result = new LinkedHashMap<>();
		if (targets.isEmpty()) {
			return result;
		}
		for (String kind : kinds) {
			String agreed = null;
			boolean consistent = true;
			String blankReason = "";
			for (Open open : targets) {
				MemorySegment segment = open.segment;
				if (segment == null) {
					consistent = false;
					blankReason = "segment-null";
					break;
				}
				int now = relativeTick(segment, world);
				MemorySegment.StoredObject batch = pickBatch(segment, player, kind, now, null);
				if (batch == null || batch.causalId == null || batch.causalId.isEmpty()) {
					consistent = false;
					blankReason = batch == null ? "no-batch" : "empty-batch-id";
					break;
				}
				TraceLog.log("source kind=%s segment=%s batch=%s source=%s",
						kind, segment.id, batch.causalId, batch.source);
				if (agreed == null) {
					agreed = batch.causalId;
				} else if (!agreed.equals(batch.causalId)) {
					consistent = false;
					blankReason = "cross-segment-source-mismatch";
					break;
				}
			}
			if (consistent && agreed != null && !agreed.isEmpty()) {
				result.put(kind, agreed);
				TraceLog.log("source chosen kind=%s sourceCausalId=%s segments=%d", kind, agreed, targets.size());
			} else {
				TraceLog.log("source blank kind=%s reason=%s segments=%d", kind,
						blankReason.isEmpty() ? "no-source" : blankReason, targets.size());
			}
		}
		return result;
	}

	/**
	 * 挑这一种材料本次最该扣的批次：<b>最近记录的一批优先</b>（t 大的先），t 相同再
	 * craft &gt; container &gt; ground。
	 *
	 * <p>1.19.71 改序的原因：旧序把容器永远排在合成成品之前，二级合成会把「木板」挂到
	 * 旧箱子里的那批，而真正的一级成品（刚合成的木板）一直没被消耗，记忆里留下幻影，
	 * 账本父链也接错。物理上更可能是刚做出来的那批先被用掉，所以最近批次优先。
	 *
	 * <p>只认 container / craft / ground 三种来源；归属仍是 owns 或 pickedBy 任一成立。
	 */
	private static MemorySegment.StoredObject pickBatch(MemorySegment segment, ServerPlayerEntity player,
			String kind, int t, Set<String> exclude) {
		if (segment == null || kind == null || kind.isEmpty() || player == null) {
			return null;
		}
		MemorySegment.StoredObject best = null;
		long bestRank = Long.MIN_VALUE;
		StringBuilder candidates = TraceLog.ENABLED ? new StringBuilder() : null;
		for (MemorySegment.StoredObject object : segment.objects) {
			int count = eligibleCount(object, player, kind, t, exclude);
			if (count <= 0) {
				continue;
			}
			long tie = sourceTie(object.source);
			long rank = (long) object.t * 10L + tie;
			if (candidates != null) {
				if (candidates.length() > 0) {
					candidates.append("; ");
				}
				candidates.append(object.causalId).append("(amount=").append(count)
						.append(",t=").append(object.t).append(",source=").append(object.source)
						.append(",tie=").append(tie).append(",rank=").append(rank).append(")");
			}
			if (rank > bestRank) {
				bestRank = rank;
				best = object;
			}
		}
		// 候选与选中原因一起打，便于复核“为什么选了这批而不是那批”；关闭日志时不构造候选串。
		if (TraceLog.ENABLED) {
			String selected = best == null ? "null"
					: best.causalId + "(t=" + best.t + ",source=" + best.source + ")";
			TraceLog.log("pickBatch segment=%s kind=%s t=%d candidates=[%s] selected=%s bestRank=%d reason=highest-rank",
					segment.id, kind, t, candidates, selected, bestRank);
		}
		return best;
	}

	/** t 相同时的来源优先：合成成品优先于容器/随身，容器/随身优先于地面。 */
	private static int sourceTie(String source) {
		if ("craft".equals(source)) {
			return 2;
		}
		if ("container".equals(source) || "station".equals(source) || "carried".equals(source)) {
			return 1;
		}
		return 0;
	}

	/**
	 * 从一个批次开始扣，扣完继续找下一批，直到数量够或没有批次；每次实际扣减都挂一条 craftLink。
	 *
	 * <p>1.19.71：旧实现只扣一个 best 批次，数量不够就停，导致部分消耗时链上数量偏小、
	 * 后续比例换算跟着错；这里改成多批续扣。
	 */
	private static void consumeBatches(MemorySegment segment, ServerPlayerEntity player, String kind,
			int amount, int t, String craftId, String itemSnbt,
			MemorySegment.StoredObject preferred) {
		if (segment == null || kind == null || kind.isEmpty() || amount <= 0) {
			return;
		}
		int left = amount;
		Set<String> exclude = new HashSet<>();
		MemorySegment.StoredObject next = validBatch(preferred, player, kind, t) ? preferred : null;
		TraceLog.log("consumeBatches start segment=%s kind=%s amount=%d t=%d craftId=%s preferred=%s",
				segment.id, kind, amount, t, craftId,
				preferred == null ? "null" : preferred.causalId);
		while (left > 0) {
			MemorySegment.StoredObject batch = next != null ? next
					: pickBatch(segment, player, kind, t, exclude);
			if (batch == null) {
				TraceLog.log("consumeBatches stop kind=%s reason=no-batch left=%d", kind, left);
				break;
			}
			int take = Math.min(left, batch.countAt(t));
			if (take <= 0) {
				TraceLog.log("consumeBatches stop kind=%s batch=%s reason=zero-count left=%d",
						kind, batch.causalId, left);
				break;
			}
			batch.addChange(t, -take);
			if ("container".equals(batch.source)) {
				// 容器批次用 remaining 记“上一次实际看到的数量”，同步成扣减后的值，
				// 下一次同步才不会把同一次消耗再算一遍。
				batch.remaining = batch.countAt(t);
			}
			// 部分消耗即挂链：记录实际扣减量与成品引用；同一 craftId 的多种材料由段内归并。
			segment.linkCraft(craftId, batch.causalId, kind, take, itemSnbt);
			TraceLog.log("consumeBatches take kind=%s batch=%s take=%d remaining=%d source=%s leftAfter=%d",
					kind, batch.causalId, take, batch.countAt(t), batch.source, left - take);
			if (batch.countAt(t) <= 0) {
				batch.removedAt = Math.max(1, t);
			}
			exclude.add(batch.causalId);
			left -= take;
			next = null;
		}
		TraceLog.log("consumeBatches done kind=%s craftId=%s consumed=%d left=%d batches=%d",
				kind, craftId, amount - left, left, exclude.size());
	}

	private static boolean validBatch(MemorySegment.StoredObject batch, ServerPlayerEntity player,
			String kind, int t) {
		if (batch == null || batch.causalId == null || batch.causalId.isEmpty() || player == null) {
			return false;
		}
		if (!"container".equals(batch.source) && !"craft".equals(batch.source)
				&& !"ground".equals(batch.source) && !"carried".equals(batch.source)) {
			return false;
		}
		if (batch.mergedAway) {
			return false;
		}
		UUID playerId = player.getUuid();
		boolean heldByPlayer = batch.owns(playerId)
				|| (batch.pickedBy != null && batch.pickedBy.equals(playerId.toString()));
		if (!heldByPlayer || batch.countAt(t) <= 0) {
			return false;
		}
		ItemStack stack = parseSnbt(batch.itemSnbt);
		return !stack.isEmpty() && kind.equals(CausalLedger.kindOf(stack));
	}

	/**
	 * 逐槽记录容器内容（F12 双箱 54 槽）。
	 *
	 * <p>槽位上界完全由传入 {@code inventory.size()} 决定：单箱 27、双箱经 A 组 ContainerBook
	 * 合并成的 {@code DoubleInventory} 为 54（槽位 0..53 原样写入 sourceSlot，key 取坐标较小那一半），
	 * 这里不假设 27/9，也不做任何槽位截断。嵌套容器（潜影盒等）只把外层 ItemStack 整体 NBT 落盘，
	 * <b>禁止</b>递归展开其内部库存。
	 */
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
			addObject(segment, object);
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
	 * v15（1.20.6）：关容器屏时，把「这一格比上次看到的少了多少」归因给关屏玩家。
	 *
	 * <p>这是容器侧多级追溯的缺口所在：{@code syncContainerRemovals} 只记
	 * {@code removedAt}，不知道是谁拿的、拿到哪个槽；目标把 5 个原木从箱子拿出去合成后，
	 * 5 张合成单据的 {@code sourceCausalId} 全是空，{@code resolveCrafted} 从容器这侧
	 * 找不到任何成品链，只能判 5 件缺口并收回复制品。
	 *
	 * <p>在 {@code addContainerContents} 之前调用：它会把 {@code remaining} 刷成关屏时的现值，
	 * 之后再算就拿不到「拿走了多少」。只认关屏事件点的差值，不做每 tick 全容器扫描；
	 * 若 5 秒定时扫描已经先看到减少，这里拿不到归属，保持原行为（记移除、不记拾取）。
	 */
	private static void attributeContainerPickups(MemorySegment segment, ServerPlayerEntity player,
			String key, Inventory inventory, ServerWorld world) {
		if (segment == null || player == null || key == null || inventory == null) {
			return;
		}
		int now = relativeTick(segment, world);
		// recordCarriedContinuation 会往 objects 里加 carried，先快照，避免遍历时并发修改。
		for (MemorySegment.StoredObject object : new ArrayList<>(segment.objects)) {
			if (!key.equals(object.containerKey)) {
				continue;
			}
			int before = object.remaining < 0 ? countObjectStack(object) : object.remaining;
			int actual = countContainerObject(inventory, object);
			int picked = before - actual;
			if (picked <= 0) {
				continue;
			}
			ItemStack template = parseSnbt(object.itemSnbt);
			if (template.isEmpty()) {
				continue;
			}
			String kind = CausalLedger.kindOf(template);
			int slot = findPickedSlot(player, kind, picked);
			segment.recordPickup(object.causalId, player.getUuid(), now, picked, slot);
			recordCarriedContinuation(segment, player, object, now, picked, slot);
			CausalLedger.notePickup(object.causalId, player.getUuid(), picked, slot, kind);
			CausalLedger.noteCarried(CausalLedger.CARRIED_PREFIX + object.causalId, object.causalId,
					player.getUuid(), picked, slot, kind, segment.dimension);
			TraceLog.log("container pickup capture segment=%s key=%s id=%s who=%s picked=%d slot=%d t=%d",
					segment.id, key, object.causalId, player.getUuid(), picked, slot, now);
		}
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

	/**
	 * 对象入段的唯一收口（F04）：先按快照体积做越界判定，越界置 missing=true 并由
	 * {@link MemoryVolume#markMissingIfOutOfRange} 只 WARN 一次，然后<b>仍然保留落盘</b>
	 * （回放侧跳过 missing 对象），不再静默丢弃、也不做出生点补位。
	 * 调用方需自行保证 256 件上限检查（本方法不重复判上限）。
	 */
	private static void addObject(MemorySegment segment, MemorySegment.StoredObject object) {
		if (segment == null || object == null) {
			return;
		}
		MemoryVolume.markMissingIfOutOfRange(object);
		segment.objects.add(object);
	}

	private static MemorySegment.StoredObject stored(ItemStack stack, String causalId,
			double x, double y, double z, int t) {
		return stored(stack, causalId, x, y, z, t, "");
	}

	private static MemorySegment.StoredObject stored(ItemStack stack, String causalId,
			double x, double y, double z, int t, String recipeId) {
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
		object.recipeId = recipeId == null ? "" : recipeId;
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

	/**
	 * 地面掉落物的真实丢出者 UUID；读不到（自然掉落 / 老数据 / 读取异常）时返回 {@code null}。
	 *
	 * <p>1.19.65 起本方法只表达「谁丢的」，供 {@code ghostOrigin} 溯源；归属兜底
	 * （读不到时算给本次记录者）由采样调用方在 {@code addOwner} 处处理，
	 * 避免把记录者误写成「原丢出者」。
	 */
	private static UUID groundOwner(ItemEntity entity) {
		try {
			Entity owner = entity.getOwner();
			return owner == null ? null : owner.getUuid();
		} catch (Throwable ignored) {
			return null;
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
			int bx = (int) Math.floor(segment.x + object.x);
			int bz = (int) Math.floor(segment.z + object.z);
			if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
				continue;
			}
			// 1.19.65 起地面对象（含鬼物）主键统一为 ground:<dim>#<实体UUID>，id 必可解析，
			// 不再像旧版那样对 ghost: 主键解析失败就 continue、跳过整段消失追踪与 owner 补齐。
			// id==null 只可能是历史 ghost: 段对象/脏数据：无法按 UUID 找实体，按「实体已不在」处理。
			Entity entity = id == null ? null : world.getEntity(id);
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
				if (actual > before) {
					// v12：合并让这只实体装下了更多货，账本记录总量也要跟着长；
					// 否则 record.amount 停在 1，记忆里拿 4 个只认 1 个。
					CausalLedger.noteGroundCount(object.causalId, actual);
				}
				object.remaining = actual;
				object.removedAt = actual <= 0 ? Math.max(1, now) : 0;
				continue;
			}
			if (object.removedAt == 0) {
				int before = object.remaining < 0 ? countObjectStack(object) : object.remaining;
				// 1.19.77：先判断是不是「合并进旁边同类掉落物」而不是被目标捡走。
				// 合并进别的实体后原 UUID 已经没了，但东西还在世界里；把合并目标写进
				// mergedInto，退出结算才能顺着新实体/它的拾取槽把数量追回来。
				String mergedInto = "";
				if (object.pickedBy == null || object.pickedBy.isEmpty()) {
					mergedInto = findMergedInto(segment, world, object, before);
				}
				boolean merged = !mergedInto.isEmpty();
				if (before > 0) {
					// v12 合并即归并：合并只是「换了个实体装同一批货」，东西没有离开世界，
					// 不能计入 targetRemoved。旧写法「被合并方各记 1 + 合并方记 4」
					// 会把现实里的 4 个原木数成 7 个。
					if (!merged) {
						object.targetRemoved += before;
					}
					object.addChange(now, -before);
				}
				object.remaining = 0;
				object.removedAt = Math.max(1, now);
				if (merged) {
					object.mergedInto = mergedInto;
					object.mergedAway = true;
					CausalLedger.markMerged(object.causalId, mergedInto);
					MemorySegment.StoredObject target = segment.object(mergedInto);
					if (target != null) {
						// 归属跟着货走：合并目标接管被合并方的全部归属。
						for (String owner : object.owners) {
							target.addOwner(owner);
						}
						if (object.ghostOrigin != null && !object.ghostOrigin.isEmpty()) {
							target.addOwner(object.ghostOrigin);
						}
						CausalLedger.noteGroundCount(target.causalId, target.countAt(now));
					}
					TraceLog.log("ground merged segment=%s from=%s into=%s count=%d",
							segment.id, object.causalId, mergedInto, before);
				}
				// 消失入口的 owner 补齐（采样/拾取/消失三入口之一）：
				if (merged) {
					// 已归并到目标对象，归属由目标承载，这里不再按「谁背包里有同类」猜。
				} else if (object.pickedBy == null || object.pickedBy.isEmpty()) {
					// 无拾取事件证据（合并/实体消失/旧段）：回退“谁背包里有同类”的 item-id 启发式，
					// 保持 1.19.64 行为；有事件证据时不用它反推，避免误标恰好持有同类的参与者。
					addOwnerIfHolding(segment, world, object);
				} else {
					// PickupMixin 已按实体 UUID 写入 pickedBy：五参 recordPickup 通常已 addOwner，
					// 这里再兜底确保拾取者在 owners（旧内存对象/时序异常），让 enter 可见性与合成挂链成立。
					try {
						UUID picked = UUID.fromString(object.pickedBy);
						if (!object.owns(picked)) {
							object.addOwner(picked);
						}
					} catch (RuntimeException ignored) {
						// pickedBy 不是合法 UUID（脏数据）：忽略，不影响消失记账。
					}
				}
			}
		}
	}

	/**
	 * 1.19.77：在消失点附近找“吃掉了这只掉落物”的同类实体。
	 *
	 * <p>只认 4 格内、种类完全相同、数量不小于消失前数量的实体；找不到返回空串。
	 * 不做跨种类/远距离猜测，避免把无关的东西挂成合并链。
	 */
	private static String findMergedInto(MemorySegment segment, ServerWorld world,
			MemorySegment.StoredObject object, int before) {
		if (segment == null || world == null || object == null || before <= 0
				|| object.itemSnbt == null || object.itemSnbt.isEmpty()) {
			return "";
		}
		ItemStack template = parseSnbt(object.itemSnbt);
		if (template.isEmpty()) {
			return "";
		}
		String kind = CausalLedger.kindOf(template);
		double wx = segment.x + object.x;
		double wy = segment.y + object.y;
		double wz = segment.z + object.z;
		Box box = new Box(wx - 4, wy - 3, wz - 4, wx + 4, wy + 3, wz + 4);
		String best = "";
		int bestCount = -1;
		for (ItemEntity other : world.getEntitiesByClass(ItemEntity.class, box,
				item -> !item.isRemoved() && !item.getStack().isEmpty())) {
			String otherId = CausalLedger.groundId(segment.dimension, other);
			if (otherId.isEmpty() || otherId.equals(object.causalId)) {
				continue;
			}
			if (!kind.equals(CausalLedger.kindOf(other.getStack()))) {
				continue;
			}
			int count = other.getStack().getCount();
			if (count >= before && count > bestCount) {
				best = otherId;
				bestCount = count;
			}
		}
		return best;
	}

	/**
	 * F05 拾取事件（由 PickupMixin 在 {@code ServerPlayerEntity.sendPickup(Entity,int)} HEAD 调用，
	 * 只在真实拾取事件点写入，不新增每 tick 扫描）。
	 *
	 * <p>归属完全按<b>掉落物实体 UUID</b>：{@code CausalLedger.groundId(dimension, entity)}
	 * 生成 {@code ground:<维度>#<实体UUID>}，用它在每个 active 录制段里找采样时建的 StoredObject，
	 * 再调 {@link MemorySegment#recordPickup} 记拾取者 UUID / 段内 tick / 实际数量。
	 * 找不到对应对象（未录制的掉落物、已合并、跨维度、记忆世界副本）就安静返回，
	 * <b>不按 item id / 种类反推归属，也不硬造对象</b>。
	 * 拾取者一律取事件参数 player；{@link #findPickedSlot} 只是在「已由事件确定的拾取者」背包内
	 * 按 kind 定位本次落入的槽位（供 ps 精确扣减），并非用种类反推拾取者。
	 *
	 * @param count 原版 sendPickup 传入的数量（=插入背包前该叠数量）；部分拾取时用实体剩余量算真实插入数
	 */
	public static void onPickup(ServerPlayerEntity player, ItemEntity entity, int count) {
		if (player == null || entity == null || count <= 0
				|| OPEN.isEmpty() || MemoryInvasion.isInside(player)) {
			return;
		}
		ServerWorld world = player.getServerWorld();
		if (world == null || entity.getWorld() != world) {
			return;
		}
		// sendPickup 在 ItemEntity.onPlayerCollision 里于 PlayerInventory.insertStack 成功之后调用；
		// 此时实体栈已被插入动作改写（整叠拾取后为空，部分拾取后为剩余）。
		// 用“插入前 count - 实体当前剩余”得到本次真正进背包的件数，避免部分拾取多记；异常时退回原版 count。
		int picked = count;
		try {
			int remaining = entity.getStack().isEmpty() ? 0 : entity.getStack().getCount();
			if (remaining >= 0 && remaining < count) {
				picked = count - remaining;
			}
		} catch (RuntimeException ignored) {
			// 读不到剩余量就用原版给的 count
		}
		if (picked <= 0) {
			picked = count;
		}
		if (picked <= 0) {
			return;
		}
		// 槽位与 kind 都是玩家级的（与具体段无关），首次命中段时算一次即可；槽位找不到给 -1、
		// kind 读不到给 ""，A 的 recordPickup/notePickup 保留默认值，结算侧走实体 UUID 地面扣减/鬼类型剥离兜底。
		int pickedSlot = -1;
		String pickedKind = "";
		boolean slotResolved = false;
		// 账本是全局单例：同一 causalId（维度+实体 UUID）在多个并发录制段里相同，
		// notePickup 只按 causalId 记一次，避免逐段重复调用把 pickedCount 累加翻倍；段对象仍逐段写。
		Set<String> notedPickups = new HashSet<>();
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.world != world || open.segment == null) {
				continue;
			}
			MemorySegment segment = open.segment;
			// 必须用段自己的 dimension 拼 id：采样时就是 groundId(segment.dimension, entity)，
			// 这样同一实体在多个并发录制段里都能各自命中。
			String causalId = CausalLedger.groundId(segment.dimension, entity);
			MemorySegment.StoredObject hit = causalId.isEmpty() ? null : segment.object(causalId);
			if (hit == null) {
				continue;
			}
			if (!slotResolved) {
				// 优先用段内记录的地面栈 kind（采样时落盘，最稳）；读不到再用实体当前栈。
				ItemStack recorded = parseSnbt(hit.itemSnbt);
				pickedKind = recorded.isEmpty() ? pickupKind(entity) : CausalLedger.kindOf(recorded);
				pickedSlot = findPickedSlot(player, pickedKind, picked);
				slotResolved = true;
			}
			int t = relativeTick(segment, world);
			// 五参版：写 pk/pkT/pkC/ps 并 addOwner(拾取者)，让“别人丢、目标捡”的物归属目标。
			segment.recordPickup(causalId, player.getUuid(), t, picked, pickedSlot);
			// v12 拾取续链：地面批次被捡走后 countAt 归零，合成时 pickBatch 就选不中它，
			// 因果链在「地面→背包」这个交接点断掉（实测 craft:6~9 的 parts 没有 src）。
			// 这里补一条 carried 批次代表「某人背包里那 N 件」，让备料能选到、craftLinks 能挂上。
			recordCarriedContinuation(segment, player, hit, t, picked, pickedSlot);
			// 账本拾取证据（A 新增五参版）：落 eon_memory_ledger.json；pickedKind 供 1.19.66 位置迁移写回
			// （容器/末影箱按 kind 找槽）与 A 侧本人身上按 kind 受限回退。仍按 causalId 去重：
			// 账本是全局单例，同一 causalId（维度+实体 UUID）在多个并发录制段里相同，只记一次，
			// 避免逐段重复调用把 pickedCount 累加翻倍；段对象 recordPickup 仍逐段写。
			if (notedPickups.add(causalId)) {
				CausalLedger.notePickup(causalId, player.getUuid(), picked, pickedSlot, pickedKind);
				// 账本同为全局单例：carried 记录也必须按 causalId 只登记一次，
				// 否则多个并发录制段会把 amount/pickedCount 累加翻倍。
				CausalLedger.noteCarried(CausalLedger.CARRIED_PREFIX + causalId, causalId,
						player.getUuid(), picked, pickedSlot, pickedKind, segment.dimension);
			}
		}
	}

	/**
	 * v12：把「批次被捡进背包」这件事续成一条 {@code carried} 批次。
	 *
	 * <p>为什么必须有它：{@code pickBatch}/{@code eligibleCount} 按 {@code countAt(t)} 选来源，
	 * 地面/容器批次在被拿走那一刻数量归零，之后的合成再也选不中它，
	 * 于是 {@code Craft.parts[i].sourceCausalId} 为空、原批次上挂不到 {@code craftLinks}，
	 * 记忆里拿走那件东西时 {@code resolveCrafted} 找不到成品链，只能判追溯缺口。
	 *
	 * <p>carried 批次的语义是「{@code pickedBy} 这个人背包里、从这条原批次来的 N 件」：
	 * 参与备料与挂链，但<b>不铺成地面掉落物</b>（东西在人家背包里，不该掉一地），
	 * 结算时按本人背包精确 kind 扣，绝不跨玩家。
	 *
	 * <p>v15（1.20.6）：origin 不再只限地面，容器关屏时拿走的批次也走同一条续链；
	 * 否则容器里的 5 个原木被目标拿出去合成后，5 张合成单据的 sourceCausalId 全是空，
	 * 多级追溯从容器这一侧永远断在第一步。
	 *
	 * <p>同一批次被分多次拿走时复用同一条 carried 批次，用 addChange 追加，
	 * 保证时间线上「什么时候有多少件」仍然准确。
	 */
	private static void recordCarriedContinuation(MemorySegment segment, ServerPlayerEntity player,
			MemorySegment.StoredObject origin, int t, int picked, int slot) {
		if (segment == null || player == null || origin == null || picked <= 0
				|| origin.causalId == null || origin.causalId.isEmpty()) {
			return;
		}
		if (segment.objects.size() >= MAX_OBJECTS_PER_SEGMENT) {
			return;
		}
		String carriedId = CausalLedger.CARRIED_PREFIX + origin.causalId;
		MemorySegment.StoredObject carried = segment.object(carriedId);
		if (carried == null) {
			carried = new MemorySegment.StoredObject();
			carried.causalId = carriedId;
			carried.source = "carried";
			carried.itemSnbt = origin.itemSnbt;
			carried.x = player.getX() - segment.x;
			carried.y = player.getY() - segment.y;
			carried.z = player.getZ() - segment.z;
			carried.t = Math.max(0, t);
			carried.initialCount = picked;
			carried.remaining = picked;
			carried.originCausalId = origin.causalId;
			carried.ghostType = origin.ghostType;
			carried.ghostOrigin = origin.ghostOrigin;
			addObject(segment, carried);
		} else {
			carried.addChange(Math.max(0, t), picked);
			carried.remaining = Math.max(0, carried.remaining) + picked;
		}
		carried.addOwner(player.getUuid());
		carried.pickedBy = player.getUuid().toString();
		carried.pickedAt = Math.max(0, t);
		carried.pickedCount = Math.max(0, carried.pickedCount) + picked;
		if (slot >= 0) {
			carried.pickedSlot = slot;
			carried.sourceSlot = slot;
		}
		TraceLog.log("carried continuation segment=%s from=%s id=%s who=%s amount=%d slot=%d t=%d",
				segment.id, origin.causalId, carriedId, player.getUuid(), picked, slot, t);
	}

	/**
	 * 拾取物的 kind（物品 id + 去本模组标签后的 NBT，鬼眼按鬼类型区分）。
	 *
	 * <p>sendPickup 在 {@code insertStack} 成功之后触发：整叠被捡走时实体栈 count 已被置 0，
	 * 但 item/NBT 仍在；{@link CausalLedger#kindOf} 对空栈直接返回 {@code "0"}，
	 * 故 count=0 时复制一份置 1 再算 kind。
	 */
	private static String pickupKind(ItemEntity entity) {
		if (entity == null) {
			return "";
		}
		ItemStack stack = entity.getStack();
		if (stack == null) {
			return "";
		}
		if (!stack.isEmpty()) {
			return CausalLedger.kindOf(stack);
		}
		try {
			ItemStack probe = stack.copy();
			probe.setCount(1);
			return CausalLedger.kindOf(probe);
		} catch (RuntimeException ignored) {
			return "";
		}
	}

	/**
	 * 拾取事件点算「这批东西落到了背包哪个槽」（1.19.65，供 ps 精确扣减）。
	 *
	 * <p>调用时机：PickupMixin 在 sendPickup HEAD 调 onPickup，而 sendPickup 在原版
	 * {@code PlayerInventory.insertStack} 成功之后才触发，此刻背包已是插入后的状态。
	 * 只在这一个事件点扫一次主背包 0..{@link PlayerInventory#MAIN_SIZE}-1（共 36 格；
	 * javap 核对原版 insertStack/addStack/getEmptySlot 只写 main，不写盔甲/副手），O(36)，
	 * <b>不是每 tick 扫描</b>。
	 *
	 * <p>取法（确定性、无状态）：
	 * <ol>
	 *   <li>kind 必须与拾取物一致（{@link CausalLedger#kindOf} 含 NBT，鬼眼按鬼类型区分），
	 *       记忆副本跳过；</li>
	 *   <li>若存在「数量恰好等于本次插入数 picked」的同类槽，优先取最早的一个——整批落一个空槽
	 *       （或整叠合并）时该槽 post-count 恰为 picked，证据最强；</li>
	 *   <li>否则取最早的同类槽——贴近原版 insertStack「从 0 开始找第一个可合并槽、再找第一个空槽」
	 *       的升序顺序；</li>
	 *   <li>一个候选都没有返回 -1，由 A 侧保留 -1，结算走实体 UUID 地面扣减/鬼类型剥离兜底。</li>
	 * </ol>
	 *
	 * <p><b>失效场景（已知局限，需在报告中说明）：</b>
	 * <ul>
	 *   <li>没有拾取前背包快照，若玩家原本就有多个同类堆叠，无法区分「新并入的槽」与「旧槽」，
	 *       只能按数量/槽位启发式选一个；但选中的必是同类同 NBT 槽，A 的 removeSlotFromTarget
	 *       会再次校验 kind，不符返回 0、不跨槽，故不会扣错物品种类；</li>
	 *   <li>一次拾取被原版拆分到多个槽（多槽合并/填充）时只记最匹配的一个槽，其余槽不记；</li>
	 *   <li>非堆叠物（鬼眼/工具，maxCount=1）若背包已有多只同类，最早槽位可能选到旧槽；
	 *       同类鬼眼在结算侧等价，A 不再要求 ghostCount==1，直接挑一只（鬼槽优先）。</li>
	 * </ul>
	 */
	private static int findPickedSlot(ServerPlayerEntity player, String kind, int picked) {
		if (player == null || kind == null || kind.isEmpty() || "0".equals(kind) || picked <= 0) {
			return -1;
		}
		PlayerInventory inventory = player.getInventory();
		int mainSize = Math.min(PlayerInventory.MAIN_SIZE, inventory.size());
		int earliest = -1;
		int exactCount = -1;
		for (int i = 0; i < mainSize; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack == null || stack.isEmpty() || CausalLedger.isMemoryCopy(stack)) {
				continue;
			}
			if (!kind.equals(CausalLedger.kindOf(stack))) {
				continue;
			}
			if (earliest < 0) {
				earliest = i;
			}
			// 整批恰好落在一个槽：post-count == picked；多个命中取最早，保持确定性。
			if (exactCount < 0 && stack.getCount() == picked) {
				exactCount = i;
			}
		}
		return exactCount >= 0 ? exactCount : earliest;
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
		addObject(segment, object);
	}

	/**
	 * v12：方块变更入口（放置/破坏/活塞/爆炸等一切走 {@code ServerWorld.setBlockState} 的改动）。
	 *
	 * <p>体积快照只在开段采一次，之后放的方块以前完全看不到，记忆里只留一句
	 * 「使用了 草方块」的文字。这里把变更按段内 tick 记进 {@code blockChanges}，
	 * 回放时按时间应用到记忆世界，驾驭鬼母之后放的方块才会真的出现。
	 *
	 * <p>由 {@code he.mixin.BlockChangeRecordMixin} 在 setBlockState 成功返回时调用。
	 * 没有任何录制段时立刻返回，不做任何计算，保证平时零开销。
	 */
	public static void onBlockChange(ServerWorld world, BlockPos pos, BlockState state) {
		if (world == null || pos == null || state == null || OPEN.isEmpty()) {
			return;
		}
		String key = null;
		for (Open open : new ArrayList<>(OPEN.values())) {
			if (open.world != world || open.segment == null) {
				continue;
			}
			MemorySegment segment = open.segment;
			int dx = pos.getX() - segment.x;
			int dy = pos.getY() - segment.y;
			int dz = pos.getZ() - segment.z;
			if (Math.abs(dx) > MemoryVolume.RADIUS_XZ || Math.abs(dz) > MemoryVolume.RADIUS_XZ
					|| Math.abs(dy) > MemoryVolume.RADIUS_Y) {
				continue;
			}
			if (key == null) {
				key = MemoryVolume.stateKey(state);
				if (key == null || key.isEmpty()) {
					return;
				}
			}
			int t = relativeTick(segment, world);
			segment.addBlockChange(t, dx, dy, dz, key);
		}
	}

	private static void close(UUID owner) {
		Open open = OPEN.remove(owner);
		if (open == null) {
			return;
		}
		try {
			MinecraftServer server = open.world.getServer();
			if (server != null) {
				ServerPlayerEntity player = server.getPlayerManager().getPlayer(owner);
				if (player != null && player.getServerWorld() == open.world) {
					appendTrack(open.segment, player);
					// 封段前再核对一次容器：目标在最后几秒拿走的东西也要记下 removedAt。
					scanContainers(open.segment, player, open.world);
				}
			}
		} catch (Throwable t) {
			// 单个玩家封段补采失败不阻断其段入库，也不影响其他玩家。
			ExistenceOrNothingness.LOGGER.warn("[记忆] 封段补采失败 owner={}", owner, t);
		} finally {
			// v12：分帧体积采集若尚未完成（玩家提前离开/入侵结束/关服），先同步补采中心一小块，
			// 补不出来再安全中止。旧实现一律 abortCapture 丢弃半成品，导致活不到十几秒的短段
			// 整段没有 volume，进记忆是一片空白地形（实测段 52cbdebf 只活 32 tick，JSON 无 volume）。
			try {
				if (!open.segment.volume.finishCaptureCenter(24)) {
					open.segment.volume.abortCapture();
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 中止体积采集失败 owner={}", owner, t);
			}
			// 不再在段尾把参与者的整个背包快照塞进记忆。
			// 背包里的东西是「已经拿到的」，不是记忆场景里的物件；
			// 一旦当成可拾取物铺出来，进记忆就会看到自己的整包东西掉在地上。
			// 无论补采是否异常都要把段交给时间线（add 自身异常单独兜住，不影响后续 owner）。
			try {
				MemoryTimeline.add(owner, open.segment);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 段写入时间线失败 owner={}", owner, t);
			}
		}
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
		// 关服保存：单个玩家封段失败不影响其他人，也不中断关服保存流程。
		for (UUID owner : new HashSet<>(OPEN.keySet())) {
			try {
				close(owner);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 关服封段失败 owner={}", owner, t);
			}
		}
		// 两个持久化各自隔离：时间线失败不阻断账本保存，反之亦然，且都不向上抛中断关服。
		try {
			MemoryTimeline.save();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 关服保存时间线失败", t);
		}
		try {
			CausalLedger.save();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 关服保存因果账本失败", t);
		}
	}
}

