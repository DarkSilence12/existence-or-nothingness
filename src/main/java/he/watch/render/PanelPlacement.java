package he.watch.render;

import he.watch.stream.WatchStreamConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;

/**
 * 天幕板的世界空间摆放状态（纯客户端，仅影响本地渲染，不同步、不持久化）。
 *
 * <p>1.20.50 起天幕板不再是「焊死跟随相机」的 HUD 式贴片，而是摆在观看者世界里的虚拟投影板：
 * 进入观看时在前方 {@link #DEFAULT_DISTANCE} 格、下移一定高度处锚定（面向观看者、16:9），
 * 之后由鼠标直接操作：
 * <ul>
 *   <li>准星射线命中面板（{@link #isAimed}）+ 按住右键拖动 → 面板跟随拖动在视线右 / 上平面内移动；</li>
 *   <li>Shift + 右键拖动 → 旋转面板朝向（偏航 / 俯仰）；</li>
 *   <li>左键单击面板 → 复位到当前视角正前方默认位置。</li>
 * </ul>
 * 未指向面板时 {@link #isAimed} 为 false，不拦截任何右键 / 左键原版交互。
 *
 * @author 长河
 * @license MIT
 */
public final class PanelPlacement {

	/** 默认前置距离（格）。 */
	public static final double DEFAULT_DISTANCE = 3.6;
	/** 默认下移量（格，负值向下；面板上沿在准星下方，避免挡视线）。 */
	public static final double DEFAULT_OFFSET_Y = -1.30;
	/** 面板整体缩放（相对 12×6.75 的基准尺寸）；0.30 → 3.60×2.025 格，保持 16:9。 */
	public static final double PANEL_SCALE = 0.30;

	/** 右键拖动灵敏度：鼠标每偏移 1° 对应的面板移动格数 / 旋转角度。 */
	public static final double MOVE_BLOCKS_PER_DEGREE = 0.04;
	public static final double ROTATE_DEGREES_PER_DEGREE = 0.5;
	/** 面板朝向俯仰极限，避免翻到背面无法再命中。 */
	public static final double MAX_NORMAL_PITCH = 80.0;

	/** 命中判定在面板边框外再放宽的格数（好抓一点）。 */
	private static final double AIM_MARGIN = 0.08;

	private static boolean anchored;
	private static double centerX;
	private static double centerY;
	private static double centerZ;
	/** 面板正面法线朝向（面板 → 观看者），用相机朝向同款 yaw/pitch 公式表示。 */
	private static double normalYaw;
	private static double normalPitch;

	private PanelPlacement() {
	}

	// ------------------------------------------------------------------
	// 锚定 / 复位
	// ------------------------------------------------------------------

	/** 观看开始时在当前视角正前方锚定面板（默认位置 + 面向观看者）。 */
	public static void anchorToCamera(MinecraftClient client) {
		if (client == null || client.player == null) {
			return;
		}
		float yaw = client.player.getYaw();
		float pitch = client.player.getPitch();
		Vec3d forward = forward(yaw, pitch);
		Vec3d right = rightOf(yaw);
		Vec3d up = right.crossProduct(forward);
		Vec3d eye = client.player.getEyePos();
		Vec3d center = eye
				.add(forward.multiply(DEFAULT_DISTANCE))
				.add(up.multiply(DEFAULT_OFFSET_Y));
		centerX = center.x;
		centerY = center.y;
		centerZ = center.z;
		// 正面法线朝向观看者 = 视线反向；换算成 f(yaw+180°, -pitch)
		normalYaw = normalizeYaw(yaw + 180.0F);
		normalPitch = clamp(-pitch, -MAX_NORMAL_PITCH, MAX_NORMAL_PITCH);
		anchored = true;
	}

	/** 左键复位：把面板重新摆回当前视角正前方默认位置并面向观看者。 */
	public static void resetToCamera(MinecraftClient client) {
		anchorToCamera(client);
	}

	/** 未锚定时按当前视角锚定（渲染兜底）。 */
	public static void ensureAnchored(MinecraftClient client) {
		if (!anchored) {
			anchorToCamera(client);
		}
	}

	/** 停止观看 / 断线时清除锚定，下次观看重新贴到视角正前方。 */
	public static void clear() {
		anchored = false;
	}

	public static boolean isAnchored() {
		return anchored;
	}

	// ------------------------------------------------------------------
	// 拖动移动 / 转向
	// ------------------------------------------------------------------

	/**
	 * 右键拖动移动：把鼠标偏转角换算成相机右 / 上方向的世界位移。
	 * 相机在拖动期间保持冻结（由 ClientWatchControl 恢复视角），所以用拖动起始视角构造基向量。
	 */
	public static boolean moveBy(double deltaYawDeg, double deltaPitchDeg, float cameraYaw, float cameraPitch) {
		if (!anchored) {
			return false;
		}
		double stepX = deltaYawDeg * MOVE_BLOCKS_PER_DEGREE;
		// 鼠标向上移动 → deltaPitchDeg 为负，面板应向上移动
		double stepUp = -deltaPitchDeg * MOVE_BLOCKS_PER_DEGREE;
		if (Math.abs(stepX) < 1.0E-9 && Math.abs(stepUp) < 1.0E-9) {
			return false;
		}
		Vec3d right = rightOf(cameraYaw);
		Vec3d forward = forward(cameraYaw, cameraPitch);
		Vec3d up = right.crossProduct(forward);
		Vec3d delta = right.multiply(stepX).add(up.multiply(stepUp));
		if (delta.lengthSquared() < 1.0E-12) {
			return false;
		}
		centerX += delta.x;
		centerY += delta.y;
		centerZ += delta.z;
		return true;
	}

