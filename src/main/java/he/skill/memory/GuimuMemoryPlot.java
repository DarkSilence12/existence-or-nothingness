package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母记忆基地的地块分配表。
 *
 * <p>每个玩家一个唯一 {@code plotIndex}，不拿 UUID 直接当坐标，
 * 避免两个玩家撞到同一块地。分配结果写在存档根目录的
 * {@code eon_guimu_memory_plots.json}，服务器重启后不变。
 *
 * <p>坐标：16 列网格，中心间距 256，地块 128×128，中间留 128 格隔离带。
 * 第 {@code index} 块地的左下角是
 * {@code (index % 16 × 256, index / 16 × 256)}，中心再加 64。
 * 256 块用完后索引继续往后长，第二行不够就自动往下一行排，不回收旧地块。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuMemoryPlot {

	public static final int GRID = 16;
	public static final int SPACING = 256;
	public static final int SIZE = 128;
	public static final int HALF = SIZE / 2;

	/** 初始网格容量：16×16 = 256 块（设计 §八）；超过后按行继续向后排，不回收旧地。 */
	public static final int INITIAL_PLOT_COUNT = GRID * GRID;

	public static final int BASE_Y = 64;
	public static final int SPAWN_Y = 69;
	/** 基岩层相对 {@link #BASE_Y} 的偏移（超平坦：基岩 1 层）。 */
	public static final int BEDROCK_OFFSET = 0;
	/** 泥土层数量（超平坦：泥土 3 层）。 */
	public static final int DIRT_LAYER_COUNT = 3;
	/** 草方块层相对 {@link #BASE_Y} 的偏移（基岩 1 + 泥土 3 = 第 4 层，y=68）。 */
	public static final int GRASS_OFFSET = BEDROCK_OFFSET + DIRT_LAYER_COUNT + 1;
	/** 玩家站立层（草方块上一层，y=69），与 {@link #SPAWN_Y} 一致。 */
	public static final int STAND_Y = BASE_Y + GRASS_OFFSET + 1;

	private static final String FILE_NAME = "eon_guimu_memory_plots.json";
	private static final Map<UUID, Integer> PLOTS = new HashMap<>();
	private static final Set<Integer> USED = new HashSet<>();

	private static int next;
	private static Path file;
	private static boolean loaded;

	private GuimuMemoryPlot() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(GuimuMemoryPlot::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			// 先落盘，再清空静态表，避免同一 JVM 内重启服务端后读到上一轮的地块分配
			save();
			PLOTS.clear();
			USED.clear();
			next = 0;
			file = null;
			loaded = false;
		});
	}

	/** 玩家的地块；没有就分配一块并落盘。 */
	public static Plot forPlayer(UUID player) {
		return plot(indexFor(player));
	}

	/** 只读当前索引；没有返回 -1，不分配。 */
	public static int existingIndex(UUID player) {
		if (player == null) {
			return -1;
		}
		Integer index = PLOTS.get(player);
		return index == null ? -1 : index;
	}

	/**
	 * 只读快照：当前已分配的 {@code owner → plotIndex}（A4 迁移枚举 owner 用）。
	 *
	 * <p>返回副本，调用方遍历期间即使别的线程改表也不会 {@link java.util.ConcurrentModificationException}；
	 * 不触发分配、不写盘。服务端线程串行访问，正常情况下就是同一份表的拷贝。
	 */
	public static Map<UUID, Integer> snapshot() {
		return new LinkedHashMap<>(PLOTS);
	}

	public static int indexFor(UUID player) {
		if (player == null) {
			return -1;
		}
		Integer existing = PLOTS.get(player);
		if (existing != null) {
			return existing;
		}
		int index = next;
		while (USED.contains(index)) {
			index++;
		}
		next = index + 1;
		PLOTS.put(player, index);
		USED.add(index);
		if (index >= INITIAL_PLOT_COUNT) {
			// 设计 §八：人多扩到 32×32；但 32×32 自动迁移在设计 §13 暂缓清单内，
			// 这里只告警并继续按行向后排（坐标公式天然支持，不会与旧地块重叠），不做迁移。
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆基地地块已超过初始 {} 块（当前 #{}），"
					+ "32×32 自动扩容迁移按设计 §13 暂缓，暂按行向后追加",
					ExistenceOrNothingness.MOD_ID, INITIAL_PLOT_COUNT, index + 1);
		}
		save();
		return index;
	}

	public static Plot plot(int index) {
		int safe = Math.max(0, index);
		int minX = (safe % GRID) * SPACING;
		int minZ = (safe / GRID) * SPACING;
		return new Plot(safe, minX, minZ, minX + SIZE - 1, minZ + SIZE - 1,
				minX + HALF, minZ + HALF);
	}

	public static boolean contains(Plot plot, double x, double z) {
		return plot != null
				&& x >= plot.minX() && x < plot.minX() + SIZE
				&& z >= plot.minZ() && z < plot.minZ() + SIZE;
	}

	public static double clampX(Plot plot, double x) {
		return Math.max(plot.minX() + 1.0, Math.min(plot.maxX() - 0.5, x));
	}

	public static double clampZ(Plot plot, double z) {
		return Math.max(plot.minZ() + 1.0, Math.min(plot.maxZ() - 0.5, z));
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		PLOTS.clear();
		USED.clear();
		next = 0;
		try {
			JsonObject obj = JsonFiles.readOrNull(file);
			if (obj != null) {
				if (obj.has("next")) {
					next = Math.max(0, obj.get("next").getAsInt());
				}
				if (obj.has("plots") && obj.get("plots").isJsonArray()) {
					JsonArray array = obj.getAsJsonArray("plots");
					for (JsonElement element : array) {
						if (!element.isJsonObject()) {
							continue;
						}
						JsonObject entry = element.getAsJsonObject();
						try {
							UUID id = UUID.fromString(entry.get("uuid").getAsString());
							int index = Math.max(0, entry.get("index").getAsInt());
							PLOTS.put(id, index);
							USED.add(index);
						} catch (RuntimeException ignored) {
							// 单条坏数据跳过
						}
					}
				}
			}
			loaded = true;
		} catch (Throwable t) {
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母地块表载入失败，本次不覆盖",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void save() {
		if (file == null || !loaded) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			obj.addProperty("next", next);
			JsonArray array = new JsonArray();
			for (Map.Entry<UUID, Integer> entry : PLOTS.entrySet()) {
				JsonObject item = new JsonObject();
				item.addProperty("uuid", entry.getKey().toString());
				item.addProperty("index", entry.getValue());
				array.add(item);
			}
			obj.add("plots", array);
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母地块表保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public record Plot(int index, int minX, int minZ, int maxX, int maxZ,
					   int centerX, int centerZ) {
	}
}