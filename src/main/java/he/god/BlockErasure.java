package he.god;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 「抹除方块」的追溯清理（1.20.48 可续扫重写）。
 *
 * <h2>为什么要有它</h2>
 * 只把方块类型记进黑名单，只能拦住「以后再放 / 以后生成」，
 * 世界里<b>已经摆着的</b>那一堆不会消失 —— 玩家会看到「我明明抹了泥土，地上还是泥土」。
 * 这里负责把已有的实例清掉。
 *
 * <h2>旧版为什么会「有残留、清一半突然不动」</h2>
 * <ul>
 *   <li><b>预算耗尽直接丢进度</b>：旧版扫到 tick 预算（128 格）用完就从队列弹出该项，
 *       区块里剩下的目标方块没有任何游标记录，再也不会被扫到 → 残留；</li>
 *   <li><b>未加载区块被静默丢弃</b>：取区块拿到 null 后只 `continue`，去重表也已摘掉，
 *       之后区块加载回来也不会重新入队 → 卡死项；</li>
 *   <li><b>开开关只改标志位</b>：追溯 / 总开关打开时，当前已经加载的区块根本不入队，
 *       旧世界里的存量方块一直留着；</li>
 *   <li><b>名单变化游标失效</b>：新增一类追溯方块后，旧游标停在老位置，新类型不会从头扫。</li>
 * </ul>
 *
 * <h2>可续扫机制（本版）</h2>
 * <ol>
 *   <li><b>游标 / 进度</b>：每个排队项带扫描游标 `sectionIndex * 4096 + 局部索引`；
 *       扫到预算耗尽时带游标重新入队，下一 tick 从上次位置接着扫，进度不丢；</li>
 *   <li><b>预算耗尽重入队</b>：区块没扫完不出队（留在去重表内），续扫完成才摘除；</li>
 *   <li><b>未加载暂存</b>：目标区块当时未加载 → 移入 WAITING，CHUNK_LOAD 回调里提升回队列，
 *       不静默丢；维度整体卸载则直接摘除；</li>
 *   <li><b>主动重扫</b>：开启追溯 / 总开关、或追溯名单变化时，遍历各维度玩家周边
 *       已加载区块并入队（不是只翻标志位）；</li>
 *   <li><b>游标失效</b>：名单变化 / 开关重开时清空队列与游标，已加载区块从头重扫。</li>
 * </ol>
 *
 * <h2>为什么不能在区块加载回调里改方块（沿用旧结论）</h2>
 * <p>在 {@code CHUNK_LOAD} 回调里直接 {@code world.setBlockState} 会踩进
 * 「区块加载中 → 同步再加载区块 → 回调套娃」的死路，服务端线程卡在
 * {@code ThreadedAnvilChunkStorage.getChunk} 上等自己，游戏卡死。
 * 所以回调里<b>一行世界访问都不做</b>，只塞坐标；真正改方块推迟到 tick 末尾并限流。
 *
 * <p>只有<b>本次更新之后抹掉的</b>类型才进扫描名单：老存档里已经抹过的类型维持
 * 「只拦生成、不追溯」，免得一升级就把人家脚下的地整片清空。
 *
 * @author 长河
 * @license MIT
 */
public final class BlockErasure {

	/** 当场扫描的区块半径。4 = 9x9 = 81 个区块（中心当场扫，其余排队）。 */
	private static final int SWEEP_RADIUS = 4;

	/** 每 tick 最多处理几个排队区块。 */
	private static final int CHUNKS_PER_TICK = 2;

	/** 每 tick 最多抹掉几格，防止一 tick 改几万方块（每个 setBlockState 都要同步客户端）。 */
	private static final int BLOCKS_PER_TICK = 128;

	/** 队列上限：载入大型存档时排队会爆，超了就丢（下次加载该区块再排）。 */
	private static final int QUEUE_LIMIT = 8192;

	/** 主动重扫时，围绕每个玩家向外覆盖的区块半径。 */
	private static final int RESCAN_RADIUS = 8;

	/** 一个区块局部坐标位数：16×16×16 = 4096。 */
	private static final int SECTION_SIZE = 4096;

	/** 待处理：world + 区块坐标 + 扫描游标（-1 表示从头开始）。 */
	private static final Deque<Pending> QUEUE = new ArrayDeque<>();
	/** 去重：维度 → 区块 long key（QUEUE 与 WAITING 合计）。 */
	private static final Map<RegistryKey<World>, Set<Long>> TRACKED = new HashMap<>();
	/** 区块当时未加载：暂存到这里，CHUNK_LOAD 时再提升回队列，不静默丢。 */
	private static final Map<RegistryKey<World>, Set<Long>> WAITING = new HashMap<>();