	/** Shift+右键拖动转向：调整面板正面法线的偏航 / 俯仰（相对世界）。 */
	public static boolean rotateBy(double deltaYawDeg, double deltaPitchDeg) {
		if (!anchored) {
			return false;
		}
		double dy = deltaYawDeg * ROTATE_DEGREES_PER_DEGREE;
		double dp = deltaPitchDeg * ROTATE_DEGREES_PER_DEGREE;
		if (Math.abs(dy) < 1.0E-9 && Math.abs(dp) < 1.0E-9) {
			return false;
		}
		// 拖右 → 正面法线向右转（相机 yaw 增大对应向右，面板法线同向用减）
		normalYaw = normalizeYaw(normalYaw - dy);
		// 拖上（deltaPitch 负）→ 法线抬起（normalPitch 减小）
		normalPitch = clamp(normalPitch + dp, -MAX_NORMAL_PITCH, MAX_NORMAL_PITCH);
		return true;
	}

	// ------------------------------------------------------------------
	// 准星射线命中判定
	// ------------------------------------------------------------------

	/** 当前第一人称准星是否指向投影板正面（仅游戏内、无打开界面时）。 */
	public static boolean isAimed(MinecraftClient client) {
		if (client == null || client.player == null || !anchored) {
			return false;
		}
		if (client.currentScreen != null) {
			return false;
		}
		Vec3d eye = client.player.getEyePos();
		Vec3d dir = forward(client.player.getYaw(), client.player.getPitch());
		Vec3d center = new Vec3d(centerX, centerY, centerZ);
		Vec3d normal = normal();
		Vec3d toCenter = center.subtract(eye);
		// normal 为「面板 → 观看者」正面法线：相机必须在正面一侧，即 (eye - center)·normal > 0，
		// 等价于 (center - eye)·normal < 0；否则视为从背面看板，不参与拖动。
		if (toCenter.dotProduct(normal) >= 0.0) {
			return false;
		}
		double denom = dir.dotProduct(normal);
		if (Math.abs(denom) < 1.0E-6) {
			return false;
		}
		double t = toCenter.dotProduct(normal) / denom;
		if (t <= 0.0 || t > 64.0) {
			return false;
		}
		Vec3d hit = eye.add(dir.multiply(t));
		Vec3d z = normal;
		Vec3d x = rightAxisOfNormal(z);
		Vec3d y = z.crossProduct(x);
		double localX = hit.subtract(center).dotProduct(x);
		double localY = hit.subtract(center).dotProduct(y);
		double border = WatchStreamConfig.PANEL_BORDER_EXTRA * PANEL_SCALE;
		double halfW = WatchStreamConfig.PANEL_WIDTH_BLOCKS * PANEL_SCALE / 2.0 + border + AIM_MARGIN;
		double halfH = WatchStreamConfig.PANEL_HEIGHT_BLOCKS * PANEL_SCALE / 2.0 + border + AIM_MARGIN;
		return Math.abs(localX) <= halfW && Math.abs(localY) <= halfH;
	}

	// ------------------------------------------------------------------
	// 访问器
	// ------------------------------------------------------------------

	public static double centerX() {
		return centerX;
	}

	public static double centerY() {
		return centerY;
	}

	public static double centerZ() {
		return centerZ;
	}

	public static double normalYaw() {
		return normalYaw;
	}

	public static double normalPitch() {
		return normalPitch;
	}

	public static double scale() {
		return PANEL_SCALE;
	}

	/** 面板朝向向量（面板 → 观看者），单位向量；与相机视线前向公式一致。 */
	public static Vec3d normal() {
		return forward((float) normalYaw, (float) normalPitch);
	}

	/** 面板局部 +X（屏幕右方向）：worldUp × zAxis，退化时回退 (1,0,0)。 */
	public static Vec3d rightAxisOfNormal(Vec3d z) {
		Vec3d x = new Vec3d(z.z, 0.0, -z.x);
		double len = x.length();
		return len < 1.0E-6 ? new Vec3d(1.0, 0.0, 0.0) : x.multiply(1.0 / len);
	}

	/** 相机 / 法线通用前向：f(yaw,pitch)=(-sin y·cos p, -sin p, cos y·cos p)。 */
	public static Vec3d forward(float yawDeg, float pitchDeg) {
		double yaw = Math.toRadians(yawDeg);
		double pitch = Math.toRadians(pitchDeg);
		return new Vec3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch),
				Math.cos(yaw) * Math.cos(pitch));
	}

	/** 相机水平右向：(-cos yaw, 0, -sin yaw)。 */
	public static Vec3d rightOf(float yawDeg) {
		double yaw = Math.toRadians(yawDeg);
		return new Vec3d(-Math.cos(yaw), 0.0, -Math.sin(yaw));
	}

	private static double normalizeYaw(double yaw) {
		double v = yaw % 360.0;
		if (v >= 180.0) {
			v -= 360.0;
		} else if (v < -180.0) {
			v += 360.0;
		}
		return v;
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}
}