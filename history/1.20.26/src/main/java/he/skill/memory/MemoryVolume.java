package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FluidBlock;
import net.minecraft.registry.Registries;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 记忆中心附近的一块三维方块快照。
 *
 * <p>高度图只能看出地表轮廓，房子没有墙、屋顶和室内。这里在每段开始时
 * 抓取记录点周围以 {@link #RADIUS} 为半径的真实方块状态，入侵时按原样铺回来：
 * 墙、屋顶、树、台阶朝向都能保留。范围外的远景仍然走 {@link MemoryTerrain}
 * 高度图，避免把整片世界都存下来。
 *
 * <p>契约第七节 F04：录制半径与快照体积同源。水平（X/Z）统一 128 格（{@link #RADIUS}），
 * 垂直（Y）统一 ±64（{@link #RADIUS_Y}，取自录制侧既有三处 {@code >64} 过滤），
 * 快照为 256×256×128；旧的 64×64×48（半宽 32 / 半高 24）口径已删除。
 * 超出范围、或回放时原方块已不存在的对象，由调用方写
 * {@code StoredObject.missing=true}，回放不显示、不补位、不出生点造箱。
 *
 * <p>数据按 16×16×16 的区块段保存，纯空气的段直接不写。旧版 24×24×32 与
 * 64×64×48 的扁平/分段数据仍能读入，会放在新范围的正中心。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryVolume {

	/**
	 * 水平权威记忆半径（格，中心到边缘，X/Z 轴）。
	 *
	 * <p>录制侧 {@code MemoryRecorder.RADIUS}（128.0）、地表
	 * {@link MemoryTerrain#HALF} 与本值必须是同一个数；C 组应改为引用
	 * {@link #memoryRadius()}，禁止再各写一份 128/64/48。
	 */
	public static final int RADIUS = 128;

	/** 水平半宽（X/Z），等于水平权威半径 {@link #RADIUS}。 */
	public static final int RADIUS_XZ = RADIUS;

	/**
	 * 垂直半高（Y 轴）= 64。
	 *
	 * <p><b>为什么是 64 而不是 128（本体 1.19.64 裁决的正式同源口径）：</b>
	 * 录制侧的真实垂直边界就是 {@code MemoryRecorder} 三处既有 {@code > 64} 过滤
	 * （scanContainers / onContainerOpened / onContainerClosed，基线 787/858/909 行），
	 * 快照垂直半高取 64 才与录制面同源；若取 128，快照会比录制面多出 64 格，
	 * 记录不到的方块也被存进体积、白占内存与遍历。同时记忆维度类型
	 * {@code data/existence_or_nothingness/dimension_type/memory.json} 为
	 * min_y=0 / height=256、回放基准 MemoryShell baseY=64，垂直半高 64 时回放
	 * y∈[0,127] 天然合法，无需改数据包 JSON、无需改 MEMORY_BASE_Y，也避开负 y 越界；
	 * capture 遍历量也由 256³（约 16.7M 次 getBlockState）降到 256×256×128
	 * （约 8.4M 次），减小开段卡顿（契约九性能红线）。
	 * 本值是「垂直取自录制侧既有 ±64 过滤」，不是随手改数。
	 */
	public static final int RADIUS_Y = 64;

	/** 快照水平边长（X/Z）= 2×RADIUS_XZ = 256。 */
	public static final int SIZE_XZ = RADIUS_XZ * 2;

	/** 快照垂直边长（Y）= 2×RADIUS_Y = 128（垂直 ±64）。 */
	public static final int SIZE_Y = RADIUS_Y * 2;

	/** 内部区块段边长。 */
	private static final int SECTION = 16;

	private static final int SECTIONS_X = SIZE_XZ / SECTION;
	private static final int SECTIONS_Y = (SIZE_Y + SECTION - 1) / SECTION;
	private static final int SECTIONS_Z = SIZE_XZ / SECTION;
	private static final int SECTION_VOLUME = SECTION * SECTION * SECTION;

	/** 本类统一日志（与 MemoryDimension 同名 logger，便于在 latest.log 过滤）。 */
	private static final Logger LOGGER = LoggerFactory.getLogger("existence_or_nothingness/memory");

	/** 空状态单例：回放时大量命中空气，避免每次调用 Blocks.AIR.getDefaultState()。 */
	private static final BlockState AIR = Blocks.AIR.getDefaultState();

	/** 缺件 WARN 去重集合：同一 key 全进程只打一条，避免每轮扫描/每个 tick 刷屏。 */
	private static final Set<String> WARNED_ONCE =
			Collections.newSetFromMap(new ConcurrentHashMap<>());

	/** 去重集合上限，超过后整体清空，防止长期运行无限增长。 */
	private static final int WARNED_CAP = 4096;

	/**
	 * 分帧采集：每个服务端 tick 全服所有采集任务合计最多处理的方块数。
	 *
	 * <p>一个 16³ 区块段 = {@link #SECTION_VOLUME}=4096 次 getBlockState；
	 * 8 个区块段 = 32768 次/tick。旧实现开段当 tick 一次性跑 8,388,608 次
	 * （256×256×128），主线程卡顿明显；拆成每 tick 固定预算后，单人约 256 tick
	 * （≈12.8 秒）采完，远短于 60 秒段长，多人同时开段时预算全局共享、互不叠加尖峰。
	 */
	private static final int CAPTURE_BLOCK_BUDGET_PER_TICK = SECTION_VOLUME * 8;

	/** 正在分帧采集的任务；由 {@link #tickCaptures()} 在服务端主线程每 tick 驱动。 */
	private static final List<CaptureJob> ACTIVE_CAPTURES = new ArrayList<>();

	private final Section[] sections = new Section[SECTIONS_X * SECTIONS_Y * SECTIONS_Z];
	private boolean captured;
	/** 分帧采集进行中：此时 {@link #isEmpty()} 仍按未完成处理，避免半成品被封段落盘。 */
	private boolean capturing;

	public MemoryVolume() {
	}
	/** 权威半径的 double 形式，兼容录制侧 squaredDistanceTo(RADIUS*RADIUS) 比较。 */
	public static double memoryRadiusDouble() {
		return (double) RADIUS;
	}
	/**
	 * 绝对坐标是否落在以 (cx,cy,cz) 为中心的快照范围内：水平（X/Z）半宽
	 * {@link #RADIUS_XZ}=128，垂直（Y）半高 {@link #RADIUS_Y}=64，边界按闭区间判定。
	 */
	public static boolean contains(int cx, int cy, int cz, int x, int y, int z) {
		return Math.abs(x - cx) <= RADIUS_XZ
				&& Math.abs(z - cz) <= RADIUS_XZ
				&& Math.abs(y - cy) <= RADIUS_Y;
	}
	/**
	 * 把一个无法原位还原的对象标记为 {@code missing=true}，并对同一 key 只 WARN 一次。
	 *
	 * <p>依赖 A 组在 {@code MemorySegment.StoredObject} 新增的
	 * {@code public boolean missing = false}（本类不自行往 MemorySegment 加字段）。
	 * B 组回放侧必须在铺放前跳过 missing 对象：不显示、不补位、不在出生点造箱。
	 */
	public static void markMissing(MemorySegment.StoredObject object, String reason) {
		if (object == null) {
			return;
		}
		object.missing = true;
		String key = String.valueOf(object.causalId) + '|' + reason;
		if (WARNED_ONCE.size() >= WARNED_CAP) {
			WARNED_ONCE.clear();
		}
		if (WARNED_ONCE.add(key)) {
			LOGGER.warn("[记忆] 对象无法原位还原，标记 missing 且回放不显示：id={} reason={}",
					object.causalId, reason);
		}
	}

	/**
	 * 统一越界判定：相对坐标超出快照范围时置 missing 并 WARN 一次。
	 * 水平（X/Z）与垂直（Y）分别判定，reason 按轴区分，便于日志定位。
	 *
	 * @return true=在范围内；false=越界（已写 missing=true）
	 */
	public static boolean markMissingIfOutOfRange(MemorySegment.StoredObject object) {
		if (object == null) {
			return true;
		}
		boolean xzOk = Math.abs(object.x) <= RADIUS_XZ && Math.abs(object.z) <= RADIUS_XZ;
		boolean yOk = Math.abs(object.y) <= RADIUS_Y;
		if (xzOk && yOk) {
			return true;
		}
		// 两轴同时越界时只记第一条（水平优先），markMissing 自身按 key 去重，不会刷屏。
		if (!xzOk) {
			markMissing(object, "out-of-radius-xz-" + RADIUS_XZ);
		} else {
			markMissing(object, "out-of-radius-y-" + RADIUS_Y);
		}
		return false;
	}

	/**
	 * 回放时把局部 y（0..{@link #SIZE_Y}，即 0..127）映射进目标记忆世界后，落在
	 * {@code [replayBottomY, replayTopY)} 内的合法局部区间 [lo,hi)。
	 *
	 * <p>按本体裁决的垂直口径 {@link #RADIUS_Y}=64：{@link #offsetY()}=-64，
	 * B 组 MemoryShell 回放基准 baseY=64，故 {@code vy0=baseY-RADIUS_Y=0}，
	 * 局部 ly∈[0,128) 映射到世界 y∈[0,127]，在 memory.json（min_y=0 / height=256）
	 * 内天然合法、无需裁剪，也无需改数据包 JSON 或 MEMORY_BASE_Y。本方法保留给 B 组
	 * 在其它 baseY / 维度高度下做防御性裁剪；当前标准配置下返回 [0,128)。
	 */
	public static int[] replayLocalYRange(int replayBottomY, int replayTopY, int baseY) {
		int vy0 = baseY - RADIUS_Y; // 等价于 baseY + offsetY()
		int lo = Math.max(0, replayBottomY - vy0);
		int hi = Math.min(SIZE_Y, replayTopY - vy0);
		if (hi < lo) {
			return new int[]{0, 0};
		}
		return new int[]{lo, hi};
	}

	/**
	 * 启动以记录点为中心的一块方块的分帧采集。
	 *
	 * <p>本方法立即返回，不阻塞开段：实际遍历按 16×16×16 区块段切片排队，
	 * 由 {@link #tickCaptures()} 每 tick 按 {@link #CAPTURE_BLOCK_BUDGET_PER_TICK}
	 * 预算推进，全部切片完成后才把 {@link #captured} 置 true（“提交”给段/时间线）。
	 * 采集内容与旧的一次性实现完全一致：同样的范围、同样的方块判定、同样的 waterlogged
	 * 处理（见 {@link #isPureFluid}），只是拆到多帧执行。
	 *
	 * <p>采集期间若玩家离开/入侵结束/段被关闭，调用 {@link #abortCapture()} 安全中止并
	 * 丢弃半成品（{@link #captured} 保持 false，{@link #isEmpty()} 为 true，不会落半个快照）。
	 */
	public void capture(ServerWorld world, int centerX, int centerY, int centerZ) {
		if (world == null) {
			return;
		}
		// 幂等：同一 volume 重复启动时先丢弃旧任务/旧半成品，避免两个任务写同一组 sections。
		abortCapture();
		Arrays.fill(sections, null);
		captured = false;
		capturing = true;
		ACTIVE_CAPTURES.add(new CaptureJob(this, world, centerX, centerY, centerZ,
				world.getBottomY(), world.getTopY()));
	}

	/**
	 * 中止采集并丢弃半成品。已完整采集（{@link #captured}=true）时为空操作，
	 * 不会清掉已提交的快照。幂等、吞异常，供段关闭/玩家离开路径调用。
	 */
	public void abortCapture() {
		if (!capturing) {
			return;
		}
		discardCaptureData();
		ACTIVE_CAPTURES.removeIf(job -> job.volume == this);
	}

	/**
	 * v12：方块增量轨道用的公开编码入口，与体积快照同一套稳定键
	 * {@code minecraft:id[prop=value,...]}，跨版本 rawId 错位也能还原。
	 */
	public static String stateKey(BlockState state) {
		return state == null ? "" : stableStateKey(state);
	}

	/** v12：稳定键 → BlockState；解析失败返回 null，调用方跳过该条变更。 */
	public static BlockState stateFromKey(String key) {
		return key == null || key.isEmpty() ? null : rebuildStableState(key);
	}

	/** 采集是否仍在分帧进行中（未完成也未中止）。 */
	public boolean isCapturing() {
		return capturing;
	}

	/**
	 * v12：封段兜底——分帧采集还没跑完就要封段时，同步把「中心一小块」补齐并提交。
	 *
	 * <p>旧实现直接 {@link #abortCapture()} 丢弃半成品，导致活不到十几秒的短段
	 * （玩家跑动/切维度/进记忆都会提前封段）整段没有 volume，进记忆是一片空白地形。
	 * 这里只同步采中心 ±half 覆盖到的 16³ 切片（half=24 时约 27 个切片、11 万次读方块，
	 * 一次性几十毫秒），其余切片留空由高度图兜底，保证记忆里有地形而不是虚空。
	 *
	 * @return true=已提交一份可用快照；false=没在采集或兜底失败（调用方仍可 abortCapture）
	 */
	public boolean finishCaptureCenter(int half) {
		if (captured) {
			return true;
		}
		if (!capturing) {
			return false;
		}
		CaptureJob job = null;
		for (CaptureJob candidate : ACTIVE_CAPTURES) {
			if (candidate.volume == this) {
				job = candidate;
				break;
			}
		}
		if (job == null) {
			discardCaptureData();
			return false;
		}
		int span = Math.max(0, half);
		int sxLo = Math.max(0, (RADIUS_XZ - span) / SECTION);
		int sxHi = Math.min(SECTIONS_X - 1, (RADIUS_XZ + span) / SECTION);
		int szLo = Math.max(0, (RADIUS_XZ - span) / SECTION);
		int szHi = Math.min(SECTIONS_Z - 1, (RADIUS_XZ + span) / SECTION);
		int syLo = Math.max(0, (RADIUS_Y - span) / SECTION);
		int syHi = Math.min(SECTIONS_Y - 1, (RADIUS_Y + span) / SECTION);
		try {
			for (int sy = syLo; sy <= syHi; sy++) {
				for (int sz = szLo; sz <= szHi; sz++) {
					for (int sx = sxLo; sx <= sxHi; sx++) {
						if (sections[sectionIndex(sx, sy, sz)] != null) {
							continue;
						}
						job.sx = sx;
						job.sy = sy;
						job.sz = sz;
						processSection(job);
					}
				}
			}
		} catch (Throwable t) {
			LOGGER.warn("[记忆] 封段中心兜底采集失败 center={},{},{}",
					job.centerX, job.centerY, job.centerZ, t);
			ACTIVE_CAPTURES.removeIf(candidate -> candidate.volume == this);
			discardCaptureData();
			return false;
		}
		ACTIVE_CAPTURES.removeIf(candidate -> candidate.volume == this);
		capturing = false;
		captured = true;
		return true;
	}

	/** 只清本 volume 的采集状态与半成品数组，不动调度队列（供调度器迭代中调用，避免 CME）。 */
	private void discardCaptureData() {
		capturing = false;
		Arrays.fill(sections, null);
		captured = false;
	}

	/**
	 * 每服务端 tick 驱动所有采集任务，全局共享 {@link #CAPTURE_BLOCK_BUDGET_PER_TICK} 预算。
	 * 由 {@code MemoryRecorder.tick} 在每 tick 最前面调用（不受采样间隔早退影响）。
	 * 单个任务异常只丢弃该任务，不影响其他任务与服务端 tick。
	 */
	public static void tickCaptures() {
		if (ACTIVE_CAPTURES.isEmpty()) {
			return;
		}
		int budget = CAPTURE_BLOCK_BUDGET_PER_TICK;
		for (Iterator<CaptureJob> iterator = ACTIVE_CAPTURES.iterator(); iterator.hasNext(); ) {
			CaptureJob job = iterator.next();
			boolean finished = false;
			try {
				while (budget > 0 && !job.done) {
					int calls = processSection(job);
					budget -= Math.max(1, calls);
					advanceSection(job);
					if (job.sy >= SECTIONS_Y) {
						job.done = true;
					}
				}
				finished = job.done;
			} catch (Throwable t) {
				// 单任务采集异常：丢弃半成品并移出队列，绝不让异常冒泡到服务端 tick。
				// 这里不能调 abortCapture()（其 removeIf 会与当前迭代器冲突），直接清数据后用迭代器移除。
				LOGGER.warn("[记忆] 体积快照分帧采集异常，丢弃半成品 center={},{},{}",
						job.centerX, job.centerY, job.centerZ, t);
				job.volume.discardCaptureData();
				iterator.remove();
				continue;
			}
			if (finished) {
				job.volume.capturing = false;
				job.volume.captured = true;
				iterator.remove();
			}
		}
	}

	/** 推进到下一个区块段切片（顺序与旧实现 ly→lz→lx 一致：sy 外、sz 中、sx 内）。 */
	private static void advanceSection(CaptureJob job) {
		job.sx++;
		if (job.sx >= SECTIONS_X) {
			job.sx = 0;
			job.sz++;
		}
		if (job.sz >= SECTIONS_Z) {
			job.sz = 0;
			job.sy++;
		}
	}

	/**
	 * 处理一个 16×16×16 区块段切片，返回本次实际 getBlockState 次数（用于预算扣减）。
	 * 段内逐格顺序与旧的三层循环一致；世界高度外的 y 直接跳过（旧实现按 ly 判 bottom/top）。
	 */
	private static int processSection(CaptureJob job) {
		int baseX = job.centerX - RADIUS_XZ + job.sx * SECTION;
		int baseY = job.centerY - RADIUS_Y + job.sy * SECTION;
		int baseZ = job.centerZ - RADIUS_XZ + job.sz * SECTION;
		BlockPos.Mutable pos = new BlockPos.Mutable();
		int calls = 0;
		for (int ly = 0; ly < SECTION; ly++) {
			int worldY = baseY + ly;
			if (worldY < job.bottom || worldY >= job.top) {
				continue;
			}
			for (int lz = 0; lz < SECTION; lz++) {
				int worldZ = baseZ + lz;
				// R-D：没加载的区块一律不采。1.20.1 的 ServerWorld.getBlockState 会走
				// getChunk(..., create=true)，在主线程同步读盘/生成区块；视距压到 6-8 时
				// 128 格快照的四角正好落在未加载区，开段后十几秒里就会规律性卡顿。
				// 跳过未加载切片只是让那一角记忆里没有方块，比卡服好。
				int chunkZ = worldZ >> 4;
				int firstChunkX = baseX >> 4;
				int lastChunkX = (baseX + SECTION - 1) >> 4;
				boolean firstLoaded = job.world.isChunkLoaded(firstChunkX, chunkZ);
				boolean lastLoaded = firstChunkX == lastChunkX
						|| job.world.isChunkLoaded(lastChunkX, chunkZ);
				if (!firstLoaded && !lastLoaded) {
					continue;
				}
				boolean straddlesChunks = !firstLoaded || !lastLoaded;
				for (int lx = 0; lx < SECTION; lx++) {
					int worldX = baseX + lx;
					if (straddlesChunks && !job.world.isChunkLoaded(worldX >> 4, chunkZ)) {
						continue;
					}
					pos.set(worldX, worldY, worldZ);
					BlockState state = job.world.getBlockState(pos);
					calls++;
					if (state.isAir()) {
						continue;
					}
					// 水和岩浆等纯流体不复制：放回记忆里会流动，既卡又容易淹掉整片地。
					// 但 waterlogged 固体方块（含水楼梯/台阶等）不是 FluidBlock，必须保留：
					// 其含水状态已编码在 BlockState rawId 里，回放 setBlockState 会一并还原。
					if (!isPureFluid(state)) {
						int localX = job.sx * SECTION + lx;
						int localY = job.sy * SECTION + ly;
						int localZ = job.sz * SECTION + lz;
						job.volume.setRaw(localX, localY, localZ,
								Block.getRawIdFromState(state), stableStateKey(state));
					}
				}
			}
		}
		return calls;
	}

	/**
	 * 是否为“纯流体方块”（水/岩浆等 FluidBlock 本体）。
	 *
	 * <p>旧判定 {@code state.getFluidState().isEmpty()} 会把 waterlogged 固体方块一并跳过
	 * （它们的 FluidState 非空），导致含水楼梯/台阶在记忆快照里整体丢失。这里改为只跳过
	 * 流体方块自身；waterlogged 固体的流体来自方块属性，rawId 已携带，照常采集。
	 */
	private static boolean isPureFluid(BlockState state) {
		return state.getBlock() instanceof FluidBlock;
	}

	/**
	 * 生成跨版本稳定的方块状态键：{@code minecraft:id[prop=value,...]}。
	 * 与数字 rawId 并行保存（新 JSON 键 {@code pn}），只作保护，不改变现有 palette/data 语义。
	 * 取不到时返回空串，退化为旧的纯 rawId 行为。
	 */
	private static String stableStateKey(BlockState state) {
		try {
			StringBuilder builder = new StringBuilder(Registries.BLOCK.getId(state.getBlock()).toString());
			Map<Property<?>, Comparable<?>> entries = state.getEntries();
			if (!entries.isEmpty()) {
				builder.append('[');
				boolean first = true;
				for (Map.Entry<Property<?>, Comparable<?>> entry : entries.entrySet()) {
					if (!first) {
						builder.append(',');
					}
					first = false;
					builder.append(entry.getKey().getName()).append('=').append(entry.getValue());
				}
				builder.append(']');
			}
			return builder.toString();
		} catch (RuntimeException ignored) {
			return "";
		}
	}

	/** 解析稳定键里的方块注册 id（方括号前的部分）；非法返回 null。 */
	private static String recordedBlockId(String stableKey) {
		if (stableKey == null || stableKey.isEmpty()) {
			return null;
		}
		int bracket = stableKey.indexOf('[');
		String idPart = bracket < 0 ? stableKey : stableKey.substring(0, bracket);
		return idPart.isEmpty() ? null : idPart;
	}

	/** 跨版本 rawId 错位时，用稳定键重建方块状态；失败返回 null（调用方保留 raw 映射结果）。 */
	private static BlockState rebuildStableState(String stableKey) {
		try {
			int bracket = stableKey.indexOf('[');
			String idPart = bracket < 0 ? stableKey : stableKey.substring(0, bracket);
			Block block = Registries.BLOCK.getOrEmpty(new Identifier(idPart)).orElse(null);
			if (block == null) {
				return null;
			}
			BlockState state = block.getDefaultState();
			if (bracket < 0 || stableKey.length() <= bracket + 1) {
				return state;
			}
			String props = stableKey.substring(bracket + 1, stableKey.length() - 1);
			if (props.isEmpty()) {
				return state;
			}
			for (String pair : props.split(",")) {
				int eq = pair.indexOf('=');
				if (eq <= 0) {
					continue;
				}
				String name = pair.substring(0, eq);
				String value = pair.substring(eq + 1);
				for (Property<?> property : state.getProperties()) {
					if (!property.getName().equals(name)) {
						continue;
					}
					Optional<? extends Comparable<?>> parsed = property.parse(value);
					if (parsed.isPresent()) {
						state = applyProperty(state, property, parsed.get());
					}
					break;
				}
			}
			return state;
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static BlockState applyProperty(BlockState state, Property property, Comparable value) {
		return state.with(property, value);
	}

	/** 一个待采集的区块段切片任务（游标按 sy→sz→sx 推进）。 */
	private static final class CaptureJob {
		final MemoryVolume volume;
		final ServerWorld world;
		final int centerX;
		final int centerY;
		final int centerZ;
		final int bottom;
		final int top;
		int sx;
		int sy;
		int sz;
		boolean done;

		CaptureJob(MemoryVolume volume, ServerWorld world, int centerX, int centerY, int centerZ,
				int bottom, int top) {
			this.volume = volume;
			this.world = world;
			this.centerX = centerX;
			this.centerY = centerY;
			this.centerZ = centerZ;
			this.bottom = bottom;
			this.top = top;
		}
	}

	private int sectionIndex(int sx, int sy, int sz) {
		return (sy * SECTIONS_Z + sz) * SECTIONS_X + sx;
	}

	private void setRaw(int lx, int ly, int lz, int rawId, String stableKey) {
		int sx = lx / SECTION;
		int sy = ly / SECTION;
		int sz = lz / SECTION;
		if (sx < 0 || sx >= SECTIONS_X || sy < 0 || sy >= SECTIONS_Y
				|| sz < 0 || sz >= SECTIONS_Z) {
			return;
		}
		int index = sectionIndex(sx, sy, sz);
		Section section = sections[index];
		if (section == null) {
			section = new Section();
			sections[index] = section;
		}
		section.set(lx % SECTION, ly % SECTION, lz % SECTION, rawId, stableKey);
	}

	public boolean isEmpty() {
		if (!captured) {
			return true;
		}
		for (Section section : sections) {
			if (section != null && section.nonAir > 0) {
				return false;
			}
		}
		return true;
	}

	public int offsetX() {
		return -RADIUS_XZ;
	}

	public int offsetY() {
		return -RADIUS_Y;
	}

	public int offsetZ() {
		return -RADIUS_XZ;
	}

	public boolean coversColumn(int segmentX, int segmentZ) {
		return segmentX >= offsetX() && segmentX < offsetX() + SIZE_XZ
				&& segmentZ >= offsetZ() && segmentZ < offsetZ() + SIZE_XZ;
	}

	public BlockState stateAt(int lx, int ly, int lz) {
		if (lx < 0 || lx >= SIZE_XZ || ly < 0 || ly >= SIZE_Y || lz < 0 || lz >= SIZE_XZ) {
			return AIR;
		}
		int sx = lx / SECTION;
		int sy = ly / SECTION;
		int sz = lz / SECTION;
		Section section = sections[sectionIndex(sx, sy, sz)];
		return section == null ? AIR
				: section.stateAt(lx % SECTION, ly % SECTION, lz % SECTION);
	}

	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("w", SIZE_XZ);
		json.addProperty("h", SIZE_Y);
		json.addProperty("d", SIZE_XZ);
		json.addProperty("px", offsetX());
		json.addProperty("py", offsetY());
		json.addProperty("pz", offsetZ());

		JsonArray sectionArray = new JsonArray();
		for (int sy = 0; sy < SECTIONS_Y; sy++) {
			for (int sz = 0; sz < SECTIONS_Z; sz++) {
				for (int sx = 0; sx < SECTIONS_X; sx++) {
					Section section = sections[sectionIndex(sx, sy, sz)];
					if (section == null || section.nonAir <= 0) {
						continue;
					}
					JsonObject one = new JsonObject();
					one.addProperty("sx", sx);
					one.addProperty("sy", sy);
					one.addProperty("sz", sz);
					JsonArray paletteArray = new JsonArray();
					section.palette.forEach(paletteArray::add);
					one.add("palette", paletteArray);
					// 新增键 pn：与 palette 下标一一对应的跨版本稳定状态键；老档无此键时读取走 rawId 旧路径。
					JsonArray paletteKeyArray = new JsonArray();
					section.paletteKeys.forEach(paletteKeyArray::add);
					one.add("pn", paletteKeyArray);
					ByteBuffer buffer = ByteBuffer.allocate(SECTION_VOLUME * 2).order(ByteOrder.LITTLE_ENDIAN);
					for (short value : section.blocks) {
						buffer.putShort(value);
					}
					// R-C：先 Deflate(GZIP) 再 Base64。调色板字节流里空气占绝大多数，
					// 压缩比通常 5-10 倍；写 z=true，读侧按标志解压，老档（无 z 键）走原路径。
					byte[] raw = buffer.array();
					byte[] payload = raw;
					boolean zipped = false;
					try {
						java.io.ByteArrayOutputStream bos =
								new java.io.ByteArrayOutputStream(Math.max(64, raw.length / 4));
						try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bos)) {
							gz.write(raw);
						}
						if (bos.size() < raw.length) {
							payload = bos.toByteArray();
							zipped = true;
						}
					} catch (IOException ignored) {
						// 压缩失败就存原文，不因为省空间而丢数据
					}
					one.addProperty("data", Base64.getEncoder().encodeToString(payload));
					if (zipped) {
						one.addProperty("z", true);
					}
					sectionArray.add(one);
				}
			}
		}
		json.add("sections", sectionArray);
		return json;
	}

	public static MemoryVolume fromJson(JsonObject json) {
		MemoryVolume volume = new MemoryVolume();
		try {
			if (json == null) {
				return volume;
			}
			// 新版：按 16×16×16 区块段保存。
			if (json.has("sections") && json.get("sections").isJsonArray()) {
				for (var element : json.getAsJsonArray("sections")) {
					if (!element.isJsonObject()) {
						continue;
					}
					JsonObject one = element.getAsJsonObject();
					int sx = intOr(one, "sx", 0);
					int sy = intOr(one, "sy", 0);
					int sz = intOr(one, "sz", 0);
					if (sx < 0 || sx >= SECTIONS_X || sy < 0 || sy >= SECTIONS_Y
							|| sz < 0 || sz >= SECTIONS_Z) {
						continue;
					}
					Section section = new Section();
					if (one.has("palette") && one.get("palette").isJsonArray()) {
						section.palette.clear();
						section.paletteIndex.clear();
						section.paletteKeys.clear();
						for (var color : one.getAsJsonArray("palette")) {
							section.palette.add(color.getAsInt());
						}
						// pn 为新增键：老档缺失时全部补空串，stateAt 退回纯 rawId 映射。
						JsonArray keyArray = one.has("pn") && one.get("pn").isJsonArray()
								? one.getAsJsonArray("pn") : null;
						for (int i = 0; i < section.palette.size(); i++) {
							section.paletteIndex.put(section.palette.get(i), i);
							String stableKey = "";
							if (keyArray != null && i < keyArray.size()
									&& keyArray.get(i).isJsonPrimitive()) {
								stableKey = keyArray.get(i).getAsString();
							}
							section.paletteKeys.add(stableKey);
						}
					}
					if (!one.has("data") || !one.get("data").isJsonPrimitive()) {
						continue;
					}
					byte[] decoded;
					boolean zipped = one.has("z") && one.get("z").isJsonPrimitive()
							&& one.get("z").getAsBoolean();
					if (zipped) {
						// R-C 读侧：base64 → gunzip。坏包按坏数据跳过，不影响其他切片。
						try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(
								new java.io.ByteArrayInputStream(
										Base64.getDecoder().decode(one.get("data").getAsString())))) {
							decoded = gz.readAllBytes();
						} catch (IOException corrupt) {
							continue;
						}
					} else {
						decoded = Base64.getDecoder().decode(one.get("data").getAsString());
					}
					if (decoded.length != SECTION_VOLUME * 2) {
						continue;
					}
					ByteBuffer buffer = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN);
					for (int i = 0; i < section.blocks.length; i++) {
						section.blocks[i] = buffer.getShort();
						if ((section.blocks[i] & 0xFFFF) > 0) {
							section.nonAir++;
						}
					}
					if (section.nonAir > 0) {
						volume.sections[volume.sectionIndex(sx, sy, sz)] = section;
					}
				}
				volume.captured = true;
				return volume;
			}

			// 旧版：整块 palette + data；放到新范围的正中心。
			if (!json.has("data") || !json.get("data").isJsonPrimitive()) {
				return volume;
			}
			int w = Math.max(1, intOr(json, "w", 24));
			int h = Math.max(1, intOr(json, "h", 32));
			int d = Math.max(1, intOr(json, "d", w));
			List<Integer> oldPalette = new ArrayList<>();
			oldPalette.add(0);
			if (json.has("palette") && json.get("palette").isJsonArray()) {
				oldPalette.clear();
				for (var color : json.getAsJsonArray("palette")) {
					oldPalette.add(color.getAsInt());
				}
			}
			byte[] decoded = Base64.getDecoder().decode(json.get("data").getAsString());
			if (decoded.length != w * h * d * 2) {
				return volume;
			}
			ByteBuffer buffer = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN);
			for (int y = 0; y < h; y++) {
				for (int z = 0; z < d; z++) {
					for (int x = 0; x < w; x++) {
						int index = buffer.getShort() & 0xFFFF;
						if (index <= 0 || index >= oldPalette.size()) {
							continue;
						}
						int nx = x - w / 2 + SIZE_XZ / 2;
						int ny = y - h / 2 + SIZE_Y / 2;
						int nz = z - d / 2 + SIZE_XZ / 2;
						// 旧版扁平格式没有稳定键，传 null：回放时沿用 rawId 映射结果（旧行为）。
						volume.setRaw(nx, ny, nz, oldPalette.get(index), null);
					}
				}
			}
			volume.captured = true;
		} catch (RuntimeException ignored) {
			// 坏数据按没有三维快照处理，仍然能看出高度图。
		}
		return volume;
	}

	private static int intOr(JsonObject json, String key, int fallback) {
		try {
			return json.has(key) ? json.get(key).getAsInt() : fallback;
		} catch (RuntimeException ignored) {
			return fallback;
		}
	}

	/** 一个 16×16×16 的区块段；空气段不创建。 */
	private static final class Section {
		private final List<Integer> palette = new ArrayList<>();
		/**
		 * 与 {@link #palette} 下标一一对应的跨版本稳定状态键（新增保护，不改变 palette 语义）。
		 * 老档没有 {@code pn} 键时全部为空串，回放走纯 rawId 旧路径。
		 */
		private final List<String> paletteKeys = new ArrayList<>();
		private final Map<Integer, Integer> paletteIndex = new HashMap<>();
		private final short[] blocks = new short[SECTION_VOLUME];
		/**
		 * v19：调色板下标 → 解析后的 BlockState 缓存。
		 *
		 * <p>回放一个区块要读 3 万多次 {@link #stateAt}；旧实现每次都做
		 * rawId→BlockState 和注册名比对，是开壳卡顿的主因之一。同一段内调色板
		 * 通常只有几十种方块，按槽位缓存后回放只剩一次数组读取。
		 */
		private BlockState[] paletteStates = new BlockState[0];
		private int nonAir;

		private Section() {
			palette.add(0);
			paletteKeys.add("");
			paletteIndex.put(0, 0);
		}

		private void set(int lx, int ly, int lz, int rawId, String stableKey) {
			int index = indexOf(rawId, stableKey);
			if (index <= 0) {
				return;
			}
			int slot = (ly * SECTION + lz) * SECTION + lx;
			if (blocks[slot] == 0) {
				nonAir++;
			}
			blocks[slot] = (short) index;
		}

		private int indexOf(int stateId, String stableKey) {
			Integer existing = paletteIndex.get(stateId);
			if (existing != null) {
				return existing;
			}
			if (palette.size() >= Short.MAX_VALUE) {
				return 0;
			}
			int index = palette.size();
			palette.add(stateId);
			paletteKeys.add(stableKey == null ? "" : stableKey);
			paletteIndex.put(stateId, index);
			return index;
		}

		private BlockState stateAt(int lx, int ly, int lz) {
			int index = blocks[(ly * SECTION + lz) * SECTION + lx] & 0xFFFF;
			if (index <= 0 || index >= palette.size()) {
				return AIR;
			}
			if (index < paletteStates.length) {
				BlockState cached = paletteStates[index];
				if (cached != null) {
					return cached;
				}
			}
			int rawId = palette.get(index);
			BlockState mapped;
			try {
				mapped = Block.getStateFromRawId(rawId);
			} catch (RuntimeException ignored) {
				return AIR;
			}
			// 跨版本保护：rawId 是版本相关的运行时编号，换版本后同一数字可能静默映射到别的方块。
			// 有稳定键时先校验注册 id 是否仍是录制时的方块；一致则完全沿用 raw 映射结果（含属性），
			// 不一致才用稳定键重建；重建失败也保留 raw 映射结果（不改变原有兜底行为）。
			String stableKey = index < paletteKeys.size() ? paletteKeys.get(index) : "";
			String recordedId = recordedBlockId(stableKey);
			if (recordedId == null) {
				return cacheState(index, mapped);
			}
			String mappedId;
			try {
				mappedId = Registries.BLOCK.getId(mapped.getBlock()).toString();
			} catch (RuntimeException ignored) {
				mappedId = "";
			}
			if (recordedId.equals(mappedId)) {
				return cacheState(index, mapped);
			}
			BlockState rebuilt = rebuildStableState(stableKey);
			if (rebuilt != null) {
				warnRawMismatchOnce(recordedId, mappedId, rawId);
				return cacheState(index, rebuilt);
			}
			return cacheState(index, mapped);
		}

		/** 把解析结果写回调色板槽位；调色板只增不减，扩容后旧缓存保留。 */
		private BlockState cacheState(int index, BlockState state) {
			if (index >= paletteStates.length) {
				int size = Math.max(index + 1, palette.size());
				paletteStates = Arrays.copyOf(paletteStates, size);
			}
			paletteStates[index] = state;
			return state;
		}
	}

	/** 同一对“录制 id / 错块 id”只 warn 一次，避免回放大片错块时刷爆日志。 */
	private static void warnRawMismatchOnce(String recordedId, String mappedId, int rawId) {
		String key = recordedId + "->" + mappedId;
		synchronized (WARNED_ONCE) {
			if (WARNED_ONCE.size() >= WARNED_CAP) {
				WARNED_ONCE.clear();
			}
			if (!WARNED_ONCE.add(key)) {
				return;
			}
		}
		LOGGER.warn("[记忆] 体积快照 rawId 跨版本错位，已按稳定键重建：录制={} 映射={} rawId={}",
				recordedId, mappedId, rawId);
	}
}
