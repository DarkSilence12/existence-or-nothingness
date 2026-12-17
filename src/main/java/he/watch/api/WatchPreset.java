package he.watch.api;

/**
 * 画质档位（契约 §2）。{@code kbPerFrame} 是 JPEG q0.6 的经验值，用于面板预估带宽。
 *
 * @author 长河
 * @license MIT
 */
public enum WatchPreset {

	/** 流畅：320×180，约 10KB/帧。 */
	SMOOTH(320, 180, 10),
	/** 均衡：480×270，约 20KB/帧。 */
	BALANCED(480, 270, 20),
	/** 清晰：854×480，约 45KB/帧。 */
	CLEAR(854, 480, 45),
	/** 高清：1280×720，约 90KB/帧。 */
	HD(1280, 720, 90);

	private final int width;
	private final int height;
	private final int kbPerFrame;

	WatchPreset(int width, int height, int kbPerFrame) {
		this.width = width;
		this.height = height;
		this.kbPerFrame = kbPerFrame;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** 单帧经验体积（KB），用于带宽预估。 */
	public int kbPerFrame() {
		return kbPerFrame;
	}

	/** 网络序号 → 档位；越界返回 {@link #BALANCED}（容错，不抛异常）。 */
	public static WatchPreset byOrdinal(int ordinal) {
		WatchPreset[] values = values();
		if (ordinal < 0 || ordinal >= values.length) {
			return BALANCED;
		}
		return values[ordinal];
	}

	/** 界面上显示的名字。 */
	public String displayName() {
		return switch (this) {
			case SMOOTH -> "流畅";
			case BALANCED -> "均衡";
			case CLEAR -> "清晰";
			case HD -> "高清";
		};
	}
}