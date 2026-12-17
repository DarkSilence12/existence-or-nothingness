package he.watch.api;

/**
 * 推流设置：档位 + 帧率（契约 §2）。
 *
 * <p>帧率合法区间 20–60，构造时自动夹紧，避免面板 / 网络两侧各自判一遍。
 *
 * @author 长河
 * @license MIT
 */
public record WatchSettings(WatchPreset preset, int fps) {

	/** 帧率下限。 */
	public static final int MIN_FPS = 20;
	/** 帧率上限。 */
	public static final int MAX_FPS = 60;
	/** 帧率步进（滑杆一格）。 */
	public static final int FPS_STEP = 5;
	/** 默认帧率。 */
	public static final int DEFAULT_FPS = 45;

	public WatchSettings {
		if (preset == null) {
			preset = WatchPreset.BALANCED;
		}
		fps = Math.max(MIN_FPS, Math.min(MAX_FPS, fps));
	}

	/** 默认设置（均衡 / 45fps）。 */
	public static WatchSettings defaults() {
		return new WatchSettings(WatchPreset.BALANCED, DEFAULT_FPS);
	}

	/** 预估带宽（kbps）= 单帧 KB × 帧率 × 8。 */
	public int estimatedKbps() {
		return preset.kbPerFrame() * fps * 8;
	}

	/** 预估带宽的易读文本（KB/s）。 */
	public String bandwidthText() {
		return (preset.kbPerFrame() * fps) + " KB/s";
	}

	/** 推流端负载粗估：分辨率像素数 × 帧率归一化到 0–100（1280×720×60 = 100）。 */
	public int encoderLoadPercent() {
		double pixels = (double) preset.width() * preset.height() * fps;
		double full = (double) WatchPreset.HD.width() * WatchPreset.HD.height() * MAX_FPS;
		return (int) Math.min(100, Math.round(pixels / full * 100.0D));
	}

	/**
	 * 该组合是否需要高负载提示：高清 &gt;30fps 或 清晰 &gt;45fps。
	 *
	 * @return 0 = 正常；1 = 偏高（黄）；2 = 很高（红）
	 */
	public int loadLevel() {
		if (preset == WatchPreset.HD && fps > 30) {
			return 2;
		}
		if (preset == WatchPreset.CLEAR && fps > 45) {
			return 1;
		}
		return 0;
	}
}