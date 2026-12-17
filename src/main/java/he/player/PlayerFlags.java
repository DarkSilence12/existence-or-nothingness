package he.player;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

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

	/** 已经播过四鬼提示的玩家。 */
	private static final Set<UUID> OMEN_SHOWN = new HashSet<>();

	/** 被「抹除」后欠一次正常死亡的玩家：重连时结算。 */
	private static final Set<UUID> ERASED = new HashSet<>();

	/** 已经提示过“鬼母能力增强”的玩家。 */
	private static final Set<UUID> GUIMU_PROMPTED = new HashSet<>();

	/** 当前这座黑域是鬼母灰白域（5.5 级）的玩家。 */
	private static final Set<UUID> GUIMU_DOMAIN = new HashSet<>();

	private static Path file;
	/** 存档是否已成功载入（含文件不存在的全新档）；false 时拒绝回写，防止坏档被空态覆盖。 */
	private static boolean loaded;
	/** 坏档拒绝回写的 warn 只打一次，避免高频 save 刷屏；每次 load 开始时复位。 */
	private static boolean saveBlockedWarned;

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
	// 鬼母觉醒提示
	// ------------------------------------------------------------------

	public static boolean guimuPrompted(UUID player) {
		return player != null && GUIMU_PROMPTED.contains(player);
	}

	public static void markGuimuPrompted(UUID player) {
		if (player != null && GUIMU_PROMPTED.add(player)) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 鬼母灰白域
	// ------------------------------------------------------------------

	public static boolean guimuDomain(UUID player) {
		return player != null && GUIMU_DOMAIN.contains(player);
	}

	public static void markGuimuDomain(UUID player) {
		if (player != null && GUIMU_DOMAIN.add(player)) {
			save();
		}
	}

	public static void clearGuimuDomain(UUID player) {
		if (player != null && GUIMU_DOMAIN.remove(player)) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		saveBlockedWarned = false;
		// 跨存档防串档（P1）：单人同 JVM 从 A 档切到 B 档时，静态集合里可能残留 A 档的
		// 「待抹除死亡 / 已播四鬼提示」标记；必须在读文件之前无条件清空，保证缺档、坏档、
		// 成功三条分支都从空态开始（对齐 GodStore.load 先 reset 再分支的口径）。
		OMEN_SHOWN.clear();
		ERASED.clear();
		GUIMU_PROMPTED.clear();
		GUIMU_DOMAIN.clear();
		JsonObject obj;
		try {
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			// 解析失败：先把坏档挪走留证，再置 loaded=false 拒绝回写。内存集合已在读取前
			// 清空，不会把上一档的标记带进本档；loaded=false 保证空态不会覆盖被隔离的坏档。
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 玩家标记载入失败，坏档已备份，本次不覆盖正式存档",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		if (obj == null) {
			// 文件不存在：按全新存档处理（集合已在读取前清空），loaded=true 允许后续保存。
			loaded = true;
			return;
		}
		try {
			// 解析成功：集合已在读取前清空，直接重建。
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
			if (obj.has("guimu_prompted") && obj.get("guimu_prompted").isJsonArray()) {
				JsonArray array = obj.getAsJsonArray("guimu_prompted");
				for (JsonElement element : array) {
					try {
						if (element.isJsonPrimitive()) {
							GUIMU_PROMPTED.add(UUID.fromString(element.getAsString()));
						}
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			if (obj.has("guimu_domain") && obj.get("guimu_domain").isJsonArray()) {
				JsonArray array = obj.getAsJsonArray("guimu_domain");
				for (JsonElement element : array) {
					try {
						if (element.isJsonPrimitive()) {
							GUIMU_DOMAIN.add(UUID.fromString(element.getAsString()));
						}
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			loaded = true;
		} catch (Throwable t) {
			// 重建中途失败：内存可能处于半态，拒绝回写，避免把半态写回正式文件。
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 玩家标记重建失败，已拒绝回写",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void save() {
		if (file == null) {
			return;
		}
		if (!loaded) {
			if (!saveBlockedWarned) {
				saveBlockedWarned = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 玩家标记未成功载入，拒绝回写以保护坏档: {}",
						ExistenceOrNothingness.MOD_ID, file);
			}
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
			JsonArray guimuPrompted = new JsonArray();
			GUIMU_PROMPTED.forEach(uuid -> guimuPrompted.add(uuid.toString()));
			obj.add("guimu_prompted", guimuPrompted);
			JsonArray guimuDomain = new JsonArray();
			GUIMU_DOMAIN.forEach(uuid -> guimuDomain.add(uuid.toString()));
			obj.add("guimu_domain", guimuDomain);
			// 临时文件 + ATOMIC_MOVE 覆盖，任何时刻正式文件要么是旧内容、要么是新内容。
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 玩家标记保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
