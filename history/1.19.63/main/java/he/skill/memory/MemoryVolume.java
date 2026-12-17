package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 记忆中心附近的一块三维方块快照。
 *
 * <p>高度图只能看出地表轮廓，房子没有墙、屋顶和室内。这里在每段开始时
 * 抓取记录点周围 64×64×48 格的真实方块状态，入侵时按原样铺回来：
 * 墙、屋顶、树、台阶朝向都能保留。范围外的远景仍然走 {@link MemoryTerrain}
 * 高度图，避免把整片世界都存下来。
 *
 * <p>数据按 16×16×16 的区块段保存，纯空气的段直接不写。地面附近通常只有
 * 十几段非空，一段大约 150~250 KB；旧版 24×24×32 的扁平数据仍能读入，
 * 会放在新范围的正中心。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryVolume {

	/** 水平范围：64×64 格。 */
	public static final int SIZE_XZ = 64;

	/** 垂直范围：48 格。 */
	public static final int SIZE_Y = 48;

	/** 内部区块段边长。 */
	private static final int SECTION = 16;

	private static final int SECTIONS_X = SIZE_XZ / SECTION;
	private static final int SECTIONS_Y = (SIZE_Y + SECTION - 1) / SECTION;
	private static final int SECTIONS_Z = SIZE_XZ / SECTION;
	private static final int SECTION_VOLUME = SECTION * SECTION * SECTION;

	private static final int RADIUS_XZ = SIZE_XZ / 2;
	private static final int RADIUS_Y = SIZE_Y / 2;

	private final Section[] sections = new Section[SECTIONS_X * SECTIONS_Y * SECTIONS_Z];
	private boolean captured;

	public MemoryVolume() {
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
