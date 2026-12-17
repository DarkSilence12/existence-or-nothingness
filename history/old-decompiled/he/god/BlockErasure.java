package he.god;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.class_1923;
import net.minecraft.class_1937;
import net.minecraft.class_2246;
import net.minecraft.class_2248;
import net.minecraft.class_2338;
import net.minecraft.class_2680;
import net.minecraft.class_2818;
import net.minecraft.class_2826;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_5321;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 「抹除方块」的追溯清理。
 *
 * <h2>为什么要有它</h2>
 * 只把方块类型记进黑名单，只能拦住「以后再放 / 以后生成」，
 * 世界里<b>已经摆着的</b>那一堆不会消失 —— 玩家会看到「我明明抹了泥土，地上还是泥土」。
 * 这里负责把已有的实例清掉。
 *
 * <h2>怎么清（1.10.6 重写）</h2>
 * <ol>
 *   <li><b>当场</b>：只清脚下这一个区块，其余 8×8 个邻居<b>排进队列</b>；</li>
 *   <li><b>补漏</b>：新区块加载时也只<b>登记</b>，等这一 tick 的
 *       {@code END_SERVER_TICK} 再动手 —— 每 tick 最多 2 个区块 / 4096 格。</li>
 * </ol>
 *
 * <h2>为什么不能在区块加载回调里改方块（这次卡死的根因）</h2>
 * <p>1.10.5 及以前是「{@code CHUNK_LOAD} 回调里直接 {@code world.setBlockState}」。
 * 这会踩进两条死路：
 * <ul>
 *   <li>{@code setBlockState} 会触发别的模组（guiyubuding）挂在
 *       {@code setBlockState} 上的 mixin，它内部又去 {@code getBlockState}，
 *       于是从「区块正在加载完成」的路径里<b>同步再加载一个区块</b>；</li>
 *   <li>被同步加载的那个区块的 {@code CHUNK_LOAD} 回调又跑一遍清理，
 *       层层套娃，最后卡在 {@code ThreadedAnvilChunkStorage.getChunk} 上等一个
 *       永远轮不到的自己 —— 服务端线程 TIMED_WAITING，客户端
 *       {@code startIntegratedServer} 跟着一起等，游戏就「卡死」了。</li>
 * </ul>
 * <p>所以现在 <b>区块加载回调里一行世界访问都不做</b>，只往队列里塞坐标；
 * 真正改方块推迟到 tick 末尾，并且限流。
 *
 * <p>只有<b>本次更新之后抹掉的</b>类型才进扫描名单：
 * 老存档里已经抹过的类型（比如测试时抹的泥土 / 基岩）维持「只拦生成、不追溯」，
 * 免得一升级就把人家脚下的地整片清空。想连它们也清，重新抹一次同类方块即可。
 *
 * @author 长河
 * @license MIT
 */
public final class BlockErasure {

	/** 当场扫描的区块半径。4 = 9x9 = 81 个区块（现在只当场清中心那块，其余排队）。 */
	private static final int SWEEP_RADIUS = 4;

	/** 每 tick 最多处理几个排队区块。 */
	private static final int CHUNKS_PER_TICK = 1;

	/** 每 tick 最多抹掉几格，防止一 tick 改几万方块（每个 setBlockState 都要同步客户端）。 */
	private static final int BLOCKS_PER_TICK = 128;

	/** 队列上限：载入大型存档时排队会爆，超了就丢（下次加载该区块再排）。 */
	private static final int QUEUE_LIMIT = 8192;

	/** 待处理：world + 区块坐标。 */
	private static final Deque<Pending> QUEUE = new ArrayDeque<>();
	/** 每个维度已排队的区块，用来去重。 */
	private static final Map<class_5321<class_1937>, Set<Long>> QUEUED = new HashMap<>();

	/**
	 * 是否对「以后加载的区块」也做追溯清理。
	 *
	 * <p><b>默认关</b>：这个开关一旦开着，神飞过的地方会成片成片地掉方块
	 * （泥土 / 草方块这种满地都是的类型等于在铲世界），而且每加载一个区块就要改上百格。
	 * 「抹除方块」本身只保证<b>点过的那一片</b>（{@link #sweepLoaded}）清干净。
	 * 真想把某类方块从整个世界抹掉，再手动 {@code /eon god sweep on}。
	 */
	private static volatile boolean enabled;
	/** 上次写日志的 tick，避免每 tick 刷一行。 */
	private static long lastLogTick = Long.MIN_VALUE;

	private BlockErasure() {
	}

	/** 排队里的一项。 */
	private record Pending(class_3218 world, class_1923 pos) {
	}

