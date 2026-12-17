package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.block.BlockState;
import net.minecraft.registry.Registries;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 一段记忆的地表高度图。
 *
 * <p>不是整块复制世界——256×256 格按 4 格精度采 64×64 个点，
 * 每个点只存「最上面那块是什么、比记录点高多少」。
 * 重建时每点铺 4×4 的两层，够看出是那片地方，又不会把 TPS 打死。
 *
 * <p>采样是滚动的：每秒 256 个点，16 秒扫完一遍，60 秒的段能扫三遍多。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryTerrain {

	/** 每个采样点覆盖的方块数（4×4）。 */
	public static final int STEP = 4;

	/**
	 * 中心到边缘（128 格）。
	 *
	 * <p>与 {@link MemoryVolume#RADIUS} 同源：地表高度图和三维快照共用唯一权威
	 * 半径，不再在本类另写一份 128/256，避免 F04 那种两套口径。
	 */
	public static final int HALF = MemoryVolume.RADIUS;

	/** 覆盖总宽度（2×HALF = 256 格 = 8 区块半径）。 */
	public static final int SPAN = HALF * 2;

	/** 采样网格边长（SPAN/STEP = 64×64）。 */
	public static final int GRID = SPAN / STEP;

	private final List<String> palette = new ArrayList<>();
	private final Map<String, Integer> paletteIndex = new HashMap<>();
	private final byte[] blocks = new byte[GRID * GRID];
	private final byte[] heights = new byte[GRID * GRID];
	private int cursor;

	public MemoryTerrain() {
		palette.add("minecraft:air");
		paletteIndex.put("minecraft:air", 0);
	}

	/** 每秒采一批点；扫完一圈自动从头继续，越晚的采样越新。 */
	public void sample(ServerWorld world, int centerX, int centerY, int centerZ, int count) {
		if (world == null) {
			return;
		}
		int bottom = world.getBottomY();
		for (int n = 0; n < count; n++) {
			int index = cursor++ & (GRID * GRID - 1);
			int gx = index % GRID;
			int gz = index / GRID;
			int wx = centerX - HALF + gx * STEP + STEP / 2;
			int wz = centerZ - HALF + gz * STEP + STEP / 2;
			int top = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, wx, wz);
			if (top <= bottom) {
				blocks[index] = 0;
				heights[index] = 0;
				continue;
			}
			BlockState state = world.getBlockState(new BlockPos(wx, top - 1, wz));
			String id = Registries.BLOCK.getId(state.getBlock()).toString();
			blocks[index] = (byte) indexOf(id);
			int offset = top - 1 - centerY;
			heights[index] = (byte) Math.max(-64, Math.min(63, offset));
		}
	}

	private int indexOf(String id) {
		Integer existing = paletteIndex.get(id);
		if (existing != null) {
			return existing;
		}
		if (palette.size() >= 255) {
			return 0;
		}
		int index = palette.size();
		palette.add(id);
		paletteIndex.put(id, index);
		return index;
	}

	public String block(int gx, int gz) {
		if (gx < 0 || gx >= GRID || gz < 0 || gz >= GRID) {
			return "minecraft:air";
		}
		int index = blocks[gz * GRID + gx] & 0xFF;
		return index < palette.size() ? palette.get(index) : "minecraft:air";
	}

	public int height(int gx, int gz) {
		if (gx < 0 || gx >= GRID || gz < 0 || gz >= GRID) {
			return 0;
		}
		return heights[gz * GRID + gx];
	}

	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		JsonArray paletteArray = new JsonArray();
		palette.forEach(paletteArray::add);
		json.add("palette", paletteArray);
		json.addProperty("blocks", Base64.getEncoder().encodeToString(blocks));
		json.addProperty("heights", Base64.getEncoder().encodeToString(heights));
		return json;
	}

	public static MemoryTerrain fromJson(JsonObject json) {
		MemoryTerrain terrain = new MemoryTerrain();
		try {
			if (json.has("palette") && json.get("palette").isJsonArray()) {
				terrain.palette.clear();
				for (var element : json.getAsJsonArray("palette")) {
					terrain.palette.add(element.getAsString());
				}
				for (int i = 0; i < terrain.palette.size(); i++) {
					terrain.paletteIndex.put(terrain.palette.get(i), i);
				}
			}
			byte[] decodedBlocks = Base64.getDecoder().decode(json.get("blocks").getAsString());
			byte[] decodedHeights = Base64.getDecoder().decode(json.get("heights").getAsString());
			if (decodedBlocks.length == terrain.blocks.length) {
				System.arraycopy(decodedBlocks, 0, terrain.blocks, 0, terrain.blocks.length);
			}
			if (decodedHeights.length == terrain.heights.length) {
				System.arraycopy(decodedHeights, 0, terrain.heights, 0, terrain.heights.length);
			}
		} catch (RuntimeException ignored) {
			// 坏数据按空地表处理
		}
		return terrain;
	}
}