	/**
	 * 是否对「以后加载的区块」也做追溯清理。
	 *
	 * <p><b>默认关</b>：这个开关一旦开着，神飞过的地方会成片成片地掉方块
	 * （泥土 / 草方块这种满地都是的类型等于在铲世界），而且每加载一个区块就要改上百格。
	 * 「抹除方块」本身只保证<b>点过的那一片</b>（{@link #sweepLoaded}）清干净。
	 * 真想把某类方块从整个世界抹掉，再手动开总开关 / 单条追溯。
	 */
	private static volatile boolean enabled;

	// ---- 统计（自检断言 / 日志用） ----
	private static long lastTickMillis;
	private static int queuePeak;
	private static long lastLogTick = Long.MIN_VALUE;

	private BlockErasure() {
	}

	/** 排队里的一项。 */
	private record Pending(ServerWorld world, ChunkPos pos, int cursor) {
		Pending withCursor(int newCursor) {
			return new Pending(world, pos, newCursor);
		}
	}

	/** 单区块扫描结果：清掉格数、下次续扫游标、是否整区块扫完。 */
	private static final class StripResult {
		int removed;
		int cursor;
		boolean finished;
	}

	public static void init() {
		// 只登记，不碰世界：这里是区块加载完成的回调内部，任何 getBlockState /
		// setBlockState 都可能再触发一次同步区块加载（见类注释）。
		ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
			RegistryKey<World> dim = world.getRegistryKey();
			long key = chunk.getPos().toLong();
			Set<Long> waiting = WAITING.get(dim);
			if (waiting != null && waiting.remove(key)) {
				// 之前未加载而暂存的项：区块回来了，提升回队列续扫
				enqueue(world, chunk.getPos(), -1);
				return;
			}
			if (enabled) {
				enqueue(world, chunk.getPos(), -1);
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(BlockErasure::tick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> clearAll());
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 抹除方块已挂载（可续扫）：游标断点续扫 / 未加载暂存重入队 / 主动重扫；"
						+ "每 tick {} 区块 / {} 格；「以后加载的区块也追溯清理」默认关闭",
				ExistenceOrNothingness.MOD_ID, CHUNKS_PER_TICK, BLOCKS_PER_TICK);
	}

	/** 是否对以后加载的区块也追溯清理（默认关）。 */
	public static boolean sweepOnLoad() {
		return enabled;
	}

	public static void setSweepOnLoad(boolean value) {
		setSweepOnLoad(value, null);
	}

	/**
	 * 总开关。打开时清空旧游标并主动把当前已加载区块入队重扫；关闭时清空全部排队项。
	 *
	 * @param server 可为 null（老调用点兼容）；非 null 时打开开关会主动重扫已加载区块
	 */
	public static void setSweepOnLoad(boolean value, MinecraftServer server) {
		enabled = value;
		if (!value) {
			clearAll();
		} else {
			clearAll();
			if (server != null) {
				rescanLoadedChunks(server);
			}
		}
	}

	/**
	 * 诊断 / 自检用：把指定区块直接入队，不管当前是否加载。
	 *
	 * <p>生产路径不调用；未加载区块会进入 WAITING，等区块加载回来时再提升续扫，
	 * 用于核验「未加载区块不被静默丢弃」。
	 */
	public static void enqueueProbe(ServerWorld world, ChunkPos pos) {
		enqueue(world, pos, -1);
	}

	/**
	 * 追溯名单（某类方块）增减后调用：旧游标全部失效，已加载区块从头重扫。
	 *
	 * <p>新增一类追溯方块时，光靠旧队列里的游标扫不到新类型；这里清空队列与游标，
	 * 再把当前已加载的区块重新入队。
	 */
	public static void onSweepSetChanged(MinecraftServer server) {
		clearAll();
		if (server != null) {
			rescanLoadedChunks(server);
		}
	}

