package he.god;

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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 虚无神破境 · 存档级状态。
 *
 * <p>和 {@link he.ritual.RitualStore} 一样的写法：世界存档根目录下一个 json，
 * 不依赖本体的 ConfigAPI（那玩意不落盘）。
 *
 * <p>存的是「这一趟仪式走到哪了」：三座碑的坐标（按认碑顺序）、当前幕、
 * 已喂的鬼、仪式开始时的自我值、失败锁。神胎实体本身不存，重启后按阶段重新生成。
 *
 * @author 长河
 * @license MIT
 */
public final class GodRitualStore {

	/** 还没开始，可以在三界认碑。 */
	public static final int PHASE_IDLE = 0;
	/** 三碑齐，等玩家从第一座碑开始。 */
	public static final int PHASE_READY = 1;
	/** 理论神格已落下，等驾驭 + 观测。 */
	public static final int PHASE_FALLEN = 2;
	/** 正在三座碑之间打神胎、喂鬼、烧碑。 */
	public static final int PHASE_ACT = 3;
	/** 无我之境，喂最后两只 + 铃叠加战。 */
	public static final int PHASE_FINAL = 4;
	/** 已入第六槽，金棺固化中。 */
	public static final int PHASE_SEAL = 5;
	/** 已成神。 */
	public static final int PHASE_DONE = 6;

	private static final String FILE_NAME = "eon_god_ritual.json";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static int phase = PHASE_IDLE;
	private static UUID owner;
	private static final List<String> BEACONS = new ArrayList<>();
	private static int actIndex;
	private static final Set<String> FED = new LinkedHashSet<>();
	private static long unstableUntil;
	private static int selfAtStart = 100;
	private static int layers;
	private static boolean replaced;
	private static String coffinKey = "";

	private static Path file;

	private GodRitualStore() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(GodRitualStore::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 读写
	// ------------------------------------------------------------------

	public static int phase() {
		return phase;
	}

	public static void setPhase(int value) {
		phase = value;
		save();
	}

	public static UUID owner() {
		return owner;
	}

	public static void setOwner(UUID value) {
		owner = value;
		save();
	}

	public static boolean isOwner(UUID id) {
		return id != null && id.equals(owner);
	}

	public static List<String> beacons() {
		return BEACONS;
	}

	public static boolean addBeacon(String key) {
		if (key == null || key.isEmpty() || BEACONS.size() >= 3 || BEACONS.contains(key)) {
			return false;
		}
		BEACONS.add(key);
		save();
		return true;
	}

	public static void clearBeacons() {
		BEACONS.clear();
		save();
	}

	public static int actIndex() {
		return actIndex;
	}

	public static void setActIndex(int value) {
		actIndex = value;
		save();
	}

	public static Set<String> fed() {
		return FED;
	}

	public static boolean addFed(String type) {
		if (type == null || !FED.add(type)) {
			return false;
		}
		save();
		return true;
	}

	public static boolean fed(String type) {
		return type != null && FED.contains(type);
	}

	public static long unstableUntil() {
		return unstableUntil;
	}

	public static boolean unstable(long now) {
		return unstableUntil > now;
	}

	public static void setUnstable(long until) {
		unstableUntil = until;
		save();
	}

	public static int selfAtStart() {
		return selfAtStart;
	}

	public static void setSelfAtStart(int value) {
		selfAtStart = value;
		save();
	}

	public static int layers() {
		return layers;
	}

	public static void setLayers(int value) {
		layers = Math.max(0, value);
		save();
	}

	public static boolean replaced() {
		return replaced;
	}

	public static void setReplaced(boolean value) {
		replaced = value;
		save();
	}

	public static String coffinKey() {
		return coffinKey;
	}

	public static void setCoffinKey(String value) {
		coffinKey = value == null ? "" : value;
		save();
	}

	/** 清掉整趟仪式（不动失败锁）。 */
	public static void clearRun() {
		phase = PHASE_IDLE;
		owner = null;
		BEACONS.clear();
		actIndex = 0;
		FED.clear();
		layers = 0;
		replaced = false;
		coffinKey = "";
		selfAtStart = 100;
		save();
	}

	public static void clearAll() {
		clearRun();
		unstableUntil = 0L;
		save();
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	public static boolean save() {
		if (file == null) {
			return false;
		}
		try {
			JsonObject obj = new JsonObject();
			obj.addProperty("phase", phase);
			obj.addProperty("owner", owner == null ? "" : owner.toString());
			JsonArray beacons = new JsonArray();
			BEACONS.forEach(beacons::add);
			obj.add("beacons", beacons);
			obj.addProperty("actIndex", actIndex);
			JsonArray fed = new JsonArray();
			FED.forEach(fed::add);
			obj.add("fed", fed);
			obj.addProperty("unstableUntil", unstableUntil);
			obj.addProperty("selfAtStart", selfAtStart);
			obj.addProperty("layers", layers);
			obj.addProperty("replaced", replaced);
			obj.addProperty("coffin", coffinKey);
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(obj, writer);
			}
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 虚无神仪式存档写入失败",
					ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	private static void load(MinecraftServer server) {
		resetFields();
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
				phase = obj.has("phase") ? obj.get("phase").getAsInt() : PHASE_IDLE;
				String id = obj.has("owner") ? obj.get("owner").getAsString() : "";
				owner = id.isEmpty() ? null : UUID.fromString(id);
				if (obj.has("beacons") && obj.get("beacons").isJsonArray()) {
					for (JsonElement element : obj.getAsJsonArray("beacons")) {
						String key = element.getAsString();
						if (!key.isEmpty() && BEACONS.size() < 3) {
							BEACONS.add(key);
						}
					}
				}
				actIndex = obj.has("actIndex") ? obj.get("actIndex").getAsInt() : 0;
				if (obj.has("fed") && obj.get("fed").isJsonArray()) {
					for (JsonElement element : obj.getAsJsonArray("fed")) {
						FED.add(element.getAsString());
					}
				}
				unstableUntil = obj.has("unstableUntil")
						? obj.get("unstableUntil").getAsLong() : 0L;
				selfAtStart = obj.has("selfAtStart") ? obj.get("selfAtStart").getAsInt() : 100;
				layers = obj.has("layers") ? obj.get("layers").getAsInt() : 0;
				replaced = obj.has("replaced") && obj.get("replaced").getAsBoolean();
				coffinKey = obj.has("coffin") ? obj.get("coffin").getAsString() : "";
			}
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 虚无神仪式存档载入：phase={} 碑={} 幕={} 已喂={}",
					ExistenceOrNothingness.MOD_ID, phase, BEACONS.size(), actIndex, FED.size());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 虚无神仪式存档载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void resetFields() {
		phase = PHASE_IDLE;
		owner = null;
		BEACONS.clear();
		actIndex = 0;
		FED.clear();
		layers = 0;
		replaced = false;
		coffinKey = "";
		selfAtStart = 100;
		unstableUntil = 0L;
	}
}
