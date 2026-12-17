package he.god.domain;

import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.nio.file.Path;

/**
 * 神域的开关、半径与展开强度。
 *
 * <p>重做之后神域是一套<b>自包含</b>的状态：
 * <ul>
 *   <li>{@link #enabled()} 是玩家在神谕面板上按的总开关；</li>
 *   <li>{@link #radius()} 是单座域的半径；</li>
 *   <li>{@link #fullDimension()} 是第 9 天自动发生的「失去边界」；</li>
 *   <li>{@link #strength()} 是 0~1 的展开度，只用来做视觉与生效渐变，
 *       开域 1.5 秒、收域 1.2 秒，不会一帧跳到底。</li>
 * </ul>
 *
 * <p><b>这里不出现任何主包 / 鬼域附属的调用。</b>神域不是「借」来的鬼域，
 * 所以我们不去改玩家的鬼域等级、不摆放别人的域、不开关别人的域 ——
 * 上一版就是在这里把玩家身上别的鬼的鬼域一起点着了。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainState {

	public static final int MIN_RADIUS = 16;
	public static final int MAX_RADIUS = 256;
	public static final int DEFAULT_RADIUS = 64;
	/** 信标域默认半径（钉在坐标上的那几座）。 */
	public static final int DEFAULT_BEACON_RADIUS = 64;

	/** 开域渐变：30 tick 铺满。 */
	private static final float OPEN_STEP = 1.0f / 30.0f;
	/** 收域渐变：24 tick 收干净。 */
	private static final float CLOSE_STEP = 1.0f / 24.0f;

	private static final String FILE_NAME = "eon_domain.json";

	private static boolean enabled = true;
	private static int radius = DEFAULT_RADIUS;
	/** 信标域的默认半径（每座还可以单独覆盖，见 GodStore#pinnedRadius）。 */
	private static int beaconRadius = DEFAULT_BEACON_RADIUS;
	private static boolean fullDimension;
	private static float strength;

	private static Path file;
	/** 存档是否已成功载入；坏档隔离后置 false，拒绝回写，避免空态覆盖好档。 */
	private static boolean loaded;

	private DomainState() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(DomainState::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 每 tick 的展开 / 收敛
	// ------------------------------------------------------------------

	/**
	 * 由 {@link DomainServer} 每 tick 调一次。
	 *
	 * @param want 这一 tick 是否应该展开（神在线 + 总开关开 + 不在终局）
	 */
	public static void tick(boolean want) {
		float target = want ? 1.0f : 0.0f;
		if (strength < target) {
			strength = Math.min(target, strength + OPEN_STEP);
		} else if (strength > target) {
			strength = Math.max(target, strength - CLOSE_STEP);
		}
	}

	/** 已经展开到能看见 / 能生效的程度。 */
	public static boolean open() {
		return strength > 0.02f;
	}

	/** 0~1 的展开度。 */
	public static float strength() {
		return strength;
	}

	/** 网络包用：0~255 的展开度。 */
	public static int strengthByte() {
		int value = Math.round(strength * 255.0f);
		return Math.max(0, Math.min(255, value));
	}

	/** 读档 / 换存档时复位渐变。 */
	public static void resetRamp() {
		strength = 0.0f;
	}

	// ------------------------------------------------------------------
	// 状态
	// ------------------------------------------------------------------

	public static boolean enabled() {
		return enabled;
	}

	public static void setEnabled(boolean value) {
		if (enabled == value) {
			return;
		}
		enabled = value;
		save();
	}

	public static int radius() {
		return radius;
	}

	public static void setRadius(int value) {
		int clamped = Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, value));
		if (radius == clamped) {
			return;
		}
		radius = clamped;
		save();
	}

	/** 信标域的<b>默认</b>半径；每座信标还可以单独覆盖。 */
	public static int beaconRadius() {
		return beaconRadius;
	}

	public static void setBeaconRadius(int value) {
		int clamped = Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, value));
		if (beaconRadius == clamped) {
			return;
		}
		beaconRadius = clamped;
		save();
	}

	public static boolean fullDimension() {
		return fullDimension;
	}
	public static void setFullDimension(boolean value) {
		if (fullDimension == value) {
			return;
		}
		fullDimension = value;
		save();
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		JsonObject obj;
		try {
			// 只读解析，不碰内存；文件不存在时 readOrNull 返回 null（按全新存档处理）
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			// 解析失败：坏档隔离留证，内存（含运行时渐变 strength）保持原样，
			// 置 loaded=false 拒绝后续回写
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域存档解析失败，坏档已隔离，本次不加载: {}",
					ExistenceOrNothingness.MOD_ID, file, t);
			return;
		}
		// 解析成功（含文件不存在）后才复位默认值并重建
		resetRamp();
		enabled = true;
		radius = DEFAULT_RADIUS;
		beaconRadius = DEFAULT_BEACON_RADIUS;
		fullDimension = false;
		if (obj == null) {
			loaded = true;
			return;
		}
		try {
			if (obj.has("enabled")) {
				enabled = obj.get("enabled").getAsBoolean();
			}
			if (obj.has("radius")) {
				radius = Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, obj.get("radius").getAsInt()));
			}
			if (obj.has("beaconRadius")) {
				beaconRadius = Math.max(MIN_RADIUS,
						Math.min(MAX_RADIUS, obj.get("beaconRadius").getAsInt()));
			}
			if (obj.has("fullDimension")) {
				fullDimension = obj.get("fullDimension").getAsBoolean();
			}
			loaded = true;
			ExistenceOrNothingness.LOGGER.info("[{}] 神域存档载入：开关={} 半径={} 全维度={}",
					ExistenceOrNothingness.MOD_ID, enabled ? "开" : "关", radius, fullDimension);
		} catch (Throwable t) {
			// 重建中途失败：同样拒绝回写，避免半成品状态覆盖好档
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域存档重建失败，已拒绝回写: {}",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void save() {
		if (!loaded) {
			return;
		}
		if (file == null) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			obj.addProperty("enabled", enabled);
			obj.addProperty("radius", radius);
			obj.addProperty("beaconRadius", beaconRadius);
			obj.addProperty("fullDimension", fullDimension);
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域存档写入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
