package he.skill;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 失明白名单 —— 被写进名单的玩家<b>不会</b>被鬼域技能一的失明影响。
 *
 * <p>存成世界存档根目录下的 {@code eon_blind_whitelist.json}
 * （{@code uuid -> 玩家名}），跟着存档走，重启不丢。
 *
 * <p>用 JSON 而不是本体的 {@code ConfigAPI}：本体那套 save/load 是空实现
 * （见 {@code AddonConfig} 的注释），写进去也不会落盘。
 *
 * @author 长河
 * @license MIT
 */
public final class BlindWhitelist {

	private static final String FILE_NAME = "eon_blind_whitelist.json";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** uuid -> 玩家名（只用于展示，判定只看 uuid）。 */
	private static final Map<UUID, String> ENTRIES = new LinkedHashMap<>();

	private static Path file;

	private BlindWhitelist() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(BlindWhitelist::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 判定 / 修改
	// ------------------------------------------------------------------

	public static boolean isImmune(PlayerEntity player) {
		return player != null && ENTRIES.containsKey(player.getUuid());
	}

	public static boolean add(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		boolean added = ENTRIES.put(player.getUuid(), player.getName().getString()) == null;
		save();
		return added;
	}

	/** 按名字或 uuid 移除，返回被移除的玩家名。 */
	public static String remove(String nameOrUuid) {
		if (nameOrUuid == null || nameOrUuid.isBlank()) {
			return null;
		}
		UUID byUuid = null;
		try {
			byUuid = UUID.fromString(nameOrUuid.trim());
		} catch (IllegalArgumentException ignored) {
			// 不是 uuid，按名字找
		}
		for (Map.Entry<UUID, String> e : ENTRIES.entrySet()) {
			if (e.getKey().equals(byUuid) || e.getValue().equalsIgnoreCase(nameOrUuid.trim())) {
				ENTRIES.remove(e.getKey());
				save();
				return e.getValue();
			}
		}
		return null;
	}

	public static String describe() {
		if (ENTRIES.isEmpty()) {
			return "（空）";
		}
		StringBuilder sb = new StringBuilder();
		ENTRIES.forEach((uuid, name) -> sb.append(name).append(" (").append(uuid).append(")  "));
		return sb.toString().trim();
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		ENTRIES.clear();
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
				for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
					try {
						ENTRIES.put(UUID.fromString(e.getKey()), e.getValue().getAsString());
					} catch (IllegalArgumentException ignored) {
						// 单条坏数据跳过，不影响其它条目
					}
				}
			}
			ExistenceOrNothingness.LOGGER.info("[{}] 失明白名单已载入：{} 人",
					ExistenceOrNothingness.MOD_ID, ENTRIES.size());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 失明白名单载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void save() {
		if (file == null) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			ENTRIES.forEach((uuid, name) -> obj.addProperty(uuid.toString(), name));
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(obj, writer);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 失明白名单保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
