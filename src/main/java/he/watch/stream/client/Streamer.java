package he.watch.stream.client;

import he.ExistenceOrNothingness;
import he.watch.WatchChannels;
import he.watch.api.WatchPreset;
import he.watch.stream.WatchStreamConfig;
import he.watch.stream.codec.JpegFrames;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.network.PacketByteBuf;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 主人侧推流端：
 * <ol>
 *   <li>{@link WorldRenderEvents#END} 抓主 framebuffer（此时只有世界，HUD/聊天/准星尚未绘制）；</li>
 *   <li>GPU blit 到目标档位分辨率的小 FBO，再 {@code glReadPixels} 同步读回 RGBA；</li>
 *   <li>有界队列（满丢最旧帧）交给独立编码线程：垂直翻转 + JPEG q0.6 + 按 30KB 分片发送；</li>
 *   <li>按 {@code WatchSettings.fps} 限速，跑不到就丢帧，不硬锁渲染线程；</li>
 *   <li>{@link #stop()} 立即停止采集、注销回调、中断编码线程并释放 FBO / 缓冲。</li>
 * </ol>
 *
 * <p>抓帧 / 读回全程 try-catch 兜底，任何异常都不允许冒泡到渲染线程。
 *
 * @author 长河
 * @license MIT
 */
final class Streamer {

	private final long streamId;
	private final WatchPreset preset;
	private final int fps;
	private final StreamStatsHolder stats;

	private final int width;
	private final int height;
	private final int frameBytes;
	private final long frameIntervalNanos;

	private volatile boolean running;
	private Thread encoderThread;

	private ScaledFramebuffer scaledFbo;
	private ByteBuffer readBuffer;

	private final BlockingQueue<FrameJob> queue =
			new ArrayBlockingQueue<>(WatchStreamConfig.FRAME_QUEUE_CAPACITY);
	private final BlockingQueue<byte[]> bufferPool =
			new ArrayBlockingQueue<>(WatchStreamConfig.BUFFER_POOL_SIZE);

	private long lastCaptureNanos;
	private long seq;

	Streamer(long streamId, WatchPreset preset, int fps, StreamStatsHolder stats) {
		this.streamId = streamId;
		this.preset = preset;
		this.fps = fps;
		this.stats = stats;
		this.width = preset.width();
		this.height = preset.height();
		this.frameBytes = width * height * 4;
		this.frameIntervalNanos = 1_000_000_000L / Math.max(1, fps);
	}

	void start() {
		for (int i = 0; i < WatchStreamConfig.BUFFER_POOL_SIZE; i++) {
			bufferPool.offer(new byte[frameBytes]);
		}
		readBuffer = ByteBuffer.allocateDirect(frameBytes);
		scaledFbo = new ScaledFramebuffer(width, height);

		running = true;
		// END 回调由 ClientStreamManager 的永久分发器在有活跃 Streamer 时转发到 onEnd。
		encoderThread = new Thread(this::encodeLoop, "watch-stream-encoder");
		encoderThread.setDaemon(true);
		encoderThread.start();

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 推流采集已启动 streamId={} {}x{} @{}fps",
				ExistenceOrNothingness.MOD_ID, streamId, width, height, fps);
	}

	// ------------------------------------------------------------------
	// 渲染线程：抓帧 + blit + 读回 + 入队
	// ------------------------------------------------------------------

	/** 由 ClientStreamManager 的 END 分发器在渲染线程调用。 */
	void onEnd(WorldRenderContext context) {
		if (!running) {
			return;
		}
		long now = System.nanoTime();
		if (now - lastCaptureNanos < frameIntervalNanos) {
			return;
		}
		lastCaptureNanos = now;
		// 测量渲染线程上每次实际抓帧尝试的耗时（blit + 同步 glReadPixels + 拷贝 + 入队），
		// 供总控 / 面板通过 WatchStream.clientStats() 读取真实阻塞；基准里的 ms 仅为 JPEG 编码段。
		long t0 = System.nanoTime();
		try {
			captureAndEnqueue();
		} catch (Throwable t) {
			// 绝不让抓帧异常崩掉渲染线程。
			stats.incCaptureError();
		} finally {
			stats.recordCapture((System.nanoTime() - t0) / 1_000_000L);
		}
	}

	private void captureAndEnqueue() {
		MinecraftClient client = MinecraftClient.getInstance();
		Framebuffer main = client.getFramebuffer();
		if (main == null || scaledFbo == null) {
			return;
		}

		byte[] pixels = bufferPool.poll();
		if (pixels == null) {
			// 所有复用缓冲都在途（编码跟不上）：直接丢这一帧，不阻塞渲染线程。
			stats.incDropped();
			return;
		}

		try {
			int mainFbo = main.fbo;
			// 主 framebuffer 颜色纹理 → 小 FBO（GPU 缩放，LINEAR）。
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scaledFbo.fbo);
			GL30.glBlitFramebuffer(
					0, 0, main.textureWidth, main.textureHeight,
					0, 0, width, height,
					GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);

			// 从小 FBO 同步读回（PBO 异步读回为可选优化，当前用同步实现，见交付报告风险）。
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scaledFbo.fbo);
			readBuffer.clear();
			GL11.glReadPixels(0, 0, width, height,
					GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readBuffer);

			// 恢复主 framebuffer 绑定（读 + 写都恢复），避免污染后续 HUD 渲染。
			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);

			readBuffer.position(0);
			readBuffer.get(pixels, 0, frameBytes);
		} catch (Throwable t) {
			stats.incCaptureError();
			bufferPool.offer(pixels);
			return;
		}

		stats.incCaptured();
		long frameSeq = seq++;
		FrameJob job = new FrameJob(frameSeq, pixels);

		if (!queue.offer(job)) {
			// 队列满：丢最旧帧，把它的缓冲归还池，再入新帧。
			FrameJob oldest = queue.poll();
			if (oldest != null) {
				stats.incDropped();
				bufferPool.offer(oldest.pixels);
			}
			if (!queue.offer(job)) {
				stats.incDropped();
				bufferPool.offer(pixels);
			}
		}
	}

	// ------------------------------------------------------------------
	// 编码线程：JPEG + 分片 + 发送
	// ------------------------------------------------------------------

	private void encodeLoop() {
		while (running) {
			FrameJob job;
			try {
				job = queue.poll(200L, TimeUnit.MILLISECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
			if (job == null) {
				continue;
			}
			try {
				long t0 = System.nanoTime();
				byte[] jpeg = JpegFrames.encodeRgbaToJpeg(
						job.pixels, width, height, WatchStreamConfig.JPEG_QUALITY);
				long encodeMs = (System.nanoTime() - t0) / 1_000_000L;
				stats.recordEncoded(jpeg.length, encodeMs);
				// stop 已触发则不再发送最后一帧，保证停止后立即停止转发。
				if (!running) {
					continue;
				}
				sendChunks(job.seq, jpeg);
				stats.recordSent();
			} catch (Throwable t) {
				stats.incEncodeError();
			} finally {
				bufferPool.offer(job.pixels);
			}
		}
	}

	private void sendChunks(long frameSeq, byte[] jpeg) {
		int chunkCount = JpegFrames.chunkCount(jpeg.length, WatchStreamConfig.MAX_CHUNK_BYTES);
		if (chunkCount <= 0 || chunkCount > WatchStreamConfig.MAX_CHUNKS_PER_FRAME) {
			return;
		}
		for (int i = 0; i < chunkCount; i++) {
			int from = i * WatchStreamConfig.MAX_CHUNK_BYTES;
			int len = Math.min(WatchStreamConfig.MAX_CHUNK_BYTES, jpeg.length - from);
			byte[] chunk = Arrays.copyOfRange(jpeg, from, from + len);

			PacketByteBuf buf = PacketByteBufs.create();
			buf.writeLong(streamId);
			buf.writeVarInt((int) frameSeq);
			buf.writeVarInt(i);
			buf.writeVarInt(chunkCount);
			buf.writeVarInt(width);
			buf.writeVarInt(height);
			buf.writeByteArray(chunk);
			ClientPlayNetworking.send(WatchChannels.C2S_FRAME, buf);
		}
	}

	// ------------------------------------------------------------------
	// 停止：立即停采集 + 释放 GL 资源（调用方在渲染线程）
	// ------------------------------------------------------------------

	void stop() {
		running = false;
		// END 分发器是 ClientStreamManager 注册的永久监听器，这里只需让本实例失活；
		// 分发器读到 streamer==null / running==false 后立即跳过。
		if (encoderThread != null) {
			encoderThread.interrupt();
			try {
				encoderThread.join(500L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			encoderThread = null;
		}
		queue.clear();
		bufferPool.clear();
		if (scaledFbo != null) {
			try {
				scaledFbo.delete();
			} catch (Throwable ignored) {
				// 释放失败也不阻塞停止流程。
			}
			scaledFbo = null;
		}
		readBuffer = null;
	}

	/** 目标分辨率小 FBO：只需要颜色附件，不需要深度。 */
	private static final class ScaledFramebuffer extends Framebuffer {
		ScaledFramebuffer(int width, int height) {
			super(false);
			this.resize(width, height, false);
		}
	}

	private record FrameJob(long seq, byte[] pixels) {
	}
}