	public static void init() {
		// 只登记，不碰世界：这里是区块加载完成的回调内部，任何 getBlockState /
		// setBlockState 都可能再触发一次同步区块加载（见类注释）。
		ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
			if (!enabled || GodStore.sweptBlocks().isEmpty()) {
				return;
			}
			enqueue(world, chunk.method_12004());
		});
		ServerTickEvents.END_SERVER_TICK.register(BlockErasure::tick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> clearQueue());
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 抹除方块已挂载：当场清中心区块 / 其余排队（每 tick {} 区块 / {} 格）；"
						+ "「以后加载的区块也追溯清理」默认关闭，/eon god sweep on 才开",
				ExistenceOrNothingness.MOD_ID, CHUNKS_PER_TICK, BLOCKS_PER_TICK);
	}

	/** 是否对以后加载的区块也追溯清理（默认关）。 */
	public static boolean sweepOnLoad() {
		return enabled;
	}

	public static void setSweepOnLoad(boolean value) {
		enabled = value;
		if (!value) {
			clearQueue();
		}
	}

	/**
	 * 抹掉一类方块的当下：清掉脚下这一个区块，周围 {@link #SWEEP_RADIUS} 圈排进队列。
	 *
	 * <p>只在玩家点方块的同步路径里调用，不在区块加载回调里 —— 所以这里改方块是安全的。
	 *
	 * @return 这一个区块里清掉的格数
	 */
	public static int sweepLoaded(class_3218 world, class_2338 center, class_2248 block) {
		Set<class_2248> blocks = Set.of(block);
		int cx = center.method_10263() >> 4;
		int cz = center.method_10260() >> 4;
		class_2818 chunk = world.method_14178().method_12126(cx, cz, false);
		int removed = chunk == null ? 0 : strip(world, chunk, blocks, BLOCKS_PER_TICK);
		// 其余邻居：排进队列，之后每 tick 慢慢来
		for (int dx = -SWEEP_RADIUS; dx <= SWEEP_RADIUS; dx++) {
			for (int dz = -SWEEP_RADIUS; dz <= SWEEP_RADIUS; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				enqueue(world, new class_1923(cx + dx, cz + dz));
			}
		}
		return removed;
	}

	// ------------------------------------------------------------------
	// 队列
	// ------------------------------------------------------------------

	private static void enqueue(class_3218 world, class_1923 pos) {
		if (world == null || pos == null) {
			return;
		}
		Set<Long> seen = QUEUED.computeIfAbsent(world.method_27983(), k -> new HashSet<>());
		long key = pos.method_8324();
		if (!seen.add(key)) {
			return;
		}
		if (QUEUE.size() >= QUEUE_LIMIT) {
			seen.remove(key);
			return;
		}
		QUEUE.add(new Pending(world, pos));
	}

	private static void tick(MinecraftServer server) {
		if (QUEUE.isEmpty() || GodStore.sweptBlocks().isEmpty()) {
			return;
		}
		Set<class_2248> blocks = resolve(GodStore.sweptBlocks());
		if (blocks.isEmpty()) {
			clearQueue();
			return;
		}
		int chunks = 0;
		int removed = 0;
		while (chunks < CHUNKS_PER_TICK && removed < BLOCKS_PER_TICK && !QUEUE.isEmpty()) {
			Pending pending = QUEUE.poll();
			if (pending == null) {
				break;
			}
			Set<Long> seen = QUEUED.get(pending.world().method_27983());
			if (seen != null) {
				seen.remove(pending.pos().method_8324());
			}
			if (pending.world().method_8503() == null) {
				continue; // 维度已经卸载
			}
			// getWorldChunk(..., false)：只拿已经加载的，不会在这里触发新的区块加载
			class_2818 chunk = pending.world().method_14178()
					.method_12126(pending.pos().field_9181, pending.pos().field_9180, false);
			if (chunk == null) {
				continue;
			}
			removed += strip(pending.world(), chunk, blocks,
					Math.min(BLOCKS_PER_TICK - removed, 128));
			chunks++;
		}
		// 每 5 秒最多一行：以前是「只要吃满预算就写一行」，飞行时等于每 tick 刷屏
		long now = server.method_3780();
		if (removed > 0 && now - lastLogTick >= 100) {
			lastLogTick = now;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 抹除方块：本 tick 清 {} 格，剩余 {} 个区块排队",
					ExistenceOrNothingness.MOD_ID, removed, QUEUE.size());
		}
	}

	private static void clearQueue() {
		QUEUE.clear();
		QUEUED.clear();
	}

	/** 排队里还有多少区块（调试用）。 */
	public static int queued() {
		return QUEUE.size();
	}

	/** 把 string 名单翻成 Block 集合（未知 id 直接跳过）。 */
	private static Set<class_2248> resolve(Set<String> ids) {
		Set<class_2248> blocks = new HashSet<>();
		for (String id : new ArrayList<>(ids)) {
			try {
				class_2248 block = class_7923.field_41175.method_10223(new class_2960(id));
				if (block != null && block != class_2246.field_10124) {
					blocks.add(block);
				}
			} catch (Throwable ignored) {
				// 坏 id 跳过
			}
		}
		return blocks;
	}

	/**
	 * 清一个区块里的目标方块。
	 *
	 * @param budget 这一次最多改几格
	 * @return 实际清掉的格数
	 */
	private static int strip(class_3218 world, class_2818 chunk, Set<class_2248> blocks, int budget) {
		if (blocks.isEmpty() || budget <= 0) {
			return 0;
		}
		int removed = 0;
		int bottom = world.method_31607();
		class_2826[] sections = chunk.method_12006();
		for (int i = 0; i < sections.length; i++) {
			class_2826 section = sections[i];
			if (section == null || section.method_38292()) {
				continue;
			}
			// 先问一句调色板里有没有：绝大多数区块这里就返回了，不会真的去遍历 4096 个方块
			if (!section.method_19523(state -> blocks.contains(state.method_26204()))) {
				continue;
			}
			int baseY = bottom + (i << 4);
			for (int x = 0; x < 16; x++) {
				for (int y = 0; y < 16; y++) {
					for (int z = 0; z < 16; z++) {
						class_2680 state = section.method_12254(x, y, z);
						if (!blocks.contains(state.method_26204())) {
							continue;
						}
						class_2338 pos = new class_2338(chunk.method_12004().method_8326() + x, baseY + y,
								chunk.method_12004().method_8328() + z);
						// NOTIFY_LISTENERS：只同步给客户端，不做连锁邻块更新，
						// 否则整片地面消失时会引发成千上万次 updateNeighbors，直接卡死
						world.method_8652(pos, class_2246.field_10124.method_9564(), class_2248.field_31028);
						removed++;
						if (removed >= budget) {
							return removed;
						}
					}
				}
			}
		}
		return removed;
	}
}