	/**
	 * 把所有已加载维度里、玩家周边已加载的区块入队重扫。
	 *
	 * <p>口径：只覆盖「玩家周边 {@link #RESCAN_RADIUS} 格半径内确实已加载」的区块；
	 * 未加载 / 跨维度区块不在此列，前者靠 WAITING 在加载回来时再扫，后者随维度生命周期保留。
	 */
	public static void rescanLoadedChunks(MinecraftServer server) {
		if (server == null) {
			return;
		}
		for (ServerWorld world : server.getWorlds()) {
			List<ServerPlayerEntity> players = world.getPlayers();
			if (players.isEmpty()) {
				continue;
			}
			for (ServerPlayerEntity player : players) {
				int pcx = player.getBlockPos().getX() >> 4;
				int pcz = player.getBlockPos().getZ() >> 4;
				for (int dx = -RESCAN_RADIUS; dx <= RESCAN_RADIUS; dx++) {
					for (int dz = -RESCAN_RADIUS; dz <= RESCAN_RADIUS; dz++) {
						ChunkPos cp = new ChunkPos(pcx + dx, pcz + dz);
						WorldChunk chunk = world.getChunkManager().getWorldChunk(cp.x, cp.z, false);
						if (chunk != null) {
							enqueue(world, cp, -1);
						}
					}
				}
			}
		}
	}

	/**
	 * 抹掉一类方块的当下：清掉脚下这一个区块（没扫完带游标续扫），
	 * 周围 {@link #SWEEP_RADIUS} 圈排进队列。
	 *
	 * <p>只在玩家点方块的同步路径里调用，不在区块加载回调里 —— 所以这里改方块是安全的。
	 *
	 * @return 这一个区块里当场清掉的格数
	 */
	public static int sweepLoaded(ServerWorld world, BlockPos center, Block block) {
		Set<Block> blocks = Set.of(block);
		int cx = center.getX() >> 4;
		int cz = center.getZ() >> 4;
		WorldChunk chunk = world.getChunkManager().getWorldChunk(cx, cz, false);
		int removed = 0;
		if (chunk != null) {
			StripResult res = strip(world, chunk, blocks, BLOCKS_PER_TICK, -1);
			removed = res.removed;
			if (!res.finished) {
				// 中心区块没扫完：带游标入队续扫，剩余目标不再丢
				enqueue(world, chunk.getPos(), res.cursor);
			}
		}
		for (int dx = -SWEEP_RADIUS; dx <= SWEEP_RADIUS; dx++) {
			for (int dz = -SWEEP_RADIUS; dz <= SWEEP_RADIUS; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				enqueue(world, new ChunkPos(cx + dx, cz + dz), -1);
			}
		}
		return removed;
	}

	// ------------------------------------------------------------------
	// 队列 / 游标
	// ------------------------------------------------------------------

	private static void enqueue(ServerWorld world, ChunkPos pos, int cursor) {
		if (world == null || pos == null) {
			return;
		}
		RegistryKey<World> dim = world.getRegistryKey();
		Set<Long> tracked = TRACKED.computeIfAbsent(dim, k -> new HashSet<>());
		Set<Long> waiting = WAITING.computeIfAbsent(dim, k -> new HashSet<>());
		long key = pos.toLong();
		// 去重：已在队列里的不重复排；原先在 WAITING 暂存的允许提升回队列
		boolean wasWaiting = waiting.remove(key);
		if (tracked.contains(key) && !wasWaiting) {
			return;
		}
		if (QUEUE.size() >= QUEUE_LIMIT) {
			if (wasWaiting) {
				waiting.add(key); // 额度满：退回暂存，等下一拨
			}
			return;
		}
		tracked.add(key);
		QUEUE.add(new Pending(world, pos, cursor));
		if (QUEUE.size() > queuePeak) {
			queuePeak = QUEUE.size();
		}
	}

