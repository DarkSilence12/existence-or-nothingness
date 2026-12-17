package he.skill;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母 V 的「永久死机」。
 *
 * <p>不是把鬼打死，而是把灵异强度锁在 0、死机标记锁死：
 * 鬼还在，但再也恢复不了、开不了域、动不了、也杀不了人。
 *
 * <p>本体 {@code GhostEntity} 有一个自动解死机：当
 * {@code isDeadlocked() && spiritualStrength > 0.2 × max} 时会自己把
 * {@code deadlocked} 改回 false。所以这里必须每秒把强度重新压回 0；
 * 只写一次 deadlocked 是撑不住的。
 *
 * <p>UUID 名单写进存档根目录的 {@code eon_guimu_deadlock.json}：
 * 服务器重启、区块重载后，鬼一加载就重新压住，不会被复苏因子慢慢养回来。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuDeadlockState {

	private static final String FILE_NAME = "eon_guimu_deadlock.json";
	private static final Set<UUID> DEADLOCKED = new HashSet<>();

	private static Path file;
	private static boolean loaded;

	private GuimuDeadlockState() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(GuimuDeadlockState::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
		ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
			if (entity instanceof GhostEntity ghost && DEADLOCKED.contains(ghost.getUuid())) {
				enforce(ghost);
			}
		});
	}

	/** 把一只鬼打成永久死机。 */
	public static void apply(GhostEntity ghost) {
		if (ghost == null) {
			return;
		}
		if (DEADLOCKED.add(ghost.getUuid())) {
			save();
		}
		enforce(ghost);
		ExistenceOrNothingness.LOGGER.info("[{}] 鬼母永久死机：{}（{}）",
				ExistenceOrNothingness.MOD_ID, ghost.getName().getString(), ghost.getUuid());
	}

	public static boolean isDeadlocked(UUID id) {
		return id != null && DEADLOCKED.contains(id);
	}

	/** 每秒压一次：强度、死机、压制、鬼域、杀人规律、移动、AI。 */
	public static void tick(MinecraftServer server) {
		if (server == null || DEADLOCKED.isEmpty()) {
			return;
		}
		for (ServerWorld world : server.getWorlds()) {
			for (Entity entity : world.iterateEntities()) {
				if (entity instanceof GhostEntity ghost
						&& DEADLOCKED.contains(ghost.getUuid())) {
					try {
						enforce(ghost);
					} catch (Throwable t) {
						ExistenceOrNothingness.LOGGER.warn(
								"[{}] 鬼母死机压制异常：{}",
								ExistenceOrNothingness.MOD_ID,
								ghost.getName().getString(), t);
					}
				}
			}
		}
	}

	private static void enforce(GhostEntity ghost) {
		// 强度锁 0：本体那条「>20% 自动解死机」永远不成立
		if (ghost.getSpiritualStrength() != 0) {
			ghost.setSpiritualStrength(0);
		}
		if (!ghost.isDeadlocked()) {
			ghost.setDeadlocked(true);
		}
		if (!ghost.isSuppressed()) {
			ghost.setSuppressed(true);
		}
		ghost.disableGhostDomain();
		ghost.disableKillingRules();
		ghost.setMovementDisabled(true);
		ghost.setGhostBehaviorsEnabled(false);
		ghost.setTarget(null);
		ghost.setAttackTarget(null);
		ghost.setChaseTarget(null);
		ghost.setChasing(false);
		ghost.setVelocity(Vec3d.ZERO);
	}

	/** 调试用：解除一只鬼的死机（正常游戏不给入口）。 */
	public static void release(UUID id) {
		if (id != null && DEADLOCKED.remove(id)) {
			save();
		}
	}

	public static void clearAll() {
		if (!DEADLOCKED.isEmpty()) {
			DEADLOCKED.clear();
			save();
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		DEADLOCKED.clear();
		try {
			JsonObject obj = JsonFiles.readOrNull(file);
			if (obj != null && obj.has("deadlocked") && obj.get("deadlocked").isJsonArray()) {
				JsonArray array = obj.getAsJsonArray("deadlocked");
				for (JsonElement element : array) {
					try {
						if (element.isJsonPrimitive()) {
							DEADLOCKED.add(UUID.fromString(element.getAsString()));
						}
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			loaded = true;
		} catch (Throwable t) {
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母死机名单载入失败，本次不覆盖",
					ExistenceOrNothingness.MOD_ID, t);
		}
		// 存档加载时已经存在的鬼不会触发 ENTITY_LOAD，这里补一次
		if (loaded && !DEADLOCKED.isEmpty()) {
			for (ServerWorld world : server.getWorlds()) {
				for (Entity entity : world.iterateEntities()) {
					if (entity instanceof GhostEntity ghost
							&& DEADLOCKED.contains(ghost.getUuid())) {
						try {
							enforce(ghost);
						} catch (Throwable ignored) {
							// 单只失败不阻塞其它鬼
						}
					}
				}
			}
		}
	}

	private static void save() {
		if (file == null || !loaded) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			JsonArray array = new JsonArray();
			DEADLOCKED.forEach(id -> array.add(id.toString()));
			obj.add("deadlocked", array);
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母死机名单保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}