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
import net.minecraft.block.BarrelBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.enums.ChestType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.inventory.DoubleInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkStatus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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

	/** v19：只在 -Deon.perf=true 时输出采样，默认零日志开销。 */
	private static final boolean PERF = Boolean.getBoolean("eon.perf");

		/** 一次入侵最长 120 秒（范围大了，给够时间走）。 */
	private static final int DURATION_TICKS = 20 * 120;

	/** 一次最多生成多少个玩家影子，防止一段里 32 个人把客户端压垮。 */
	private static final int MAX_ECHOES = 24;

	/** 一次最多生成多少个生物/鬼影子。 */
	private static final int MAX_MOB_ECHOES = 16;

	/** 本体被杀的反噬：最大生命的 20%。 */
	private static final float BACKLASH = 0.2f;

	/** 退出清理：记忆世界内副本实体的兜底扫描半径（格，与回放水平半径 128 同源）。 */
	private static final double MEMORY_TRACE_RADIUS = 128.0D;

	/** 退出清理：回现实后施术者 returnPos 脚边副本掉落物的扫描半径（格）。 */
	private static final double RETURN_TRACE_RADIUS = 8.0D;

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	/**
	 * 两次入侵之间的冷却（tick）。90 秒。
	 *
	 * <p>没有冷却时「秒进秒出」既是 PvP 里的支配策略，也在反复构造/销毁临时维度
	 * （见 MemoryDimension），是稳定性问题的一半来源。冷却在会话收尾时开始计。
	 */
	private static final long COOLDOWN_TICKS = 20L * 90L;

	/** caster uuid → 冷却结束的服务器 tick。 */
	private static final Map<UUID, Long> COOLDOWN_UNTIL = new HashMap<>();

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
		/**
		 * v12：所有地面记忆复制品（含合成成品）：causalId → 实体 UUID。
		 * 每 5 tick 按 countAt(elapsed) 校正数量，现实里已被消耗掉的副本要跟着消失。
		 */
		final Map<String, UUID> itemCopies = new HashMap<>();
		/**
		 * v16 (1.20.4)：已经呈现过（成功铺出复制品）的批次 causalId。
		 * 捡早了的增长重铺只认这些批次：没到呈现时间/从未铺出的不提前补，
		 * 已拿满（liveCount<=0）的不重铺。
		 */
		final Set<String> spawnedItems = new HashSet<>();
		/**
		 * v12：合成成品呈现 bundle：代表 causalId → 同一次合成爆发的全部成员 causalId。
		 * 一次 shift-click 连做 9 次「原木→木板」在现实里是一叠 36 个木板，
		 * 旧实现铺成 9 叠 4 个全叠在同一格，就是用户说的「记忆里爆一大堆物品」。
		 */
		final Map<String, List<String>> bundles = new HashMap<>();
		/** v12：已回放到记忆世界的方块变更（相对段原点坐标 → 状态），区块重建时按此补铺。 */
		final Map<BlockPos, BlockState> blockOverlay = new HashMap<>();
		/** v12：blockChanges 已回放到的下标。 */
		int blockCursor;
		/**
		 * v15 (1.20.3)：进记忆时为还原「记录期间才放下的容器」而提前应用的 blockChanges 下标。
		 * tickBlockChanges 到点跳过这些下标，避免施术者提前拆箱后又被回放重新放回来。
		 */
		final Set<Integer> preappliedBlocks = new HashSet<>();
		final List<UUID> echoes = new ArrayList<>();
		final List<MobEcho> mobEchoes = new ArrayList<>();
		final List<MemorySegment.StoredObject> objects = new ArrayList<>();
		/** v18 (1.20.14)：causalId → 对象索引，避免每 tick/每次拾取线性扫 objects。 */
		final Map<String, MemorySegment.StoredObject> objectIndex = new HashMap<>();
		final List<ScheduledObject> pendingObjects = new ArrayList<>();
		final List<ScheduledContainer> pendingContainers = new ArrayList<>();
		/** v18：下一次有待生成对象到期的 tick；没有待生成对象时为 Integer.MAX_VALUE。 */
		int nextSpawnAt;
		/** 我们摆出来的记忆容器：方块坐标 → 它装着的那批记忆物件。 */
		final Map<BlockPos, MemoryContainerView> memoryContainers = new HashMap<>();
		/** v18：memoryContainers 的去重视图缓存；容器增删时置 dirty。 */
		final List<MemoryContainerView> containerViews = new ArrayList<>();
		boolean containerViewsDirty = true;
		/** 施术者真正从记忆里拿走的批次：causalId → 数量。 */
		final Map<String, Integer> takeOrders = new LinkedHashMap<>();
		/** 施术者在记忆里拆箱销毁的批次：causalId → 数量。 */
		final Map<String, Integer> destroyOrders = new LinkedHashMap<>();
		/** 本次会话已经按订单拿走的数量：结算时先落一份，供 destroy 封顶时扣减。 */
		final Map<String, Integer> takenCounts = new HashMap<>();
		/** 已经通过右键影子夺走的鬼槽，避免同一槽重复下单。 */
		final Set<String> ghostClaimed = new HashSet<>();
		/** 退出时补发的鬼槽驾驭物/被塞进容器又取不出的东西。 */
		final List<ItemStack> pendingGrants = new ArrayList<>();
		/** N2：本会话在 ContainerBook 占用集合里的会话 id（用施术者 UUID 字符串，同会话唯一）。 */
		String sessionId;
		/** F13：上一 tick 打开着的记忆容器视图，用于检测关屏并做 handler/世界/坐标三校验。 */
		MemoryContainerView openView;
		/** N2：槽位占用冲突提示节流：physicalKey → 上次提示时的 elapsedTicks。 */
		final Map<String, Integer> busyWarnAt = new HashMap<>();
	}

	/** 一件按时间出现的普通物品。 */
	private static final class ScheduledObject {
		MemorySegment.StoredObject object;
		int at;
		/** v12：同一次合成爆发的成员（含 object 自己）；单件时为 null。 */
		List<MemorySegment.StoredObject> members;

		ScheduledObject(MemorySegment.StoredObject object, int at) {
			this.object = object;
			this.at = at;
		}

		ScheduledObject(MemorySegment.StoredObject object, int at,
				List<MemorySegment.StoredObject> members) {
			this.object = object;
			this.at = at;
			this.members = members;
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
		/** 主锚点：双箱时为坐标较小的那一半，单箱为该箱坐标。 */
		BlockPos pos;
		/** 本视图覆盖的全部物理坐标（双箱=左右两半，单箱=自身）；拆箱/关屏时按此注销。 */
		final List<BlockPos> positions = new ArrayList<>();
		/** 操作库存：双箱为 54 槽 DoubleInventory，单箱为方块实体自身的 27 槽。 */
		Inventory inventory;
		/** 双箱时的两个半箱库存，用于关屏时匹配 vanilla 打开的 DoubleInventory。 */
		Inventory firstHalf;
		Inventory secondHalf;
		/** 是否为 54 槽合并记录（新链 sourceSlot 0..53）；false=旧版每半箱一条/单箱。 */
		boolean combined;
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
		/** F14/N6：这段影子轨迹最后一帧的段内 tick；播完即冻结在末帧，不再循环重播。 */
		int endTick;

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
		// 会话 WAL：崩服后靠它把「隐身 + 孤儿壳 + 丢位置」恢复回来。
		MemorySessionJournal.init();
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.player != null) {
				MemorySessionJournal.recover(handler.player, server);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player == null) {
				return;
			}
			UUID uuid = handler.player.getUuid();
			Session session = SESSIONS.get(uuid);
			// F13：断线先清 ContainerBook 的 OPEN_CONTAINERS 并拿回绑定 sessionId，
			// 再走 discard（内部 grant→purgeAllMemoryTraces，含⑤释放占用）；try/finally 兜底。
			String boundSession = ContainerBook.clearOpenContainer(uuid);
			try {
				if (session != null) {
					// discard 内会统一走 purgeAllMemoryTraces（含 releaseSession）与场景销毁。
					discard(session, handler.player);
				} else if (!boundSession.isEmpty()) {
					// 会话表已不在（例如已 finish），但 OPEN_CONTAINERS 还绑着占用，照样释放。
					ContainerBook.releaseSession(boundSession);
				}
			} finally {
				// 兜底：discard 若在统一清理前异常，这里再走一次 purgeAllMemoryTraces，
				// 覆盖背包/末影箱/光标、记忆世界副本实体、记忆容器、回现实脚边与占用释放；
				// session 已不在（finish 已收尾）时 helper 仍会补一次施术者背包副本清除。
				try {
					purgeAllMemoryTraces(session, handler.player);
				} catch (Throwable ignored) {
					// 断线清理路径不能再向外抛异常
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

	/** 调试命令入口：跳过「存在异类 + 鬼母」门禁。 */
	public static String enterDebug(ServerPlayerEntity caster, int index) {
		return caster == null ? "§c只能由玩家执行"
				: enterInternal(caster, caster.getUuid(), index, true);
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
		return enterInternal(caster, targetUuid, index, false);
	}

	/** 调试命令入口：跳过「存在异类 + 鬼母」门禁。 */
	public static String enterDebug(ServerPlayerEntity caster, UUID targetUuid, int index) {
		return enterInternal(caster, targetUuid, index, true);
	}

	private static String enterInternal(ServerPlayerEntity caster, UUID targetUuid, int index,
			boolean bypassGate) {
		if (caster == null) {
			return "§c只能由玩家执行";
		}
		if (!bypassGate && !MemoryRecorder.isEnabled(caster)) {
			return MemoryAccess.denialMessage(caster);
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
		// 冷却：上一次入侵收尾后才开始计，防止秒进秒出反复造/销临时维度。
		Long until = COOLDOWN_UNTIL.get(caster.getUuid());
		if (until != null) {
			long left = until - server.getTicks();
			if (left > 0) {
				return "§c记忆还没沉淀，还要等 " + ((left + 19) / 20) + " 秒";
			}
			COOLDOWN_UNTIL.remove(caster.getUuid());
		}
		// 上一次入侵的日志还没收尾（正常进程内不该出现）：先按恢复剧本处理，别叠第二条会话。
		if (MemorySessionJournal.isPrepared(caster.getUuid())) {
			MemorySessionJournal.recover(caster, server);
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
		// 进入过程任一步失败都要回滚：已建临时维度释放、已施加的传送/隐身/缓降/本体壳/
		// 容器绑定/会话表全部撤销，保证玩家回到“没进过记忆世界”的状态（SESSIONS.put 前后异常都覆盖）。
		Session session = null;
		boolean teleportedIn = false;
		boolean invisibilityApplied = false;
		boolean slowFallingApplied = false;
		boolean containerBound = false;
		ServerWorld originalWorld = caster.getServerWorld();
		boolean wasInvisibleBefore = caster.isInvisible();
		try {
		session = new Session();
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
		// N2：一个施术者同时只有一个活跃会话，用其 UUID 字符串作为占用集合的 sessionId。
		session.sessionId = caster.getUuid().toString();
		// WAL：先把「要进去了」这件事 fsync 落盘，再传送/隐身/生壳。
		// 崩在这之后的任何一步，重启都能按这条记录删壳、恢复隐身、送回原位。
		MemorySessionJournal.begin(caster, targetUuid, session.returnDim,
				session.returnPos.x, session.returnPos.y, session.returnPos.z,
				session.yaw, session.pitch, session.wasInvisible);
		// 新格式的记录已经把身上的鬼和普通背包写进 segment；v1-v4 没有完整背包，进谁就补谁的当前持有物。
		if (segment.version < 5) {
			collectHeldObjects(session, server, targetUuid);
		}
		Set<String> seenIds = new HashSet<>();
		for (MemorySegment.StoredObject existing : session.objects) {
			seenIds.add(existing.causalId);
		}
		for (MemorySegment.StoredObject object : segment.objects) {
			if (session.objects.size() >= MemoryRecorder.MAX_OBJECTS_PER_SEGMENT) {
				break;
			}
			// F04：快照外/建模失败对象不进会话。先按录制半径补一次越界标记（幂等、WARN 去重），
			// 已经 missing（如原容器缺失）的直接跳过：不进 pendingObjects/pendingContainers、不铺块、不显示。
			if (!object.missing) {
				MemoryVolume.markMissingIfOutOfRange(object);
			}
			if (object.missing) {
				continue;
			}
			// 反馈3：可见性不能只按 owns（owners 集合）过滤。地面/合成等来源里，
			// 别人丢出的东西可能在这段记忆里被目标亲手捡走（pickedBy=目标，四参
			// recordPickup 会顺带 addOwner；旧段/时序缺口下 owner 可能还没补上），
			// 也可能本就是目标丢出的鬼物（ghostOrigin=目标，仅溯源用）。
			// 归属应跟着拾取事件走：不能因为丢出者不在本段参与者里、或 owner 尚未补齐，
			// 就把这件东西整件从记忆里滤掉——否则“目标捡到别人丢的物并拿去合成”的
			// 整条链在进记忆时就看不见。container 是场景本身的一部分：开段时扫到的箱子，
			// 不管目标有没有开过，里面记录时的东西都应能看到，否则“提前去箱子里拿”永远是空箱，
			// 故容器仍无条件放行；inventory 快照在下方另行过滤，missing 在上方已跳过。
			boolean containerSource = "container".equals(object.source);
			boolean ownedByTarget = object.owns(targetUuid);
			boolean pickedByTarget = targetUuid.toString().equals(object.pickedBy);
			boolean ghostOriginTarget = targetUuid.toString().equals(object.ghostOrigin);
			// v12：已归并进别的地面实体的批次不再单独参与可见性——它的货、归属、数量
			// 全部由合并目标承载。旧写法让「A 丢的 4 只、B 捡走」里被合并的 3 只
			// 因为 owners 只有 A 而整件被滤掉，用户看到的就是「丢四个只出一个」。
			if (object.mergedAway) {
				continue;
			}
			if (!containerSource && !ownedByTarget && !pickedByTarget && !ghostOriginTarget) {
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
			if (seenIds.add(object.causalId)) {
				session.objects.add(object);
			}
		}
		// 同一件东西可能先掉在地上、后被捡进背包，旧记录会同时留下
		// ground 和 inventory 两份；v5 及更早的段没有时间戳，直接按
		// 内容 + 归属做一次去重，避免进记忆后地上出现两份。
		List<MemorySegment.StoredObject> deduped = dedupeObjects(session.objects);
		session.objects.clear();
		session.objects.addAll(deduped);
		rebuildObjectIndex(session);

		ServerWorld back = caster.getServerWorld();
		// 本体壳统一走 spawnMemoryBody：记忆体标记、血量兜底、跳过主/副手驾驭物都在里面；
		// 非玩家来源打死壳后的原位重建也复用同一套，保证同位置 / 同标记 / 同血量。
		spawnMemoryBody(session, caster, back,
				caster.getX(), caster.getY(), caster.getZ(), caster.getYaw());
		// 壳生成后立刻补 bodyId：仍早于传送，崩在传送前后都能按 id 把壳删掉。
		if (session.bodyId != null) {
			MemorySessionJournal.setBody(caster.getUuid(), session.bodyId);
		}

		MemoryShell shell = new MemoryShell(memoryWorld, segment, 0, 0);
		// v20：整片出生区在传送前铺完，避免进入记忆后逐区块重建造成 FPS 尖峰。
		shell.buildArea();
		session.shell = shell;
		scheduleObjects(session);
		spawnDueObjects(session, caster);
		spawnEchoes(session, memoryWorld, shell);
		Vec3d spawn = shell.spawn();
		caster.teleport(memoryWorld, spawn.x, spawn.y, spawn.z, caster.getYaw(), caster.getPitch());
		teleportedIn = true;
		caster.setInvisible(true);
		invisibilityApplied = true;
		caster.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(
				net.minecraft.entity.effect.StatusEffects.SLOW_FALLING, 100, 0, false, false, false));
		slowFallingApplied = true;
		SESSIONS.put(caster.getUuid(), session);
		// F13/N2：把可能残留的 OPEN_CONTAINERS 条目绑定到本会话，断线时 clearOpenContainer 能拿回 sessionId。
		ContainerBook.bindOpenSession(caster.getUuid(), session.sessionId);
		containerBound = true;
		caster.sendMessage(Text.literal("§d你走进了 " + target.getName().getString()
				+ " 的第 " + index + " 段记忆 §7（本体留在原地）"), false);
		return null;
		} catch (Throwable enterEx) {
			// 进入失败回滚：每一步独立 try/catch，任一环节异常不阻断后续回滚。
			ExistenceOrNothingness.LOGGER.warn("[记忆] 进入记忆世界失败，开始回滚 caster={} target={} segment={}",
					caster.getUuid(), targetUuid, index, enterEx);
			// 1) 若已传送进记忆世界，先送回原维度原位置（同时让本体壳所在区块加载，便于下一步清壳）。
			if (teleportedIn && session != null && session.returnDim != null && session.returnPos != null) {
				try {
					ServerWorld backWorld = server.getWorld(session.returnDim);
					if (backWorld != null) {
						caster.teleport(backWorld, session.returnPos.x, session.returnPos.y, session.returnPos.z,
								session.yaw, session.pitch);
					}
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] 回滚传送失败 caster={}", caster.getUuid(), t);
				}
			}
			// 2) 恢复进入前的隐身状态；移除本次新加的缓降。
			if (invisibilityApplied) {
				try {
					caster.setInvisible(wasInvisibleBefore);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] 回滚隐身失败 caster={}", caster.getUuid(), t);
				}
			}
			if (slowFallingApplied) {
				try {
					caster.removeStatusEffect(net.minecraft.entity.effect.StatusEffects.SLOW_FALLING);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] 回滚缓降失败 caster={}", caster.getUuid(), t);
				}
			}
			// 3) 清掉已生成的现实本体壳（内部含区块未加载兜底，幂等）。
			if (session != null) {
				try {
					discardMemoryBody(session, originalWorld);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] 回滚本体壳失败 caster={}", caster.getUuid(), t);
				}
			}
			// 4) 解除容器会话绑定并摘除会话表，保证玩家不留在无会话状态。
			if (containerBound && session != null) {
				try {
					ContainerBook.releaseSession(session.sessionId);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] 回滚容器绑定失败 caster={}", caster.getUuid(), t);
				}
			}
			try {
				SESSIONS.remove(caster.getUuid());
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 回滚摘除会话失败 caster={}", caster.getUuid(), t);
			}
			// 5) 释放已建临时维度（只调一次；session 尚未建好时直接释放局部 handle）。
			if (session != null) {
				releaseDimensionOnce(session);
			} else {
				try {
					MemoryDimension.release(handle);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] 回滚释放临时维度失败", t);
				}
			}
			// 6) 回滚完成：抹掉 WAL，避免下次上线把一次失败的进入当成崩溃来恢复。
			try {
				MemorySessionJournal.done(caster.getUuid());
			} catch (Throwable ignored) {
				// 日志抹除失败不影响回滚结果
			}
			return "§c进入记忆失败，已回滚到进入前状态：" + enterEx.getMessage();
		}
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
		// 只作用于本会话登记过的记忆箱坐标；场景里复制出来但没登记的箱子拆不动（事件层已拦）。
		MemoryContainerView view = session.memoryContainers.remove(pos);
		if (view == null) {
			// 双箱两半都登记了同一 view，理论上 remove(pos) 必中；这里兜底按坐标反查。
			for (MemoryContainerView candidate : new ArrayList<>(session.memoryContainers.values())) {
				if (candidate.positions.contains(pos)) {
					view = candidate;
					break;
				}
			}
			if (view == null) {
				return;
			}
		}
		// 双箱视图在左右两半坐标上都登记了，拆一只等于整组销毁，把另一半的登记也摘掉。
		for (BlockPos registered : view.positions) {
			session.memoryContainers.remove(registered);
		}
		invalidateContainerViews(session);
		Inventory inventory = view.inventory;
		if (inventory == null && blockEntity instanceof Inventory beInventory) {
			inventory = beInventory;
		}
		if (inventory != null) {
			// 先按视图里每个批次还剩多少下单；不能按种类汇总，
			// 否则两个同种类堆会互相顶替，拆箱销毁错目标。
			// N2：拆箱是整箱物理销毁，先做一遍纯预检——任一物理槽被其他会话占用就整箱中止：
			// 不占槽、不下单、不清空、不置 AIR，避免半箱销毁或错扣目标现实。
			List<ViewSlot> toDestroy = new ArrayList<>();
			for (ViewSlot slot : view.slots.values()) {
				int desired = Math.max(0, slot.object.countAt(session.elapsedTicks) - slot.taken);
				if (desired <= 0) {
					continue;
				}
				BlockPos phys = physicalSlotPos(view, slot.slot);
				int physSlot = physicalSlotIndex(view, slot.slot);
				if (isSlotBusyByOther(session, phys, physSlot)) {
					warnSlotBusy(session, player, phys, physSlot);
					return;
				}
				toDestroy.add(slot);
			}
			for (ViewSlot slot : toDestroy) {
				int desired = Math.max(0, slot.object.countAt(session.elapsedTicks) - slot.taken);
				BlockPos phys = physicalSlotPos(view, slot.slot);
				int physSlot = physicalSlotIndex(view, slot.slot);
				// 预检通过后正式占用（同会话重入返回 true），再记销毁单。
				tryOccupySlot(session, phys, physSlot);
				addDestroyOrder(session, slot.object.causalId, desired);
			}
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack actual = inventory.getStack(i);
				if (!actual.isEmpty() && !CausalLedger.isMemoryCopy(actual)) {
					// 施术者自己塞进来的真实物品，拆箱时原样还他，不能跟着销毁。
					session.pendingGrants.add(actual.copy());
				}
				inventory.setStack(i, ItemStack.EMPTY);
			}
			inventory.markDirty();
		}
		if (world instanceof ServerWorld serverWorld) {
			// 双箱两半都登记在 view.positions：取消原版破坏后必须把两半都置 AIR，
			// 否则另一半会残留成空箱；单箱时 positions 只有自身。
			for (BlockPos registered : view.positions) {
				serverWorld.setBlockState(registered, Blocks.AIR.getDefaultState(),
						net.minecraft.block.Block.NOTIFY_ALL);
			}
			try {
				serverWorld.syncWorldEvent(null, 2001, pos,
						net.minecraft.block.Block.getRawIdFromState(state));
			} catch (RuntimeException ignored) {
				// 只是破碎音效/粒子，失败不影响销毁
			}
		}
	}

	/** 记忆世界维度 id，占用 key 一律用它，不硬编码维度名。 */
	private static String memoryDimension(Session session) {
		return session.memoryWorld.getRegistryKey().getValue().toString();
	}

	/** 视图内操作槽位 → 物理方块坐标：双箱 slot&lt;27 在前半（坐标较小半箱），否则后半；单箱即锚点。 */
	private static BlockPos physicalSlotPos(MemoryContainerView view, int slot) {
		if (view.combined && view.positions.size() >= 2) {
			return slot < 27 ? view.positions.get(0) : view.positions.get(1);
		}
		return view.pos;
	}

	/** 视图内操作槽位 → 该物理半箱 BE 内的局部槽号（双箱第二半要减 27），保证占用 key 是真物理槽位。 */
	private static int physicalSlotIndex(MemoryContainerView view, int slot) {
		if (view.combined && view.positions.size() >= 2 && slot >= 27) {
			return slot - 27;
		}
		return slot;
	}

	/** N2：占用一个记忆容器物理槽位；key 一律由 {@link ContainerBook#physicalKey} 生成，不自行拼串。 */
	private static boolean tryOccupySlot(Session session, BlockPos pos, int physicalSlot) {
		if (session == null || session.sessionId == null || pos == null) {
			return true;
		}
		return ContainerBook.tryOccupySlot(session.sessionId, memoryDimension(session),
				pos.getX(), pos.getY(), pos.getZ(), physicalSlot);
	}

	/** N2：纯预检该物理槽是否正被其他会话占用（不写入占用集合），拆箱整箱中止前用。 */
	private static boolean isSlotBusyByOther(Session session, BlockPos pos, int physicalSlot) {
		if (session == null || session.sessionId == null || pos == null) {
			return false;
		}
		return ContainerBook.isSlotOccupiedByOther(session.sessionId, memoryDimension(session),
				pos.getX(), pos.getY(), pos.getZ(), physicalSlot);
	}

	/** N2：占用冲突提示按 physicalKey 节流（40 tick=2 秒一次），避免每 tick 刷屏。 */
	private static void warnSlotBusy(Session session, ServerPlayerEntity player, BlockPos pos, int physicalSlot) {
		if (session == null || player == null || pos == null) {
			return;
		}
		String key = ContainerBook.physicalKey(memoryDimension(session),
				pos.getX(), pos.getY(), pos.getZ(), physicalSlot);
		Integer last = session.busyWarnAt.get(key);
		if (last == null || session.elapsedTicks - last >= 40) {
			session.busyWarnAt.put(key, session.elapsedTicks);
			MemoryUi.slotOccupied(player);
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
		// N-3：拆箱数量也要先扣掉本会话已按订单拿走的部分，避免同一件东西被“拿走+销毁”双记。
		int cap = object == null ? amount
				: Math.max(0, recordedCount(object) - session.takeOrders.getOrDefault(causalId, 0));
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
			long perfStart = PERF ? System.nanoTime() : 0L;
			ServerPlayerEntity caster = server.getPlayerManager().getPlayer(session.caster);
			if (caster == null || caster.isDead()) {
				discard(session);
				continue;
			}
			ServerWorld back = server.getWorld(session.returnDim);
			if (back != null && session.bodyId != null) {
				Entity body = back.getEntity(session.bodyId);
				if (body instanceof EchoEntity echo && isMemoryBodyDead(echo)) {
					if (echo.wasKilledByPlayer()) {
						// 真实玩家（含玩家弹射物）击杀本体壳：保留原惩罚——20% 反噬 + 弹回现实。
						caster.damage(caster.getDamageSources().magic(), caster.getMaxHealth() * BACKLASH);
						caster.sendMessage(Text.literal("§c本体被杀，记忆把你吐了出来"), false);
						finish(session, caster, false);
						continue;
					}
					// 鬼域 AOE / 招鬼 / 化相 / 自己技能误伤 / 环境 / setHealth 抹除等非玩家来源：
					// 不弹人、不反噬，原位重凝新壳，保证不出现尸体、会话继续。
					rebuildMemoryBody(session, caster, back, echo);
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
			List<MemoryContainerView> containerViews = uniqueContainerViews(session);
			MemoryContainerView openContainer = findOpenContainerView(session, caster, containerViews);
			tickMemoryContainers(session, caster, containerViews, openContainer, false);
			// F13：每 tick 轮询 currentScreenHandler 切换，关屏时做三要素校验并释放占用。
			tickContainerScreen(session, caster, openContainer);
			tickGroundRemovals(session);
			respawnGrownItems(session, caster);
			tickBlockChanges(session);
			tickMobEchoes(session);
			if (--session.ticksLeft <= 0) {
				caster.sendMessage(Text.literal("§7记忆到头了"), false);
				// N6：120s 到期强制结算并弹出：先关掉可能开着的容器界面，避免带着 GUI 被传送。
				try {
					caster.closeHandledScreen();
				} catch (Throwable ignored) {
					// 界面已关闭时忽略
				}
				finish(session, caster, true);
			}
			if (PERF && session.elapsedTicks % 100 == 0) {
				double ms = (System.nanoTime() - perfStart) / 1_000_000.0;
				ExistenceOrNothingness.LOGGER.info(
						"[EON-PERF] server tick={}ms objects={} containers={} views={} open={} pendingObj={} pendingBox={} drops={}",
						String.format("%.2f", ms), session.objects.size(), session.memoryContainers.size(),
						containerViews.size(), openContainer != null,
						session.pendingObjects.size(), session.pendingContainers.size(), session.drops.size());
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

	/** v18：objects 去重完成后建一次 causalId 索引；之后 findObject 走 O(1)。 */
	private static void rebuildObjectIndex(Session session) {
		if (session == null) {
			return;
		}
		session.objectIndex.clear();
		for (MemorySegment.StoredObject object : session.objects) {
			if (object != null && object.causalId != null && !object.causalId.isEmpty()) {
				session.objectIndex.put(object.causalId, object);
			}
		}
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
		if ("container".equals(object.source) || "carried".equals(object.source)) {
			// 同一口箱子里的两叠面包不能因为长得一样就并成一件；
			// 每个槽位都是独立批次，按 causalId 保留。
			// v12：carried 续链批次同理——它承载因果链，绝不能被当成重复项删掉。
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

	/**
	 * v12：合成成品呈现分组键。同一 tick + 同一物品 NBT + 同一批归属 = 现实里的一叠。
	 * 不同玩家同一 tick 各做各的，不能并成一叠，否则拿取订单会记到别人头上。
	 */
	private static String bundleKey(MemorySegment.StoredObject object, int at) {
		List<String> owners = new ArrayList<>(object.owners);
		owners.sort(String::compareTo);
		return at + "|" + object.itemSnbt + "|" + String.join(",", owners);
	}

	private static void scheduleObjects(Session session) {
		Map<String, List<MemorySegment.StoredObject>> containers = new LinkedHashMap<>();
		Map<String, ScheduledObject> craftBundles = new LinkedHashMap<>();
		session.nextSpawnAt = 0;
		int order = 0;
		for (MemorySegment.StoredObject object : session.objects) {
			// F04：missing 对象不进 pendingObjects/pendingContainers，不铺块、不显示、不补位。
			if (object.missing) {
				continue;
			}
			// 站点原料批次只用于账本/回扣，不在记忆场景铺成地面掉落物或容器。
			if ("station".equals(object.source)) {
				continue;
			}
			// v12：随身续链批次代表「目标背包里那 N 件」，只参与备料/挂链/结算，不铺地。
			if ("carried".equals(object.source)) {
				continue;
			}
			// v12：已被原版合并掉的批次，货已由合并目标承载，不再单独铺一份。
			if (object.mergedAway) {
				continue;
			}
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
			} else if ("craft".equals(object.source)) {
				// v12：同一 tick、同一种类、同一批归属的合成单据合为一叠呈现。
				// 一次 shift-click 连做 9 次「原木→木板」现实里是一叠 36 个，
				// 逐单据铺会变成 9 叠 4 个全叠在同一格（用户实测的「爆一大堆」）。
				String key = bundleKey(object, at);
				ScheduledObject bundle = craftBundles.get(key);
				if (bundle == null) {
					List<MemorySegment.StoredObject> list = new ArrayList<>();
					list.add(object);
					craftBundles.put(key, new ScheduledObject(object, at, list));
				} else {
					bundle.members.add(object);
				}
			} else {
				session.pendingObjects.add(new ScheduledObject(object, at));
			}
		}
		for (ScheduledObject bundle : craftBundles.values()) {
			if (bundle.members.size() <= 1) {
				session.pendingObjects.add(new ScheduledObject(bundle.object, bundle.at));
				continue;
			}
			List<String> ids = new ArrayList<>(bundle.members.size());
			for (MemorySegment.StoredObject member : bundle.members) {
				ids.add(member.causalId);
			}
			session.bundles.put(bundle.object.causalId, ids);
			session.pendingObjects.add(bundle);
		}
		for (Map.Entry<String, List<MemorySegment.StoredObject>> entry : containers.entrySet()) {
			// 容器是场景的一部分：进记忆就该在原地，不能等回放到第 60 秒
			// 才凭空出现一个桶。里面的东西也一次性摆好；地面掉落物才按时间出现。
			session.pendingContainers.add(new ScheduledContainer(entry.getKey(), entry.getValue(), 0));
		}
	}
	/** 每 tick 只放已经到时间的东西，不再一进门就把整段倒出来。 */
	private static void spawnDueObjects(Session session, ServerPlayerEntity caster) {
		if (session.shell == null) {
			return;
		}
		// v18：没到下一个到期 tick 就整段跳过，避免每 tick 线性扫全部待生成对象。
		if (session.elapsedTicks < session.nextSpawnAt) {
			return;
		}
		int nextAt = Integer.MAX_VALUE;
		Iterator<ScheduledObject> objects = session.pendingObjects.iterator();
		while (objects.hasNext()) {
			ScheduledObject scheduled = objects.next();
			if (scheduled.at > session.elapsedTicks) {
				nextAt = Math.min(nextAt, scheduled.at);
				continue;
			}
			spawnMemoryItem(session, caster, session.shell, scheduled.object, scheduled.members);
			objects.remove();
		}
		Iterator<ScheduledContainer> containers = session.pendingContainers.iterator();
		while (containers.hasNext()) {
			ScheduledContainer scheduled = containers.next();
			if (scheduled.at > session.elapsedTicks) {
				nextAt = Math.min(nextAt, scheduled.at);
				continue;
			}
			// F04：整组都 missing（原箱缺失/越界）时直接丢弃，不派发、不补位、不造箱。
			boolean anyLive = false;
			for (MemorySegment.StoredObject object : scheduled.objects) {
				if (object != null && !object.missing) {
					anyLive = true;
					break;
				}
			}
			if (anyLive) {
				spawnMemoryContainers(session, caster, session.shell, scheduled.objects);
			}
			containers.remove();
		}
		session.nextSpawnAt = nextAt;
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
		// v12：一叠呈现的合成成品背后可能是多张单据，按单据顺序把拿取量分摊下去，
		// 每张单据各自封顶，退出时逐单追溯，账目仍然一单一清。
		List<String> bundle = session.bundles.get(causalId);
		if (bundle != null && bundle.size() > 1) {
			int left = amount;
			int accepted = 0;
			for (String memberId : bundle) {
				if (left <= 0) {
					break;
				}
				MemorySegment.StoredObject member = findObject(session, memberId);
				if (member == null) {
					continue;
				}
				int cap = recordedCount(member);
				int already = session.takeOrders.getOrDefault(memberId, 0);
				int take = Math.min(left, Math.max(0, cap - already));
				if (take <= 0) {
					continue;
				}
				session.takeOrders.merge(memberId, take, Integer::sum);
				left -= take;
				accepted += take;
			}
			if (left > 0) {
				ItemStack template = memoryStack(object);
				if (!template.isEmpty()) {
					removeKindFromPlayer(player, itemKind(template), left);
				}
			}
			TraceLog.log("bundle picked head=%s members=%d requested=%d accepted=%d",
					causalId, bundle.size(), amount, accepted);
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

	/**
	 * 记忆世界地面复制品的拾取事件：由 {@code he.mixin.PickupMixin} 在
	 * {@code ServerPlayerEntity.sendPickup} HEAD 接入，是<b>唯一</b>的拿取上报入口。
	 *
	 * <p><b>为什么不覆写 {@link MemoryItemEntity#onPlayerCollision}</b>（1.19.68 根因）：
	 * 原版 1.20.1 {@code ItemEntity.onPlayerCollision} 的字节码顺序是
	 * <pre>
	 *   insertStack(this.getStack()) 成功
	 *   sendPickup(this, 插入前数量)
	 *   if (stack.isEmpty()) { discard(); stack.setCount(插入前数量); }   // javap 偏移 80-87
	 * </pre>
	 * 整叠拾取时原版把实体栈数量<b>恢复成拾取前</b>，所以在 {@code super} 返回后再算
	 * {@code before - after} 恒为 0（旧实现即如此）：整叠捡走永远没有拿取订单，
	 * 退出时这些复制品只会被 {@link #purgeAllMemoryTraces} 清掉，玩家看到的就是
	 * 「从地上捡的东西没有被判定到、带不出来」。只有背包塞不下、只捡走一部分时
	 * 才碰巧算得出数量。
	 *
	 * <p>sendPickup HEAD 的时刻：{@code insertStack} 已经改写过实体栈，原版的
	 * {@code setCount} 恢复还没发生，因此「传入数量 - 实体剩余」就是本次真正进背包的件数；
	 * 该口径与 {@link MemoryRecorder#onPickup} 完全一致，不依赖任何背包差值的猜测。
	 *
	 * @param requested {@code sendPickup} 传入的插入前数量
	 */
	public static void onMemoryItemPickup(ServerPlayerEntity player, ItemEntity entity, int requested) {
		if (player == null || entity == null || requested <= 0) {
			return;
		}
		if (!(entity instanceof MemoryItemEntity memoryItem)) {
			return;
		}
		Session session = SESSIONS.get(player.getUuid());
		if (session == null || !player.getUuid().equals(session.caster)
				|| entity.getWorld() != session.memoryWorld) {
			return;
		}
		String causalId = memoryItem.getCausalId();
		if (causalId.isEmpty()) {
			return;
		}
		int remaining = entity.getStack().isEmpty() ? 0 : entity.getStack().getCount();
		int picked = remaining >= 0 && remaining < requested ? requested - remaining : requested;
		if (picked <= 0) {
			return;
		}
		onMemoryItemPicked(player, causalId, picked);
	}

	private static void spawnMemoryItem(Session session, ServerPlayerEntity caster,
			MemoryShell shell, MemorySegment.StoredObject object) {
		spawnMemoryItem(session, caster, shell, object, null);
	}

	private static void spawnMemoryItem(Session session, ServerPlayerEntity caster,
			MemoryShell shell, MemorySegment.StoredObject object,
			List<MemorySegment.StoredObject> members) {
		// F04：missing 对象不铺地面掉落物。
		if (object.missing) {
			return;
		}
		if ((members == null || members.size() <= 1)
				&& object.removedAt > 0 && session.elapsedTicks >= object.removedAt) {
			// 目标已经捡走了，记忆里不该再出现这件东西。
			// bundle 不看代表对象的 removedAt：组内可能只有部分单据被消耗，
			// 剩余件数由 liveCount 统一算，为 0 时自然不铺。
			return;
		}
		ItemStack stack = memoryStack(object);
		if (stack.isEmpty()) {
			return;
		}
		int at = liveCount(session, object, members);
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
		session.itemCopies.put(object.causalId, entity.getUuid());
		session.spawnedItems.add(object.causalId);
		if ("ground".equals(object.source)) {
			session.groundCopies.put(object.causalId, entity.getUuid());
		}
	}

	/**
	 * v12：这一叠此刻在记忆里应该有多少件 = 组内各批次 countAt(elapsed) 之和，
	 * 再减去施术者已经从各批次拿走的数量。单件时就是它自己的 countAt。
	 */
	private static int liveCount(Session session, MemorySegment.StoredObject object,
			List<MemorySegment.StoredObject> members) {
		if (members == null || members.size() <= 1) {
			int taken = session.takeOrders.getOrDefault(object.causalId, 0);
			return Math.max(0, object.countAt(session.elapsedTicks) - taken);
		}
		int total = 0;
		for (MemorySegment.StoredObject member : members) {
			if (member == null || member.missing) {
				continue;
			}
			int taken = session.takeOrders.getOrDefault(member.causalId, 0);
			total += Math.max(0, member.countAt(session.elapsedTicks) - taken);
		}
		return total;
	}

	private static void spawnMemoryContainers(Session session, ServerPlayerEntity caster,
			MemoryShell shell, List<MemorySegment.StoredObject> group) {
		if (group == null || group.isEmpty()) {
			return;
		}
		// F04/F12：missing 对象不铺、不补位；整组都 missing 直接返回。
		List<MemorySegment.StoredObject> live = new ArrayList<>();
		for (MemorySegment.StoredObject object : group) {
			if (object != null && !object.missing) {
				live.add(object);
			}
		}
		if (live.isEmpty()) {
			return;
		}
		group = live;
		ServerWorld world = session.memoryWorld;
		MemorySegment.StoredObject first = group.get(0);
		int baseX = (int) Math.floor(shell.originX() + first.x);
		int baseY = (int) Math.floor(shell.baseY() + first.y);
		int baseZ = (int) Math.floor(shell.originZ() + first.z);
		// 先把锚点区块及四邻区块的三维快照铺出来：双箱可能跨区块边界，另一半在相邻 chunk。
		shell.buildAt(baseX, baseZ);
		shell.buildAt(baseX + 1, baseZ);
		shell.buildAt(baseX - 1, baseZ);
		shell.buildAt(baseX, baseZ + 1);
		shell.buildAt(baseX, baseZ - 1);
		BlockPos anchor = new BlockPos(baseX, baseY, baseZ);
		// 54 槽合并记录（新链）：整组 >27 或出现 sourceSlot>=27；旧版每半箱一条（≤27、槽位 0..26）。
		boolean combined = group.size() > 27;
		for (MemorySegment.StoredObject object : group) {
			if (object.sourceSlot >= 27) {
				combined = true;
				break;
			}
		}
		// 兜底：对象槽位可能因旧数据/迁移不准，但方块变更里明确记了 LEFT/RIGHT 双箱。
		if (!combined && hasRecordedDoubleChest(session, anchor)) {
			combined = true;
		}
		// 严格原位：只认快照里已经还原的容器方块；允许上下一格的取整误差（旧数据 y 为浮点）。
		// 先按快照解析；快照没拍到双箱时再回放 blockChanges 的两半 LEFT/RIGHT。
		boolean preapplied = false;
		ReplayChest chest = resolveReplayChest(world, anchor, combined);
		if (chest == null) {
			chest = resolveReplayChest(world, anchor.up(), combined);
		}
		if (chest == null) {
			chest = resolveReplayChest(world, anchor.down(), combined);
		}
		// v15 (1.20.3)：箱子可能是记录期间才放下的——开段体积快照里没有它，
		// 但 blockChanges 记了放置（如 t=77 放箱）。进记忆瞬间 elapsed≈0 还没回放到那一 tick，
		// 旧逻辑在这里直接整批 markMissing(container-absent-in-snapshot)，
		// 用户看到的就是「存了东西的箱子在记忆里是空的/不存在」。
		// 现在把该坐标的容器放置变更提前应用再解析一次；仍失败才认 missing。
		if (chest == null && preapplyContainerPlacement(session, anchor, combined)) {
			preapplied = true;
			chest = resolveReplayChest(world, anchor, combined);
			if (chest == null) {
				chest = resolveReplayChest(world, anchor.up(), combined);
			}
			if (chest == null) {
				chest = resolveReplayChest(world, anchor.down(), combined);
			}
		}
		if (chest == null || (combined && !chest.doubleChest)) {
			// F12：原箱（或双箱配对半箱）在快照里缺失时，整批标记 missing 并跳过。
			// 不造箱、不找空位、不清方块、不在出生点补位、不按 27 把双箱拆单。
			TraceLog.log("container spawn missing segment=%s anchor=%d,%d,%d combined=%s preapplied=%s",
					session.segment.id, anchor.getX(), anchor.getY(), anchor.getZ(), combined, preapplied);
			String reason = combined ? "container-pair-absent-in-snapshot" : "container-absent-in-snapshot";
			for (MemorySegment.StoredObject object : group) {
				MemoryVolume.markMissing(object, reason);
			}
			return;
		}
		TraceLog.log("container spawn segment=%s anchor=%d,%d,%d combined=%s preapplied=%s double=%s first=%s second=%s",
				session.segment.id, anchor.getX(), anchor.getY(), anchor.getZ(), combined, preapplied,
				chest.doubleChest, chest.first, chest.second);
		createMemoryContainer(session, world, chest, group, combined);
	}

	/** 原位解析出的回放容器：双箱为 54 槽 DoubleInventory（较小半箱在前），单箱为自身 BE。 */
	private static final class ReplayChest {
		final Inventory inventory;
		final Inventory firstHalf;
		final Inventory secondHalf;
		final BlockPos first;
		final BlockPos second;
		final boolean doubleChest;

		ReplayChest(Inventory inventory, Inventory firstHalf, Inventory secondHalf,
				BlockPos first, BlockPos second, boolean doubleChest) {
			this.inventory = inventory;
			this.firstHalf = firstHalf;
			this.secondHalf = secondHalf;
			this.first = first;
			this.second = second;
			this.doubleChest = doubleChest;
		}
	}

	/**
	 * F12：严格原位解析回放容器，不造箱、不清块、不补位。
	 *
	 * <p>{@code mergeDouble=true}（新链 54 槽合并记录）时识别双箱并按「坐标较小半箱在前」
	 * 构造 {@link DoubleInventory}，与 A 组 ContainerBook.resolveContainerView 的合并口径完全一致；
	 * 配对半箱缺失返回 null，由上层 markMissing，不降级硬塞 27 槽。
	 * {@code mergeDouble=false}（旧版每半箱一条/单箱）时只返回锚点方块实体自身的 27 槽，
	 * 避免把较大半箱的 sourceSlot 0..26 错映射到合并视图的前半。
	 */
	private static ReplayChest resolveReplayChest(ServerWorld world, BlockPos anchor, boolean mergeDouble) {
		BlockEntity be = world.getBlockEntity(anchor);
		if (!(be instanceof Inventory own)) {
			return null;
		}
		if (!mergeDouble) {
			return new ReplayChest(own, own, null, anchor.toImmutable(), null, false);
		}
		BlockState state = world.getBlockState(anchor);
		if (state.getBlock() instanceof ChestBlock
				&& state.contains(ChestBlock.CHEST_TYPE)
				&& state.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
			try {
				// ChestBlock.getFacing 对 LEFT/RIGHT 返回指向配对半箱的方向（与 A 组同口径）。
				BlockPos otherPos = anchor.offset(ChestBlock.getFacing(state));
				BlockState otherState = world.getBlockState(otherPos);
				BlockEntity otherBe = world.getBlockEntity(otherPos);
				if (otherBe instanceof ChestBlockEntity
						&& otherBe instanceof Inventory other
						&& otherState.getBlock() instanceof ChestBlock
						&& otherState.contains(ChestBlock.CHEST_TYPE)
						&& otherState.get(ChestBlock.CHEST_TYPE) == state.get(ChestBlock.CHEST_TYPE).getOpposite()) {
					BlockPos firstPos = anchor;
					BlockPos secondPos = otherPos;
					Inventory first = own;
					Inventory second = other;
					if (compareBlockPos(otherPos, anchor) < 0) {
						firstPos = otherPos;
						secondPos = anchor;
						first = other;
						second = own;
					}
					return new ReplayChest(new DoubleInventory(first, second), first, second,
							firstPos.toImmutable(), secondPos.toImmutable(), true);
				}
			} catch (RuntimeException ignored) {
				// 双箱识别失败落到下面的 null（合并记录不允许静默降级）。
			}
			return null;
		}
		// 合并记录但锚点本身不是双箱（防御性：理论上不会发生），交上层按 missing 处理。
		return null;
	}

	/** 字典序比较两个方块坐标；双箱两半只在一个水平轴上不同，较小者即规范第一半。 */
	private static int compareBlockPos(BlockPos a, BlockPos b) {
		int byX = Integer.compare(a.getX(), b.getX());
		if (byX != 0) {
			return byX;
		}
		int byY = Integer.compare(a.getY(), b.getY());
		if (byY != 0) {
			return byY;
		}
		return Integer.compare(a.getZ(), b.getZ());
	}

	/**
	 * 回放容器：把“施术者拿走的”“目标现实中拿走的”分开。
	 *
	 * <p>玩家打开箱子拿走东西时，vanilla 会直接改 BlockEntity 的 Inventory；
	 * 这里每 tick 对比一次槽位数量，减少的部分记成施术者的拿取订单，
	 * 目标在现实里拿走的部分则由 {@link MemorySegment.StoredObject#remaining} 反映。
	 */
	private static void tickMemoryContainers(Session session, ServerPlayerEntity caster,
			List<MemoryContainerView> views, MemoryContainerView open, boolean force) {
		if (views == null || views.isEmpty()) {
			return;
		}
		// v18：打开中的容器每 tick 同步；其余容器每 10 tick 同步一次。
		// 容器内容只在施术者操作/时间线跨越变化点时才变，关闭状态下不需要每 tick
		// 重建 DoubleInventory、遍历全部槽位。
		boolean periodic = force || session.elapsedTicks % 10 == 0;
		if (!periodic && open == null) {
			return;
		}
		for (MemoryContainerView view : views) {
			if (!force && view != open && !periodic) {
				continue;
			}
			Inventory inventory = refreshViewInventory(session, view);
			if (inventory == null) {
				continue;
			}
			view.inventory = inventory;
			for (ViewSlot slot : view.slots.values()) {
				// 双箱退化为单箱时，第二半槽位可能越界，直接跳过，不崩。
				if (slot.slot < 0 || slot.slot >= inventory.size()) {
					continue;
				}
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
						// N2：下单前占用该物理槽位；被其他会话占用则拒绝这一笔（不增 taken、不下单），
						// 下方回填逻辑会把格子补回，相当于把这次拿走弹回。
						BlockPos phys = physicalSlotPos(view, slot.slot);
						int physSlot = physicalSlotIndex(view, slot.slot);
						if (!tryOccupySlot(session, phys, physSlot)) {
							warnSlotBusy(session, caster, phys, physSlot);
							moved = 0;
						} else {
							slot.taken += moved;
							addTakeOrder(session, slot.object.causalId, moved);
							TraceLog.log("container take segment=%s object=%s slot=%d moved=%d cap=%d display=%d taken=%d order=%d",
									session.segment.id, slot.object.causalId, slot.slot, moved, cap,
									slot.display, slot.taken,
									session.takeOrders.getOrDefault(slot.object.causalId, 0));
						}
					} else {
						TraceLog.log("container take capped segment=%s object=%s slot=%d display=%d actual=%d cap=%d taken=%d",
								session.segment.id, slot.object.causalId, slot.slot,
								slot.display, actualCount, cap, slot.taken);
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

	/** 每 tick 重新解析视图库存：双箱重建 54 槽 DoubleInventory，单箱取锚点方块实体。 */
	private static Inventory refreshViewInventory(Session session, MemoryContainerView view) {
		if (view.combined) {
			ReplayChest chest = resolveReplayChest(session.memoryWorld, view.pos, true);
			if (chest != null && chest.doubleChest) {
				view.firstHalf = chest.firstHalf;
				view.secondHalf = chest.secondHalf;
				return chest.inventory;
			}
			// 配对半箱在运行中丢失（被拆/异常）：退回锚点半箱，越界槽位由调用方跳过。
			if (session.memoryWorld.getBlockEntity(view.pos) instanceof Inventory own) {
				view.firstHalf = own;
				view.secondHalf = null;
				view.combined = false;
				return own;
			}
			return null;
		}
		return session.memoryWorld.getBlockEntity(view.pos) instanceof Inventory own ? own : null;
	}

	/**
	 * F13：每 tick 检测记忆容器界面的打开/关闭。
	 *
	 * <p>Fabric 0.92.6 没有服务端关屏事件，唯一钩子在 A 组
	 * ServerPlayerCloseScreenMixin→ContainerBook.onScreenClosed（且未做三校验），
	 * 因此 B 侧用 END_SERVER_TICK 轮询 currentScreenHandler 切换兜底。
	 * 关屏时必须 handler/世界/坐标三要素一致才认并 releaseSession；不一致只 WARN，
	 * 最终由 finish/discard/断线的 releaseSession 兜底。
	 */
	private static void tickContainerScreen(Session session, ServerPlayerEntity caster,
			MemoryContainerView open) {
		if (session.openView != null && open != session.openView) {
			handleMemoryContainerClosed(session, caster, session.openView);
		}
		if (open != null && session.sessionId != null && !session.sessionId.isEmpty()) {
			// A 的开箱回调新建 OPEN_CONTAINERS 时 sessionId 还是空串（enter 时该条目尚不存在，
			// bindOpenSession 会空转）；这里在检测到记忆容器确实打开后补绑，保证断线时
			// clearOpenContainer 能拿回本会话 id。finish/discard 另有 session.sessionId 兜底。
			ContainerBook.bindOpenSession(caster.getUuid(), session.sessionId);
		}
		session.openView = open;
	}

	/** 找到玩家当前界面里正在操作的记忆容器视图；没开记忆容器返回 null。 */
	private static MemoryContainerView findOpenContainerView(Session session, ServerPlayerEntity caster,
			List<MemoryContainerView> views) {
		if (session == null || caster == null || caster.currentScreenHandler == null) {
			return null;
		}
		ScreenHandler handler = caster.currentScreenHandler;
		// 玩家自身背包界面不可能是记忆容器，直接跳过全部槽位比对。
		if (handler == caster.playerScreenHandler) {
			return null;
		}
		if (views == null) {
			views = uniqueContainerViews(session);
		}
		for (MemoryContainerView view : views) {
			if (handlerMatchesView(handler, view)) {
				return view;
			}
		}
		return null;
	}

	/** v18：按 view 身份去重一次，容器增删时 invalidate；避免每 tick new HashSet/ArrayList。 */
	private static List<MemoryContainerView> uniqueContainerViews(Session session) {
		if (session == null) {
			return List.of();
		}
		if (session.containerViewsDirty) {
			session.containerViews.clear();
			Set<MemoryContainerView> seen = new HashSet<>();
			for (MemoryContainerView view : session.memoryContainers.values()) {
				if (view != null && seen.add(view)) {
					session.containerViews.add(view);
				}
			}
			session.containerViewsDirty = false;
		}
		return session.containerViews;
	}

	private static void invalidateContainerViews(Session session) {
		if (session != null) {
			session.containerViewsDirty = true;
		}
	}

	/**
	 * 界面 handler 的槽位库存是否就是该视图。
	 * 单箱：Slot.inventory 与视图 BE 同一对象；双箱：vanilla 打开时新建的 DoubleInventory
	 * 包裹同样的两个半箱 BE，用 {@link DoubleInventory#isPart(Inventory)} 判定。
	 */
	private static boolean handlerMatchesView(ScreenHandler handler, MemoryContainerView view) {
		if (handler == null || view == null) {
			return false;
		}
		for (Slot slot : handler.slots) {
			Inventory inv = slot.inventory;
			if (inv == null) {
				continue;
			}
			if (inv == view.inventory || inv == view.firstHalf || inv == view.secondHalf) {
				return true;
			}
			if (inv instanceof DoubleInventory doubleInventory) {
				if (view.firstHalf != null && doubleInventory.isPart(view.firstHalf)) {
					return true;
				}
				if (view.secondHalf != null && doubleInventory.isPart(view.secondHalf)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * F13 关屏三校验：① currentScreenHandler 已回到玩家自身背包；② 玩家仍在本会话记忆世界；
	 * ③ 视图坐标仍登记且对应方块实体还是 Inventory（双箱两半都在）。三者一致才释放占用。
	 */
	private static void handleMemoryContainerClosed(Session session, ServerPlayerEntity caster,
			MemoryContainerView view) {
		boolean handlerOk = caster.currentScreenHandler == caster.playerScreenHandler;
		boolean worldOk = caster.getServerWorld() == session.memoryWorld;
		boolean posOk = false;
		if (view != null && view.pos != null) {
			posOk = session.memoryWorld.getBlockEntity(view.pos) instanceof Inventory;
			if (posOk && view.combined && view.positions.size() >= 2) {
				posOk = session.memoryWorld.getBlockEntity(view.positions.get(1)) instanceof Inventory;
			}
		}
		if (handlerOk && worldOk && posOk) {
			// 正常关屏：释放本会话占用的全部物理槽位（N2）。
			if (session.sessionId != null && !session.sessionId.isEmpty()) {
				ContainerBook.releaseSession(session.sessionId);
			}
		} else {
			// 错位关屏（切维度/界面异常/方块已被拆）：不在这里释放，避免误放；
			// finish/discard/断线的 releaseSession 会兜底。
			ExistenceOrNothingness.LOGGER.warn("[记忆] 关屏三校验未通过，暂不释放占用：handler={} world={} pos={}",
					handlerOk, worldOk, posOk);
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
		if (session.itemCopies.isEmpty()) {
			return;
		}
		// v12：不再只管 ground。合成成品在现实里被继续合成掉之后，记忆副本必须跟着缩小/消失，
		// 否则记忆里会躺着一堆「现实中早已不存在的木板」，捡了就是凭空多物。
		// 每 5 tick 校正一次，避免每 tick 遍历全部副本。
		if (session.elapsedTicks % 5 != 0) {
			return;
		}
		for (Map.Entry<String, UUID> entry : new ArrayList<>(session.itemCopies.entrySet())) {
			String causalId = entry.getKey();
			MemorySegment.StoredObject object = findObject(session, causalId);
			if (object == null) {
				session.itemCopies.remove(causalId);
				session.groundCopies.remove(causalId);
				continue;
			}
			Entity entity = session.memoryWorld.getEntity(entry.getValue());
			if (!(entity instanceof ItemEntity item) || item.isRemoved()) {
				session.itemCopies.remove(causalId);
				session.groundCopies.remove(causalId);
				continue;
			}
			List<MemorySegment.StoredObject> members = bundleMembers(session, causalId);
			int remaining = liveCount(session, object, members);
			if (remaining <= 0) {
				item.discard();
				session.itemCopies.remove(causalId);
				session.groundCopies.remove(causalId);
			} else {
				// 目标现实中只拿走一部分时，记忆里的这一叠跟着缩小，不能整叠消失。
				ItemStack stack = item.getStack();
				int want = Math.min(remaining, stack.getMaxCount());
				if (stack.getCount() != want) {
					stack.setCount(want);
					item.setStack(stack);
				}
			}
		}
	}

	/**
	 * v16 (1.20.4)：已呈现批次的增长重铺。
	 *
	 * <p>一口气丢多件被原版合并时，记录是 ic=1 + changes(+N)（如 ch=[[140,+4],[340,-5]]）。
	 * 回放按 countAt(elapsed) 在单只实体上呈现数量：施术者若在合并 tick 之前的低数量窗口
	 * （本例 elapsed 100–139，数量还是 1）捡走复制品，实体随拾取消失，
	 * 旧实现此后的增长永不再呈现——这就是「丢五个只判定一个」的真根因
	 * （录制链与 peakCount 拿取上限本身都是对的，订单却只有 1）。
	 *
	 * <p>容器视图本就有 desired=countAt-taken 的持续回填，没有这个陷阱；
	 * 这里把地面复制品对齐同一语义：已呈现过的批次，无活实体且 liveCount>0
	 * （捡早了之后合并增长/分次没拿完）时，按记录位置重铺剩余量。
	 * taken 封顶仍走 peakCount，防刷不变量不变；从未呈现/已拿满/已 missing 的不补。
	 */
	private static void respawnGrownItems(Session session, ServerPlayerEntity caster) {
		if (session.spawnedItems.isEmpty() || session.shell == null || session.elapsedTicks % 5 != 0) {
			return;
		}
		for (String causalId : new ArrayList<>(session.spawnedItems)) {
			if (session.itemCopies.containsKey(causalId)) {
				// 活实体还在，tickGroundRemovals 正在按 countAt 校正数量。
				continue;
			}
			MemorySegment.StoredObject object = findObject(session, causalId);
			if (object == null || object.missing) {
				continue;
			}
			List<MemorySegment.StoredObject> members = bundleMembers(session, causalId);
			int live = liveCount(session, object, members);
			if (live <= 0) {
				continue;
			}
			spawnMemoryItem(session, caster, session.shell, object, members);
			if (session.itemCopies.containsKey(causalId)) {
				TraceLog.log("ground regrow segment=%s id=%s elapsed=%d live=%d",
						session.segment.id, causalId, session.elapsedTicks, live);
			}
		}
	}

	/**
	 * v12：按记录时间把方块变更回放到记忆世界。
	 *
	 * <p>体积快照只在开段采一次，驾驭鬼母之后放置/破坏的方块以前完全看不到。
	 * 这里按 elapsedTicks 逐条应用，并写进 shell 的 overlay，
	 * 区块被重建（玩家走远又走回）时也能补回来。
	 */
	private static void tickBlockChanges(Session session) {
		MemorySegment segment = session.segment;
		if (segment == null || segment.blockChanges.isEmpty() || session.shell == null
				|| session.memoryWorld == null
				|| session.blockCursor >= segment.blockChanges.size()) {
			return;
		}
		ServerWorld world = session.memoryWorld;
		boolean changed = false;
		while (session.blockCursor < segment.blockChanges.size()) {
			int index = session.blockCursor;
			MemorySegment.BlockChange change = segment.blockChanges.get(index);
			if (change == null || change.t > session.elapsedTicks) {
				break;
			}
			session.blockCursor++;
			// v15 (1.20.3)：进记忆时已为还原容器提前应用过的变更，到点不再重放，
			// 否则施术者提前拆掉的记忆箱会在原放置 tick 被重新放回来。
			if (session.preappliedBlocks.contains(index)) {
				continue;
			}
			BlockState state = MemoryVolume.stateFromKey(change.state);
			if (state == null) {
				continue;
			}
			BlockPos pos = blockChangePos(session, change);
			if (pos == null) {
				continue;
			}
			session.blockOverlay.put(pos, state);
			changed = true;
			if (world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
				world.setBlockState(pos, state, Block.NOTIFY_LISTENERS);
			}
		}
		if (changed) {
			session.shell.setBlockOverlay(session.blockOverlay);
		}
	}

	/** blockChanges 的相对坐标 → 记忆世界坐标；越界返回 null（与回放同一口径）。 */
	private static BlockPos blockChangePos(Session session, MemorySegment.BlockChange change) {
		if (change == null || session.shell == null || session.memoryWorld == null) {
			return null;
		}
		int y = session.shell.baseY() + change.y;
		if (y < session.memoryWorld.getBottomY() || y >= session.memoryWorld.getTopY()) {
			return null;
		}
		return new BlockPos(session.shell.originX() + change.x, y,
				session.shell.originZ() + change.z);
	}

	/** 只认储物容器（箱/陷阱箱/木桶/潜影盒）；熔炉等功能方块不参与提前还原。 */
	private static boolean isStorageContainerState(BlockState state) {
		if (state == null) {
			return false;
		}
		Block block = state.getBlock();
		return block instanceof ChestBlock || block instanceof BarrelBlock || block instanceof ShulkerBoxBlock;
	}

	/** 立即应用一条方块变更：铺块 + 写 overlay（区块重建可补回）+ 记入预应用集合。 */
	private static void applyBlockChangeNow(Session session, int index, BlockPos pos, BlockState state) {
		session.preappliedBlocks.add(index);
		session.blockOverlay.put(pos, state);
		session.shell.setBlockOverlay(session.blockOverlay);
		ServerWorld world = session.memoryWorld;
		if (world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
			// 只通知客户端，不在这里触发邻居更新：双箱两半必须都写完后才能让原版配对，
			// 否则先写的一半会被 getStateForNeighborUpdate 降级成 SINGLE。
			world.setBlockState(pos, state, Block.NOTIFY_LISTENERS);
		}
		TraceLog.log("container preapply block segment=%s pos=%d,%d,%d state=%s index=%d t=%d",
				session.segment.id, pos.getX(), pos.getY(), pos.getZ(),
				MemoryVolume.stateKey(state), index, session.segment.blockChanges.get(index).t);
	}

	/** 方块变更里是否明确记录过锚点附近的双箱半箱（LEFT/RIGHT）。 */
	private static boolean hasRecordedDoubleChest(Session session, BlockPos anchor) {
		if (session == null || session.segment == null || anchor == null) {
			return false;
		}
		for (MemorySegment.BlockChange change : session.segment.blockChanges) {
			BlockPos pos = blockChangePos(session, change);
			if (pos == null
					|| (!pos.equals(anchor) && !pos.equals(anchor.up()) && !pos.equals(anchor.down()))) {
				continue;
			}
			BlockState state = MemoryVolume.stateFromKey(change.state);
			if (state != null && state.getBlock() instanceof ChestBlock
					&& state.contains(ChestBlock.CHEST_TYPE)
					&& state.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
				return true;
			}
		}
		return false;
	}

	/**
	 * v15 (1.20.3)：记录期间才放下的容器不在开段快照里，但 blockChanges 记了它的放置。
	 * 把锚点（含上下一格取整误差）处最早的容器放置变更提前应用到记忆世界，
	 * 让 spawnMemoryContainers 能原位解析出箱子；双箱再按朝向补配对半箱。
	 *
	 * <p>只动该容器坐标，不提前回放其它方块，时间回放语义不变。
	 *
	 * @return 是否应用了至少一条容器放置
	 */
	private static boolean preapplyContainerPlacement(Session session, BlockPos anchor, boolean combined) {
		MemorySegment segment = session.segment;
		if (segment == null || segment.blockChanges.isEmpty() || session.shell == null
				|| session.memoryWorld == null) {
			return false;
		}
		BlockPos appliedPos = null;
		BlockState appliedState = null;
		int appliedIndex = -1;
		for (int i = 0; i < segment.blockChanges.size(); i++) {
			if (session.preappliedBlocks.contains(i)) {
				continue;
			}
			BlockPos pos = blockChangePos(session, segment.blockChanges.get(i));
			if (pos == null
					|| (!pos.equals(anchor) && !pos.equals(anchor.up()) && !pos.equals(anchor.down()))) {
				continue;
			}
			BlockState state = MemoryVolume.stateFromKey(segment.blockChanges.get(i).state);
			if (!isStorageContainerState(state)) {
				continue;
			}
			applyBlockChangeNow(session, i, pos, state);
			appliedPos = pos;
			appliedState = state;
			appliedIndex = i;
			// 不 break：同一坐标可能先放单箱、再补成双箱；取最后一条（当前形态）。
		}
		if (appliedPos == null) {
			return false;
		}
		if (combined && appliedState != null
				&& appliedState.getBlock() instanceof ChestBlock
				&& appliedState.contains(ChestBlock.CHEST_TYPE)
				&& appliedState.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
			// 双箱：配对坐标必须从“录制状态”算，不能从刚放下的世界状态算。
			// 先放的一半在另一半还是空气时会被原版降级成 SINGLE，若此时再读世界状态，
			// 就会误判“不是双箱”而跳过另一半——用户看到的就是两个小箱子。
			BlockPos partner = appliedPos.offset(ChestBlock.getFacing(appliedState));
			BlockPos partnerPos = null;
			BlockState partnerState = null;
			int partnerIndex = -1;
			for (int i = 0; i < segment.blockChanges.size(); i++) {
				if (session.preappliedBlocks.contains(i)) {
					continue;
				}
				BlockPos pos = blockChangePos(session, segment.blockChanges.get(i));
				if (pos == null || !pos.equals(partner)) {
					continue;
				}
				BlockState state = MemoryVolume.stateFromKey(segment.blockChanges.get(i).state);
				if (!isStorageContainerState(state)) {
					continue;
				}
				applyBlockChangeNow(session, i, pos, state);
				partnerPos = pos;
				partnerState = state;
				partnerIndex = i;
				// 同样取最后一条：配对半箱也可能先单后双。
			}
			if (partnerState != null) {
				// 两半都放下后，再按录制状态各写一次：把可能被降级的先放半箱重新钉成 LEFT/RIGHT。
				applyBlockChangeNow(session, appliedIndex, appliedPos, appliedState);
				applyBlockChangeNow(session, partnerIndex, partnerPos, partnerState);
				// 最后一次用 FORCE_STATE 写：跳过邻居更新，保证 LEFT/RIGHT 不会被原版再降成 SINGLE。
				forceChestHalf(session.memoryWorld, appliedPos, appliedState);
				forceChestHalf(session.memoryWorld, partnerPos, partnerState);
			}
		}
		return true;
	}

	/** 双箱半箱状态强制落盘；只对带 LEFT/RIGHT 的箱子生效。 */
	private static void forceChestHalf(ServerWorld world, BlockPos pos, BlockState state) {
		if (world == null || pos == null || state == null) {
			return;
		}
		if (state.getBlock() instanceof ChestBlock
				&& state.contains(ChestBlock.CHEST_TYPE)
				&& state.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
			world.setBlockState(pos, state, Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
		}
	}

	/** v12：取一叠呈现背后的成员对象；不是 bundle 时返回 null。 */
	private static List<MemorySegment.StoredObject> bundleMembers(Session session, String causalId) {
		List<String> ids = session.bundles.get(causalId);
		if (ids == null || ids.size() <= 1) {
			return null;
		}
		List<MemorySegment.StoredObject> members = new ArrayList<>(ids.size());
		for (String id : ids) {
			MemorySegment.StoredObject member = findObject(session, id);
			if (member != null) {
				members.add(member);
			}
		}
		return members.isEmpty() ? null : members;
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

	// F12：旧的 findContainerSpot（附近找空位/清块补位/无条件 return 坐标）、clampY、
	// isSceneContainer 已整体删除。回放容器严格原位解析（见 resolveReplayChest），
	// 原箱缺失只 markMissing 并跳过，绝不造箱、不清方块、不在出生点补位。

	private static boolean createMemoryContainer(Session session, ServerWorld world,
			ReplayChest chest, List<MemorySegment.StoredObject> group, boolean combined) {
		Inventory inventory = chest.inventory;
		if (inventory == null) {
			return false;
		}
		// F12：不再 setBlockState、不强制 CHEST_TYPE=SINGLE；方块状态由三维快照原样还原（含 LEFT/RIGHT）。
		// 自定义名打在物理方块实体上，双箱两半都打。
		if (world.getBlockEntity(chest.first)
				instanceof net.minecraft.block.entity.LootableContainerBlockEntity lootable) {
			lootable.setCustomName(Text.literal("记忆容器"));
		}
		if (chest.second != null && world.getBlockEntity(chest.second)
				instanceof net.minecraft.block.entity.LootableContainerBlockEntity lootable) {
			lootable.setCustomName(Text.literal("记忆容器"));
		}
		MemoryContainerView view = new MemoryContainerView();
		view.pos = chest.first.toImmutable();
		view.positions.add(chest.first.toImmutable());
		if (chest.second != null) {
			view.positions.add(chest.second.toImmutable());
		}
		view.inventory = inventory;
		view.firstHalf = chest.firstHalf;
		view.secondHalf = chest.secondHalf;
		view.combined = combined && chest.doubleChest;
		for (int i = 0; i < group.size(); i++) {
			MemorySegment.StoredObject object = group.get(i);
			ItemStack stack = memoryStack(object);
			if (stack.isEmpty()) {
				continue;
			}
			int slotIndex = object.sourceSlot >= 0 ? object.sourceSlot : i;
			if (slotIndex >= inventory.size() || view.slots.containsKey(slotIndex)) {
				slotIndex = firstFreeSlot(view, inventory.size());
			}
			if (slotIndex < 0) {
				break;
			}
			int count = Math.max(0, Math.min(stack.getMaxCount(), object.countAt(0)));
			stack.setCount(count);
			if (count > 0) {
				inventory.setStack(slotIndex, stack);
			}
			ViewSlot slot = new ViewSlot();
			slot.slot = slotIndex;
			slot.object = object;
			slot.display = count;
			view.slots.put(slotIndex, slot);
		}
		inventory.markDirty();
		// 双箱在左右两半坐标上都登记同一个视图；拆箱/关屏按 positions 整体处理。
		for (BlockPos registered : view.positions) {
			session.memoryContainers.put(registered.toImmutable(), view);
		}
		invalidateContainerViews(session);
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

	// F12：memoryContainerState（把原箱强制换成默认箱并强制 CHEST_TYPE=SINGLE）已删除。
	// 回放容器直接使用三维快照还原出的原 BlockState（含双箱 LEFT/RIGHT），不再改写方块。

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
		// F14/N6：记录这段轨迹最后一帧的段内 tick，播完即冻结在末帧。
		echo.endTick = track.frames.get(track.frames.size() - 1).t;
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
			// F14/N6：影子只播一遍，到达末帧后冻结在最后一帧，不再按 SEGMENT_TICKS 循环重播。
			int t = Math.min(echo.age, Math.max(0, echo.endTick));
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
	private static BlockPos freeSpot(ServerWorld world, BlockPos base) {
		for (int attempt = 0; attempt < 25; attempt++) {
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
		/** 结算目标批次：有合成链时为成品对象，否则为原批次（可能为 null：成品不在段内）。 */
		final MemorySegment.StoredObject object;
		/** 折算后的成品件数（无链时即手持副本数）。 */
		final int qty;
		/** 施术者实际持有的副本种类（通常是材料种类）。 */
		final String heldKind;
		/** 施术者手里该种类的记忆副本数。 */
		final int heldQty;
		/** 是否走了合成换算链（只认段内 craftLinks；v9 的 craftedInto 单链已于 1.19.71 删除）。 */
		final boolean craftChain;
		/** 成品 causalId（craft: 单据 id）；无链时为原批次 causalId。 */
		final String productCausalId;

		CraftedOrder(MemorySegment.StoredObject object, int qty, String heldKind, int heldQty,
				boolean craftChain, String productCausalId) {
			this.object = object;
			this.qty = qty;
			this.heldKind = heldKind;
			this.heldQty = heldQty;
			this.craftChain = craftChain;
			this.productCausalId = productCausalId;
		}
	}

	/** craftLinks 命中结果：成品单据 id + 该材料单次消耗量。 */
	private static final class CraftLinkHit {
		final String productCausalId;
		final int materialAmount;

		CraftLinkHit(String productCausalId, int materialAmount) {
			this.productCausalId = productCausalId;
			this.materialAmount = materialAmount;
		}
	}

	/**
	 * N10：解析一单拿取的合成换算。
	 *
	 * <p>只认段内新链 {@link MemorySegment.StoredObject#craftLinks}（CraftLink.productCausalId +
	 * PartRef），比例取 {@link CausalLedger#craft(String)} 的 Craft.amount（一次产出成品数）
	 * 与命中材料 Part.amount（一次消耗材料数）。1.19.71 起 v9 的 craftedInto 单链已删除：
	 * 旧段只有 ci 时按“没有链”处理，不做兼容读取、不写迁移兜底。
	 *
	 * <p>关键：施术者手里拿的是<b>材料副本</b>时，先按实际手持的记忆副本数计数，
	 * 再按材料→成品比例折算成品件数去扣目标；成品副本 qty=0 不再整单跳过。
	 */
	private static CraftedOrder resolveCrafted(Session session, MemorySegment.StoredObject object,
			int orderQty, ServerPlayerEntity caster) {
		ItemStack heldTemplate = memoryStack(object);
		String heldKind = heldTemplate.isEmpty() ? null : itemKind(heldTemplate);
		int heldCopies = heldKind == null ? 0 : countMemoryCopiesByKind(caster, heldKind);
		// 订单量与实际手持副本数取小：没拿在手里的不能凭空结算。
		int baseQty = Math.max(0, Math.min(Math.max(0, orderQty), heldCopies));

		// 成品自己就是 craft 单据（causalId = craft:<uuid>:<epoch>:<seq>）。它的 craftLinks
		// 挂在被吃掉的材料批次上，成品对象本身没有 craftLinks；如果只查 findCraftLink，
		// 从记忆里直接拿走成品永远会被当成普通物品，工作台成品也永远结算不到。
		if ("craft".equals(object.source) && object.causalId != null
				&& object.causalId.startsWith("craft:")) {
			CausalLedger.Craft selfCraft = CausalLedger.craft(object.causalId);
			if (selfCraft != null) {
				TraceLog.log("resolveCrafted direct-product causalId=%s kind=%s held=%d",
						object.causalId, heldKind, baseQty);
				return new CraftedOrder(object, baseQty, heldKind, baseQty, true, object.causalId);
			}
		}

		// 唯一的材料→成品链：段内 craftLinks。
		CraftLinkHit hit = findCraftLink(session, object);
		if (hit != null) {
			CausalLedger.Craft craft = CausalLedger.craft(hit.productCausalId);
			MemorySegment.StoredObject product = findObject(session, hit.productCausalId);
			int productAmount = craft != null && craft.amount > 0 ? craft.amount : 1;
			int materialPerProduct = hit.materialAmount > 0 ? hit.materialAmount : 1;
			// 材料件数 → 成品件数（向上取整，保证扣够；目标侧 removeCraftAmount 会沿单据回扣材料）。
			int productQty = baseQty <= 0 ? 0
					: Math.max(1, (int) Math.ceil(baseQty * (double) productAmount / materialPerProduct));
			return new CraftedOrder(product, productQty, heldKind, baseQty, true,
					hit.productCausalId);
		}

		// v15（1.20.6）：容器批次被目标从箱子里拿出来后，录制侧会续一条
		// carried:<containerId>。即使这批东西没有被继续合成（没有 craftLinks），
		// 也应改用 carried 批次结算：它的 pickedBy/pickedSlot 就是「目标从箱子拿到背包」
		// 的证据，能按拾取槽/本人持有面扣；否则 removeAmountFromPresent 只会去扣
		// 那个已经空了的原槽，报假缺口并收回复制品。
		if ("container".equals(object.source)) {
			MemorySegment.StoredObject continuation = findCarriedContinuation(session, object);
			if (continuation != null) {
				TraceLog.log("resolveCrafted via-carried-deduct causalId=%s carried=%s held=%d",
						object.causalId, continuation.causalId, baseQty);
				return new CraftedOrder(continuation, baseQty, heldKind, baseQty, false,
						continuation.causalId);
			}
		}

		return new CraftedOrder(object, baseQty, heldKind, baseQty, false,
				object == null ? null : object.causalId);
	}

	/**
	 * 在 object.craftLinks 里找命中本材料的合成链，返回成品单据 id 与该材料单次消耗量。
	 *
	 * <p>v12：地面批次被捡走后，后续合成挂的是它的 carried 续链批次，
	 * 地面批次自己身上没有 craftLinks。这里顺着 {@code carried:<groundId>} 找续链，
	 * 让「记忆里拿走那 4 个原木」也能折算成它们实际变成的成品去扣，
	 * 不再一律判 entity-missing 缺口。
	 */
	private static CraftLinkHit findCraftLink(Session session, MemorySegment.StoredObject object) {
		if (object == null) {
			return null;
		}
		MemorySegment.StoredObject effective = effectiveBatch(session, object);
		if (effective != object) {
			TraceLog.log("findCraftLink via-carried object=%s carried=%s links=%d",
					object.causalId, effective.causalId, effective.craftLinks.size());
		}
		return findCraftLinkOn(effective);
	}

	// ==================== v13：多级正向追溯 ====================
	// 1.20.0 实测：carried 续链已通、findCraftLink 也命中了，但结算仍然 no-output。
	// 原因是换算只走一层：5 个原木 → 20 块木板，而这 20 块木板早已被继续合成成
	// 木棍/木镐/箱子/活板门/门/栅栏/栅栏门/台阶，目标背包里木板数是 0，
	// 于是单据链和成品兜底同时判 no-output，整单缺口。
	// v13 补上「材料 → 一级成品 → 再下一级成品 …」的多级正向追溯。

	/** 正向追溯最大层数：原木→木板→木棍→木镐 只要 3 层，8 层足够覆盖原版任何合成树。 */
	private static final int MAX_FORWARD_DEPTH = 8;
	/** 一次正向追溯最多展开的后代单据数，防止极端存档下 BFS 失控。 */
	private static final int MAX_FORWARD_NODES = 256;

	/**
	 * 取真正挂着 craftLinks 的那个批次对象。
	 *
	 * <p>地面批次被捡走后，后续合成挂的是它的 {@code carried:<groundId>} 续链批次，
	 * 地面批次自己身上是空的。
	 */
	private static MemorySegment.StoredObject effectiveBatch(Session session,
			MemorySegment.StoredObject object) {
		if (object == null) {
			return null;
		}
		if (object.craftLinks != null && !object.craftLinks.isEmpty()) {
			return object;
		}
		if (session == null || object.causalId == null || object.causalId.isEmpty()) {
			return object;
		}
		MemorySegment.StoredObject carried =
				findObject(session, CausalLedger.CARRIED_PREFIX + object.causalId);
		if (carried != null && carried.craftLinks != null && !carried.craftLinks.isEmpty()) {
			return carried;
		}
		return object;
	}

	/**
	 * 取原批次对应的 carried 续链批次，不管它有没有 craftLinks。
	 *
	 * <p>与 {@link #effectiveBatch} 的区别：effectiveBatch 只在续链已经挂上成品时
	 * 才换用 carried；这里用于「容器东西被拿走但还没合成」的结算兜底，
	 * 只要续链里有可拿的件数就返回。
	 */
	private static MemorySegment.StoredObject findCarriedContinuation(Session session,
			MemorySegment.StoredObject object) {
		if (session == null || object == null
				|| object.causalId == null || object.causalId.isEmpty()) {
			return null;
		}
		MemorySegment.StoredObject carried =
				findObject(session, CausalLedger.CARRIED_PREFIX + object.causalId);
		return carried != null && recordedCount(carried) > 0 ? carried : null;
	}

	/** 成品对象不在段内时，用账本 Craft.itemId 重建一个 1 件模板；坏 itemId 返回空栈。 */
	private static ItemStack templateFromCraft(String craftId) {
		CausalLedger.Craft craft = CausalLedger.craft(craftId);
		if (craft == null || craft.itemId == null || craft.itemId.isEmpty()) {
			return ItemStack.EMPTY;
		}
		try {
			ItemStack rebuilt = new ItemStack(Registries.ITEM.get(new Identifier(craft.itemId)));
			return rebuilt.isEmpty() ? ItemStack.EMPTY : rebuilt;
		} catch (RuntimeException badItemId) {
			return ItemStack.EMPTY;
		}
	}

	/**
	 * 从起始批次出发，沿 craftLinks 广度优先收集全部后代合成单据。
	 *
	 * <p>craftLinks 是「本批次被哪张单据吃掉了」的正向边，由 consumeBatches 写入，
	 * 所以从材料批次一路往下就能找到它最终变成的所有东西。
	 */
	private static List<MemorySegment.StoredObject> descendantCrafts(Session session,
			MemorySegment.StoredObject root) {
		List<MemorySegment.StoredObject> roots = new ArrayList<>();
		if (root != null) {
			roots.add(root);
		}
		return descendantCrafts(session, roots);
	}

	/**
	 * v16（1.20.7）：多起点版本。容器和地面两批原木被目标混着合成时，
	 * 成品会同时挂在两条链上；只从一条链展开会漏掉另一条链的成品，
	 * 导致「第一条链多扣、第二条链少算」。
	 */
	private static List<MemorySegment.StoredObject> descendantCrafts(Session session,
			List<MemorySegment.StoredObject> roots) {
		List<MemorySegment.StoredObject> out = new ArrayList<>();
		if (session == null || roots == null || roots.isEmpty()) {
			return out;
		}
		Set<String> seen = new HashSet<>();
		Map<String, Integer> depths = new HashMap<>();
		Deque<MemorySegment.StoredObject> queue = new ArrayDeque<>();
		for (MemorySegment.StoredObject root : roots) {
			if (root == null || root.causalId == null || root.causalId.isEmpty()
					|| !seen.add(root.causalId)) {
				continue;
			}
			depths.put(root.causalId, 0);
			queue.add(root);
		}
		while (!queue.isEmpty() && out.size() < MAX_FORWARD_NODES) {
			MemorySegment.StoredObject cur = queue.poll();
			int depth = depths.getOrDefault(cur.causalId, 0);
			if (depth >= MAX_FORWARD_DEPTH || cur.craftLinks == null) {
				continue;
			}
			for (MemorySegment.CraftLink link : cur.craftLinks) {
				if (link == null || link.productCausalId == null || link.productCausalId.isEmpty()) {
					continue;
				}
				if (!seen.add(link.productCausalId)) {
					continue;
				}
				depths.put(link.productCausalId, depth + 1);
				MemorySegment.StoredObject child = findObject(session, link.productCausalId);
				if (child == null) {
					// 成品对象不在段内（没被铺进记忆）：没有 craftLinks 可继续展开，到此为止。
					continue;
				}
				out.add(child);
				queue.add(child);
			}
		}
		return out;
	}

	/**
	 * 一件 craftId 的成品里，折算含多少件 startId 批次的材料。
	 *
	 * <p>沿账本 {@code Craft.parts} 的 sourceCausalId / parentCraftId 反向展开：
	 * 命中起始批次直接记 part.amount；材料本身也是合成产物就递归折算，最后除以本单产出数。
	 *
	 * <p>例（本次实测）：1 块木板 = 0.25 原木；1 根木棍 = 2×0.25/4 = 0.125 原木；
	 * 1 把木镐 = 3 木板 + 2 木棍 = 3×0.25 + 2×0.125 = 1 原木；1 个箱子 = 8×0.25 = 2 原木。
	 * 这样「扣掉 1 箱子 + 2 活板门」正好覆盖 5 个原木，不会因为只认一级成品而判缺口。
	 */
	private static double materialCostPerUnit(String startId, String craftId,
			Map<String, Double> memo, int depth) {
		if (startId == null || craftId == null || startId.isEmpty() || craftId.isEmpty()) {
			return 0D;
		}
		if (startId.equals(craftId)) {
			return 1D;
		}
		if (depth >= MAX_FORWARD_DEPTH) {
			return 0D;
		}
		Double cached = memo.get(craftId);
		if (cached != null) {
			return cached;
		}
		// 先占位 0：账本理论上是有向无环的（合成按时间发生），真出现自引用也不会无限递归。
		memo.put(craftId, 0D);
		CausalLedger.Craft craft = CausalLedger.craft(craftId);
		if (craft == null || craft.amount <= 0) {
			return 0D;
		}
		double sum = 0D;
		for (CausalLedger.Part part : craft.parts) {
			if (part == null || part.amount <= 0) {
				continue;
			}
			String src = part.sourceCausalId != null && !part.sourceCausalId.isEmpty()
					? part.sourceCausalId : part.parentCraftId;
			if (src == null || src.isEmpty()) {
				continue;
			}
			if (startId.equals(src)) {
				sum += part.amount;
			} else {
				sum += part.amount * materialCostPerUnit(startId, src, memo, depth + 1);
			}
		}
		double per = sum / craft.amount;
		memo.put(craftId, per);
		return per;
	}

	/**
	 * 一件成品里含多少件 {@code materialKind}，<b>不看出自哪条批次</b>。
	 *
	 * <p>v16（1.20.7）修正：{@link #materialCostPerUnit} 只累加能递归回到
	 * {@code startId} 的那部分材料；可实际扣减的是<b>整个成品</b>。当目标把容器和地面
	 * 两批原木混着合成（2 块地面木板 + 4 根容器木棍做栅栏门）时，每条链只算自己那一半，
	 * 合计 0.5+0.5，却把整件 1.0 的栅栏门扣走，导致第一条链多扣、第二条链少算，
	 * 最后报出「拿走 8、收回 2、缺口 10」。
	 *
	 * <p>这里按成品的完整材料成本算：part.kind 就是目标材料（原木）时直接计件；
	 * 是木板/木棍等中间产物时沿 sourceCausalId 递归；与目标材料无关的原料记 0。
	 */
	private static double materialFullCostPerUnit(String materialKind, String craftId,
			Map<String, Double> memo, int depth) {
		if (materialKind == null || materialKind.isEmpty()
				|| craftId == null || craftId.isEmpty()) {
			return 0D;
		}
		if (depth >= MAX_FORWARD_DEPTH) {
			return 0D;
		}
		Double cached = memo.get(craftId);
		if (cached != null) {
			return cached;
		}
		// 先占位 0：账本理论上有向无环，真出现自引用也不会无限递归。
		memo.put(craftId, 0D);
		CausalLedger.Craft craft = CausalLedger.craft(craftId);
		if (craft == null || craft.amount <= 0) {
			return 0D;
		}
		double sum = 0D;
		for (CausalLedger.Part part : craft.parts) {
			if (part == null || part.amount <= 0) {
				continue;
			}
			if (materialKind.equals(part.kind)) {
				sum += part.amount;
				continue;
			}
			String src = part.sourceCausalId != null && !part.sourceCausalId.isEmpty()
					? part.sourceCausalId : part.parentCraftId;
			if (src == null || !src.startsWith("craft:")) {
				// 非目标材料、也不是可解析的中间产物（石头/铁等）：不折算成原木。
				continue;
			}
			sum += part.amount * materialFullCostPerUnit(materialKind, src, memo, depth + 1);
		}
		double per = sum / craft.amount;
		memo.put(craftId, per);
		return per;
	}

	/** 正向追溯的一个候选成品：段内对象 + 扣减模板 + 每件折算多少起始材料。 */
	private static final class ForwardNode {
		final MemorySegment.StoredObject object;
		final ItemStack template;
		final double cost;
		/** 本次追溯还能从这张单据扣多少件（按账本峰值减去已扣量，实际扣不到时置 0）。 */
		int available;

		ForwardNode(MemorySegment.StoredObject object, ItemStack template, double cost) {
			this(object, template, cost, Integer.MAX_VALUE);
		}

		ForwardNode(MemorySegment.StoredObject object, ItemStack template, double cost, int available) {
			this.object = object;
			this.template = template;
			this.cost = cost;
			this.available = available;
		}
	}

	/**
	 * v13 多级正向追溯：起始批次的东西在目标身上已经被继续合成掉了，
	 * 就顺着它的全部下游单据，按「一件成品折算多少件起始材料」的比例，
	 * 从目标现实里扣那些还留着的最终成品，直到覆盖 wantUnits 件起始材料。
	 *
	 * <p>大件优先（折算系数从大到小），单次件数向上取整，累计折算值够了立刻停。
	 * 返回值是「实际覆盖到的起始材料件数」，恒 ≤ wantUnits——施术者绝不会拿到比
	 * 他记忆里拿走的更多的东西；每张单据自身的 claimedAmount 上限仍然生效，不会重复扣。
	 *
	 * @return 覆盖到的起始批次件数（0 = 下游也追不到）
	 */
	private static int chaseForward(Session session, ServerPlayerEntity caster,
			MemorySegment.StoredObject start, int wantUnits) {
		if (session == null || caster == null || start == null || wantUnits <= 0) {
			return 0;
		}
		MemorySegment.StoredObject root = effectiveBatch(session, start);
		String startId = root.causalId;
		List<MemorySegment.StoredObject> nodes = descendantCrafts(session, root);
		if (nodes.isEmpty()) {
			TraceLog.log("chaseForward skip start=%s want=%d reason=no-descendant", startId, wantUnits);
			return 0;
		}
		Map<String, Double> memo = new HashMap<>();
		List<ForwardNode> candidates = new ArrayList<>();
		for (MemorySegment.StoredObject node : nodes) {
			if (node.causalId == null || node.causalId.equals(startId)) {
				continue;
			}
			double cost = materialCostPerUnit(startId, node.causalId, memo, 0);
			if (!(cost > 0D) || Double.isNaN(cost) || Double.isInfinite(cost)) {
				continue;
			}
			ItemStack template = memoryStack(node);
			if (template.isEmpty()) {
				template = templateFromCraft(node.causalId);
			}
			if (template.isEmpty()) {
				continue;
			}
			candidates.add(new ForwardNode(node, template, cost));
		}
		if (candidates.isEmpty()) {
			TraceLog.log("chaseForward skip start=%s want=%d nodes=%d reason=no-costed-candidate",
					startId, wantUnits, nodes.size());
			return 0;
		}
		// 大件优先：先用折算系数大的成品把整数部分吃掉，剩下零头再由小件补，
		// 既少动物品件数，也尽量避免「向上取整」带来的超额扣减。
		candidates.sort((a, b) -> Double.compare(b.cost, a.cost));
		double covered = 0D;
		int deducted = 0;
		StringBuilder detail = new StringBuilder();
		CausalLedger.beginForwardProbe();
		try {
			for (ForwardNode node : candidates) {
				if (covered >= wantUnits) {
					break;
				}
				int need = (int) Math.ceil((wantUnits - covered) / node.cost);
				if (need <= 0) {
					continue;
				}
				int got = CausalLedger.removeAmountFromPresent(caster, session.target,
						node.object.causalId, node.template, need);
				if (got <= 0) {
					continue;
				}
				deducted += got;
				covered += got * node.cost;
				if (detail.length() > 0) {
					detail.append(',');
				}
				detail.append(node.object.causalId).append('x').append(got);
			}
		} finally {
			CausalLedger.endForwardProbe();
		}
		// +1e-9：浮点累加可能把恰好 5.0 算成 4.999999999，避免白丢一件。
		int result = Math.min(wantUnits, (int) Math.floor(covered + 1e-9));
		TraceLog.log("chaseForward start=%s want=%d candidates=%d deducted=%d covered=%.4f result=%d detail=[%s]",
				startId, wantUnits, candidates.size(), deducted, covered, result, detail);
		return result;
	}

	/**
	 * v16（1.20.7）：多批次共享池的正向追溯。
	 *
	 * <p>与 {@link #chaseForward} 的区别：
	 * <ul>
	 *   <li>从该 kind 的<b>全部</b> carried/地面/容器批次一起展开下游，而不是只看当前订单那一条；
	 *       目标把两批原木混着合成时，成品会同时挂在两条链上，只走一条会漏。</li>
	 *   <li>成本按成品的<b>完整材料成本</b>算（{@link #materialFullCostPerUnit}），
	 *       因为扣减的是整件成品；只算「本链那一半」会多扣值、少报覆盖。</li>
	 *   <li>选件用 best-fit（先拿不超过剩余量里最大的），避免「大件优先」在最后 0.5 件时
	 *       拿一个 1.0 件造成 0.5 的超额扣减。</li>
	 * </ul>
	 *
	 * @param poolRoots 同一 kind 的所有订单根批次；为空时退回单链
	 */
	private static int chaseForwardPooled(Session session, ServerPlayerEntity caster,
			MemorySegment.StoredObject start, int wantUnits,
			List<MemorySegment.StoredObject> poolRoots) {
		if (session == null || caster == null || start == null || wantUnits <= 0) {
			return 0;
		}
		MemorySegment.StoredObject root = effectiveBatch(session, start);
		if (root == null) {
			return 0;
		}
		String startId = root.causalId;
		ItemStack startTemplate = memoryStack(root);
		if (!startTemplate.isEmpty()) {
			// memoryStack 会打 eon_memory_copy；它不属于“物品种类”，
			// 不摘掉就会得到 minecraft:oak_log|{eon_memory_copy:1b}，
			// 与账本 Part.kind 的 minecraft:oak_log| 永远不相等，全成本恒为 0。
			CausalLedger.stripMemoryCopy(startTemplate);
		}
		String materialKind = startTemplate.isEmpty() ? "" : itemKind(startTemplate);
		if (materialKind.isEmpty()) {
			// 模板坏掉时退回旧单链逻辑，至少不会整单跳过。
			return chaseForward(session, caster, start, wantUnits);
		}
		List<MemorySegment.StoredObject> roots = new ArrayList<>();
		if (poolRoots != null) {
			for (MemorySegment.StoredObject candidateRoot : poolRoots) {
				if (candidateRoot != null && !roots.contains(candidateRoot)) {
					roots.add(candidateRoot);
				}
			}
		}
		if (!roots.contains(root)) {
			roots.add(root);
		}
		List<MemorySegment.StoredObject> nodes = descendantCrafts(session, roots);
		if (nodes.isEmpty()) {
			TraceLog.log("chaseForwardPool skip start=%s want=%d pool=%d reason=no-descendant",
					startId, wantUnits, roots.size());
			return 0;
		}
		Map<String, Double> memo = new HashMap<>();
		List<ForwardNode> candidates = new ArrayList<>();
		for (MemorySegment.StoredObject node : nodes) {
			if (node.causalId == null || node.causalId.equals(startId)) {
				continue;
			}
			double cost = materialFullCostPerUnit(materialKind, node.causalId, memo, 0);
			if (!(cost > 0D) || Double.isNaN(cost) || Double.isInfinite(cost)) {
				continue;
			}
			ItemStack template = memoryStack(node);
			if (template.isEmpty()) {
				template = templateFromCraft(node.causalId);
			}
			if (template.isEmpty()) {
				continue;
			}
			int available = availableForChase(node);
			if (available <= 0) {
				continue;
			}
			candidates.add(new ForwardNode(node, template, cost, available));
		}
		if (candidates.isEmpty()) {
			TraceLog.log("chaseForwardPool skip start=%s want=%d pool=%d nodes=%d reason=no-costed-candidate",
					startId, wantUnits, roots.size(), nodes.size());
			return 0;
		}
		double covered = 0D;
		int deducted = 0;
		StringBuilder detail = new StringBuilder();
		CausalLedger.beginForwardProbe();
		try {
			while (covered + 1e-9 < wantUnits) {
				double remaining = wantUnits - covered;
				ForwardNode best = null;
				for (ForwardNode node : candidates) {
					if (node.available <= 0 || node.cost > remaining + 1e-9) {
						continue;
					}
					if (best == null || node.cost > best.cost) {
						best = node;
					}
				}
				if (best == null) {
					// 没有一件放得进剩余量：宁可少覆盖，也不超额扣目标现实。
					break;
				}
				int take = (int) Math.floor((remaining + 1e-9) / best.cost);
				if (take <= 0) {
					break;
				}
				take = Math.min(take, best.available);
				int got = CausalLedger.removeAmountFromPresent(caster, session.target,
						best.object.causalId, best.template, take);
				if (got <= 0) {
					// 段里记着这批，但目标现实里已经不存在（木板/木棍被继续合成掉了）：
					// 置 0 后换下一件，不要把「记录峰值」当成可扣量。
					best.available = 0;
					continue;
				}
				best.available -= got;
				deducted += got;
				covered += got * best.cost;
				if (detail.length() > 0) {
					detail.append(',');
				}
				detail.append(best.object.causalId).append('x').append(got);
			}
		} finally {
			CausalLedger.endForwardProbe();
		}
		int result = Math.min(wantUnits, (int) Math.floor(covered + 1e-9));
		TraceLog.log("chaseForwardPool start=%s want=%d pool=%d candidates=%d deducted=%d covered=%.4f result=%d detail=[%s]",
				startId, wantUnits, roots.size(), candidates.size(), deducted, covered, result, detail);
		return result;
	}

	/** 这张单据还能扣多少件：账本峰值减去已扣量（目标现实里没了会在扣减时再置 0）。 */
	private static int availableForChase(MemorySegment.StoredObject node) {
		if (node == null || node.causalId == null || node.causalId.isEmpty()) {
			return 0;
		}
		int cap = recordedCount(node);
		CausalLedger.Record record = CausalLedger.record(node.causalId);
		int claimed = record == null ? 0 : record.claimedAmount;
		return Math.max(0, cap - claimed);
	}

	private static CraftLinkHit findCraftLinkOn(MemorySegment.StoredObject object) {
		if (object == null || object.craftLinks == null || object.craftLinks.isEmpty()) {
			return null;
		}
		String selfKind = null;
		ItemStack selfTemplate = memoryStack(object);
		if (!selfTemplate.isEmpty()) {
			selfKind = itemKind(selfTemplate);
		}
		for (MemorySegment.CraftLink link : object.craftLinks) {
			if (link == null || link.productCausalId == null || link.productCausalId.isEmpty()) {
				continue;
			}
			CausalLedger.Craft craft = CausalLedger.craft(link.productCausalId);
			if (craft == null) {
				// 成品单据已被 2048/120 分钟淘汰：这条链已经不可解析，跳过，不拿 part.count
				// 或 Craft.amount 猜比例，更不能返回 hit 去走坏链。
				TraceLog.log("findCraftLink craft-missing object=%s productCausalId=%s reason=evicted-or-ttl",
						object.causalId, link.productCausalId);
				continue;
			}
			for (MemorySegment.PartRef part : link.parts) {
				if (part == null) {
					continue;
				}
				// 1.19.71 清理：只认材料 id 精确匹配，删除按种类猜的旧分支。
				boolean idMatch = object.causalId != null
						&& object.causalId.equals(part.materialCausalId);
				if (!idMatch) {
					continue;
				}
				int materialAmount = part.count > 0 ? part.count : 1;
				// 比例以账本 Craft 单据里的权威消耗量为准（Craft.amount / Craft.parts[i].amount）。
				for (CausalLedger.Part cp : craft.parts) {
					if (cp != null && cp.kind != null && cp.kind.equals(part.materialKind)
							&& cp.amount > 0) {
						materialAmount = cp.amount;
						break;
					}
				}
				return new CraftLinkHit(link.productCausalId, materialAmount);
			}
			// 没有任何 PartRef 命中本材料：不猜比例，继续看下一条链。
		}
		TraceLog.log("findCraftLink miss object=%s kind=%s links=%d", object.causalId, selfKind,
				object.craftLinks.size());
		return null;
	}

	/**
	 * 只数带 MEMORY_COPY 标记的副本，用于 N10 手持材料副本结算；不数玩家原有同类。
	 *
	 * <p>持有面覆盖：主背包 36 格 + 盔甲 4 格 + 副手 1 格（PlayerInventory.size()=41，
	 * 一次遍历全覆盖）、当前光标、施术者本人末影箱。
	 *
	 * <p><b>为什么末影箱必须计入施术者持有面（1.19.66 反馈）</b>：施术者可以在记忆里打开末影箱，
	 * 把记忆副本塞进去；此时主背包/光标计数为 0，{@link #resolveCrafted} 的 baseQty 被算成 0，
	 * 整单在 {@link CausalLedger#removeAmountFromPresent} 之前就判 lost，A 组地面物四步追溯
	 * （pickedSlot → 目标本人携带 → movedWhere 记录位置 → 地面实体）根本跑不到，用户看到
	 * 「拿走了却追溯不到」。末影箱是施术者本人绑定的随身库存（跨维度跟随），与主背包同属
	 * 「施术者持有面」；这里只扫施术者本人末影箱，<b>不扫任何世界容器</b>（箱子/木桶等），
	 * 守住「不扫世界容器」红线。
	 */
	private static int countMemoryCopiesByKind(ServerPlayerEntity player, String kind) {
		if (player == null || kind == null || kind.isEmpty()) {
			return 0;
		}
		int count = countMemoryCopiesIn(player.getInventory(), kind);

		try {
			ItemStack cursor = player.currentScreenHandler.getCursorStack();
			if (cursor != null && !cursor.isEmpty() && CausalLedger.isMemoryCopy(cursor)
					&& itemKind(cursor).equals(kind)) {
				count += cursor.getCount();
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		try {
			// 施术者本人末影箱：记忆里塞进去的副本同样算「持有」，理由见方法 Javadoc。
			count += countMemoryCopiesIn(player.getEnderChestInventory(), kind);
		} catch (Throwable ignored) {
			// 末影箱未就绪时忽略，不阻断结算
		}
		return count;
	}

	/** 数单个 Inventory（PlayerInventory 主背包/盔甲/副手，或施术者末影箱）里同类记忆副本总数。 */
	private static int countMemoryCopiesIn(Inventory inventory, String kind) {
		if (inventory == null) {
			return 0;
		}
		int count = 0;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && CausalLedger.isMemoryCopy(stack) && itemKind(stack).equals(kind)) {
				count += stack.getCount();
			}
		}
		return count;
	}

	/** 施术者四个持有面里所有带 MEMORY_COPY 的副本，按物品种类汇总。 */
	private static Map<String, Integer> heldMemoryKindCounts(ServerPlayerEntity player) {
		Map<String, Integer> counts = new HashMap<>();
		if (player == null) {
			return counts;
		}
		countMemoryKindIn(counts, player.getInventory());
		try {
			ItemStack cursor = player.currentScreenHandler.getCursorStack();
			if (cursor != null && !cursor.isEmpty() && CausalLedger.isMemoryCopy(cursor)) {
				ItemStack probe = cursor.copy();
				CausalLedger.stripMemoryCopy(probe);
				counts.merge(itemKind(probe), cursor.getCount(), Integer::sum);
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		try {
			countMemoryKindIn(counts, player.getEnderChestInventory());
		} catch (Throwable ignored) {
			// 末影箱未就绪时忽略，不阻断结算
		}
		return counts;
	}

	private static void countMemoryKindIn(Map<String, Integer> counts, Inventory inventory) {
		if (inventory == null) {
			return;
		}
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || !CausalLedger.isMemoryCopy(stack)) {
				continue;
			}
			ItemStack probe = stack.copy();
			CausalLedger.stripMemoryCopy(probe);
			counts.merge(itemKind(probe), stack.getCount(), Integer::sum);
		}
	}

	/** 批次对象的物品种类；先摘掉 eon_memory_copy，避免与账本 Part.kind 带标不一致。 */
	private static String objectKind(MemorySegment.StoredObject object) {
		ItemStack template = memoryStack(object);
		if (template.isEmpty()) {
			return null;
		}
		CausalLedger.stripMemoryCopy(template);
		return itemKind(template);
	}

	/**
	 * v17（1.20.13）：结算前把「实际拿在手里的记忆副本」与 takeOrders 对账。
	 *
	 * <p>1.20.12 实测：双箱 6 个原木 + 地面 5 个原木，施术者背包最终只有 5 个原木；
	 * 容器根的取走订单没有写进 takeOrders，settleItems 只结算了地面一条链，
	 * 另外 6 个原木的副本在退出时被 purge 掉。容器 GUI（尤其 54 槽双箱）的取走路径
	 * 不应成为结算的唯一入口：退出前以「实际持有副本」为准补订单，才能保证
	 * 「拿了多少就结算多少」，不依赖某一条 GUI 事件是否漏报。
	 *
	 * <p>只补「持有量 - 已下单量」的差额，且每个根批次用 recordedCount 封顶；
	 * 因此不会凭空多结算，也不会把玩家原有同类物品算进去。
	 */
	private static void reconcileHeldOrders(Session session, ServerPlayerEntity caster) {
		if (session == null || caster == null
				|| (session.target != null && session.target.equals(session.caster))) {
			return;
		}
		Map<String, Integer> held = heldMemoryKindCounts(caster);
		if (held.isEmpty()) {
			return;
		}
		Map<String, Integer> ordered = new HashMap<>();
		for (Map.Entry<String, Integer> entry : session.takeOrders.entrySet()) {
			MemorySegment.StoredObject object = findObject(session, entry.getKey());
			String kind = objectKind(object);
			if (kind != null && !kind.isEmpty()) {
				ordered.merge(kind, Math.max(0, entry.getValue()), Integer::sum);
			}
		}
		for (Map.Entry<String, Integer> entry : held.entrySet()) {
			String kind = entry.getKey();
			int deficit = entry.getValue() - ordered.getOrDefault(kind, 0);
			if (deficit <= 0) {
				continue;
			}
			List<MemorySegment.StoredObject> candidates = new ArrayList<>();
			for (MemorySegment.StoredObject object : session.objects) {
				if (object == null || object.missing || "ghost_slot".equals(object.source)) {
					continue;
				}
				if (!kind.equals(objectKind(object))) {
					continue;
				}
				ItemStack probe = memoryStack(object);
				if (!probe.isEmpty() && !CausalLedger.ghostTypeOf(probe).isEmpty()) {
					continue;
				}
				int cap = Math.max(0, recordedCount(object)
						- session.takeOrders.getOrDefault(object.causalId, 0));
				if (cap > 0) {
					candidates.add(object);
				}
			}
			candidates.sort((a, b) -> {
				int bySource = Integer.compare(orderSourcePriority(a.source), orderSourcePriority(b.source));
				if (bySource != 0) {
					return bySource;
				}
				int capA = recordedCount(a) - session.takeOrders.getOrDefault(a.causalId, 0);
				int capB = recordedCount(b) - session.takeOrders.getOrDefault(b.causalId, 0);
				return Integer.compare(capB, capA);
			});
			for (MemorySegment.StoredObject candidate : candidates) {
				int cap = Math.max(0, recordedCount(candidate)
						- session.takeOrders.getOrDefault(candidate.causalId, 0));
				int take = Math.min(deficit, cap);
				if (take <= 0) {
					continue;
				}
				addTakeOrder(session, candidate.causalId, take);
				int after = session.takeOrders.getOrDefault(candidate.causalId, 0);
				TraceLog.log("settle reconcile kind=%s held=%d ordered=%d add=%d root=%s source=%s now=%d",
						kind, entry.getValue(), ordered.getOrDefault(kind, 0), take,
						candidate.causalId, candidate.source, after);
				deficit -= take;
				ordered.merge(kind, take, Integer::sum);
				if (deficit <= 0) {
					break;
				}
			}
			if (deficit > 0) {
				TraceLog.log("settle reconcile unresolved kind=%s held=%d deficit=%d",
						kind, entry.getValue(), deficit);
			}
		}
	}

	private static int orderSourcePriority(String source) {
		if ("container".equals(source)) {
			return 0;
		}
		if ("ground".equals(source)) {
			return 1;
		}
		if ("craft".equals(source)) {
			return 2;
		}
		if ("carried".equals(source)) {
			return 3;
		}
		return 4;
	}

	/**
	 * v16（1.20.7）：按 itemKind 汇总本次结算的所有订单根批次。
	 *
	 * <p>目标可能从箱子拿 5 个原木、地上捡 5 个原木，再把这 10 个混着合成；
	 * 两条链的成品互相交叉。结算第一条链时就要把同 kind 的另一条链一起放进候选池，
	 * 否则先结算的链会把交叉成品全拿走，后结算的链只剩自己那半，报出缺口。
	 */
	private static Map<String, List<MemorySegment.StoredObject>> poolRootsByKind(Session session) {
		Map<String, List<MemorySegment.StoredObject>> pools = new HashMap<>();
		if (session == null || session.takeOrders == null) {
			return pools;
		}
		for (String key : session.takeOrders.keySet()) {
			MemorySegment.StoredObject object = findObject(session, key);
			if (object == null || "ghost_slot".equals(object.source)) {
				continue;
			}
			ItemStack template = memoryStack(object);
			if (template.isEmpty()) {
				continue;
			}
			String kind = itemKind(template);
			if (kind == null || kind.isEmpty()) {
				continue;
			}
			MemorySegment.StoredObject root = effectiveBatch(session, object);
			if (root == null || root.causalId == null || root.causalId.isEmpty()) {
				continue;
			}
			List<MemorySegment.StoredObject> roots = pools.computeIfAbsent(kind, k -> new ArrayList<>());
			boolean seen = false;
			for (MemorySegment.StoredObject existing : roots) {
				if (existing == root || root.causalId.equals(existing.causalId)) {
					seen = true;
					break;
				}
			}
			if (!seen) {
				roots.add(root);
			}
		}
		return pools;
	}

	private static int[] settleItems(Session session, ServerPlayerEntity caster) {
		int taken = 0;
		int lost = 0;
		// v17：先按实际持有副本补齐漏记的取走订单（双箱 GUI 路径等），再结算。
		reconcileHeldOrders(session, caster);
		Map<String, List<MemorySegment.StoredObject>> poolRoots = poolRootsByKind(session);
		StringBuilder orderDump = new StringBuilder();
		for (Map.Entry<String, Integer> order : session.takeOrders.entrySet()) {
			if (orderDump.length() > 0) {
				orderDump.append(',');
			}
			orderDump.append(order.getKey()).append('=').append(order.getValue());
		}
		StringBuilder poolDump = new StringBuilder();
		for (Map.Entry<String, List<MemorySegment.StoredObject>> pool : poolRoots.entrySet()) {
			if (poolDump.length() > 0) {
				poolDump.append(',');
			}
			poolDump.append(pool.getKey()).append(':').append(pool.getValue().size());
		}
		StringBuilder heldDump = new StringBuilder();
		for (Map.Entry<String, Integer> held : heldMemoryKindCounts(caster).entrySet()) {
			if (heldDump.length() > 0) {
				heldDump.append(',');
			}
			heldDump.append(held.getKey()).append('=').append(held.getValue());
		}
		TraceLog.log("settleItems start orders=[%s] held=[%s] pools=[%s]",
				orderDump, heldDump, poolDump);
		for (Map.Entry<String, Integer> order : new LinkedHashMap<>(session.takeOrders).entrySet()) {
			// 逐条隔离：单条订单坏数据（如非法 itemId 解析、某步账本异常）只跳过该条并 warn，不拖垮整批结算。
			try {
			String causalId = order.getKey();
			MemorySegment.StoredObject object = findObject(session, causalId);
			if (object == null) {
				lost += Math.max(0, order.getValue());
				CausalLedger.markShortfall(causalId, Math.max(0, order.getValue()),
						"记忆对象不在当前段（可能被可见性过滤/对象上限截断），无法定位父单据");
				continue;
			}
			int orderQty = Math.min(Math.max(0, order.getValue()), recordedCount(object));
			if (orderQty <= 0) {
				continue;
			}
			// 鬼槽夺来的驾驭物不走普通数量结算：按鬼槽等级剥离并补发，逻辑保持 1.19.63。
			if ("ghost_slot".equals(object.source)) {
				ItemStack ghostTemplate = memoryStack(object);
				if (ghostTemplate.isEmpty()) {
					continue;
				}
				int level = CausalLedger.removeFromPresent(caster, session.target, causalId, ghostTemplate);
				if (level >= 0) {
					ItemStack grant = ghostTemplate.copy();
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
			// 反馈2：地面鬼物（1.19.65 起地面对象统一 ground:<dim>#<entityUUID> 主键，
			// ghostType 非空）走专门剥离分支，不进下面 resolveCrafted 的普通数量链：
			// 它是“一只”驾驭物，不能被当成普通物品按数量扣、按 craftLinks 比例折算。
			// 调 A 组四参 stripGhostOfType：同类型多只视为等价，直接挑一只（优先鬼槽，
			// 其次主背包，最后末影箱），成功时给本条 ground 记录（causalId）打 claimed，
			// 避免同一段记忆第二次入侵重复剥离、同一只鬼被带出两次。
			if ("ground".equals(object.source)) {
				ItemStack groundGhostTemplate = memoryStack(object);
				String groundGhostType = groundGhostTemplate.isEmpty()
						? "" : CausalLedger.ghostTypeOf(groundGhostTemplate);
				if (!groundGhostType.isEmpty()) {
					ServerPlayerEntity groundGhostTarget = session.target == null ? null
							: caster.getServer().getPlayerManager().getPlayer(session.target);
					int stripLevel = -1;
					if (groundGhostTarget != null) {
						stripLevel = CausalLedger.stripGhostOfType(groundGhostTarget,
								groundGhostType, caster.getServer(), causalId);
					}
					if (stripLevel >= 0) {
						// 剥离成功：补发 1 只无标鬼眼（等级>0 写回 StoredLevel），与鬼槽分支同口径。
						ItemStack grant = groundGhostTemplate.copy();
						grant.setCount(1);
						CausalLedger.stripMemoryCopy(grant);
						if (stripLevel > 0) {
							setStoredLevel(grant, stripLevel);
						}
						session.pendingGrants.add(grant);
						taken++;
					} else {
						// -1：目标不在线、身上/背包/末影箱都已经没有该类型鬼，或该 causalId
						// 已结算过；记缺口并在退出消息提示，不阻断退出。
						lost++;
						CausalLedger.markShortfall(causalId, 1,
								"ghost-strip-failed：目标身上已找不到该类型鬼（或目标不在线/已结算）");
					}
					continue;
				}
			}
			// N10：只认 craftLinks 比例换算；v9 的 craftedInto 单链已于 1.19.71 删除。
			CraftedOrder crafted = resolveCrafted(session, object, orderQty, caster);
			int qty = crafted.qty;
			if (qty <= 0) {
				if (crafted.heldQty > 0) {
					// 防御性分支（按当前 resolveCrafted 比例数学上不可达：baseQty>0 时成品件数至少 1）：
					// 施术者四个持有面（背包/盔甲副手/光标/末影箱）确实有副本，折算件数却为 0。
					// 不能静默 lost 并在 removeAmountFromPresent 之前 continue——否则 A 组地面普通物
					// 的四步追溯（pickedSlot→目标本人携带→movedWhere→地面实体）跑不到。
					// 至少按 1 件继续走目标追溯；若目标也扣不到，由 A 组 markShortfall 给具体原因。
					qty = 1;
				} else {
					// 所有持有面都没有该记忆副本（已用掉/丢掉/被合成/塞进不扫的世界容器）：
					// 手里确实没有，按契约不扣目标现实。v15（1.20.6）不再记 lost：
					// 同一 kind 的副本可能已经被另一张单据（比如同一段里先结算的地面/容器批次）
					// 正常消耗并转正，这里再加 lost 会凭空多报一条「收回 N 件复制品」。
					TraceLog.log("settleItems skip causalId=%s reason=no-held-copy order=%d heldKind=%s",
							causalId, orderQty, crafted.heldKind);
					continue;
				}
			}
			// 成品模板：优先成品批次；成品对象不在段内时用 Craft 单据的 itemId 重建一个 1 件模板。
			ItemStack template = crafted.object == null ? ItemStack.EMPTY : memoryStack(crafted.object);
			String deductCausalId = crafted.productCausalId != null && !crafted.productCausalId.isEmpty()
					? crafted.productCausalId : causalId;
			if (template.isEmpty() && crafted.craftChain) {
				CausalLedger.Craft craft = CausalLedger.craft(deductCausalId);
				if (craft != null && craft.itemId != null && !craft.itemId.isEmpty()) {
					try {
						// new Identifier 对非法字符会抛；单条坏 itemId 跳过模板重建，不影响其他订单。
						ItemStack rebuilt = new ItemStack(Registries.ITEM.get(new Identifier(craft.itemId)));
						if (!rebuilt.isEmpty()) {
							template = rebuilt;
						}
					} catch (RuntimeException badItemId) {
						ExistenceOrNothingness.LOGGER.warn(
								"[记忆] settleItems 跳过坏 itemId 模板重建 causalId={} itemId={}",
								deductCausalId, craft.itemId, badItemId);
					}
				}
			}
			if (template.isEmpty()) {
				// 连模板都没有（坏数据）：按实际手持种类收回副本，避免带标物品残留。
				if (crafted.heldKind != null) {
					removeKindFromPlayer(caster, crafted.heldKind, crafted.heldQty);
				}
				lost += qty;
				CausalLedger.markShortfall(deductCausalId, qty,
						"缺少成品模板：成品对象与 Craft 单据都取不到 itemId，无法按父单据回扣");
				continue;
			}
			// 扣目标现实：craft 单据内部会先扣成品、再按比例回扣材料（A 组证据型回扣，不跨位置兜底）。
			int removed = CausalLedger.removeAmountFromPresent(caster, session.target,
					deductCausalId, template, qty);
			if (crafted.craftChain && crafted.heldKind != null
					&& !crafted.heldKind.equals(itemKind(template))) {
				// 施术者手持的是材料副本：qty 是 heldQty 件材料折算后的成品件数，
				// 故按 heldQty/qty 反推被目标覆盖的材料件数（比例唯一来自 Craft 单据，
				// v9 的 recordedCount 跳数旧链已于 1.19.71 删除）。
				int coveredMaterial = Math.min(crafted.heldQty,
						(int) Math.floor((double) removed * crafted.heldQty / Math.max(1, crafted.qty)));
				// v13：一级成品也被继续合成掉了（原木→木板→木镐/箱子/门…），单据链与成品兜底
				// 同时判 no-output。顺着材料批次的全部下游做多级正向追溯，把剩下的材料件数补齐。
				if (coveredMaterial < crafted.heldQty) {
					int extra = chaseForwardPooled(session, caster, object,
							crafted.heldQty - coveredMaterial, poolRoots.get(crafted.heldKind));
					if (extra > 0) {
						coveredMaterial = Math.min(crafted.heldQty, coveredMaterial + extra);
						// 冲销一级成品单据上先前记的缺口（按材料→成品比例换算回成品件数）。
						CausalLedger.resolveShortfall(deductCausalId, (int) Math.ceil(
								(double) extra * crafted.qty / Math.max(1, crafted.heldQty)));
					}
				}
				// v15（1.20.6）：追完合成链还有余量，目标可能只是把剩下那几件留在背包里。
				// 先按 carried 续链的拾取证据直接扣本人持有面；扣到了就不再当“丢失复制品”收走。
				if (coveredMaterial < crafted.heldQty) {
					MemorySegment.StoredObject materialBatch = findCarriedContinuation(session, object);
					if (materialBatch != null) {
						int extraOwn = CausalLedger.removeAmountFromPresent(caster, session.target,
								materialBatch.causalId, memoryStack(materialBatch),
								crafted.heldQty - coveredMaterial);
						if (extraOwn > 0) {
							coveredMaterial = Math.min(crafted.heldQty, coveredMaterial + extraOwn);
						}
					}
				}
				if (coveredMaterial > 0) {
					acceptMemoryKind(session, caster, crafted.heldKind, coveredMaterial);
					taken += coveredMaterial;
				}
				int leftover = crafted.heldQty - coveredMaterial;
				if (leftover > 0) {
					removeKindFromPlayer(caster, crafted.heldKind, leftover);
					lost += leftover;
				}
			} else {
				// 手持的就是成品副本（或无合成链）：按成品种类转换/收回，只动 MEMORY_COPY。
				String kind = itemKind(template);
				int settled = removed;
				if (crafted.craftChain && removed < qty) {
					// v13：拿的是成品副本，但它在现实里也被继续合成掉了（木板→箱子→…）：
					// 同样沿它自己的下游单据多级正向追。
					MemorySegment.StoredObject productObj = crafted.object != null
							? crafted.object : findObject(session, deductCausalId);
					int extra = chaseForward(session, caster, productObj, qty - removed);
					if (extra > 0) {
						settled = Math.min(qty, removed + extra);
						CausalLedger.resolveShortfall(deductCausalId, settled - removed);
					}
				}
				if (settled > 0) {
					acceptMemoryKind(session, caster, kind, settled);
					if (settled < qty) {
						removeKindFromPlayer(caster, kind, qty - settled);
						lost += qty - settled;
					}
					taken += settled;
				} else {
					removeKindFromPlayer(caster, kind, qty);
					lost += qty;
				}
			}
			} catch (Throwable orderEx) {
				ExistenceOrNothingness.LOGGER.warn(
						"[记忆] settleItems 跳过单条坏订单 causalId={}", order.getKey(), orderEx);
			}
		}
		// destroyItems 需要知道同一批次已经按订单拿走多少（N-3：不然拆箱会吃到已取走的那部分）。
		session.takenCounts.putAll(session.takeOrders);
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
			// N10：掉线不扣目标现实，只收回施术者持有面（背包/盔甲副手/光标/本人末影箱）里的记忆复制品。
			// resolveCrafted 的 heldQty 已含末影箱计数，removeKindFromPlayer 也已覆盖末影箱，
			// 故这里无需另写末影箱循环；先按实际手持种类（材料）收回，若材料在记忆里被合成成成品，再补收成品种类。
			CraftedOrder crafted = resolveCrafted(session, object, Math.max(0, order.getValue()), caster);
			if (crafted.heldKind != null && crafted.heldQty > 0) {
				removeKindFromPlayer(caster, crafted.heldKind, crafted.heldQty);
			}
			if (crafted.object != null) {
				ItemStack template = memoryStack(crafted.object);
				if (!template.isEmpty()) {
					String productKind = itemKind(template);
					if (crafted.heldKind == null || !productKind.equals(crafted.heldKind)) {
						removeKindFromPlayer(caster, productKind, crafted.qty);
					}
				}
			}
		}
		session.takeOrders.clear();
		// N8：grantPending 统一由 finish/discard 在 purge 之前调用，这里不再补发，避免顺序颠倒。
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
			// N-3：封顶要扣掉「同一批次已经按订单拿走」的数量，否则拆箱会连已取走的一起扣，
			// 在共享箱被补货的场景里就会吃掉别人刚放进去的同种货。
			int alreadyTaken = session.takenCounts.getOrDefault(order.getKey(), 0);
			int qty = Math.min(Math.max(0, order.getValue()),
					Math.max(0, recordedCount(object) - alreadyTaken));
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
		MemorySegment.StoredObject indexed = session.objectIndex.get(causalId);
		if (indexed != null) {
			return indexed;
		}
		for (MemorySegment.StoredObject object : session.objects) {
			if (causalId.equals(object.causalId)) {
				session.objectIndex.put(causalId, object);
				return object;
			}
		}
		return null;
	}
	/** 记录时的总量；结算订单不能按“目标现在还剩多少”截断，否则目标先拿光就会变成双份。 */
	private static int recordedCount(MemorySegment.StoredObject object) {
		if (object == null) {
			return 0;
		}
		// v12：用整段峰值而不是 initialCount。地面 4 只原木被原版合并成 1 只后
		// initialCount 仍是 1、真实件数 4 记在 changes 里；用 initialCount 封顶
		// 就是用户实测的「丢四个只出一个」。峰值是这一批真实存在过的最大件数，
		// 不会超过现实里曾经有过的量，防刷不变量仍然成立。
		if (object.initialCount >= 0 || !object.changes.isEmpty()) {
			return object.peakCount();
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
		// 1.19.66：末影箱同属施术者持有面（见 countMemoryCopiesByKind 的 Javadoc）。
		// 追溯成功时，塞在本人末影箱里的副本也要摘标转真并留在末影箱；否则它仍带 MEMORY_COPY，
		// 会被随后 purgeAllMemoryCopies 的末影箱兜底清掉，造成「目标已扣、施术者却没拿到」。
		if (left > 0) {
			try {
				// 用 EnderChestInventory 具体类型（SimpleInventory 子类）才能调 addStack：
				// 1.20.1 的 Inventory 接口没有 insertStack，只有 PlayerInventory 自带该方法。
				var ender = player.getEnderChestInventory();
				for (int i = 0; i < ender.size() && left > 0; i++) {
					ItemStack stack = ender.getStack(i);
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
					if (stack.isEmpty()) {
						// 原槽已清空：直接把摘标后的真品放回同一槽，位置不变。
						ender.setStack(i, real);
					} else {
						// 只剩一半：另一叠找空位/可堆位；塞不下时先记补发，不丢在记忆世界。
						ItemStack leftover = ender.addStack(real);
						if (leftover != null && !leftover.isEmpty() && session != null) {
							session.pendingGrants.add(leftover);
						}
					}
					left -= take;
				}
				ender.markDirty();
			} catch (Throwable ignored) {
				// 末影箱未就绪时忽略，剩余数量留给 purgeAllMemoryCopies 兜底
			}
		}
		return amount - left;
	}

	/**
	 * 从施术者背包（含盔甲/副手）/光标/本人末影箱里收回指定数量的记忆复制品
	 * （失败回滚、部分追溯、掉线清理）。
	 *
	 * <p>只动带 {@link CausalLedger#MEMORY_COPY} 标记的堆。以前这里按种类删，
	 * 施术者原本就带着的同类物品会先被吃掉：进了记忆借走 3 个面包，回滚却扣了自己那 5 个。
	 * 1.19.66 起末影箱与计数口径 {@link #countMemoryCopiesByKind} 对齐：计数含末影箱，
	 * 收回也必须覆盖末影箱，否则 heldQty 含末影箱而实际删不掉。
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
		// 1.19.66：末影箱同属施术者持有面，与 countMemoryCopiesByKind 的计数口径对齐。
		if (left > 0) {
			try {
				Inventory ender = player.getEnderChestInventory();
				for (int i = 0; i < ender.size() && left > 0; i++) {
					ItemStack stack = ender.getStack(i);
					if (stack.isEmpty() || !CausalLedger.isMemoryCopy(stack)
							|| !itemKind(stack).equals(kind)) {
						continue;
					}
					int take = Math.min(left, stack.getCount());
					stack.decrement(take);
					if (stack.isEmpty()) {
						ender.setStack(i, ItemStack.EMPTY);
					}
					left -= take;
				}
				ender.markDirty();
			} catch (Throwable ignored) {
				// 末影箱未就绪时忽略，剩余数量留给 purgeAllMemoryCopies 兜底
			}
		}
		return amount - left;
	}

	private static void setStoredLevel(ItemStack stack, int level) {
		if (stack == null || stack.isEmpty() || level <= 0) {
			return;
		}
		stack.getOrCreateNbt().putInt("StoredLevel", level);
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

	/**
	 * 在现实世界指定位置生成「本体壳」并登记到 session.bodyId。
	 *
	 * <p>统一入口：enter 首次生成与非玩家来源击杀后的原位重建都走这里，保证：
	 * <ul>
	 *   <li>打 {@link EchoEntity#setMemoryBody(boolean)} 标记，{@link EchoEntity#isMemoryReplay} 为 true；</li>
	 *   <li>血量兜底到 ≥1：驾驭厉鬼 / 鬼相化相 / 无我爆发把最大生命压到 0 / 负数 / NaN 时，
	 *       用施术者当前血量（&gt;0）或 20 兜底，壳不会生成即死；</li>
	 *   <li>{@code copyEquipmentFrom(caster, true)} 跳过主 / 副手 BaseGhostEyeItem，其余四槽照旧；</li>
	 *   <li>AI 关闭、静默、持久、不掉装备、不传导伤害、带「〔本体〕」名字。</li>
	 * </ul>
	 *
	 * @return 生成的壳；实体类型创建失败或 spawn 失败返回 null（不写 bodyId）
	 */
	private static EchoEntity spawnMemoryBody(Session session, ServerPlayerEntity caster,
			ServerWorld back, double x, double y, double z, float yaw) {
		EchoEntity body = ModEntities.ECHO.create(back);
		if (body == null) {
			return null;
		}
		body.refreshPositionAndAngles(x, y, z, yaw, 0.0F);
		body.setAiDisabled(true);
		body.setSilent(true);
		body.setPersistent();
		body.setMemoryBody(true);
		body.setTargetPlayer(caster.getUuid(), caster.getName().getString());
		body.copyEquipmentFrom(caster, true);
		body.setForwardDamage(false);
		for (EquipmentSlot slot : EquipmentSlot.values()) {
			body.setEquipmentDropChance(slot, 0.0f);
		}
		body.setCustomName(Text.literal("〔本体〕").append(caster.getDisplayName()));
		body.setCustomNameVisible(true);
		// 血量兜底：max<=0/NaN 时用当前血量，再不行用 20；最后夹到 >=1，永不为 0。
		double max = caster.getMaxHealth();
		if (!(max > 0.0D)) {
			max = caster.getHealth() > 0.0F ? caster.getHealth() : 20.0D;
		}
		max = Math.max(1.0D, max);
		var maxHealth = body.getAttributeInstance(EntityAttributes.GENERIC_MAX_HEALTH);
		if (maxHealth != null) {
			maxHealth.setBaseValue(max);
		}
		body.setHealth((float) max);
		if (!back.spawnEntity(body)) {
			// 位置被占等原因 spawn 失败：丢掉未入世界的实体，避免泄漏。
			body.discard();
			return null;
		}
		session.bodyId = body.getUuid();
		return body;
	}

	/** 本体壳是否已进入死亡态（1.20.1 的 isDead() 等价 getHealth()<=0；后两个条件兜底死亡动画期）。 */
	private static boolean isMemoryBodyDead(EchoEntity echo) {
		return echo.isDead() || echo.getHealth() <= 0.0F || echo.deathTime > 0;
	}

	/**
	 * 非玩家来源（鬼域 AOE / 招鬼 / 化相 / 自己技能误伤 / 环境 / setHealth 抹除）打死壳后：
	 * 不弹人、不反噬，直接在原位重凝一具新壳，保证不留下尸体、会话继续。
	 *
	 * <p>选「重建」而非「原地复活」：LivingEntity.onDeath 已在致死伤害内同步执行
	 * （dead=true、pose=DYING、status 3 死亡状态包、drop 结算），原地 setHealth 无法复位
	 * private dead 标志与客户端死亡动画残留；重建是全新实体，死亡状态零残留，且复用
	 * {@link #spawnMemoryBody} 的同一套标记 / 装备 / 血量兜底。
	 */
	private static void rebuildMemoryBody(Session session, ServerPlayerEntity caster,
			ServerWorld back, EchoEntity oldBody) {
		double x;
		double y;
		double z;
		float yaw;
		if (oldBody != null) {
			x = oldBody.getX();
			y = oldBody.getY();
			z = oldBody.getZ();
			yaw = oldBody.getYaw();
			try {
				oldBody.discard();
			} catch (Throwable ignored) {
				// 旧壳已死，discard 失败也不阻断重建
			}
		} else if (session.returnPos != null) {
			x = session.returnPos.x;
			y = session.returnPos.y;
			z = session.returnPos.z;
			yaw = caster.getYaw();
		} else {
			x = caster.getX();
			y = caster.getY();
			z = caster.getZ();
			yaw = caster.getYaw();
		}
		EchoEntity fresh = spawnMemoryBody(session, caster, back, x, y, z, yaw);
		if (fresh == null) {
			// 类型创建 / spawn 失败：清空 bodyId，避免下一 tick 反复拿到已 discard 的死壳；会话继续。
			session.bodyId = null;
			ExistenceOrNothingness.LOGGER.warn("[记忆] 本体壳重建失败，会话继续但现实无壳 caster={}",
					session.caster);
		} else {
			ExistenceOrNothingness.LOGGER.warn(
					"[记忆] 本体壳被非玩家来源击杀，已原位重建（不弹人/不反噬）caster={} old={} new={}",
					session.caster,
					oldBody == null ? null : oldBody.getUuid(),
					fresh.getUuid());
		}
	}

	/**
	 * 丢弃现实本体壳并把 bodyId 置空；幂等、吞异常，保证收尾不被打断。
	 *
	 * <p>调用顺序要求“先把玩家传送回原世界 → 再清壳”：玩家回到 returnPos 会自然加载壳所在区块，
	 * 此时 {@code getEntity(bodyId)} 才能查到。若仍查不到（区块未加载/实体管理器尚未索引），
	 * 按 bodyId 做一次兜底：强制加载 returnPos 所在区块后重查，再用范围查询扫一遍；
	 * 找到就 discard（比清标记更彻底），discard 失败则退化为清掉 mod 持久化标记并 warn。
	 * 最终仍找不到时记 warn（含 bodyId/区块坐标），绝不在静默中留下跨重启残留。
	 */
	private static void discardMemoryBody(Session session, ServerWorld back) {
		if (session == null || session.bodyId == null) {
			return;
		}
		UUID bodyId = session.bodyId;
		// 先摘 id：保证只清一次，后续任何异常都不会重复处理同一个壳。
		session.bodyId = null;
		if (back == null) {
			ExistenceOrNothingness.LOGGER.warn(
					"[记忆] 本体壳清理跳过：原世界句柄为空 bodyId={} caster={}", bodyId, session.caster);
			return;
		}
		Entity body = findMemoryBody(back, bodyId, session);
		if (body == null) {
			// 强制加载后仍查不到：壳要么已被移除（不会再落盘），要么区块加载失败。
			// 这里无法对未加载实体清标记，明确 warn 并给出坐标，便于人工/后续启动清理核对。
			String chunk = session.returnPos == null ? "unknown"
					: (MathHelper.floor(session.returnPos.x) >> 4) + ","
					+ (MathHelper.floor(session.returnPos.z) >> 4);
			ExistenceOrNothingness.LOGGER.warn(
					"[记忆] 本体壳未找到（可能已随区块卸载且加载失败）bodyId={} caster={} chunk={}，请确认无跨重启残留",
					bodyId, session.caster, chunk);
			return;
		}
		try {
			body.discard();
			return;
		} catch (Throwable discardEx) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 本体壳 discard 失败，尝试 remove 兜底 bodyId={}",
					bodyId, discardEx);
		}
		try {
			body.remove(Entity.RemovalReason.DISCARDED);
			return;
		} catch (Throwable removeEx) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 本体壳 remove 也失败，退化为清持久化标记 bodyId={}",
					bodyId, removeEx);
		}
		// 最后兜底：清掉 mod 自己的“本体壳”持久化标记（EchoEntity.MemoryBody NBT），
		// 让它不再被当作本体壳；vanilla setPersistent 的私有标记无公开清除 API，
		// 但实体已被标记移除/区块卸载时不会再作为正常壳参与逻辑。
		if (body instanceof EchoEntity echo) {
			try {
				echo.setMemoryBody(false);
			} catch (Throwable ignored) {
				// 标记清除失败也不阻断收尾。
			}
		}
	}

	/**
	 * 按 bodyId 查找本体壳：先查已加载实体；找不到则强制加载 returnPos 所在区块后重查，
	 * 再用范围查询兜底。任何一步异常都吞掉并返回 null（由调用方 warn）。
	 */
	private static Entity findMemoryBody(ServerWorld back, UUID bodyId, Session session) {
		try {
			Entity direct = back.getEntity(bodyId);
			if (direct != null) {
				return direct;
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] getEntity 查本体壳异常 bodyId={}", bodyId, t);
		}
		// 区块未加载：按壳的出生位置（=进入时玩家位置 returnPos）强制加载所在区块。
		if (session.returnPos != null) {
			try {
				int chunkX = MathHelper.floor(session.returnPos.x) >> 4;
				int chunkZ = MathHelper.floor(session.returnPos.z) >> 4;
				back.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 兜底加载本体壳所在区块失败 bodyId={}", bodyId, t);
			}
			try {
				Entity afterLoad = back.getEntity(bodyId);
				if (afterLoad != null) {
					return afterLoad;
				}
			} catch (Throwable ignored) {
				// 继续走范围扫描。
			}
			// 范围查询兜底：实体管理器在区块加载后可能尚未完成索引，用 Box 直接扫已加载实体。
			try {
				double r = 64.0D;
				Box box = new Box(session.returnPos.x - r, session.returnPos.y - r, session.returnPos.z - r,
						session.returnPos.x + r, session.returnPos.y + r, session.returnPos.z + r);
				for (EchoEntity echo : back.getEntitiesByClass(EchoEntity.class, box,
						e -> bodyId.equals(e.getUuid()))) {
					return echo;
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 范围扫描本体壳异常 bodyId={}", bodyId, t);
			}
		}
		return null;
	}

	/**
	 * 临时维度释放的“只调一次”守卫。{@link MemoryDimension#release} 非幂等
	 * （会重复传送玩家、重复关闭 chunk manager、重复删目录），这里先把 session.handle 摘空，
	 * 再释放；finish/discard/enter 回滚任一路径调用都不会二次释放。
	 */
	private static void releaseDimensionOnce(Session session) {
		if (session == null || session.handle == null) {
			return;
		}
		MemoryDimension.Handle handle = session.handle;
		session.handle = null;
		try {
			MemoryDimension.release(handle);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 临时维度释放异常 caster={}", session.caster, t);
		}
	}

	private static void finish(Session session, ServerPlayerEntity caster, boolean resolve) {
		int taken = 0;
		int lost = 0;
		int destroyed = 0;
		try {
			// 先关掉可能开着的容器界面：vanilla 关屏会把光标上的物品退回背包，
			// 这样结算/收回才能覆盖光标里的记忆副本；也避免带着 GUI 跨维度。
			try {
				caster.closeHandledScreen();
			} catch (Throwable ignored) {
				// 界面已关闭时忽略
			}
			// 结算单独隔离：结算抛异常不阻断后续传送/补发/清理/释放。
			try {
				if (resolve) {
					// 退出前再对一次容器：玩家可能在最后一 tick 打开箱子拿了东西。
					List<MemoryContainerView> views = uniqueContainerViews(session);
					tickMemoryContainers(session, caster, views,
							findOpenContainerView(session, caster, views), true);
					int[] result = settleItems(session, caster);
					taken = result[0];
					lost = result[1];
					destroyed = destroyItems(session, caster);
				} else {
					purgeSessionItems(session, caster);
				}
			} catch (Throwable settleEx) {
				ExistenceOrNothingness.LOGGER.warn(
						"[记忆] finish 退出结算异常，按已结算部分继续收尾 caster={}", session.caster, settleEx);
			}
			ServerPlayerEntity target = session.target == null ? null
					: caster.getServer().getPlayerManager().getPlayer(session.target);

			ServerWorld back = caster.getServer().getWorld(session.returnDim);
			if (back == null) {
				back = caster.getServer().getOverworld();
			}
			// 清理链每一步独立 try/catch：任一环节异常不阻断后续环节。
			// 1) 先传送回原维度原位置并恢复隐身；玩家回到 returnPos 会自然加载本体壳所在区块，
			//    为第 5 步“先传送后清壳”创造条件（保持“玩家回到原世界”语义不变）。
			try {
				if (back != null) {
					caster.teleport(back, session.returnPos.x, session.returnPos.y, session.returnPos.z,
							session.yaw, session.pitch);
				}
				caster.setInvisible(session.wasInvisible);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 传送回原维度失败 caster={}", session.caster, t);
			}
			// 2) N8 顺序：先补发（grant 内每个分支都已摘标），再统一 purge 全部记忆痕迹。
			try {
				grantPending(session, caster);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 补发待发物品失败 caster={}", session.caster, t);
			}
			// 3) 痕迹清理（背包/末影箱/光标 + 记忆世界副本实体 + 记忆容器 + 回现实脚边 + 占用释放）。
			try {
				purgeAllMemoryTraces(session, caster);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 痕迹清理失败 caster={}", session.caster, t);
			}
			// 4) 场景销毁（与副本清理分开，保留既有顺序）：登记掉落物/影子/地表/记忆壳。
			try {
				discardDrops(session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 清理掉落物失败 caster={}", session.caster, t);
			}
			try {
				discardEchoes(session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 清理残响失败 caster={}", session.caster, t);
			}
			try {
				if (session.shell != null) {
					session.shell.clear();
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 清理记忆壳失败 caster={}", session.caster, t);
			}
			// 5) 本体壳清理：必须在传送之后；helper 内部含区块未加载兜底与持久化标记清理。
			try {
				discardMemoryBody(session, back);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 清理本体壳失败 caster={}", session.caster, t);
			}

			// 消息/UI 展示失败不影响收尾。
			try {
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
				// F07：缺口数量+原因展示后清空账本；缺口不阻断退出。
				MemoryUi.showShortfalls(caster);
			}
			} catch (Throwable msgEx) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish 结算消息展示失败 caster={}", session.caster, msgEx);
			}
		} finally {
			// 会话表摘除放在最后：先确保临时维度 release 已调用（一次性守卫，幂等），
			// 再释放容器物理槽位占用，最后摘除会话表，避免残留会话/泄漏维度。
			try {
				releaseDimensionOnce(session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish finally 释放临时维度失败 caster={}",
						session.caster, t);
			}
			try {
				if (session.sessionId != null && !session.sessionId.isEmpty()) {
					ContainerBook.releaseSession(session.sessionId);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] finish finally 释放容器占用失败 caster={}",
						session.caster, t);
			}
			SESSIONS.remove(session.caster);
			// 会话正常收尾：抹 WAL（下次上线不再按崩溃恢复），并开始计冷却。
			try {
				MemorySessionJournal.done(session.caster);
			} catch (Throwable ignored) {
				// 日志抹除失败不影响退出结果
			}
			startCooldown(session);
		}
	}

	/** 会话收尾后开始计冷却；服务器/会话缺失时静默跳过。 */
	private static void startCooldown(Session session) {
		if (session == null || session.caster == null || session.memoryWorld == null) {
			return;
		}
		try {
			MinecraftServer server = session.memoryWorld.getServer();
			if (server != null) {
				COOLDOWN_UNTIL.put(session.caster, server.getTicks() + COOLDOWN_TICKS);
			}
		} catch (Throwable ignored) {
			// 冷却只是玩法约束，取不到 tick 就不计
		}
	}

	/**
	 * 退出时补发鬼槽驾驭物和施术者塞进记忆容器又被清出的东西。
	 *
	 * <p>N8：无论成功并入背包还是溢出掉在地上，都必须先 stripMemoryCopy，
	 * 保证补发件不带 eon_memory_copy 标记（真实物品本就无标，strip 为空操作）。
	 */
	private static void grantPending(Session session, ServerPlayerEntity caster) {
		if (session.pendingGrants.isEmpty() || caster == null) {
			return;
		}
		for (ItemStack stack : session.pendingGrants) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			ItemStack copy = stack.copy();
			CausalLedger.stripMemoryCopy(copy);
			if (!caster.getInventory().insertStack(copy)) {
				// 背包塞不下：掉在玩家脚边，同样先摘标，不能把记忆复制品标带出记忆世界。
				CausalLedger.stripMemoryCopy(copy);
				caster.dropItem(copy, false);
			}
		}
		session.pendingGrants.clear();
	}

	/**
	 * N8：退出/掉线统一清理记忆复制品：主背包 + 光标（A 组 purgeMemoryCopies）+ 末影箱。
	 * 只扫玩家自身物品栏，<b>不扫任何世界容器</b>，避免误删现实箱子里的东西。
	 */
	private static void purgeAllMemoryCopies(ServerPlayerEntity caster) {
		if (caster == null) {
			return;
		}
		try {
			CausalLedger.purgeMemoryCopies(caster);
		} catch (Throwable ignored) {
			// 背包/光标清理失败也要继续扫末影箱
		}
		try {
			Inventory ender = caster.getEnderChestInventory();
			for (int i = 0; i < ender.size(); i++) {
				ItemStack stack = ender.getStack(i);
				if (!stack.isEmpty() && CausalLedger.isMemoryCopy(stack)) {
					ender.setStack(i, ItemStack.EMPTY);
				}
			}
			ender.markDirty();
		} catch (Throwable ignored) {
			// 末影箱未就绪时忽略，不阻断退出
		}
	}

	/**
	 * 反馈1：finish / discard / 断线 / 120s 到期四条退出路径统一的「记忆副本与占用」清理入口。
	 *
	 * <p>五步，每步独立 try/catch Throwable，任何一步失败都不阻断后续步骤与退出：
	 * <ol>
	 *   <li>施术者主背包（PlayerInventory 含主背包/盔甲/副手）+ 光标 + 末影箱的
	 *       eon_memory_copy 清除（复用 {@link #purgeAllMemoryCopies}）；</li>
	 *   <li>记忆世界内的副本实体：先按 session.drops 登记 UUID 清（保留原登记手段），
	 *       再以施术者（仍在记忆世界时）或会话中心（shell 原点，退出传送后走此分支）为中心、
	 *       半径 {@link #MEMORY_TRACE_RADIUS} 扫 ItemEntity（MemoryItemEntity 是其子类，一并覆盖），
	 *       isMemoryCopy 的一律 discard，防合并/未登记漏网；</li>
	 *   <li>session.memoryContainers 所有视图 inventory 逐槽清掉记忆副本并 markDirty，
	 *       然后清空 map（双箱两半登记同一 view，按视图去重只清一次）；</li>
	 *   <li>回现实后：session.returnPos 半径 {@link #RETURN_TRACE_RADIUS} 格内 ItemEntity 中
	 *       isMemoryCopy 的一律 discard（防 teleport/丢出残留），并再跑一次第①步
	 *       （防传送瞬间背包变化）；caster 为 null（断线且无法解析玩家）时按契约跳过①④，
	 *       只做②③⑤，避免 NPE；</li>
	 *   <li>ContainerBook.releaseSession(sessionId) 释放本会话全部物理槽占用，放在 finally
	 *       保证必达；releaseSession 幂等，外层 finish/discard 的 finally 再调一次也无害。</li>
	 * </ol>
	 *
	 * <p>discardDrops / discardEchoes / shell.clear / MemoryDimension.release 属于「场景销毁」，
	 * 仍由各路径在本方法之后按既有顺序调用，不在这里重复（见四条路径的调用点）。
	 *
	 * <p>空值约定：session 与 caster 同时为 null 直接返回；session 为 null 但 caster 非空
	 * （断线时会话已被 finish 摘掉的兜底）只执行第①步背包/末影箱清理；session 非空但
	 * caster 为 null（tick 中玩家离线）时跳过①④，只执行②③⑤，避免 NPE。
	 */
	private static void purgeAllMemoryTraces(Session session, ServerPlayerEntity caster) {
		// session 与 caster 同时缺失时没有任何可清理对象；session 已不在但 caster 在
		// （断线事件里会话已被 finish 摘掉的兜底场景）时，仍执行第①步背包/末影箱清理。
		if (session == null && caster == null) {
			return;
		}
		try {
			// ① 施术者主背包（含盔甲/副手）+ 光标 + 末影箱
			try {
				if (caster != null) {
					purgeAllMemoryCopies(caster);
				}
			} catch (Throwable ignored) {
				// 背包/末影箱清理失败不阻断后续步骤
			}
			// ②③④⑤都依赖 session；session 已不在（finish 已收尾）时只保留①的兜底清理。
			if (session == null) {
				return;
			}

			// ② 记忆世界副本实体：先按 session.drops 登记清，再半径 128 兜底扫
			try {
				ServerWorld memoryWorld = session.memoryWorld;
				if (memoryWorld != null) {
					for (UUID id : session.drops) {
						try {
							Entity entity = memoryWorld.getEntity(id);
							if (entity != null) {
								entity.discard();
							}
						} catch (Throwable ignored) {
							// 单个登记实体清理失败，继续清下一个
						}
					}
					double cx;
					double cy;
					double cz;
					if (caster != null && caster.getServerWorld() == memoryWorld) {
						cx = caster.getX();
						cy = caster.getY();
						cz = caster.getZ();
					} else if (session.shell != null) {
						// 退出时施术者已被传送回现实，用记忆场景中心（shell 原点）兜底。
						cx = session.shell.originX();
						cy = session.shell.baseY();
						cz = session.shell.originZ();
					} else {
						cx = 0.0D;
						cy = 64.0D;
						cz = 0.0D;
					}
					Box memoryBox = new Box(cx - MEMORY_TRACE_RADIUS, cy - MEMORY_TRACE_RADIUS,
							cz - MEMORY_TRACE_RADIUS, cx + MEMORY_TRACE_RADIUS,
							cy + MEMORY_TRACE_RADIUS, cz + MEMORY_TRACE_RADIUS);
					List<ItemEntity> memoryItems = memoryWorld.getEntitiesByClass(ItemEntity.class,
							memoryBox, item -> item != null && !item.isRemoved()
									&& CausalLedger.isMemoryCopy(item.getStack()));
					for (ItemEntity item : memoryItems) {
						try {
							item.discard();
						} catch (Throwable ignored) {
							// 单个副本实体 discard 失败，继续
						}
					}
				}
			} catch (Throwable ignored) {
				// 记忆世界扫描整体失败不阻断容器/回现实清理
			}

			// ③ 记忆容器 inventory 逐槽清副本 + markDirty，随后清空视图 map
			try {
				for (MemoryContainerView view : new ArrayList<>(
						new HashSet<>(session.memoryContainers.values()))) {
					try {
						// 双箱视图的 inventory 是 54 槽 DoubleInventory（markDirty 会同时标脏两半）；
						// 若引用丢失，按登记的全部物理坐标（双箱两半）逐 BE 兜底，避免漏掉第二半箱。
						List<Inventory> inventories = new ArrayList<>();
						if (view.inventory != null) {
							inventories.add(view.inventory);
						} else if (session.memoryWorld != null) {
							for (BlockPos registered : view.positions) {
								if (session.memoryWorld.getBlockEntity(registered) instanceof Inventory beInventory) {
									inventories.add(beInventory);
								}
							}
						}
						for (Inventory inventory : inventories) {
							for (int i = 0; i < inventory.size(); i++) {
								ItemStack stack = inventory.getStack(i);
								if (!stack.isEmpty() && CausalLedger.isMemoryCopy(stack)) {
									inventory.setStack(i, ItemStack.EMPTY);
								}
							}
							inventory.markDirty();
						}
					} catch (Throwable ignored) {
						// 单个容器清理失败，继续清下一个
					}
				}
			} catch (Throwable ignored) {
				// 视图遍历本身异常也不阻断最后一步
			} finally {
				// 无论逐槽清理是否异常，都摘掉本会话容器视图登记，避免退出后残留引用。
				try {
					session.memoryContainers.clear();
					invalidateContainerViews(session);
				} catch (Throwable ignored) {
					// clear 本身不会失败，兜底吞掉
				}
			}

			// ④ 回现实后 returnPos 半径 8 格副本掉落物 + 再跑一次①（caster 为 null 时按契约跳过）
			if (caster != null && session.returnDim != null && session.returnPos != null) {
				try {
					MinecraftServer server = caster.getServer();
					ServerWorld back = server == null ? null : server.getWorld(session.returnDim);
					if (back != null) {
						Box returnBox = new Box(session.returnPos.x - RETURN_TRACE_RADIUS,
								session.returnPos.y - RETURN_TRACE_RADIUS,
								session.returnPos.z - RETURN_TRACE_RADIUS,
								session.returnPos.x + RETURN_TRACE_RADIUS,
								session.returnPos.y + RETURN_TRACE_RADIUS,
								session.returnPos.z + RETURN_TRACE_RADIUS);
						List<ItemEntity> leftovers = back.getEntitiesByClass(ItemEntity.class,
								returnBox, item -> item != null && !item.isRemoved()
										&& CausalLedger.isMemoryCopy(item.getStack()));
						for (ItemEntity item : leftovers) {
							try {
								item.discard();
							} catch (Throwable ignored) {
								// 单个残留掉落物失败，继续
							}
						}
					}
				} catch (Throwable ignored) {
					// 回现实脚边扫描失败不阻断
				}
				try {
					// 传送瞬间背包可能变化，再清一次背包/光标/末影箱。
					purgeAllMemoryCopies(caster);
				} catch (Throwable ignored) {
					// 二次背包清理失败不阻断
				}
			}
		} finally {
			// ⑤ 释放本会话在 ContainerBook 的全部物理槽占用；finally 保证必达，releaseSession 幂等。
			try {
				if (session != null && session.sessionId != null && !session.sessionId.isEmpty()) {
					ContainerBook.releaseSession(session.sessionId);
				}
			} catch (Throwable ignored) {
				// 占用释放失败也不能阻断退出/摘会话表
			}
		}
	}

	/** 玩家掉线等无法结算的情况，只清场。 */
	private static void discard(Session session) {
		discard(session, null);
	}

	private static void discard(Session session, ServerPlayerEntity knownCaster) {
		ServerPlayerEntity caster = knownCaster;
		try {
			if (caster == null && session.memoryWorld != null && session.memoryWorld.getServer() != null) {
				caster = session.memoryWorld.getServer().getPlayerManager().getPlayer(session.caster);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] discard 解析在线玩家失败 caster={}", session.caster, t);
		}
		// 掉线 / 施术者死亡等早退路径也要清掉现实本体壳，否则会留一具无人管的壳。
		ServerWorld back = null;
		try {
			if (session.memoryWorld != null && session.memoryWorld.getServer() != null) {
				MinecraftServer discardServer = session.memoryWorld.getServer();
				back = discardServer.getWorld(session.returnDim);
				if (back == null) {
					back = discardServer.getOverworld();
				}
			}
		} catch (Throwable t) {
			back = null;
		}
		try {
			// 清理链每一步独立 try/catch：任一环节异常不阻断后续环节。
			// 1) 先传送玩家（保持既有语义：掉线/中断回主世界出生点），再清本体壳，
			//    让壳所在区块尽量随玩家加载；清壳内部另有强制加载兜底。
			if (caster != null && !caster.isDead() && session.memoryWorld != null
					&& session.memoryWorld.getServer() != null) {
				ServerWorld overworld = session.memoryWorld.getServer().getOverworld();
				BlockPos spawn = overworld.getSpawnPos();
				try {
					caster.closeHandledScreen();
				} catch (Throwable ignored) {
					// 界面已关闭
				}
				try {
					caster.teleport(overworld, spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5,
							caster.getYaw(), caster.getPitch());
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] discard 传送失败 caster={}", session.caster, t);
				}
			}
			// 2) 清会话物品 + N8 顺序：先补发（摘标），再统一 purge 全部记忆痕迹。
			if (caster != null) {
				try {
					purgeSessionItems(session, caster);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] discard 清空会话物品失败 caster={}",
							session.caster, t);
				}
				try {
					grantPending(session, caster);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[记忆] discard 补发物品失败 caster={}",
							session.caster, t);
				}
			}
			// 3) 统一清理：caster 为 null（断线且无法解析玩家）时内部只做②记忆世界副本实体、
			//    ③记忆容器、⑤占用释放，不碰玩家背包/回现实脚边，避免 NPE。
			try {
				purgeAllMemoryTraces(session, caster);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] discard 痕迹清理失败 caster={}", session.caster, t);
			}
			// 4) 场景销毁。
			try {
				discardDrops(session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] discard 清理掉落物失败 caster={}", session.caster, t);
			}
			try {
				discardEchoes(session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] discard 清理残响失败 caster={}", session.caster, t);
			}
			try {
				if (session.shell != null) {
					session.shell.clear();
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] discard 清理记忆壳失败 caster={}", session.caster, t);
			}
			// 5) 本体壳清理（传送之后，含区块未加载兜底与持久化标记清理）。
			try {
				discardMemoryBody(session, back);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] discard 清理本体壳失败 caster={}", session.caster, t);
			}
		} finally {
			// 会话表摘除放在最后：先确保临时维度 release 已调用（一次性守卫，幂等），
			// 再释放容器物理槽位占用，最后摘除会话表；断线事件外层还有 clearOpenContainer 兜底。
			try {
				releaseDimensionOnce(session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] discard finally 释放临时维度失败 caster={}",
						session.caster, t);
			}
			try {
				if (session.sessionId != null && !session.sessionId.isEmpty()) {
					ContainerBook.releaseSession(session.sessionId);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] discard finally 释放容器占用失败 caster={}",
						session.caster, t);
			}
			SESSIONS.remove(session.caster);
			// discard 也是正常收尾路径（掉线/死亡/中断）：WAL 抹掉，冷却照计。
			try {
				MemorySessionJournal.done(session.caster);
			} catch (Throwable ignored) {
				// 日志抹除失败不影响收尾
			}
			startCooldown(session);
		}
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

