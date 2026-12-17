package he.skill.memory;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.entity.MemoryEchoEntity;
import he.entity.MemoryItemEntity;
import he.registry.ModEntities;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 一次记忆入侵。
 *
 * <p>只有施术者一个人进去，对方留在现实。
 * 不搭房间、不建墙、不复制地形：直接回到那段记忆的真实坐标上，
 * 记忆里的东西按记录的位置摆在地上，像一层叠在现实上的旧影子。
 *
 * <p>本体在原地留一个「壳」：不能动、不会还手，但会被别人打死；
 * 壳一死，入侵中断，施术者吃反噬。
 *
 * <p>在记忆里不能破坏、不能放置、不能攻击现实里的东西，只能捡记忆里的物品。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryInvasion {

		/** 一次入侵最长 120 秒（范围大了，给够时间走）。 */
	private static final int DURATION_TICKS = 20 * 120;

	/** 一次最多生成多少个玩家影子，防止一段里 32 个人把客户端压垮。 */
	private static final int MAX_ECHOES = 24;

	/** 一次最多生成多少个生物/鬼影子。 */
	private static final int MAX_MOB_ECHOES = 16;

	/** 本体被杀的反噬：最大生命的 20%。 */
	private static final float BACKLASH = 0.2f;

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	private MemoryInvasion() {
	}

	private static final class Session {
		UUID caster;
		/** 这段记忆是谁的：结算只作用于他。 */
		UUID target;
		MemorySegment segment;
		ServerWorld memoryWorld;
		MemoryDimension.Handle handle;
		MemoryShell shell;
		RegistryKey<World> returnDim;
		Vec3d returnPos;
		float yaw;
		float pitch;
		UUID bodyId;
		boolean wasInvisible;
		int ticksLeft;
		/** 已经回放了多少 tick；东西按记录时间逐件出现。 */
		int elapsedTicks;
		final List<UUID> drops = new ArrayList<>();
		/** 记忆里刷出来的地面复制品：causalId → 实体 UUID，用于按 removedAt 抹掉。 */
		final Map<String, UUID> groundCopies = new HashMap<>();
		final List<UUID> echoes = new ArrayList<>();
		final List<MobEcho> mobEchoes = new ArrayList<>();
		final List<MemorySegment.StoredObject> objects = new ArrayList<>();
		final List<ScheduledObject> pendingObjects = new ArrayList<>();
		final List<ScheduledContainer> pendingContainers = new ArrayList<>();
		/** 进记忆前的背包计数；退出时用差值判断哪些是记忆复制品。 */
		final Map<String, Integer> baselineCounts = new HashMap<>();
		/** 进记忆前每个槽位的物品指纹；鬼槽等级写回时用来找真正的复制品，而不是自己原有的那一件。 */
		final Map<Integer, String> baselineSlots = new HashMap<>();
		/** 我们摆出来的记忆容器：方块坐标 → 它装着的那批记忆物件。 */
		final Map<BlockPos, MemoryContainerView> memoryContainers = new HashMap<>();
		/** 施术者真正从记忆里拿走的批次：causalId → 数量。 */
		final Map<String, Integer> takeOrders = new LinkedHashMap<>();
		/** 施术者在记忆里拆箱销毁的批次：causalId → 数量。 */
		final Map<String, Integer> destroyOrders = new LinkedHashMap<>();
		/** 已经通过右键影子夺走的鬼槽，避免同一槽重复下单。 */
		final Set<String> ghostClaimed = new HashSet<>();
		/** 退出时补发的鬼槽驾驭物/被塞进容器又取不出的东西。 */
		final List<ItemStack> pendingGrants = new ArrayList<>();
	}

	/** 一件按时间出现的普通物品。 */
	private static final class ScheduledObject {
		MemorySegment.StoredObject object;
		int at;

		ScheduledObject(MemorySegment.StoredObject object, int at) {
			this.object = object;
			this.at = at;
		}
	}

	/** 同一容器里的东西一起出现，避免一个桶分几十次创建。 */
	private static final class ScheduledContainer {
		String key;
		List<MemorySegment.StoredObject> objects;
		int at;

		ScheduledContainer(String key, List<MemorySegment.StoredObject> objects, int at) {
			this.key = key;
			this.objects = objects;
			this.at = at;
		}
	}

	/**
	 * 记忆里的一只容器。
	 *
	 * <p>每个槽位绑定一个记录批次，而不是把整箱东西当成一组同种类。
	 * 目标拿走一部分、施术者提前拿走一部分、拆箱销毁剩下的，都按槽位数量算。
	 */
	private static final class MemoryContainerView {
		BlockPos pos;
		Inventory inventory;
		final Map<Integer, ViewSlot> slots = new LinkedHashMap<>();
	}

	private static final class ViewSlot {
		int slot;
		MemorySegment.StoredObject object;
		/** 施术者从这一槽拿走的数量；目标拿走的部分由 object.remaining 反映。 */
		int taken;
		/** 上一次看到的实际数量，用来区分“施术者拿走”和“目标现实中拿走”。 */
		int display;
	}

	/** 一只生物影子的回放状态；实体本身用原版实体类型生成，只是被冻住。 */
	private static final class MobEcho {
		UUID id;
		MemorySegment.Track track;
		int originX;
		int originY;
		int originZ;
		int age;
		int frameIndex;

		MemorySegment.Frame frameAt(int t) {
			while (frameIndex + 1 < track.frames.size()
					&& track.frames.get(frameIndex + 1).t <= t) {
				frameIndex++;
			}
			while (frameIndex > 0 && track.frames.get(frameIndex).t > t) {
				frameIndex--;
			}
			return track.frames.get(frameIndex);
		}

		MemorySegment.Frame nextFrame() {
			int next = Math.min(frameIndex + 1, track.frames.size() - 1);
			return track.frames.get(next);
		}
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(MemoryInvasion::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				Session session = SESSIONS.get(handler.player.getUuid());
				if (session != null) {
					discard(session, handler.player);
				}
			}
		});

		// 记忆里只能看和捡；唯一例外是记忆容器，允许打开取里面的复制品。
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (player instanceof ServerPlayerEntity serverPlayer && isInside(serverPlayer)) {
				return isMemoryContainer(world, hitResult.getBlockPos())
						? ActionResult.PASS : ActionResult.FAIL;
			}
			return ActionResult.PASS;
		});
		AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
			if (player instanceof ServerPlayerEntity serverPlayer && isInside(serverPlayer)) {
				// 记忆里只能拆我们摆出来的记忆容器；拆掉等于把里面的复制品销毁。
				return isMemoryContainerAt(serverPlayer, pos) ? ActionResult.PASS : ActionResult.FAIL;
			}
			return ActionResult.PASS;
		});
		AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) ->
				player instanceof ServerPlayerEntity serverPlayer && isInside(serverPlayer)
						? ActionResult.FAIL : ActionResult.PASS);
		// 记忆里的生物只能看，不能喂、骑、交易或拴绳。
		// 唯一例外：右键目标影子可以夺走他鬼槽里的鬼，不会再变成地上的驾驭物。
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (!(player instanceof ServerPlayerEntity serverPlayer) || !isInside(serverPlayer)) {
				return ActionResult.PASS;
			}
			if (entity instanceof MemoryEchoEntity echo && takeGhostSlot(serverPlayer, echo)) {
				return ActionResult.SUCCESS;
			}
			return ActionResult.FAIL;
		});
		UseItemCallback.EVENT.register((player, world, hand) ->
				player instanceof ServerPlayerEntity serverPlayer && isInside(serverPlayer)
						? TypedActionResult.fail(player.getStackInHand(hand))
						: TypedActionResult.pass(ItemStack.EMPTY));
		PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
			if (player instanceof ServerPlayerEntity serverPlayer && isInside(serverPlayer)) {
				breakMemoryContainer(serverPlayer, world, pos, state, blockEntity);
				// 不管是不是记忆容器，原版破坏都取消：记忆里的方块不掉落。
				return false;
			}
			return true;
		});
	}

	/**
	 * 进入一段记忆，默认目标就是施术者自己。
	 *
	 * @return 错误信息；{@code null} 表示成功
	 */
	public static String enter(ServerPlayerEntity caster, int index) {
		return caster == null ? "§c只能由玩家执行" : enter(caster, caster.getUuid(), index);
	}

	/**
	 * 进入某一段记忆，并指定这段记忆归属的玩家。
	 *
	 * <p>面板选的是「谁的记忆 + 哪一段」：记忆里的东西只取目标玩家名下的，
	 * 退出时也只清目标玩家的现实物品。目标必须在线——离线玩家的背包不读，
	 * 免得在没有实时数据的时候乱改存档。
	 *
	 * @return 错误信息；{@code null} 表示成功
	 */
	public static String enter(ServerPlayerEntity caster, UUID targetUuid, int index) {
		if (caster == null) {
			return "§c只能由玩家执行";
		}
		if (!MemoryRecorder.isEnabled(caster)) {
			return "§c你没有驾驭鬼母";
		}
		if (targetUuid == null) {
			return "§c没有选中记忆的主人";
		}
		if (SESSIONS.containsKey(caster.getUuid())) {
			return "§c你已经在记忆里";
		}
		MinecraftServer server = caster.getServer();
		if (server == null) {
			return "§c服务器未就绪";
		}
		ServerPlayerEntity target = server.getPlayerManager().getPlayer(targetUuid);
		if (target == null) {
			return "§c目标玩家不在线，记忆对不上现实";
		}
		// 先拿段引用，再收尾当前段：收尾可能把最老的一段挤掉，段索引会整体前移。
		MemorySegment segment = MemoryTimeline.get(caster.getUuid(), index);
		if (segment == null) {
			return "§c没有第 " + index + " 段记忆";
		}
		if (!segment.hasParticipant(targetUuid)) {
			return "§c第 " + index + " 段记忆里没有 " + target.getName().getString();
		}
		if (segment.version < 9) {
			// v8 及更早的段是“先有人、后有容器/鬼槽/合成”的旧格式：
			// 里面的箱子没有内容、鬼槽没有鬼、合成链也断着。不要装作能追溯，直接提示重录。
			boolean hasContainer = false;
			for (MemorySegment.StoredObject object : segment.objects) {
				if ("container".equals(object.source)) {
					hasContainer = true;
					break;
				}
			}
			if (!hasContainer) {
				caster.sendMessage(Text.literal("§7这段记忆是旧格式（v" + segment.version
						+ "），没有容器/鬼槽/合成数据；想验收这条链，请让目标重新录一段"), false);
			}
		}
		// 把当前还没封口的一段先收尾，这样刚丢下的东西也能立刻进记忆。
		MemoryRecorder.suspend(caster);
		MemoryDimension.Handle handle = MemoryDimension.create(server);
		if (handle == null) {
			return "§c临时记忆世界创建失败";
		}
		ServerWorld memoryWorld = handle.world;

		Session session = new Session();
		session.caster = caster.getUuid();
		session.target = targetUuid;
		session.segment = segment;
		session.memoryWorld = memoryWorld;
		session.handle = handle;
		session.returnDim = caster.getServerWorld().getRegistryKey();
		session.returnPos = caster.getPos();
		session.yaw = caster.getYaw();
		session.pitch = caster.getPitch();
		session.wasInvisible = caster.isInvisible();
		session.ticksLeft = DURATION_TICKS;
		// 进记忆前的真实背包计数。记忆里的东西不再写唯一 NBT，
		// 退出时用「现在比进来时多出来的部分」判断哪些是记忆复制品。
		session.baselineCounts.putAll(countItemsByKind(caster));
		for (int i = 0; i < caster.getInventory().size(); i++) {
			session.baselineSlots.put(i, itemKind(caster.getInventory().getStack(i)));
		}
		// 新格式的记录已经把身上的鬼和普通背包写进 segment；v1-v4 没有完整背包，进谁就补谁的当前持有物。
		if (segment.version < 5) {
			collectHeldObjects(session, server, targetUuid);
		}
		for (MemorySegment.StoredObject object : segment.objects) {
			if (session.objects.size() >= MemoryRecorder.MAX_OBJECTS_PER_SEGMENT) {
				break;
			}
			// 容器是场景本身的一部分：开段时扫到的箱子，不管目标有没有开过，
			// 里面记录时的东西都应该能在记忆里看到；否则“提前去箱子里拿”永远是空箱。
			if (!object.owns(targetUuid) && !"container".equals(object.source)) {
				continue;
			}
			// 背包快照不是记忆场景里的物件。旧段曾把整包东西记成 inventory:
			// 可拾取物，进记忆时会像把背包倒在地上；这里统一不再铺它们。
			// 新段里唯一鬼物也可能被记成 inventory:（用于因果追溯），同样不该落地。
			if (isInventorySnapshot(object) || "inventory".equals(object.source)) {
				continue;
			}
			// 进自己的记忆时滤掉自己身上带着的鬼和鬼槽，
			// 避免脚边刷出自己的驾驭物；进别人的记忆时，别人的鬼正是要追溯的目标。
			if (targetUuid.equals(caster.getUuid())
					&& !"container".equals(object.source)
					&& isCarriedBy(object, caster.getUuid())) {
				continue;
			}
			if (!hasObject(session, object.causalId)) {
				session.objects.add(object);
			}
		}
		// 同一件东西可能先掉在地上、后被捡进背包，旧记录会同时留下
		// ground 和 inventory 两份；v5 及更早的段没有时间戳，直接按
		// 内容 + 归属做一次去重，避免进记忆后地上出现两份。
		List<MemorySegment.StoredObject> deduped = dedupeObjects(session.objects);
		session.objects.clear();
		session.objects.addAll(deduped);

		ServerWorld back = caster.getServerWorld();
		EchoEntity body = ModEntities.ECHO.create(back);
		if (body != null) {
			body.refreshPositionAndAngles(caster.getX(), caster.getY(), caster.getZ(), caster.getYaw(), 0);
			body.setAiDisabled(true);
			body.setSilent(true);
			body.setPersistent();
			body.setTargetPlayer(caster.getUuid(), caster.getName().getString());
			body.copyEquipmentFrom(caster);
			body.setForwardDamage(false);
			for (EquipmentSlot slot : EquipmentSlot.values()) {
				body.setEquipmentDropChance(slot, 0.0f);
			}
			body.setCustomName(Text.literal("〔本体〕").append(caster.getDisplayName()));
			body.setCustomNameVisible(true);
			var maxHealth = body.getAttributeInstance(EntityAttributes.GENERIC_MAX_HEALTH);
			if (maxHealth != null) {
				maxHealth.setBaseValue(caster.getMaxHealth());
			}
			body.setHealth(caster.getMaxHealth());
			back.spawnEntity(body);
			session.bodyId = body.getUuid();
		}

		MemoryShell shell = new MemoryShell(memoryWorld, segment, 0, 0);
		shell.buildCenter();
		session.shell = shell;
		scheduleObjects(session);
		spawnDueObjects(session, caster);
		spawnEchoes(session, memoryWorld, shell);
		Vec3d spawn = shell.spawn();
		caster.teleport(memoryWorld, spawn.x, spawn.y, spawn.z, caster.getYaw(), caster.getPitch());
		caster.setInvisible(true);
		caster.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(
				net.minecraft.entity.effect.StatusEffects.SLOW_FALLING, 100, 0, false, false, false));
		SESSIONS.put(caster.getUuid(), session);
		caster.sendMessage(Text.literal("§d你走进了 " + target.getName().getString()
				+ " 的第 " + index + " 段记忆 §7（本体留在原地）"), false);
		return null;
	}

	/** 主动退出，仍然结算已经拿到的东西。 */
	public static boolean exit(ServerPlayerEntity caster) {
		Session session = caster == null ? null : SESSIONS.get(caster.getUuid());
		if (session == null) {
			return false;
		}
		finish(session, caster, true);
		return true;
	}

	public static boolean isInside(ServerPlayerEntity caster) {
		return caster != null && SESSIONS.containsKey(caster.getUuid());
	}

	/**
	 * 记忆里可交互的方块：任何带物品栏的容器。
	 *
	 * <p>记忆场景会把现实里的箱子原样铺回来，它们没有内容、但能打开；
	 * 记录过的容器则由我们换成装满记忆复制品的木桶。只认木桶会让
	 * 场景里看得见的箱子全都点不开，所以这里放宽到所有 Inventory。
	 */
	private static boolean isMemoryContainer(World world, BlockPos pos) {
		if (world == null || pos == null) {
			return false;
		}
		// 末影箱连着现实玩家的末影箱，不能借记忆场景把它打开。
		if (world.getBlockState(pos).isOf(Blocks.ENDER_CHEST)) {
			return false;
		}
		return world.getBlockEntity(pos) instanceof Inventory;
	}

	private static boolean isMemoryContainerAt(ServerPlayerEntity player, BlockPos pos) {
		Session session = player == null ? null : SESSIONS.get(player.getUuid());
		return session != null && pos != null && session.memoryContainers.containsKey(pos);
	}

	/**
	 * 拆掉一只记忆容器：把里面的复制品销毁，退出时从目标现实里对应抹掉。
	 *
	 * <p>只认我们摆出来的容器；场景里复制出来的普通箱子仍然拆不动。
	 * 箱子里已经被施术者先拿走的格子不会重复记销毁。
	 */
	private static void breakMemoryContainer(ServerPlayerEntity player, World world, BlockPos pos,
			BlockState state, BlockEntity blockEntity) {
		Session session = player == null ? null : SESSIONS.get(player.getUuid());
		if (session == null || pos == null) {
			return;
		}
		MemoryContainerView view = session.memoryContainers.remove(pos);
		if (view == null) {
			return;
		}
		if (blockEntity instanceof Inventory inventory) {
			// 先按视图里每个批次还剩多少下单；不能按种类汇总，
			// 否则两个同种类堆会互相顶替，拆箱销毁错目标。
			for (ViewSlot slot : view.slots.values()) {
				int desired = Math.max(0, slot.object.countAt(session.elapsedTicks) - slot.taken);
				if (desired > 0) {
					addDestroyOrder(session, slot.object.causalId, desired);
				}
			}
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack actual = inventory.getStack(i);
				if (!actual.isEmpty() && !CausalLedger.isMemoryCopy(actual)) {
					// 施术者自己塞进来的真实物品，拆箱时原样还他，不能跟着销毁。
					session.pendingGrants.add(actual.copy());
				}
				inventory.setStack(i, ItemStack.EMPTY);
			}
			blockEntity.markDirty();
		}
		if (world instanceof ServerWorld serverWorld) {
			serverWorld.setBlockState(pos, Blocks.AIR.getDefaultState(),
					net.minecraft.block.Block.NOTIFY_ALL);
			try {
				serverWorld.syncWorldEvent(null, 2001, pos,
						net.minecraft.block.Block.getRawIdFromState(state));
			} catch (RuntimeException ignored) {
				// 只是破碎音效/粒子，失败不影响销毁
			}
		}
	}

	private static void addDestroyOrder(Session session, String causalId, int amount) {
		if (session == null || causalId == null || causalId.isEmpty() || amount <= 0) {
			return;
		}
		if (session.target != null && session.target.equals(session.caster)) {
			// 自己的记忆只能回看，拆箱不销毁自己现实里的东西。
			return;
		}
		MemorySegment.StoredObject object = findObject(session, causalId);
		int cap = object == null ? amount : recordedCount(object);
		int already = session.destroyOrders.getOrDefault(causalId, 0);
		int destroy = Math.min(amount, Math.max(0, cap - already));
		if (destroy > 0) {
			session.destroyOrders.merge(causalId, destroy, Integer::sum);
		}
	}

	private static void tick(MinecraftServer server) {
		if (SESSIONS.isEmpty()) {
			return;
		}
		for (Session session : new ArrayList<>(SESSIONS.values())) {
			ServerPlayerEntity caster = server.getPlayerManager().getPlayer(session.caster);
			if (caster == null || caster.isDead()) {
				discard(session);
				continue;
			}
			ServerWorld back = server.getWorld(session.returnDim);
			if (back != null && session.bodyId != null) {
				Entity body = back.getEntity(session.bodyId);
				if (body instanceof LivingEntity living && living.isDead()) {
					caster.damage(caster.getDamageSources().magic(), caster.getMaxHealth() * BACKLASH);
					caster.sendMessage(Text.literal("§c本体被杀，记忆把你吐了出来"), false);
					finish(session, caster, false);
					continue;
				}
			}
			if (caster.getServerWorld() != session.memoryWorld) {
				finish(session, caster, true);
				continue;
			}
			if (session.shell != null) {
				session.shell.tick(caster);
			}
			session.elapsedTicks++;
			spawnDueObjects(session, caster);
			tickMemoryContainers(session);
			tickGroundRemovals(session);
			tickMobEchoes(session);
			if (--session.ticksLeft <= 0) {
				caster.sendMessage(Text.literal("§7记忆到头了"), false);
				finish(session, caster, true);
			}
		}
	}

	/**
	 * 把参与者「已经拿在手里」的东西补进记忆。
	 *
	 * <p>地面和箱子由 {@link MemoryRecorder} 记；这里补两种：
	 * 背包里的鬼眼，以及已经嵌进鬼槽的鬼。
	 * 不补普通背包物品——那会把整包东西都变成可追溯目标，成本和副作用都太大。
	 */
	private static void collectHeldObjects(Session session, MinecraftServer server, UUID targetUuid) {
		MemorySegment segment = session.segment;
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		for (MemorySegment.Participant participant : segment.participants) {
			if (!participant.uuid.equals(targetUuid.toString())) {
				continue;
			}
			ServerPlayerEntity player;
			try {
				player = server.getPlayerManager().getPlayer(UUID.fromString(participant.uuid));
			} catch (RuntimeException ignored) {
				continue;
			}
			if (player == null) {
				continue;
			}
			var inventory = player.getInventory();
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (CausalLedger.isUniqueGhostItem(stack) && !CausalLedger.isMemoryCopy(stack)) {
					String type = CausalLedger.ghostTypeOf(stack);
					if (!type.isEmpty()) {
						addObject(session, player, stack, CausalLedger.ghostId(player.getUuid(), type),
								participant.x, participant.y, participant.z);
					}
				}
			}
			// v1-v4 没有完整背包，也不要补当前普通背包：
			// 那会把整包东西变成记忆里的可拾取物，进记忆就像被倒了一地。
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
					String causalId = CausalLedger.ghostSlotId(player.getUuid(), slot, type);
					addObject(session, player, stack, causalId, participant.x, participant.y, participant.z);
				} catch (Throwable ignored) {
					// 未解锁槽位
				}
			}
		}
	}

	private static void addObject(Session session, ServerPlayerEntity owner, ItemStack stack,
			String causalId, double x, double y, double z) {
		addObject(session, owner, stack, causalId, x, y, z, "inventory", "");
	}

	private static void addObject(Session session, ServerPlayerEntity owner, ItemStack stack,
			String causalId, double x, double y, double z, String source, String containerKey) {
		if (session.objects.size() >= MemoryRecorder.MAX_OBJECTS_PER_SEGMENT) {
			return;
		}
		if (causalId == null || causalId.isEmpty() || hasObject(session, causalId)) {
			return;
		}
		if (session.target != null && session.target.equals(session.caster)
				&& isCarriedId(causalId, session.caster)) {
			return;
		}
		String snbt = stack.writeNbt(new NbtCompound()).toString();
		if (snbt.length() > 8192) {
			return;
		}
		MemorySegment.StoredObject object = new MemorySegment.StoredObject();
		object.causalId = causalId;
		object.itemSnbt = snbt;
		object.x = x - session.segment.x;
		object.y = y - session.segment.y;
		object.z = z - session.segment.z;
		// 进记忆时补采的持有物视为“一开始就在身上”，t=0。
		object.t = 0;
		object.addOwner(session.target);
		object.source = source;
		object.containerKey = containerKey == null ? "" : containerKey;
		session.objects.add(object);
		CausalLedger.observe(owner, causalId, stack, session.segment.dimension, x, y, z);
	}

	private static boolean hasObject(Session session, String causalId) {
		for (MemorySegment.StoredObject object : session.objects) {
			if (causalId.equals(object.causalId)) {
				return true;
			}
		}
		return false;
	}

	/** 旧段的整包背包快照：不是场景里的物件，永远不铺到地上。 */
	private static boolean isInventorySnapshot(MemorySegment.StoredObject object) {
		return object != null && "inventory".equals(object.source)
				&& object.causalId != null && object.causalId.startsWith("inventory:");
	}

	private static boolean isCarriedBy(MemorySegment.StoredObject object, UUID uuid) {
		return object != null && isCarriedId(object.causalId, uuid);
	}

	/** 这个 id 是不是这名玩家身上带着的东西（背包鬼眼 / 鬼槽 / 背包快照）。 */
	private static boolean isCarriedId(String causalId, UUID uuid) {
		if (causalId == null || uuid == null) {
			return false;
		}
		String prefix = uuid.toString();
		return causalId.startsWith("ghostslot:" + prefix + ":")
				|| causalId.startsWith("ghost:" + prefix + ":")
				|| causalId.startsWith("inventory:" + prefix + ":");
	}

	/**
	 * 同一件东西先掉在地上、后来被捡进背包时，记录会同时留下
	 * ground 和 inventory 两份。它们内容相同、归属相同，只是来源不同；
	 * 这里只处理「一比一」的跨来源重复，保留更接近段尾状态的那份。
	 *
	 * <p>同一来源的多份（比如地上真的有 8 个面包）不合并，避免把真实数量吃掉。
	 */
	private static List<MemorySegment.StoredObject> dedupeObjects(List<MemorySegment.StoredObject> objects) {
		Map<String, List<MemorySegment.StoredObject>> groups = new LinkedHashMap<>();
		for (MemorySegment.StoredObject object : objects) {
			groups.computeIfAbsent(dedupeKey(object), ignored -> new ArrayList<>()).add(object);
		}
		List<MemorySegment.StoredObject> result = new ArrayList<>();
		for (List<MemorySegment.StoredObject> group : groups.values()) {
			if (group.size() <= 1) {
				result.addAll(group);
				continue;
			}
			Set<String> sources = new HashSet<>();
			for (MemorySegment.StoredObject object : group) {
				sources.add(object.source);
			}
			// 只合并“地上捡起来”的同一条：ground + inventory。
			// 容器里的东西和背包里的东西即使 NBT 一模一样，也是两件独立的物品；
			// 以前这里会把箱子里的驾驭物当成背包里那件的重复项删掉，箱子就空了。
			boolean groundPicked = sources.size() == 2 && sources.contains("ground")
					&& sources.contains("inventory");
			if (!groundPicked || group.size() != 2) {
				result.addAll(group);
				continue;
			}
			MemorySegment.StoredObject chosen = group.get(0);
			for (MemorySegment.StoredObject candidate : group) {
				if (sourcePriority(candidate.source) > sourcePriority(chosen.source)) {
					chosen = candidate;
				}
			}
			result.add(chosen);
		}
		return result;
	}

	private static String dedupeKey(MemorySegment.StoredObject object) {
		if ("container".equals(object.source)) {
			// 同一口箱子里的两叠面包不能因为长得一样就并成一件；
			// 每个槽位都是独立批次，按 causalId 保留。
			return object.causalId;
		}
		List<String> owners = new ArrayList<>(object.owners);
		owners.sort(String::compareTo);
		return object.itemSnbt + "|" + String.join(",", owners);
	}

	private static int sourcePriority(String source) {
		if ("ghost_slot".equals(source)) {
			return 4;
		}
		if ("inventory".equals(source)) {
			return 3;
		}
		if ("container".equals(source)) {
			return 2;
		}
		return 1;
	}

	private static void scheduleObjects(Session session) {
		Map<String, List<MemorySegment.StoredObject>> containers = new LinkedHashMap<>();
		int order = 0;
		for (MemorySegment.StoredObject object : session.objects) {
			// 鬼槽不是地面掉落物：它只存在于目标的鬼槽里。
			// 以前这里漏了 ghost_slot，导致驾驭物在记忆里直接变成 ItemEntity 爆一地。
			if ("ghost_slot".equals(object.source)) {
				continue;
			}
			// 目标身上带着的鬼眼不铺成地面掉落物：
			// 装备槽里的已经由影子渲染；背包里的再刷一份，影子拿起来用就会像“驾驭物爆地”。
			if ("inventory".equals(object.source)
					&& object.causalId != null && object.causalId.startsWith("ghost:")) {
				continue;
			}
			int at = object.t;
			// v5 及更早的段没有时间戳。全部按 0 放会又变成“一瞬间全出来”，
			// 所以旧段按记录顺序错开；新段严格按记录时间。
			if (session.segment.version < 6 && at <= 0) {
				at = 10 + order * 8;
			}
			at = Math.max(0, Math.min(DURATION_TICKS - 20, at));
			order++;
			if ("container".equals(object.source)) {
				if (object.countAt(0) <= 0) {
					// 记录时这个槽位已经被目标拿空/换成别的东西，不要为 0 件物品建容器。
					continue;
				}
				String key = object.containerKey.isEmpty()
						? "pos:" + object.x + "," + object.y + "," + object.z
						: object.containerKey;
				containers.computeIfAbsent(key, ignored -> new ArrayList<>()).add(object);
			} else {
				session.pendingObjects.add(new ScheduledObject(object, at));
			}
		}
		for (Map.Entry<String, List<MemorySegment.StoredObject>> entry : containers.entrySet()) {
			// 容器是场景的一部分：进记忆就该在原地，不能等回放到第 60 秒
			// 才凭空出现一个桶。里面的东西也一次性摆好；地面掉落物才按时间出现。
			session.pendingContainers.add(new ScheduledContainer(entry.getKey(), entry.getValue(), 0));
		}
	}

	/** 这件鬼眼在记录时是不是正被目标拿在手里/穿在身上。 */
	private static boolean isEquippedGhost(Session session, MemorySegment.StoredObject object) {
		if (session == null || session.segment == null || object == null
				|| object.causalId == null || !object.causalId.startsWith("ghost:")) {
			return false;
		}
		String rest = object.causalId.substring("ghost:".length());
		int colon = rest.indexOf(':');
		if (colon < 0) {
			return false;
		}
		String uuid = rest.substring(0, colon);
		String type = rest.substring(colon + 1);
		if (type.isEmpty()) {
			return false;
		}
		for (MemorySegment.Track track : session.segment.tracks) {
			if (!uuid.equals(track.uuid) || track.gear.isEmpty()) {
				continue;
			}
			MemorySegment.Gear gear = gearAt(track, object.t);
			if (gear == null) {
				continue;
			}
			for (String snbt : new String[]{
					gear.main, gear.off, gear.head, gear.chest, gear.legs, gear.feet}) {
				ItemStack stack = parse(snbt);
				if (!stack.isEmpty() && type.equals(CausalLedger.ghostTypeOf(stack))) {
					return true;
				}
			}
		}
		return false;
	}

	private static MemorySegment.Gear gearAt(MemorySegment.Track track, int t) {
		MemorySegment.Gear found = null;
		for (MemorySegment.Gear gear : track.gear) {
			if (gear.t > t) {
				break;
			}
			found = gear;
		}
		return found == null ? track.gear.get(0) : found;
	}

	/** 每 tick 只放已经到时间的东西，不再一进门就把整段倒出来。 */
	private static void spawnDueObjects(Session session, ServerPlayerEntity caster) {
		if (session.shell == null) {
			return;
		}
		Iterator<ScheduledObject> objects = session.pendingObjects.iterator();
		while (objects.hasNext()) {
			ScheduledObject scheduled = objects.next();
			if (scheduled.at > session.elapsedTicks) {
				continue;
			}
			spawnMemoryItem(session, caster, session.shell, scheduled.object);
			objects.remove();
		}
		Iterator<ScheduledContainer> containers = session.pendingContainers.iterator();
		while (containers.hasNext()) {
			ScheduledContainer scheduled = containers.next();
			if (scheduled.at > session.elapsedTicks) {
				continue;
			}
			spawnMemoryContainers(session, caster, session.shell, scheduled.objects);
			containers.remove();
		}
	}

	/**
	 * 记忆掉落物被施术者捡起时调用。
	 *
	 * <p>只记“从哪一批拿了多少”，不在这里判断现实里能不能扣；
	 * 真正结算留到退出时逐单追溯。这样中途吃东西/丢东西也不会把账算错。
	 */
	public static void onMemoryItemPicked(ServerPlayerEntity player, String causalId, int amount) {
		if (player == null || causalId == null || causalId.isEmpty() || amount <= 0) {
			return;
		}
		Session session = SESSIONS.get(player.getUuid());
		if (session == null || !player.getUuid().equals(session.caster)) {
			return;
		}
		MemorySegment.StoredObject object = findObject(session, causalId);
		if (object == null) {
			return;
		}
		ItemStack template = memoryStack(object);
		int cap = recordedCount(object);
		if (cap <= 0) {
			if (!template.isEmpty()) {
				removeKindFromPlayer(player, itemKind(template), amount);
			}
			return;
		}
		int already = session.takeOrders.getOrDefault(causalId, 0);
		int take = Math.min(amount, Math.max(0, cap - already));
		if (take > 0) {
			session.takeOrders.merge(causalId, take, Integer::sum);
		}
		if (take < amount && !template.isEmpty()) {
			// 超过记录数量的复制品不能留在背包里变真品。
			removeKindFromPlayer(player, itemKind(template), amount - take);
		}
	}

	private static void spawnMemoryItem(Session session, ServerPlayerEntity caster,
			MemoryShell shell, MemorySegment.StoredObject object) {		if (object.removedAt > 0 && session.elapsedTicks >= object.removedAt) {
			// 目标已经捡走了，记忆里不该再出现这件东西。
			return;
		}
		ItemStack stack = memoryStack(object);
		if (stack.isEmpty()) {
			return;
		}
		int at = Math.max(0, object.countAt(session.elapsedTicks));
		if (at <= 0) {
			return;
		}
		stack.setCount(Math.min(at, stack.getMaxCount()));
		ServerWorld world = session.memoryWorld;
		int baseY = (int) Math.floor(shell.baseY() + object.y);
		baseY = Math.max(world.getBottomY() + 1, Math.min(world.getTopY() - 4, baseY));
		BlockPos base = new BlockPos(
				(int) Math.floor(shell.originX() + object.x), baseY,
				(int) Math.floor(shell.originZ() + object.z));
		BlockPos spot = freeSpot(world, base);
		if (spot == null) {
			return;
		}
		MemoryItemEntity entity = new MemoryItemEntity(world, spot.getX() + 0.5, spot.getY() + 0.2,
				spot.getZ() + 0.5, stack);
		entity.setCausalId(object.causalId);
		entity.setOwner(caster.getUuid());
		entity.setToDefaultPickupDelay();
		entity.setNeverDespawn();
		world.spawnEntity(entity);
		session.drops.add(entity.getUuid());
		if ("ground".equals(object.source)) {
			session.groundCopies.put(object.causalId, entity.getUuid());
		}
	}

	private static void spawnMemoryContainers(Session session, ServerPlayerEntity caster,
			MemoryShell shell, List<MemorySegment.StoredObject> group) {
		if (group.isEmpty()) {
			return;
		}
		ServerWorld world = session.memoryWorld;
		MemorySegment.StoredObject first = group.get(0);
		int baseX = Math.max(-120, Math.min(120, (int) Math.floor(first.x)));
		int baseZ = Math.max(-120, Math.min(120, (int) Math.floor(first.z)));
		int baseY = (int) Math.floor(shell.baseY() + first.y);
		baseY = Math.max(world.getBottomY() + 1, Math.min(world.getTopY() - 4, baseY));
		if (group.size() <= 27) {
			// 正常单箱：优先把记录时的原箱子换成装着记忆物品的箱子。
			// 三维快照只覆盖开段时的方块：开段之后才放的箱子、或快照没扫到的
			// 箱子，记录里仍然有 container 物件，不能在这里整只吞掉。
			// 找不到原方块时，在记录坐标附近找一个落点重建这只箱子；
			// 这不是给影子战利品造临时桶，桶里只装这段记录本身的容器内容。
			BlockPos spot = findSceneContainerAt(world, shell, baseX, baseY, baseZ);
			if (spot == null) {
				spot = findContainerSpot(world, shell, baseX, baseY, baseZ, new ArrayList<>());
			}
			if (spot == null) {
				return;
			}
			createMemoryContainer(session, world, spot, group, 0, group.size());
			return;
		}
		// 54 格双箱才需要拆成两只；这是少数情况，仍按原来的找位逻辑。
		List<BlockPos> used = new ArrayList<>();
		int index = 0;
		while (index < group.size()) {
			BlockPos spot = findContainerSpot(world, shell, baseX, baseY, baseZ, used);
			used.add(spot);
			int end = Math.min(group.size(), index + 27);
			if (!createMemoryContainer(session, world, spot, group, index, end)) {
				// 建容器失败也不要倒在地上一件件爆开；换到出生点旁再试一次。
				BlockPos fallback = findContainerSpot(world, shell, 0, baseY, 0, used);
				used.add(fallback);
				createMemoryContainer(session, world, fallback, group, index, end);
			}
			index = end;
		}
	}

	/** 只认三维快照里已经复制出来的原容器；没有就返回 null，不另造容器。 */
	private static BlockPos findSceneContainerAt(ServerWorld world, MemoryShell shell,
			int x, int y, int z) {
		BlockPos base = new BlockPos(x, y, z);
		for (BlockPos candidate : new BlockPos[]{base, base.up(), base.down()}) {
			shell.buildAt(candidate.getX(), candidate.getZ());
			if (isSceneContainer(world, candidate)) {
				return candidate;
			}
		}
		return null;
	}

	/**
	 * 回放容器：把“施术者拿走的”“目标现实中拿走的”分开。
	 *
	 * <p>玩家打开箱子拿走东西时，vanilla 会直接改 BlockEntity 的 Inventory；
	 * 这里每 tick 对比一次槽位数量，减少的部分记成施术者的拿取订单，
	 * 目标在现实里拿走的部分则由 {@link MemorySegment.StoredObject#remaining} 反映。
	 */
	private static void tickMemoryContainers(Session session) {
		if (session.memoryContainers.isEmpty()) {
			return;
		}
		for (MemoryContainerView view : session.memoryContainers.values()) {
			if (!(session.memoryWorld.getBlockEntity(view.pos) instanceof Inventory inventory)) {
				continue;
			}
			view.inventory = inventory;
			for (ViewSlot slot : view.slots.values()) {
				ItemStack template = memoryStack(slot.object);
				if (template.isEmpty()) {
					continue;
				}
				String kind = itemKind(template);
				ItemStack actual = inventory.getStack(slot.slot);
				boolean sameKind = !actual.isEmpty() && itemKind(actual).equals(kind);
				int actualCount = sameKind ? actual.getCount() : 0;
				if (!actual.isEmpty() && !sameKind) {
					// 施术者把别的东西塞进了记忆容器：不是记忆复制品的，
					// 退出时原样还他；记忆复制品则直接丢掉，不能当战利品带出去。
					if (!CausalLedger.isMemoryCopy(actual)) {
						session.pendingGrants.add(actual.copy());
					}
					inventory.setStack(slot.slot, ItemStack.EMPTY);
					// 这不是“拿走记忆物品”，不要把 display 的差额记成拿取。
					actualCount = slot.display;
				}
				if (actualCount < slot.display) {
					int moved = slot.display - actualCount;
					int cap = Math.max(0, slot.object.countAt(session.elapsedTicks) - slot.taken);
					moved = Math.min(moved, cap);
					if (moved > 0) {
						slot.taken += moved;
						addTakeOrder(session, slot.object.causalId, moved);
					}
				} else if (actualCount > slot.display) {
					int returned = Math.min(actualCount - slot.display, slot.taken);
					slot.taken -= returned;
					if (returned > 0) {
						removeTakeOrder(session, slot.object.causalId, returned);
					}
					int foreign = actualCount - slot.display - returned;
					if (foreign > 0) {
						ItemStack extra = template.copy();
						extra.setCount(Math.min(foreign, extra.getMaxCount()));
						session.pendingGrants.add(extra);
					}
				}
				int desired = Math.max(0, slot.object.countAt(session.elapsedTicks) - slot.taken);
				desired = Math.min(desired, template.getMaxCount());
				if (actualCount != desired || actual.isEmpty() != (desired == 0)) {
					ItemStack shown = template.copy();
					shown.setCount(Math.min(desired, shown.getMaxCount()));
					inventory.setStack(slot.slot, desired <= 0 ? ItemStack.EMPTY : shown);
				}
				slot.display = desired;
			}
		}
	}

	private static void addTakeOrder(Session session, String causalId, int amount) {
		if (session == null || causalId == null || causalId.isEmpty() || amount <= 0) {
			return;
		}
		if (session.target != null && session.target.equals(session.caster)) {
			// 进自己的记忆只是回看，不能从自己现实里扣东西。
			return;
		}
		MemorySegment.StoredObject object = findObject(session, causalId);
		int cap = object == null ? amount : recordedCount(object);
		int already = session.takeOrders.getOrDefault(causalId, 0);
		int take = Math.min(amount, Math.max(0, cap - already));
		if (take > 0) {
			session.takeOrders.merge(causalId, take, Integer::sum);
		}
	}

	private static void removeTakeOrder(Session session, String causalId, int amount) {
		if (session == null || causalId == null || amount <= 0) {
			return;
		}
		int already = session.takeOrders.getOrDefault(causalId, 0);
		int left = Math.max(0, already - amount);
		if (left <= 0) {
			session.takeOrders.remove(causalId);
		} else {
			session.takeOrders.put(causalId, left);
		}
	}

	private static void tickGroundRemovals(Session session) {
		if (session.groundCopies.isEmpty()) {
			return;
		}
		for (MemorySegment.StoredObject object : session.objects) {
			if (!"ground".equals(object.source)) {
				continue;
			}
			UUID id = session.groundCopies.get(object.causalId);
			if (id == null) {
				continue;
			}
			Entity entity = session.memoryWorld.getEntity(id);
			if (entity instanceof ItemEntity item) {
				int takenByCaster = session.takeOrders.getOrDefault(object.causalId, 0);
				int remaining = Math.max(0, object.countAt(session.elapsedTicks) - takenByCaster);
				if (remaining <= 0) {
					item.discard();
					session.groundCopies.remove(object.causalId);
				} else {
					// 目标现实中只拿走一部分时，记忆里的这一叠跟着缩小，不能整叠消失。
					ItemStack stack = item.getStack();
					stack.setCount(Math.min(remaining, stack.getMaxCount()));
					item.setStack(stack);
				}
			} else {
				session.groundCopies.remove(object.causalId);
			}
		}
	}

	private static ItemStack memoryStack(MemorySegment.StoredObject object) {
		ItemStack stack = parse(object.itemSnbt);
		if (stack.isEmpty()) {
			return ItemStack.EMPTY;
		}
		// 不再往记忆复制品上写唯一 id；只写一个固定布尔标记。
		// 同一叠东西仍然能叠，退出/掉线/崩溃时也能统一认出并清掉。
		NbtCompound nbt = stack.getNbt() == null ? new NbtCompound() : stack.getNbt();
		nbt.remove(CausalLedger.MEMORY_TAG);
		nbt.remove(CausalLedger.MEMORY_REF);
		nbt.remove(CausalLedger.LEGACY_CAUSAL_KEY);
		nbt.putBoolean(CausalLedger.MEMORY_COPY, true);
		stack.setNbt(nbt);
		return stack;
	}

	/**
	 * 给一个记录过的容器找落脚点，永远返回一个位置。
	 *
	 * <p>顺序：记录时的原位置（场景里复制出来的箱子/桶优先直接换掉）→
	 * 这一列的地表 → 附近 5×5 的空地 → 实在没有就清出一格。
	 * 以前找不到位置会把整箱东西一件件丢到地上，看起来像箱子炸了；
	 * 现在宁可覆盖掉记忆场景里的一块方块，也不把物品倒在地面。
	 */
	private static BlockPos findContainerSpot(ServerWorld world, MemoryShell shell,
			int baseX, int baseY, int baseZ, List<BlockPos> used) {
		int x = Math.max(-120, Math.min(120, baseX));
		int z = Math.max(-120, Math.min(120, baseZ));
		int y = clampY(world, baseY);
		shell.buildAt(shell.originX() + x, shell.originZ() + z);

		// 1) 记录时的位置：三维快照通常把原来的箱子铺回来了，直接换成能开的桶。
		BlockPos base = new BlockPos(x, y, z);
		for (BlockPos candidate : new BlockPos[]{base, base.up(), base.down()}) {
			if (!used.contains(candidate) && isSceneContainer(world, candidate)) {
				shell.buildAt(candidate.getX(), candidate.getZ());
				return candidate;
			}
		}

		// 2) 否则抬到这一列的地表，保证玩家够得到。
		int surface = shell.surfaceY(shell.originX() + x, shell.originZ() + z);
		for (int dy = 1; dy >= -3; dy--) {
			BlockPos pos = new BlockPos(x, clampY(world, surface + dy), z);
			shell.buildAt(pos.getX(), pos.getZ());
			if (!used.contains(pos) && world.isAir(pos)) {
				return pos;
			}
		}

		// 3) 附近 5×5 找空地；如果那里正好也是复制出来的容器，也可以换。
		for (int attempt = 0; attempt < 25; attempt++) {
			int dx = (attempt % 5) - 2;
			int dz = (attempt / 5) - 2;
			BlockPos pos = new BlockPos(
					Math.max(-120, Math.min(120, x + dx)),
					clampY(world, surface + 1),
					Math.max(-120, Math.min(120, z + dz)));
			shell.buildAt(pos.getX(), pos.getZ());
			if (!used.contains(pos) && (world.isAir(pos) || isSceneContainer(world, pos))) {
				return pos;
			}
		}

		// 4) 最后一招：清掉一块。记忆世界是一次性的副本，覆盖一块不心疼。
		for (int attempt = 0; attempt < 25; attempt++) {
			int dx = (attempt % 5) - 2;
			int dz = (attempt / 5) - 2;
			BlockPos pos = new BlockPos(
					Math.max(-120, Math.min(120, x + dx)),
					clampY(world, surface + 1),
					Math.max(-120, Math.min(120, z + dz)));
			if (!used.contains(pos)) {
				world.setBlockState(pos, Blocks.AIR.getDefaultState(),
						net.minecraft.block.Block.NOTIFY_LISTENERS);
				return pos;
			}
		}
		return base;
	}

	private static int clampY(ServerWorld world, int y) {
		return Math.max(world.getBottomY() + 1, Math.min(world.getTopY() - 3, y));
	}

	private static boolean isSceneContainer(ServerWorld world, BlockPos pos) {
		return world.getBlockEntity(pos) instanceof Inventory;
	}

	private static boolean createMemoryContainer(Session session, ServerWorld world, BlockPos pos,
			List<MemorySegment.StoredObject> group, int from, int to) {
		BlockState original = world.getBlockState(pos);
		world.setBlockState(pos, memoryContainerState(original),
				net.minecraft.block.Block.NOTIFY_ALL);
		BlockEntity blockEntity = world.getBlockEntity(pos);
		if (!(blockEntity instanceof Inventory inventory)) {
			return false;
		}
		if (blockEntity instanceof net.minecraft.block.entity.LootableContainerBlockEntity lootable) {
			lootable.setCustomName(Text.literal("记忆容器"));
		}
		MemoryContainerView view = new MemoryContainerView();
		view.pos = pos.toImmutable();
		view.inventory = inventory;
		for (int i = from; i < to; i++) {
			MemorySegment.StoredObject object = group.get(i);
			ItemStack stack = memoryStack(object);
			if (stack.isEmpty()) {
				continue;
			}
			int slotIndex = object.sourceSlot >= 0 ? object.sourceSlot : i - from;
			if (slotIndex >= inventory.size() || view.slots.containsKey(slotIndex)) {
				slotIndex = firstFreeSlot(view, inventory.size());
			}
			if (slotIndex < 0) {
				break;
			}
			int count = Math.max(0, Math.min(stack.getMaxCount(), object.countAt(0)));			stack.setCount(count);
			if (count > 0) {
				inventory.setStack(slotIndex, stack);
			}
			ViewSlot slot = new ViewSlot();
			slot.slot = slotIndex;
			slot.object = object;
			slot.display = count;
			view.slots.put(slotIndex, slot);
		}
		blockEntity.markDirty();
		// 每个槽位绑定一个记录批次；拆箱时只销毁这个视图里还剩的数量。
		session.memoryContainers.put(pos.toImmutable(), view);
		return true;
	}

	private static int firstFreeSlot(MemoryContainerView view, int size) {
		for (int i = 0; i < size; i++) {
			if (!view.slots.containsKey(i)) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * 记忆里的容器保持原样：箱子还是箱子、桶还是桶、潜影盒还是潜影盒。
	 * 不再一律换成木桶；只有记录位置本来就不是可存储容器时才退回箱子。
	 */
	private static BlockState memoryContainerState(BlockState original) {
		net.minecraft.block.Block block = Blocks.CHEST;
		if (original.isOf(Blocks.BARREL)) {
			block = Blocks.BARREL;
		} else if (original.isOf(Blocks.TRAPPED_CHEST)) {
			block = Blocks.TRAPPED_CHEST;
		} else if (original.getBlock() instanceof net.minecraft.block.ShulkerBoxBlock) {
			block = original.getBlock();
		}
		BlockState state = block.getDefaultState();
		// 复制出来的双箱只剩半张，强制单箱，避免另一半不存在时打不开。
		if (state.contains(net.minecraft.block.ChestBlock.CHEST_TYPE)) {
			state = state.with(net.minecraft.block.ChestBlock.CHEST_TYPE,
					net.minecraft.block.enums.ChestType.SINGLE);
		}
		if (state.contains(net.minecraft.state.property.Properties.FACING)
				&& original.contains(net.minecraft.state.property.Properties.FACING)) {
			state = state.with(net.minecraft.state.property.Properties.FACING,
					original.get(net.minecraft.state.property.Properties.FACING));
		} else if (state.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)
				&& original.contains(net.minecraft.state.property.Properties.HORIZONTAL_FACING)) {
			state = state.with(net.minecraft.state.property.Properties.HORIZONTAL_FACING,
					original.get(net.minecraft.state.property.Properties.HORIZONTAL_FACING));
		}
		return state;
	}

	/** 给这一段里每个有轨迹的参与者生成影子；玩家走 MemoryEcho，生物走冻结实体。 */
	private static void spawnEchoes(Session session, ServerWorld world, MemoryShell shell) {
		int spawned = 0;
		int mobSpawned = 0;
		for (MemorySegment.Track track : session.segment.tracks) {
			if (track.frames.isEmpty()) {
				continue;
			}
			if (track.kind == 1) {
				if (mobSpawned >= MAX_MOB_ECHOES) {
					continue;
				}
				if (spawnMobEcho(session, world, shell, track)) {
					mobSpawned++;
				}
				continue;
			}
			if (spawned >= MAX_ECHOES) {
				continue;
			}
			MemoryEchoEntity echo = ModEntities.MEMORY_ECHO.create(world);
			if (echo == null) {
				continue;
			}
			echo.bind(session.segment, track, shell.originX(), shell.baseY(), shell.originZ());
			echo.setCustomNameVisible(true);
			world.spawnEntity(echo);
			session.echoes.add(echo.getUuid());
			spawned++;
		}
	}

	private static boolean spawnMobEcho(Session session, ServerWorld world,
			MemoryShell shell, MemorySegment.Track track) {
		if (track.entityType.isEmpty()) {
			return false;
		}
		EntityType<?> type;
		try {
			type = Registries.ENTITY_TYPE.get(new Identifier(track.entityType));
		} catch (RuntimeException ignored) {
			return false;
		}
		if (type == null) {
			return false;
		}
		Entity entity = type.create(world);
		if (entity == null) {
			return false;
		}
		// 先把 NBT 里会冲突的 UUID/坐标/运动清掉，再读装备、品种、颜色等外观数据。
		if (!track.entitySnbt.isEmpty()) {
			try {
				NbtCompound nbt = StringNbtReader.parse(track.entitySnbt);
				nbt.remove("UUID");
				nbt.remove("Pos");
				nbt.remove("Motion");
				nbt.remove("Rotation");
				nbt.remove("Passengers");
				nbt.remove("Leash");
				nbt.remove("FallDistance");
				nbt.remove("PortalCooldown");
				nbt.remove("Fuse");
				entity.readNbt(nbt);
			} catch (Exception ignored) {
				// 坏 NBT 就保留默认外观，至少轨迹还在
			}
		}
		entity.setNoGravity(true);
		entity.setInvulnerable(true);
		entity.setSilent(true);
		entity.setCustomNameVisible(false);
		entity.noClip = true;
		if (entity instanceof MobEntity mob) {
			mob.setPersistent();
			mob.setAiDisabled(true);
			mob.setTarget(null);
			mob.setCanPickUpLoot(false);
		}
		if (entity instanceof GhostEntity ghost) {
			// 鬼的 tick 里带鬼域和攻击逻辑，回放时全部关掉，只留模型。
			ghost.setGhostBehaviorsEnabled(false);
			ghost.setMovementDisabled(true);
			ghost.setKillingRulesEnabled(false);
			ghost.disableGhostDomain();
			ghost.setAttackTarget(null);
			ghost.setChaseTarget(null);
			ghost.setVisible(true);
		}
		MemorySegment.Frame first = track.frames.get(0);
		entity.refreshPositionAndAngles(
				shell.originX() + first.x,
				shell.baseY() + first.y,
				shell.originZ() + first.z,
				first.yaw, first.pitch);
		entity.setVelocity(Vec3d.ZERO);
		world.spawnEntity(entity);
		session.echoes.add(entity.getUuid());
		MobEcho echo = new MobEcho();
		echo.id = entity.getUuid();
		echo.track = track;
		echo.originX = shell.originX();
		echo.originY = shell.baseY();
		echo.originZ = shell.originZ();
		session.mobEchoes.add(echo);
		return true;
	}

	private static void tickMobEchoes(Session session) {
		if (session.mobEchoes.isEmpty()) {
			return;
		}
		for (MobEcho echo : new ArrayList<>(session.mobEchoes)) {
			Entity entity = session.memoryWorld.getEntity(echo.id);
			if (!(entity instanceof LivingEntity living) || entity.isRemoved()) {
				session.mobEchoes.remove(echo);
				continue;
			}
			int segmentTicks = Math.max(1, MemoryRecorder.SEGMENT_TICKS);
			int t = echo.age % segmentTicks;
			if (echo.age > 0 && t == 0) {
				echo.frameIndex = 0;
			}
			MemorySegment.Frame from = echo.frameAt(t);
			MemorySegment.Frame to = echo.nextFrame();
			float alpha = 0.0f;
			if (to != from) {
				int span = to.t - from.t;
				alpha = span <= 0 ? 0.0f : MathHelper.clamp((t - from.t) / (float) span, 0.0f, 1.0f);
			}
			double x = echo.originX + MathHelper.lerp(alpha, from.x, to.x);
			double y = echo.originY + MathHelper.lerp(alpha, from.y, to.y);
			double z = echo.originZ + MathHelper.lerp(alpha, from.z, to.z);
			float yaw = from.yaw + MathHelper.wrapDegrees(to.yaw - from.yaw) * alpha;
			float pitch = MathHelper.lerp(alpha, from.pitch, to.pitch);
			living.setPosition(x, y, z);
			living.setYaw(yaw);
			living.setBodyYaw(yaw);
			living.setHeadYaw(yaw);
			living.setPitch(pitch);
			living.setVelocity(Vec3d.ZERO);
			echo.age++;
		}
	}

	private static void discardEchoes(Session session) {
		for (UUID id : session.echoes) {
			Entity entity = session.memoryWorld.getEntity(id);
			if (entity != null) {
				entity.discard();
			}
		}
		session.echoes.clear();
		session.mobEchoes.clear();
	}

	/** 一个箱子里几十格东西会落在同一点，横向铺开 5×5，再往上找空位。 */
	private static BlockPos freeSpot(ServerWorld world, BlockPos base) {		for (int attempt = 0; attempt < 25; attempt++) {
			int dx = (attempt % 5) - 2;
			int dz = (attempt / 5) - 2;
			BlockPos.Mutable pos = new BlockPos.Mutable(base.getX() + dx, base.getY(), base.getZ() + dz);
			for (int up = 0; up < 4; up++) {
				if (world.isAir(pos)) {
					return pos.toImmutable();
				}
				pos.move(0, 1, 0);
			}
		}
		return null;
	}

	/**
	 * 右键目标影子：按记录顺序夺走一个鬼槽。
	 * 鬼槽物件不生成地面掉落物，拿取只记订单，退出时再从目标鬼槽剥离。
	 */
	private static boolean takeGhostSlot(ServerPlayerEntity caster, MemoryEchoEntity echo) {
		Session session = SESSIONS.get(caster.getUuid());
		if (session == null || echo == null || echo.getTargetUuid() == null
				|| !echo.getTargetUuid().equals(session.target)) {
			return false;
		}
		for (MemorySegment.StoredObject object : session.objects) {
			if (!"ghost_slot".equals(object.source) || !object.owns(session.target)
					|| session.ghostClaimed.contains(object.causalId)) {
				continue;
			}
			ItemStack template = memoryStack(object);
			if (template.isEmpty()) {
				continue;
			}
			session.ghostClaimed.add(object.causalId);
			addTakeOrder(session, object.causalId, 1);
			String name = template.getName().getString();
			caster.sendMessage(Text.literal("§d夺取鬼槽：§f" + name), true);
			return true;
		}
		caster.sendMessage(Text.literal("§7这个影子的鬼槽里没有可夺的东西"), true);
		return false;
	}

	/** 一单拿取换算后的结果：材料单可能被换成成品单。 */
	private static final class CraftedOrder {
		final MemorySegment.StoredObject object;
		final int qty;

		CraftedOrder(MemorySegment.StoredObject object, int qty) {
			this.object = object;
			this.qty = qty;
		}
	}

	/**
	 * 顺着合成链把这批材料换成它最后变成的成品，数量按产出比等比换算。
	 *
	 * <p>3 木板 → 4 木棍：从记忆箱里拿走 3 块木板，退出时就按 4 根木棍去追；
	 * 成品又被合成过就继续往下走，最多 8 跳，防止坏数据死循环。
	 */
	private static CraftedOrder resolveCrafted(Session session, MemorySegment.StoredObject object,
			int qty) {
		int hops = 0;
		while (object != null && object.craftedInto != null && !object.craftedInto.isEmpty()
				&& hops++ < 8) {
			MemorySegment.StoredObject next = findObject(session, object.craftedInto);
			if (next == null) {
				break;
			}
			int from = Math.max(1, recordedCount(object));
			int to = Math.max(1, recordedCount(next));
			qty = Math.max(1, (int) Math.ceil(qty * (double) to / from));
			object = next;
		}
		return new CraftedOrder(object, qty);
	}

	/**
	 * 结算：逐条拿取订单追溯，不再比较进出背包的数量差。
	 *
	 * <p>施术者拿走多少，就按这个批次去目标现实里扣多少；扣到多少算多少。
	 * 对不上现实的那部分，从施术者背包里按种类收回，不会留成真实物品。
	 */
	private static int[] settleItems(Session session, ServerPlayerEntity caster) {
		int taken = 0;
		int lost = 0;
		for (Map.Entry<String, Integer> order : new LinkedHashMap<>(session.takeOrders).entrySet()) {
			String causalId = order.getKey();
			MemorySegment.StoredObject object = findObject(session, causalId);
			if (object == null) {
				lost += Math.max(0, order.getValue());
				continue;
			}
			int qty = Math.min(Math.max(0, order.getValue()), recordedCount(object));
			if (qty <= 0) {
				continue;
			}
			// 这批材料在现实里已经被合成掉了：这一单换成成品去结算，
			// 否则会去目标背包里按同类材料误扣，或者直接判对不上。
			CraftedOrder crafted = resolveCrafted(session, object, qty);
			object = crafted.object;
			qty = Math.min(crafted.qty, recordedCount(object));
			if (object == null || qty <= 0) {
				lost += Math.max(0, order.getValue());
				continue;
			}
			ItemStack template = memoryStack(object);
			if (template.isEmpty()) {
				continue;
			}
			if (!"ghost_slot".equals(object.source)) {
				// 施术者已经把记忆复制品丢掉/用掉时，不能再去扣目标现实中对应数量；
				// 只按他手里还剩下的件数追溯。
				int available = countItemsByKind(caster).getOrDefault(itemKind(template), 0);
				if (available < qty) {
					lost += qty - available;
					qty = available;
				}
				if (qty <= 0) {
					continue;
				}
			}
			if ("ghost_slot".equals(object.source)) {
				int level = CausalLedger.removeFromPresent(caster, session.target, causalId, template);
				if (level >= 0) {
					ItemStack grant = template.copy();
					grant.setCount(1);
					CausalLedger.stripMemoryCopy(grant);
					if (level > 0) {
						setStoredLevel(grant, level);
					}
					session.pendingGrants.add(grant);
					taken++;
				} else {
					lost++;
				}
				continue;
			}
			int removed = CausalLedger.removeAmountFromPresent(caster, session.target,
					object.causalId, template, qty);
			if (removed > 0) {
				// 扣到多少，就把多少复制品转成真品；剩下没扣到的收回。
				acceptMemoryKind(session, caster, itemKind(template), removed);
				if (removed < qty) {
					removeKindFromPlayer(caster, itemKind(template), qty - removed);
					lost += qty - removed;
				}
				taken += removed;
			} else {
				removeKindFromPlayer(caster, itemKind(template), qty);
				lost += qty;
			}
		}
		session.takeOrders.clear();
		return new int[]{taken, lost};
	}

	/** 掉线/中断：按拿取订单把记忆复制品从施术者背包收回，不碰目标现实。 */
	private static void purgeSessionItems(Session session, ServerPlayerEntity caster) {
		if (caster == null) {
			return;
		}
		for (Map.Entry<String, Integer> order : session.takeOrders.entrySet()) {
			MemorySegment.StoredObject object = findObject(session, order.getKey());
			if (object == null || "ghost_slot".equals(object.source)) {
				// 鬼槽夺来的东西退出时才补发；掉线时本来就不在背包里。
				continue;
			}
			// 材料可能已经被合成掉了：按成品收回，否则成品复制品会留在背包里。
			CraftedOrder crafted = resolveCrafted(session, object, Math.max(0, order.getValue()));
			if (crafted.object == null) {
				continue;
			}
			ItemStack template = memoryStack(crafted.object);
			if (!template.isEmpty()) {
				removeKindFromPlayer(caster, itemKind(template), crafted.qty);
			}
		}
		session.takeOrders.clear();
		// 施术者自己塞进记忆容器、又被我们清出来的真实物品，不能跟着记忆一起没。
		grantPending(session, caster);
	}

	/** 在记忆里拆箱销毁的东西：从目标现实里抹掉，不转给施术者。 */
	private static int destroyItems(Session session, ServerPlayerEntity caster) {
		if (session.destroyOrders.isEmpty()) {
			return 0;
		}
		int destroyed = 0;
		for (Map.Entry<String, Integer> order : new LinkedHashMap<>(session.destroyOrders).entrySet()) {
			MemorySegment.StoredObject object = findObject(session, order.getKey());
			if (object == null) {
				continue;
			}
			ItemStack template = memoryStack(object);
			if (template.isEmpty()) {
				continue;
			}
			int qty = Math.min(Math.max(0, order.getValue()), recordedCount(object));
			if (qty <= 0) {
				continue;
			}
			if ("ghost_slot".equals(object.source)) {
				if (CausalLedger.removeFromPresent(caster, session.target,
						object.causalId, template) >= 0) {
					destroyed++;
				}
			} else {
				destroyed += CausalLedger.removeAmountFromPresent(caster, session.target,
						object.causalId, template, qty);
			}
		}
		session.destroyOrders.clear();
		return destroyed;
	}

	private static MemorySegment.StoredObject findObject(Session session, String causalId) {
		if (session == null || causalId == null || causalId.isEmpty()) {
			return null;
		}
		for (MemorySegment.StoredObject object : session.objects) {
			if (causalId.equals(object.causalId)) {
				return object;
			}
		}
		return null;
	}

	private static int objectCount(MemorySegment.StoredObject object) {
		if (object == null) {
			return 0;
		}
		if (object.remaining >= 0) {
			return object.remaining;
		}
		return recordedCount(object);
	}

	/** 记录时的总量；结算订单不能按“目标现在还剩多少”截断，否则目标先拿光就会变成双份。 */
	private static int recordedCount(MemorySegment.StoredObject object) {
		if (object == null) {
			return 0;
		}
		if (object.initialCount >= 0) {
			return object.initialCount;
		}
		ItemStack stack = memoryStack(object);
		return stack.isEmpty() ? 0 : stack.getCount();
	}

	/** 从施术者背包/光标里按种类收回指定数量，用于失败回滚和部分追溯。 */
	/**
	 * 结算成功一部分：把背包里指定数量的记忆复制品摘掉标记，变成真品。
	 * 只动带 {@link CausalLedger#MEMORY_COPY} 的同种类物品，不碰玩家原有物品。
	 */
	private static int acceptMemoryKind(Session session, ServerPlayerEntity player, String kind, int amount) {
		if (player == null || kind == null || amount <= 0) {
			return 0;
		}
		int left = amount;
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || !CausalLedger.isMemoryCopy(stack)
					|| !itemKind(stack).equals(kind)) {
				continue;
			}
			int take = Math.min(left, stack.getCount());
			if (take >= stack.getCount()) {
				CausalLedger.stripMemoryCopy(stack);
				left -= take;
				continue;
			}
			ItemStack real = stack.copy();
			real.setCount(take);
			CausalLedger.stripMemoryCopy(real);
			stack.decrement(take);
			if (!inventory.insertStack(real) && session != null) {
				// 背包塞不下就先记着，传送回现实后再发，绝不能丢在记忆世界里。
				session.pendingGrants.add(real);
			}
			left -= take;
		}
		return amount - left;
	}

	/**
	 * 从施术者背包/光标里收回指定数量的记忆复制品（失败回滚、部分追溯、掉线清理）。
	 *
	 * <p>只动带 {@link CausalLedger#MEMORY_COPY} 标记的堆。以前这里按种类删，
	 * 施术者原本就带着的同类物品会先被吃掉：进了记忆借走 3 个面包，回滚却扣了自己那 5 个。
	 */
	private static int removeKindFromPlayer(ServerPlayerEntity player, String kind, int amount) {
		if (player == null || kind == null || amount <= 0) {
			return 0;
		}
		int left = amount;
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || !CausalLedger.isMemoryCopy(stack)
					|| !itemKind(stack).equals(kind)) {
				continue;
			}
			int take = Math.min(left, stack.getCount());
			stack.decrement(take);
			if (stack.isEmpty()) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
			left -= take;
		}
		try {
			ItemStack cursor = player.currentScreenHandler.getCursorStack();
			if (left > 0 && cursor != null && !cursor.isEmpty()
					&& CausalLedger.isMemoryCopy(cursor) && itemKind(cursor).equals(kind)) {
				int take = Math.min(left, cursor.getCount());
				cursor.decrement(take);
				left -= take;
				if (cursor.isEmpty()) {
					player.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
				}
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		return amount - left;
	}

	private static void setStoredLevel(ItemStack stack, int level) {
		if (stack == null || stack.isEmpty() || level <= 0) {
			return;
		}
		stack.getOrCreateNbt().putInt("StoredLevel", level);
	}

	private static boolean removesCasterInventory(Session session, String causalId) {
		if (session.target == null || !session.target.equals(session.caster) || causalId == null) {
			return false;
		}
		return causalId.startsWith("inventory:") || causalId.startsWith("ghostslot:");
	}

	private static Map<String, Integer> countItemsByKind(ServerPlayerEntity player) {
		Map<String, Integer> counts = new HashMap<>();
		if (player == null) {
			return counts;
		}
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty()) {
				counts.merge(itemKind(stack), stack.getCount(), Integer::sum);
			}
		}
		try {
			ItemStack cursor = player.currentScreenHandler.getCursorStack();
			if (cursor != null && !cursor.isEmpty()) {
				counts.merge(itemKind(cursor), cursor.getCount(), Integer::sum);
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		return counts;
	}

	/** 找一件同类的实际物品，用来把鬼槽等级写回真正的物品而不是模板。 */
	private static ItemStack findStackByKind(ServerPlayerEntity player, String kind) {
		if (player == null) {
			return null;
		}
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && itemKind(stack).equals(kind)) {
				return stack;
			}
		}
		// 退出时可能正把物品拿在鼠标上。
		try {
			ItemStack cursor = player.currentScreenHandler.getCursorStack();
			if (cursor != null && !cursor.isEmpty() && itemKind(cursor).equals(kind)) {
				return cursor;
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		return null;
	}

	/**
	 * 找「进来时这个槽位不是这件东西」的同类堆，也就是记忆里新捡到的复制品。
	 * 自己原来就带着一件完全相同的驾驭物时，先找普通同类会写错对象。
	 */
	private static ItemStack findExtraStack(ServerPlayerEntity player, String kind, Session session) {
		if (player == null) {
			return null;
		}
		var inventory = player.getInventory();
		for (int i = inventory.size() - 1; i >= 0; i--) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && itemKind(stack).equals(kind)
					&& !kind.equals(session.baselineSlots.get(i))) {
				return stack;
			}
		}
		try {
			ItemStack cursor = player.currentScreenHandler.getCursorStack();
			if (cursor != null && !cursor.isEmpty() && itemKind(cursor).equals(kind)) {
				return cursor;
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		return findStackByKind(player, kind);
	}

	private static void removeExcessItems(ServerPlayerEntity player, Map<String, Integer> expected) {
		if (player == null) {
			return;
		}
		Map<String, Integer> current = countItemsByKind(player);
		for (Map.Entry<String, Integer> entry : current.entrySet()) {
			int excess = entry.getValue() - expected.getOrDefault(entry.getKey(), 0);
			if (excess <= 0) {
				continue;
			}
			removeItemsByKind(player, entry.getKey(), excess);
		}
	}

	private static int removeItemsByKind(ServerPlayerEntity player, String kind, int amount) {
		int remaining = amount;
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.size() && remaining > 0; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || !itemKind(stack).equals(kind)) {
				continue;
			}
			int take = Math.min(remaining, stack.getCount());
			stack.decrement(take);
			remaining -= take;
			if (stack.isEmpty()) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
		}
		if (remaining > 0) {
			try {
				ItemStack cursor = player.currentScreenHandler.getCursorStack();
				if (cursor != null && !cursor.isEmpty() && itemKind(cursor).equals(kind)) {
					int take = Math.min(remaining, cursor.getCount());
					cursor.decrement(take);
					remaining -= take;
					if (cursor.isEmpty()) {
						player.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
					}
				}
			} catch (Throwable ignored) {
				// 界面还没建好
			}
		}
		try {
			player.playerScreenHandler.syncState();
		} catch (Throwable ignored) {
			// 玩家正在关界面
		}
		return amount - remaining;
	}

	/** 只比较物品 id + NBT，不含数量；用于正常叠加和按堆收回。 */
	private static String itemKind(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "0";
		}
		NbtCompound nbt = stack.getNbt() == null ? new NbtCompound() : stack.getNbt().copy();
		nbt.remove(CausalLedger.MEMORY_TAG);
		nbt.remove(CausalLedger.MEMORY_REF);
		nbt.remove(CausalLedger.LEGACY_CAUSAL_KEY);
		return Registries.ITEM.getId(stack.getItem()) + "|" + (nbt.isEmpty() ? "" : nbt);
	}

	private static void finish(Session session, ServerPlayerEntity caster, boolean resolve) {
		int taken = 0;
		int lost = 0;
		int destroyed = 0;
		if (resolve) {
			// 退出前再对一次容器：玩家可能在最后一 tick 打开箱子拿了东西。
			tickMemoryContainers(session);
			int[] result = settleItems(session, caster);
			taken = result[0];
			lost = result[1];
			destroyed = destroyItems(session, caster);
		} else {
			purgeSessionItems(session, caster);
		}
		CausalLedger.purgeMemoryCopies(caster);
		ServerPlayerEntity target = session.target == null ? null
				: caster.getServer().getPlayerManager().getPlayer(session.target);

		ServerWorld back = caster.getServer().getWorld(session.returnDim);
		if (back == null) {
			back = caster.getServer().getOverworld();
		}
		if (session.bodyId != null && back != null) {
			Entity body = back.getEntity(session.bodyId);
			if (body != null) {
				body.discard();
			}
		}
		if (back != null) {
			caster.teleport(back, session.returnPos.x, session.returnPos.y, session.returnPos.z,
					session.yaw, session.pitch);
		}
		caster.setInvisible(session.wasInvisible);
		grantPending(session, caster);
		discardDrops(session);
		discardEchoes(session);
		if (session.shell != null) {
			session.shell.clear();
		}
		MemoryDimension.release(session.handle);
		session.handle = null;
		SESSIONS.remove(session.caster);

		if (resolve) {
			String who = target == null ? "目标" : target.getName().getString();
			if (taken > 0) {
				caster.sendMessage(Text.literal("§a追溯成功：§f从 " + who + " 的现实里拿走 " + taken + " 件"), false);
			}
			if (lost > 0) {
				caster.sendMessage(Text.literal("§7" + who + " 的现实对不上记忆，收回 " + lost + " 件复制品"), false);
			}
			if (destroyed > 0) {
				caster.sendMessage(Text.literal("§c你在记忆里销毁了 " + destroyed + " 件物品，"
						+ who + " 的现实里对应消失"), false);
			}
			if (taken == 0 && lost == 0 && destroyed == 0) {
				caster.sendMessage(Text.literal("§7你什么也没带走"), false);
			}
		}
	}

	/** 退出时补发鬼槽驾驭物和施术者塞进记忆容器又被清出的东西。 */
	private static void grantPending(Session session, ServerPlayerEntity caster) {
		if (session.pendingGrants.isEmpty() || caster == null) {
			return;
		}
		for (ItemStack stack : session.pendingGrants) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			ItemStack copy = stack.copy();
			if (!caster.getInventory().insertStack(copy)) {
				caster.dropItem(copy, false);
			}
		}
		session.pendingGrants.clear();
	}

	/** 玩家掉线等无法结算的情况，只清场。 */
	private static void discard(Session session) {
		discard(session, null);
	}

	private static void discard(Session session, ServerPlayerEntity knownCaster) {
		ServerPlayerEntity caster = knownCaster != null ? knownCaster
				: session.memoryWorld.getServer().getPlayerManager().getPlayer(session.caster);
		if (caster != null && !caster.isDead()) {
			ServerWorld overworld = session.memoryWorld.getServer().getOverworld();
			BlockPos spawn = overworld.getSpawnPos();
			caster.teleport(overworld, spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5,
					caster.getYaw(), caster.getPitch());
		}
		if (caster != null) {
			purgeSessionItems(session, caster);
			// 施术者塞进记忆容器、本来要原样还他的真实物品，掉线也要归还。
			grantPending(session, caster);
		}
		CausalLedger.purgeMemoryCopies(caster);
		discardDrops(session);
		discardEchoes(session);
		if (session.shell != null) {
			session.shell.clear();
		}
		MemoryDimension.release(session.handle);
		session.handle = null;
		SESSIONS.remove(session.caster);
	}

	private static void discardDrops(Session session) {
		for (UUID id : session.drops) {
			Entity entity = session.memoryWorld.getEntity(id);
			if (entity != null) {
				entity.discard();
			}
		}
		session.drops.clear();
	}

	private static ItemStack parse(String snbt) {
		try {
			return ItemStack.fromNbt(StringNbtReader.parse(snbt));
		} catch (Exception ignored) {
			return ItemStack.EMPTY;
		}
	}
}
