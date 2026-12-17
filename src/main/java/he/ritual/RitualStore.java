package he.ritual;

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
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 异类仪式的存档级状态。
 *
 * <p>只存三样跨存档有意义的东西：
 * <ul>
 *   <li>{@code anomalies}：走四无仪式成为异类的玩家（和本体
 *       {@code smfs:become_aberration} 区分开，用来挂「四无」专属被动）；</li>
 *   <li>{@code unstable}：存在不稳的到期时间（毫秒），期间不能重开仪式；</li>
 *   <li>{@code bellLocked}：归零以后被锁住的铃主人，唯一性回收要跳过它。</li>
 * </ul>
 *
 * <p>和 {@link he.player.PlayerFlags} 同一套写法：世界存档根目录下一个 json。
 *
 * @author 长河
 * @license MIT
 */
public final class RitualStore {

	private static final String FILE_NAME = "eon_ritual.json";

	/** 走四无仪式成为异类的玩家。 */
	private static final Set<UUID> ANOMALIES = new HashSet<>();
	/** 存在不稳到期时间（毫秒）。 */
	private static final Map<UUID, Long> UNSTABLE = new HashMap<>();
	/** 铃被锁住的玩家，唯一性回收跳过。 */
	private static final Set<UUID> BELL_LOCKED = new HashSet<>();

	private static Path file;
	/** 存档是否已成功载入（含文件不存在的全新档）；false 时拒绝回写，防止坏档被空态覆盖。 */
	private static boolean loaded;
	/** 坏档拒绝回写的 warn 只打一次，避免高频 save 刷屏；每次 load 开始时复位。 */
	private static boolean saveBlockedWarned;

	private RitualStore() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(RitualStore::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 异类
	// ------------------------------------------------------------------

	public static boolean isAnomaly(UUID player) {
		return player != null && ANOMALIES.contains(player);
	}

	public static void markAnomaly(UUID player) {
		if (player != null && ANOMALIES.add(player)) {
			save();
		}
	}

	public static void clearAnomaly(UUID player) {
		if (player != null && ANOMALIES.remove(player)) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 存在不稳
	// ------------------------------------------------------------------

	/** 还在存在不稳期间吗。 */
	public static boolean isUnstable(UUID player, long now) {
		Long until = player == null ? null : UNSTABLE.get(player);
		return until != null && until > now;
	}

	public static long unstableUntil(UUID player) {
		Long until = player == null ? null : UNSTABLE.get(player);
		return until == null ? 0L : until;
	}

	public static void setUnstable(UUID player, long until) {
		if (player == null) {
			return;
		}
		if (until <= System.currentTimeMillis()) {
			if (UNSTABLE.remove(player) != null) {
				save();
			}
			return;
		}
		UNSTABLE.put(player, until);
		save();
	}

	public static void clearUnstable(UUID player) {
		if (player != null && UNSTABLE.remove(player) != null) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 铃锁定
	// ------------------------------------------------------------------

	public static boolean bellLocked(UUID owner) {
		return owner != null && BELL_LOCKED.contains(owner);
	}

	public static void lockBell(UUID owner) {
		if (owner != null && BELL_LOCKED.add(owner)) {
			save();
		}
	}

	public static void unlockBell(UUID owner) {
		if (owner != null && BELL_LOCKED.remove(owner)) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		saveBlockedWarned = false;
		JsonObject obj;
		try {
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			// 解析失败：先把坏档挪走留证，再置 loaded=false 拒绝回写；此时尚未清空内存，保持原态。
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式标记载入失败，坏档已备份，本次不覆盖正式存档",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		// 读文件成功（含文件不存在）后先无条件清空三张静态表：同 JVM 退回标题再开一个无此 JSON
		// 的新档时，避免上一档的仪式标记残留并被写进新档（对齐 GodStore#load 的 reset 样板）。
		ANOMALIES.clear();
		UNSTABLE.clear();
		BELL_LOCKED.clear();
		if (obj == null) {
			// 文件不存在：按全新存档处理，内存已清空，允许后续保存。
			loaded = true;
			return;
		}
		try {
			ANOMALIES.addAll(readIds(obj, "anomalies"));
			BELL_LOCKED.addAll(readIds(obj, "bellLocked"));
			if (obj.has("unstable") && obj.get("unstable").isJsonObject()) {
				for (Map.Entry<String, JsonElement> entry
						: obj.getAsJsonObject("unstable").entrySet()) {
					try {
						UNSTABLE.put(UUID.fromString(entry.getKey()),
								entry.getValue().getAsLong());
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			loaded = true;
		} catch (Throwable t) {
			// 重建中途失败：内存可能处于半态，拒绝回写，避免把半态写回正式文件。
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式标记重建失败，已拒绝回写",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static Set<UUID> readIds(JsonObject obj, String key) {
		Set<UUID> result = new HashSet<>();
		if (!obj.has(key) || !obj.get(key).isJsonArray()) {
			return result;
		}
		JsonArray array = obj.getAsJsonArray(key);
		for (JsonElement element : array) {
			try {
				if (element.isJsonPrimitive()) {
					result.add(UUID.fromString(element.getAsString()));
				}
			} catch (RuntimeException ignored) {
				// 单条坏数据跳过
			}
		}
		return result;
	}

	public static void save() {
		if (file == null) {
			return;
		}
		if (!loaded) {
			if (!saveBlockedWarned) {
				saveBlockedWarned = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 仪式标记未成功载入，拒绝回写以保护坏档: {}",
						ExistenceOrNothingness.MOD_ID, file);
			}
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			JsonArray anomalies = new JsonArray();
			ANOMALIES.forEach(id -> anomalies.add(id.toString()));
			obj.add("anomalies", anomalies);
			JsonArray locked = new JsonArray();
			BELL_LOCKED.forEach(id -> locked.add(id.toString()));
			obj.add("bellLocked", locked);
			JsonObject unstable = new JsonObject();
			UNSTABLE.forEach((id, until) -> unstable.addProperty(id.toString(), until));
			obj.add("unstable", unstable);
			// 临时文件 + ATOMIC_MOVE 覆盖，任何时刻正式文件要么是旧内容、要么是新内容。
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式标记保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
