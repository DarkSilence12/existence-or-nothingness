package he.skill;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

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

	/** uuid -> 玩家名（只用于展示，判定只看 uuid）。 */
	private static final Map<UUID, String> ENTRIES = new LinkedHashMap<>();

	private static Path file;
	/** 存档是否已成功载入（含文件不存在的全新档）；false 时拒绝回写，防止坏档被空态覆盖。 */
	private static boolean loaded;
	/** 坏档拒绝回写的 warn 只打一次，避免高频 save 刷屏；每次 load 开始时复位。 */
	private static boolean saveBlockedWarned;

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
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		saveBlockedWarned = false;
		// 跨存档串档修复：同 JVM 换存档时，先无条件清空上一档的内存名单，
		// 再读文件 / 判 null（坏档与文件不存在两条分支都不会残留上一档数据）。
		// 坏档仍置 loaded=false 拒绝回写，保护原文件（与 GodStore 载入保护样板一致）。
		ENTRIES.clear();
		JsonObject obj;
		try {
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			// 解析失败：先把坏档挪走留证，再置 loaded=false 拒绝回写；内存已清空，不带上一档数据。
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 失明白名单载入失败，坏档已备份，本次不覆盖正式存档",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		if (obj == null) {
			// 文件不存在：按全新存档处理，内存为空态，允许后续保存。
			loaded = true;
			return;
		}
		try {
			for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
				try {
					ENTRIES.put(UUID.fromString(e.getKey()), e.getValue().getAsString());
				} catch (IllegalArgumentException ignored) {
					// 单条坏数据跳过，不影响其它条目
				}
			}
			loaded = true;
			ExistenceOrNothingness.LOGGER.info("[{}] 失明白名单已载入：{} 人",
					ExistenceOrNothingness.MOD_ID, ENTRIES.size());
		} catch (Throwable t) {
			// 重建中途失败：内存可能处于半态，拒绝回写，避免把半态写回正式文件。
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 失明白名单重建失败，已拒绝回写",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void save() {
		if (file == null) {
			return;
		}
		if (!loaded) {
			if (!saveBlockedWarned) {
				saveBlockedWarned = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 失明白名单未成功载入，拒绝回写以保护坏档: {}",
						ExistenceOrNothingness.MOD_ID, file);
			}
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			ENTRIES.forEach((uuid, name) -> obj.addProperty(uuid.toString(), name));
			// 临时文件 + ATOMIC_MOVE 覆盖，任何时刻正式文件要么是旧内容、要么是新内容。
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 失明白名单保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
