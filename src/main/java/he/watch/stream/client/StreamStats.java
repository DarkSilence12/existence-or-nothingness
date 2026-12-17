package he.watch.stream.client;

/**
 * 推流 / 观看端运行统计快照（供控制线 / 状态面板显示实际帧率等）。
 *
 * @author 长河
 * @license MIT
 */
public record StreamStats(
		long captured,
		long encoded,
		long sentFrames,
		long droppedFrames,
		long captureErrors,
		long encodeErrors,
		long decodeErrors,
		long uploadErrors,
		long malformedPackets,
		long sentBytes,
		double actualFps,
		long lastEncodeMs,
		long lastCaptureMs,
		double avgCaptureMs) {

	public static StreamStats empty() {
		return new StreamStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.0D, 0L, 0L, 0.0D);
	}
}
