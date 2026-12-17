package he.watch.stream.client;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 客户端统计的可变计数器。抓帧在渲染线程、编码 / 解码在后台线程，
 * 因此计数用 {@link AtomicLong}；实际帧率窗口只由编码线程写、其它线程读。
 *
 * @author 长河
 * @license MIT
 */
final class StreamStatsHolder {

	private final AtomicLong captured = new AtomicLong();
	private final AtomicLong encoded = new AtomicLong();
	private final AtomicLong sentFrames = new AtomicLong();
	private final AtomicLong droppedFrames = new AtomicLong();
	private final AtomicLong captureErrors = new AtomicLong();
	private final AtomicLong encodeErrors = new AtomicLong();
	private final AtomicLong decodeErrors = new AtomicLong();
	private final AtomicLong uploadErrors = new AtomicLong();
	private final AtomicLong malformedPackets = new AtomicLong();
	private final AtomicLong sentBytes = new AtomicLong();

	private volatile double actualFps;
	private volatile long lastEncodeMs;

	/** 渲染线程抓帧耗时（毫秒）：最近一次 + EMA 平均，供进游戏实测同步读回阻塞。 */
	private volatile long lastCaptureMs;
	private volatile double avgCaptureMs;

	/** 以下两个字段只由编码线程更新。 */
	private volatile long windowFrames;
	private volatile long windowStartNanos = System.nanoTime();

	void incCaptured() {
		captured.incrementAndGet();
	}

	void recordEncoded(int jpegBytes, long encodeMs) {
		encoded.incrementAndGet();
		sentBytes.addAndGet(jpegBytes);
		lastEncodeMs = encodeMs;
	}

	/** 渲染线程每次实际抓帧尝试结束后记录（含同步 glReadPixels 阻塞）。 */
	void recordCapture(long captureMs) {
		lastCaptureMs = captureMs;
		avgCaptureMs = avgCaptureMs <= 0.0D ? captureMs : avgCaptureMs * 0.8D + captureMs * 0.2D;
	}

	void recordSent() {
		sentFrames.incrementAndGet();
		long n = ++windowFrames;
		long now = System.nanoTime();
		long elapsed = now - windowStartNanos;
		if (elapsed >= 1_000_000_000L) {
			double fps = n * 1_000_000_000.0D / elapsed;
			actualFps = actualFps <= 0.0D ? fps : actualFps * 0.5D + fps * 0.5D;
			windowFrames = 0L;
			windowStartNanos = now;
		}
	}

	void incDropped() {
		droppedFrames.incrementAndGet();
	}

	void incCaptureError() {
		captureErrors.incrementAndGet();
	}

	void incEncodeError() {
		encodeErrors.incrementAndGet();
	}

	void incDecodeError() {
		decodeErrors.incrementAndGet();
	}

	void incUploadError() {
		uploadErrors.incrementAndGet();
	}

	void incMalformed() {
		malformedPackets.incrementAndGet();
	}

	StreamStats snapshot() {
		return new StreamStats(
				captured.get(), encoded.get(), sentFrames.get(), droppedFrames.get(),
				captureErrors.get(), encodeErrors.get(), decodeErrors.get(), uploadErrors.get(),
				malformedPackets.get(), sentBytes.get(), actualFps, lastEncodeMs,
				lastCaptureMs, avgCaptureMs);
	}
}
