package he.player;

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
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 每个玩家一份的跨存档标记。
 *
 * <p>目前只存 {@code omen}：同驭四鬼后的三条紫色提示是否已经播过。
 * 四鬼的结构刷新已经改成结构级的一次性记录，和玩家无关，
 * 见 {@link he.spawn.StructureHauntState}。
 *
 * <p>用世界存档根目录的 {@code eon_player_flags.json}，和
 * {@link he.skill.BlindWhitelist} 同一套写法；本体 ConfigAPI 不落盘，不能用。
 *
 * @author 长河
 * @license MIT
 */
public final class PlayerFlags {

	private static final String FILE_NAME = "eon_player_flags.json";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** 已经播过四鬼提示的玩家。 */
	private static final Set<UUID> OMEN_SHOWN = new HashSet<>();

	/** 被「抹除」后欠一次正常死亡的玩家：重连时结算。 */
	private static final Set<UUID> ERASED = new HashSet<>();

	private static Path file;

	private PlayerFlags() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(PlayerFlags::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 四鬼提示
	// ------------------------------------------------------------------

	public static boolean omenShown(UUID player) {
		return player != null && OMEN_SHOWN.contains(player);
	}

	public static void markOmenShown(UUID player) {
		if (player != null && OMEN_SHOWN.add(player)) {
			save();
		}
	}

	public static void resetOmen(UUID player) {
		if (player != null && OMEN_SHOWN.remove(player)) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 抹除待死亡
	// ------------------------------------------------------------------

	/** 这个玩家是不是被抹除后还没结算死亡。 */
	public static boolean isErased(UUID player) {
		return player != null && ERASED.contains(player);
	}

	/** 被抹除：记下来，等重连时走正常死亡。 */
	public static void markErased(UUID player) {
		if (player != null && ERASED.add(player)) {
			save();
		}
	}

	/** 死亡已结算：清掉标记。 */
	public static void clearErased(UUID player) {
		if (player != null && ERASED.remove(player)) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		OMEN_SHOWN.clear();
		ERASED.clear();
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
				if (obj.has("omen") && obj.get("omen").isJsonArray()) {
					JsonArray array = obj.getAsJsonArray("omen");
					for (JsonElement element : array) {
						try {
							if (element.isJsonPrimitive()) {
								OMEN_SHOWN.add(UUID.fromString(element.getAsString()));
							}
						} catch (RuntimeException ignored) {
							// 单条坏数据跳过
						}
					}
				}
				if (obj.has("erased") && obj.get("erased").isJsonArray()) {
					JsonArray array = obj.getAsJsonArray("erased");
					for (JsonElement element : array) {
						try {
							if (element.isJsonPrimitive()) {
								ERASED.add(UUID.fromString(element.getAsString()));
							}
						} catch (RuntimeException ignored) {
							// 单条坏数据跳过
						}
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 玩家标记载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void save() {
		if (file == null) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			JsonArray omen = new JsonArray();
			OMEN_SHOWN.forEach(uuid -> omen.add(uuid.toString()));
			obj.add("omen", omen);
			JsonArray erased = new JsonArray();
			ERASED.forEach(uuid -> erased.add(uuid.toString()));
			obj.add("erased", erased);
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(obj, writer);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 玩家标记保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
