package he.spawn;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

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

	/** 结构ID@起始区块x,z。 */
	private static final Set<String> PROCESSED = new LinkedHashSet<>();

	private static Path file;
	/** 存档是否已成功载入（含文件不存在的全新档）；false 时拒绝回写，防止坏档被空态覆盖。 */
	private static boolean loaded;
	/** 坏档拒绝回写的 warn 只打一次，避免高频 save 刷屏；每次 load 开始时复位。 */
	private static boolean saveBlockedWarned;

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
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		saveBlockedWarned = false;
		JsonObject obj;
		try {
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			// 解析失败：先把坏档挪走留证，再置 loaded=false 拒绝回写；此时尚未清空内存，保持原态。
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新状态载入失败，坏档已备份，本次不覆盖正式存档",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		// 读文件成功（含文件不存在）后先无条件清空静态集合：同 JVM 退回标题再开一个无此 JSON
		// 的新档时，避免上一档的结构判定残留并被写进新档（对齐 GodStore#load 的 reset 样板）。
		PROCESSED.clear();
		if (obj == null) {
			// 文件不存在：按全新存档处理，内存已清空，允许后续保存。
			loaded = true;
			return;
		}
		try {
			if (obj.has("processed") && obj.get("processed").isJsonArray()) {
				JsonArray array = obj.getAsJsonArray("processed");
				for (JsonElement element : array) {
					if (element != null && element.isJsonPrimitive()) {
						PROCESSED.add(element.getAsString());
					}
				}
			}
			loaded = true;
		} catch (Throwable t) {
			// 重建中途失败：内存可能处于半态，拒绝回写，避免把半态写回正式文件。
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新状态重建失败，已拒绝回写",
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
				ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新状态未成功载入，拒绝回写以保护坏档: {}",
						ExistenceOrNothingness.MOD_ID, file);
			}
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			JsonArray array = new JsonArray();
			PROCESSED.forEach(array::add);
			obj.add("processed", array);
			// 临时文件 + ATOMIC_MOVE 覆盖，任何时刻正式文件要么是旧内容、要么是新内容。
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新状态保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
