package he.config;

import he.ExistenceOrNothingness;
import com.xie.smfs.api.ConfigAPI;

/**
 * 配置项。
 *
 * <p>⚠️ 本体 {@code ConfigAPIImpl#saveConfig/loadConfig} 是空实现，这些值不落盘。
 *
 * @author 长河
 * @license MIT
 */
public final class AddonConfig {

	public static final String KEY_ENABLED = "enabled";
	public static final String KEY_SPAWN_MIN_DAY = "spawn_min_day";
	public static final String KEY_SPAWN_CHANCE = "spawn_chance";
	public static final String KEY_SPAWN_INTERVAL = "spawn_interval";
	public static final String KEY_SPAWN_NIGHT_ONLY = "spawn_night_only";

	public static final boolean DEFAULT_ENABLED = true;
	public static final int DEFAULT_MIN_DAY = 10;
	public static final int DEFAULT_CHANCE = 30;
	public static final int DEFAULT_INTERVAL = 24000;
	public static final boolean DEFAULT_NIGHT_ONLY = false;

	private static volatile boolean registered = false;

	private AddonConfig() {
	}

	public static synchronized void register() {
		if (registered) {
			return;
		}
		ConfigAPI api = ExistenceOrNothingness.config();
		if (api == null) {
			ExistenceOrNothingness.LOGGER.warn("[{}] ConfigAPI 未注册，跳过配置",
					ExistenceOrNothingness.MOD_ID);
			return;
		}
		String id = ExistenceOrNothingness.MOD_ID;
		try {
			api.addBooleanConfig(id, KEY_ENABLED, DEFAULT_ENABLED, "是否启用本模组厉鬼的地点刷新");
			api.addIntConfig(id, KEY_SPAWN_MIN_DAY, DEFAULT_MIN_DAY, "主世界野外刷新的最小天数（鬼种另有 10/10/15/15，取更大值；遗迹不看天数）");
			api.addIntConfig(id, KEY_SPAWN_CHANCE, DEFAULT_CHANCE, "每只鬼的刷新概率(0-100)");
			api.addIntConfig(id, KEY_SPAWN_INTERVAL, DEFAULT_INTERVAL, "灵异之地的刷新间隔(tick)");
			api.addBooleanConfig(id, KEY_SPAWN_NIGHT_ONLY, DEFAULT_NIGHT_ONLY, "主世界野外是否只在夜晚刷新（遗迹与灵异之地不受影响）");
			registered = true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 注册配置项失败，稍后重试",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static boolean bool(String key, boolean def) {
		ConfigAPI api = ExistenceOrNothingness.config();
		if (api == null) {
			return def;
		}
		Boolean v = api.getBooleanConfig(ExistenceOrNothingness.MOD_ID, key);
		return v == null ? def : v;
	}

	private static int integer(String key, int def) {
		ConfigAPI api = ExistenceOrNothingness.config();
		if (api == null) {
			return def;
		}
		Integer v = api.getIntConfig(ExistenceOrNothingness.MOD_ID, key);
		return v == null ? def : v;
	}

	public static boolean enabled() {
		return bool(KEY_ENABLED, DEFAULT_ENABLED);
	}

	public static int spawnMinDay() {
		return integer(KEY_SPAWN_MIN_DAY, DEFAULT_MIN_DAY);
	}

	public static int spawnChance() {
		return Math.max(0, Math.min(100, integer(KEY_SPAWN_CHANCE, DEFAULT_CHANCE)));
	}

	public static int spawnInterval() {
		return integer(KEY_SPAWN_INTERVAL, DEFAULT_INTERVAL);
	}

	public static boolean spawnNightOnly() {
		return bool(KEY_SPAWN_NIGHT_ONLY, DEFAULT_NIGHT_ONLY);
	}
}