	private static void tick(MinecraftServer server) {
		if (QUEUE.isEmpty()) {
			return;
		}
		Set<Block> blocks = resolve(GodStore.sweptBlocks());
		if (blocks.isEmpty()) {
			clearAll();
			return;
		}
		int chunks = 0;
		int removed = 0;
		long tickStart = System.nanoTime();
		while (chunks < CHUNKS_PER_TICK && removed < BLOCKS_PER_TICK && !QUEUE.isEmpty()) {
			Pending pending = QUEUE.poll();
			RegistryKey<World> dim = pending.world().getRegistryKey();
			Set<Long> tracked = TRACKED.computeIfAbsent(dim, k -> new HashSet<>());
			Set<Long> waiting = WAITING.computeIfAbsent(dim, k -> new HashSet<>());
			long key = pending.pos().toLong();

			if (pending.world().getServer() == null) {
				// 维度整体卸载：暂存无意义，摘除
				tracked.remove(key);
				waiting.remove(key);
				continue;
			}
			// getWorldChunk(..., false)：只拿已经加载的，不会在这里触发新的区块加载
			WorldChunk chunk = pending.world().getChunkManager()
					.getWorldChunk(pending.pos().x, pending.pos().z, false);
			if (chunk == null) {
				// 未加载：移入 WAITING，CHUNK_LOAD 回来时提升，不静默丢
				waiting.add(key);
				continue;
			}
			int budget = Math.min(BLOCKS_PER_TICK - removed, BLOCKS_PER_TICK);
			StripResult res = strip(pending.world(), chunk, blocks, budget, pending.cursor());
			removed += res.removed;
			chunks++;
			if (res.finished) {
				tracked.remove(key);
				waiting.remove(key);
			} else {
				// 预算耗尽：带游标重新入队，下一 tick 断点续扫
				QUEUE.add(pending.withCursor(res.cursor));
			}
		}
		lastTickMillis = (System.nanoTime() - tickStart) / 1_000_000L;

		// 每 5 秒最多一行：避免飞行时每 tick 刷屏
		long now = server.getTicks();
		if (removed > 0 && now - lastLogTick >= 100) {
			lastLogTick = now;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 抹除方块：本 tick 清 {} 格 / {} 区块（耗时 {}ms），排队 {}，暂存 {}",
					ExistenceOrNothingness.MOD_ID, removed, chunks, lastTickMillis,
					QUEUE.size(), waitingSize());
		}
	}

	private static void clearAll() {
		QUEUE.clear();
		TRACKED.clear();
		WAITING.clear();
	}

	/** 把 string 名单翻成 Block 集合（未知 id 直接跳过）。 */
	private static Set<Block> resolve(Set<String> ids) {
		Set<Block> blocks = new HashSet<>();
		for (String id : new ArrayList<>(ids)) {
			try {
				Block block = Registries.BLOCK.get(new Identifier(id));
				if (block != null && block != Blocks.AIR) {
					blocks.add(block);
				}
			} catch (Throwable ignored) {
				// 坏 id 跳过
			}
		}
		return blocks;
	}

	/**
	 * 清一个区块里的目标方块，从游标位置续扫。
	 *
	 * @param budget     这一次最多改几格
	 * @param startCursor 起始游标（-1 表示从头）
	 * @return 扫描结果（清掉格数 / 下次游标 / 是否扫完）
	 */
	private static StripResult strip(ServerWorld world, WorldChunk chunk, Set<Block> blocks,
			int budget, int startCursor) {
		StripResult result = new StripResult();
		if (blocks.isEmpty() || budget <= 0) {
			result.finished = false;
			result.cursor = startCursor;
			return result;
		}
		ChunkSection[] sections = chunk.getSectionArray();
		int startSection = Math.max(0, startCursor < 0 ? 0 : startCursor / SECTION_SIZE);
		int startLocal = startCursor < 0 ? 0 : startCursor % SECTION_SIZE;
		int removed = 0;
		int bottom = world.getBottomY();
		for (int i = startSection; i < sections.length; i++) {
			ChunkSection section = sections[i];
			int localBase = i == startSection ? startLocal : 0;
			// 先问一句调色板里有没有：绝大多数区块这里就返回了，不会真的去遍历 4096 个方块
			if (section == null || section.isEmpty()
					|| !section.hasAny(state -> blocks.contains(state.getBlock()))) {
				continue;
			}
			int baseY = bottom + (i << 4);
			for (int idx = localBase; idx < SECTION_SIZE; idx++) {
				int x = idx & 15;
				int z = (idx >> 4) & 15;
				int y = idx >> 8;
				BlockState state = section.getBlockState(x, y, z);
				if (!blocks.contains(state.getBlock())) {
					continue;
				}
				BlockPos pos = new BlockPos(chunk.getPos().getStartX() + x, baseY + y,
						chunk.getPos().getStartZ() + z);
				// NOTIFY_LISTENERS：只同步给客户端，不做连锁邻块更新，
				// 否则整片地面消失时会引发成千上万次 updateNeighbors，直接卡死
				world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
				removed++;
				if (removed >= budget) {
					int next = idx + 1;
					if (next >= SECTION_SIZE) {
						next = (i + 1) * SECTION_SIZE;
					}
					result.removed = removed;
					result.cursor = next;
					result.finished = false;
					return result;
				}
			}
		}
		result.removed = removed;
		result.cursor = -1;
		result.finished = true;
		return result;
	}

	// ------------------------------------------------------------------
	// 统计访问（自检 / 面板诊断用）
	// ------------------------------------------------------------------

	/** 未加载暂存区块数。 */
	public static int waitingSize() {
		int sum = 0;
		for (Set<Long> set : WAITING.values()) {
			sum += set.size();
		}
		return sum;
	}
}
