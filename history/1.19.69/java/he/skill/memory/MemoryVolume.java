package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

	/** 缺件 WARN 去重集合：同一 key 全进程只打一条，避免每轮扫描/每个 tick 刷屏。 */
	private static final Set<String> WARNED_ONCE =
			Collections.newSetFromMap(new ConcurrentHashMap<>());

	/** 去重集合上限，超过后整体清空，防止长期运行无限增长。 */
	private static final int WARNED_CAP = 4096;

	private final Section[] sections = new Section[SECTIONS_X * SECTIONS_Y * SECTIONS_Z];
	private boolean captured;

	public MemoryVolume() {
	}

	/** 权威半径取用接口（int）。C 组 MemoryRecorder 应改为引用本值，不再自写 128。 */
	public static int memoryRadius() {
		return RADIUS;
	}

	/** 权威半径的 double 形式，兼容录制侧 squaredDistanceTo(RADIUS*RADIUS) 比较。 */
	public static double memoryRadiusDouble() {
		return (double) RADIUS;
	}

	/** 垂直半高取用接口（int，=64）。C 组三处 {@code >64} 垂直过滤应改为引用本值。 */
	public static int memoryRadiusY() {
		return RADIUS_Y;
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
	 * StoredObject.x/y/z 是相对段中心的坐标；判断是否在快照范围内。
	 * 水平（X/Z）用 {@link #RADIUS_XZ}=128，垂直（Y）用 {@link #RADIUS_Y}=64。
	 * 录制侧（C）与回放侧（B）都用它做“快照内 / 快照外”判定。
	 */
	public static boolean containsRelative(double rx, double ry, double rz) {
		return Math.abs(rx) <= RADIUS_XZ
				&& Math.abs(rz) <= RADIUS_XZ
				&& Math.abs(ry) <= RADIUS_Y;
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
	 * 抓取以记录点为中心的一块方块。只做一次，放在开段时执行。
	 */
	public void capture(ServerWorld world, int centerX, int centerY, int centerZ) {
		if (world == null) {
			return;
		}
		Arrays.fill(sections, null);
		int bottom = world.getBottomY();
		int top = world.getTopY();
		for (int ly = 0; ly < SIZE_Y; ly++) {
			int worldY = centerY - RADIUS_Y + ly;
			if (worldY < bottom || worldY >= top) {
				continue;
			}
			for (int lz = 0; lz < SIZE_XZ; lz++) {
				int worldZ = centerZ - RADIUS_XZ + lz;
				for (int lx = 0; lx < SIZE_XZ; lx++) {
					int worldX = centerX - RADIUS_XZ + lx;
					BlockState state = world.getBlockState(new BlockPos(worldX, worldY, worldZ));
					// 水和岩浆不复制：放回记忆里会流动，既卡又容易淹掉整片地。
					if (!state.isAir() && state.getFluidState().isEmpty()) {
						setRaw(lx, ly, lz, Block.getRawIdFromState(state));
					}
				}
			}
		}
		captured = true;
	}

	private int sectionIndex(int sx, int sy, int sz) {
		return (sy * SECTIONS_Z + sz) * SECTIONS_X + sx;
	}

	private void setRaw(int lx, int ly, int lz, int rawId) {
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
		section.set(lx % SECTION, ly % SECTION, lz % SECTION, rawId);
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
			return Blocks.AIR.getDefaultState();
		}
		int sx = lx / SECTION;
		int sy = ly / SECTION;
		int sz = lz / SECTION;
		Section section = sections[sectionIndex(sx, sy, sz)];
		return section == null ? Blocks.AIR.getDefaultState()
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
					ByteBuffer buffer = ByteBuffer.allocate(SECTION_VOLUME * 2).order(ByteOrder.LITTLE_ENDIAN);
					for (short value : section.blocks) {
						buffer.putShort(value);
					}
					one.addProperty("data", Base64.getEncoder().encodeToString(buffer.array()));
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
						for (var color : one.getAsJsonArray("palette")) {
							section.palette.add(color.getAsInt());
						}
						for (int i = 0; i < section.palette.size(); i++) {
							section.paletteIndex.put(section.palette.get(i), i);
						}
					}
					if (!one.has("data") || !one.get("data").isJsonPrimitive()) {
						continue;
					}
					byte[] decoded = Base64.getDecoder().decode(one.get("data").getAsString());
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
						volume.setRaw(nx, ny, nz, oldPalette.get(index));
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
		private final Map<Integer, Integer> paletteIndex = new HashMap<>();
		private final short[] blocks = new short[SECTION_VOLUME];
		private int nonAir;

		private Section() {
			palette.add(0);
			paletteIndex.put(0, 0);
		}

		private void set(int lx, int ly, int lz, int rawId) {
			int index = indexOf(rawId);
			if (index <= 0) {
				return;
			}
			int slot = (ly * SECTION + lz) * SECTION + lx;
			if (blocks[slot] == 0) {
				nonAir++;
			}
			blocks[slot] = (short) index;
		}

		private int indexOf(int stateId) {
			Integer existing = paletteIndex.get(stateId);
			if (existing != null) {
				return existing;
			}
			if (palette.size() >= Short.MAX_VALUE) {
				return 0;
			}
			int index = palette.size();
			palette.add(stateId);
			paletteIndex.put(stateId, index);
			return index;
		}

		private BlockState stateAt(int lx, int ly, int lz) {
			int index = blocks[(ly * SECTION + lz) * SECTION + lx] & 0xFFFF;
			if (index <= 0 || index >= palette.size()) {
				return Blocks.AIR.getDefaultState();
			}
			try {
				return Block.getStateFromRawId(palette.get(index));
			} catch (RuntimeException ignored) {
				return Blocks.AIR.getDefaultState();
			}
		}
	}
}
