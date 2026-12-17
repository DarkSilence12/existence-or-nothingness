package he.spawn;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 已经判定过的结构刷新。
 *
 * <p>四鬼的地点刷新改成「结构第一次加载时判一次」：
 * 判过就把 {@code 结构ID@起始区块x,z} 记下来，之后不管是区块卸载重载、
 * 服务器重启还是玩家反复进出，都不会再判第二次。
 *
 * <p>存世界存档根目录的 {@code eon_structure_haunts.json}。
 * 用 {@code SERVER_STARTING} 载入，保证在出生点区块加载之前就读到；
 * 否则服务器重启后出生点附近的结构会被当成「没判过」再刷一遍。
 *
 * @author 长河
 * @license MIT
 */
public final class StructureHauntState {

	private static final String FILE_NAME = "eon_structure_haunts.json";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** 结构ID@起始区块x,z。 */
	private static final Set<String> PROCESSED = new LinkedHashSet<>();

	private static Path file;

	private StructureHauntState() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(StructureHauntState::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	public static boolean processed(String key) {
		return key != null && PROCESSED.contains(key);
	}

	public static void markProcessed(String key) {
		if (key != null && PROCESSED.add(key)) {
			save();
		}
	}

	public static int count() {
		return PROCESSED.size();
	}

	/** 调试：清空所有结构的判定记录。 */
	public static void resetAll() {
		if (!PROCESSED.isEmpty()) {
			PROCESSED.clear();
			save();
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		PROCESSED.clear();
		try {
			file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
			if (!Files.exists(file)) {
				return;
			}
			try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				JsonElement root = JsonParser.parseReader(reader);
				if (!root.isJsonObject()) {
					return;
				}
				JsonObject obj = root.getAsJsonObject();
				if (obj.has("processed") && obj.get("processed").isJsonArray()) {
					JsonArray array = obj.getAsJsonArray("processed");
					for (JsonElement element : array) {
						if (element != null && element.isJsonPrimitive()) {
							PROCESSED.add(element.getAsString());
						}
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新状态载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void save() {
		if (file == null) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			JsonArray array = new JsonArray();
			PROCESSED.forEach(array::add);
			obj.add("processed", array);
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(obj, writer);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新状态保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
