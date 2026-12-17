package he.watch.stream;

/**
 * 记忆投影 C 线（抓帧 / 编码 / 分片 / 转发 / 重组 / 天幕板）全部可调常量。
 *
 * <p>硬约束：分辨率、片大小、质量、超时等一律具名常量，禁止散落魔法数字。
 * 本类只含 JDK 类型（String / 基本类型），不引用任何 Minecraft 类，
 * 以便脱离游戏用 {@code he.watch.stream.codec.JpegFrames} 做本地 JPEG 落盘验证。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchStreamConfig {

	private WatchStreamConfig() {
	}

	// ------------------------------------------------------------------
	// 帧分片（契约 §4：每片 ≤30KB，硬约束）
	// ------------------------------------------------------------------

	/** 单片字节上限（含 payload，不含包头等协议开销）；服务端 readByteArray 也用它做上限。 */
	public static final int MAX_CHUNK_BYTES = 30_000;

	/** 单帧最大分片数（720p q0.6 约 3~5 片，留足余量；防止恶意 chunkCount 撑爆数组）。 */
	public static final int MAX_CHUNKS_PER_FRAME = 256;

	/** 字符串字段最大长度（与 B 线 WatchProtocol.MAX_STRING_LEN 对齐，避免超长包）。 */
	public static final int MAX_STRING_LEN = 128;

	// ------------------------------------------------------------------
	// JPEG 编码（契约 §4：质量 0.6）
	// ------------------------------------------------------------------

	/** JPEG 压缩质量（0~1）。 */
	public static final float JPEG_QUALITY = 0.6f;

	// ------------------------------------------------------------------
	// 抓帧 / 编码线程 / 有界队列（契约 §4：队列积压丢旧帧，不拖死渲染线程）
	// ------------------------------------------------------------------

	/** 待编码帧队列容量（满则丢最旧帧）。 */
	public static final int FRAME_QUEUE_CAPACITY = 2;

	/** 复用的 RGBA 缓冲池大小 = 队列容量 + 编码中 + 抓帧中。 */
	public static final int BUFFER_POOL_SIZE = FRAME_QUEUE_CAPACITY + 2;

	/** 抓帧限速上限（与 {@code WatchSettings.MAX_FPS} 对齐；实际帧率由 WatchSettings.fps 决定）。 */
	public static final int CAPTURE_MAX_FPS = 60;

	/** 抓帧最小间隔（纳秒），超过设定 fps 时跳过本次抓帧，不硬锁渲染线程。 */
	public static final long CAPTURE_INTERVAL_NANOS = 1_000_000_000L / CAPTURE_MAX_FPS;

	// ------------------------------------------------------------------
	// 观看端重组（契约 §4：丢片 / 乱序丢弃整帧，不阻塞后续）
	// ------------------------------------------------------------------

	/** 一个未集齐帧的最长存活时间（纳秒），超时整帧丢弃并清理。 */
	public static final long ASSEMBLY_TIMEOUT_NANOS = 2_000_000_000L;

	/** 每收到多少个分片做一次过期重组器清扫（避免每包全表扫描）。 */
	public static final int ASSEMBLY_SWEEP_EVERY = 64;

	/**
	 * 观看端同时保留的「未集齐帧」硬上限（防异常 / 恶意流用大量不同 seq 撑爆内存）。
	 * 超出时淘汰最久未更新的未完成帧；正常 60fps 下在途帧远小于此值。
	 */
	public static final int MAX_CONCURRENT_ASSEMBLIES = 32;

	/** 解码完成待上传帧队列容量（满则丢最旧，只保留最新画面）。 */
	public static final int DECODE_QUEUE_CAPACITY = 2;

	/** 解码缓冲池大小（解码中 + 待上传 + 上传中）。 */
	public static final int DECODE_BUFFER_POOL_SIZE = 3;

	// ------------------------------------------------------------------
	// 天幕板（契约 §4：主人记忆维度中心上方 y+35，16:9，宽 12 格，Y 轴 billboard 略下倾）
	// ------------------------------------------------------------------

	/** 天幕板中心 X（记忆维度中心 (0,67,0)）。 */
	public static final double PANEL_CENTER_X = 0.0;

	/** 天幕板中心 Z。 */
	public static final double PANEL_CENTER_Z = 0.0;

	/** 主人记忆维度中心 Y：A 线 {@code GuimuBaseDimensions} 类注释明确「维度中心 (0,67,0)」。 */
	public static final double MEMORY_DIMENSION_CENTER_Y = 67.0;

	/** 天幕板相对维度中心的高度偏移（y+35）。 */
	public static final double PANEL_Y_OFFSET = 35.0;

	/** 天幕板中心 Y = 67 + 35 = 102。 */
	public static final double PANEL_CENTER_Y = MEMORY_DIMENSION_CENTER_Y + PANEL_Y_OFFSET;

	/** 天幕板宽度（格）。 */
	public static final double PANEL_WIDTH_BLOCKS = 12.0;

	/** 天幕板高度（格），16:9。 */
	public static final double PANEL_HEIGHT_BLOCKS = PANEL_WIDTH_BLOCKS * 9.0 / 16.0;

	/** 暗色边框相对屏幕每侧外扩的格数。 */
	public static final double PANEL_BORDER_EXTRA = 0.45;

	/** Y 轴 billboard 之后的轻微下倾角度（度，正值让面板法线略朝下，朝向下方观看者）。 */
	public static final double PANEL_TILT_DEGREES = 12.0;

	/** 世界空间文字缩放：MC 文字以像素为单位，乘该系数换算成格。 */
	public static final float PANEL_TEXT_SCALE = 0.05f;

	/** 无新帧超过该时长（纳秒）显示「信号中断」（契约 §4：2s）。 */
	public static final long SIGNAL_TIMEOUT_NANOS = 2_000_000_000L;

	// ------------------------------------------------------------------
	// 服务端生命周期
	// ------------------------------------------------------------------

	/** 服务端兜底巡检间隔（tick）：断线 / 维度事件之外的安全网。 */
	public static final int LIFECYCLE_TICK_INTERVAL = 20;

	/** streamId 起始值（递增 long，0 保留给无效值）。 */
	public static final long STREAM_ID_START = 1L;

	// ------------------------------------------------------------------
	// 私有生命周期通道（见 StreamChannels 类注释）
	// ------------------------------------------------------------------

	/** LIFE 通道操作码：开始。 */
	public static final int LIFE_OP_START = 1;

	/** LIFE 通道操作码：停止。 */
	public static final int LIFE_OP_STOP = 2;

	/** 角色：主人（推流端）。 */
	public static final int ROLE_OWNER = 0;

	/** 角色：观看者（天幕板）。 */
	public static final int ROLE_VIEWER = 1;

	// ------------------------------------------------------------------
	// 停止原因机器码（与 B 线 WatchMessages 的稳定 lang 键保持一致；
	// 本类不 import control，避免违反 C 线不得依赖 B 线的约束）
	// ------------------------------------------------------------------

	public static final String REASON_STOPPED = "watch.reason.stopped";
	public static final String REASON_VIEWER_LEFT_DIMENSION = "watch.reason.viewer_left_dimension";
	public static final String REASON_OWNER_LEFT_DIMENSION = "watch.reason.owner_left_dimension";
	public static final String REASON_OWNER_OFFLINE = "watch.reason.owner_offline";
	public static final String REASON_VIEWER_OFFLINE = "watch.reason.viewer_disconnect";
	public static final String REASON_DIMENSION_CHANGED = "watch.reason.dimension_changed";
	public static final String REASON_SERVER_STOPPED = "watch.reason.stopped";
}
