package he.watch.stream.client;

import he.ExistenceOrNothingness;
import he.watch.api.WatchPreset;
import he.watch.stream.FramePacket;
import he.watch.stream.WatchStreamConfig;
import he.watch.stream.codec.JpegFrames;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 观看端：接收 S2C_FRAME → {@link FrameAssembler} 按 streamId+seq 重组 →
 * 后台线程 JPEG 解码 → 渲染线程 {@code glTexSubImage2D} 上传动态纹理 →
 * 由 {@link SkyPanelRenderer} 在天幕板绘制。
 *
 * <p>JPEG 解码绝不在渲染线程；纹理上传只在渲染线程。
 *
 * @author 长河
 * @license MIT
 */
public final class Viewer {

	private final long streamId;
	private final WatchPreset preset;
	private final int width;
	private final int height;
	private final StreamStatsHolder stats;

	private final FrameAssembler assembler = new FrameAssembler();
	private final BlockingQueue<DecodedFrame> ready =
			new ArrayBlockingQueue<>(WatchStreamConfig.DECODE_QUEUE_CAPACITY);
	private final BlockingQueue<ByteBuffer> bufferPool =
			new ArrayBlockingQueue<>(WatchStreamConfig.DECODE_BUFFER_POOL_SIZE);

	private volatile boolean running;
	private ExecutorService decoder;

	private VideoTexture texture;
	private Identifier textureId;
	private volatile boolean uploaded;
	private volatile long lastFrameNanos;
	private RegistryKey<World> dimension;

	Viewer(long streamId, WatchPreset preset, StreamStatsHolder stats) {
		this.streamId = streamId;
		this.preset = preset;
		this.width = preset.width();
		this.height = preset.height();
		this.stats = stats;
	}

	void start() {
		for (int i = 0; i < WatchStreamConfig.DECODE_BUFFER_POOL_SIZE; i++) {
			bufferPool.offer(ByteBuffer.allocateDirect(width * height * 4));
		}

		texture = new VideoTexture(width, height);
		textureId = new Identifier(ExistenceOrNothingness.MOD_ID, "watch_stream_" + streamId);
		MinecraftClient.getInstance().getTextureManager().registerTexture(textureId, texture);

		decoder = Executors.newSingleThreadExecutor(runnable -> {
			Thread thread = new Thread(runnable, "watch-frame-decoder");
			thread.setDaemon(true);
			return thread;
		});

		running = true;
		lastFrameNanos = System.nanoTime();
		MinecraftClient client = MinecraftClient.getInstance();
		dimension = client.world == null ? null : client.world.getRegistryKey();

		// LAST 渲染回调由 ClientStreamManager 的永久分发器在有活跃 Viewer 时转发到
		// SkyPanelRenderer.render；本类只负责纹理 / 解码 / 维度状态。

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 观看端天幕板已启动 streamId={} {}x{}",
				ExistenceOrNothingness.MOD_ID, streamId, width, height);
	}

	/** 客户端主线程：收到一个分片。 */
	void onFrame(FramePacket packet) {
		if (!running) {
			return;
		}
		byte[] jpeg;
		try {
			jpeg = assembler.add(packet.streamId(), packet.seq(), packet.chunkIndex(),
					packet.chunkCount(), packet.width(), packet.height(),
					packet.data(), System.nanoTime());
		} catch (IllegalArgumentException e) {
			stats.incMalformed();
			return;
		}
		if (jpeg == null) {
			return;
		}
		decoder.execute(() -> decode(jpeg));
	}

	/** 后台解码线程。 */
	private void decode(byte[] jpeg) {
		if (!running) {
			return;
		}
		ByteBuffer buffer = bufferPool.poll();
		if (buffer == null) {
			stats.incDropped();
			return;
		}
		try {
			BufferedImage image = JpegFrames.decodeJpeg(jpeg);
			if (image.getWidth() != width || image.getHeight() != height) {
				// 档位固定，尺寸不符说明串流 / 异常帧，丢弃。
				bufferPool.offer(buffer);
				return;
			}
			JpegFrames.fillRgbaFlipped(image, buffer);
			DecodedFrame frame = new DecodedFrame(buffer);
			// 最新帧优先：待上传队列满就丢最旧。
			while (!ready.offer(frame)) {
				DecodedFrame oldest = ready.poll();
				if (oldest != null) {
					bufferPool.offer(oldest.buffer);
				}
			}
		} catch (Throwable t) {
			stats.incDecodeError();
			bufferPool.offer(buffer);
		}
	}

	/** 渲染线程：取最新解码帧上传到动态纹理。 */
	public void pollAndUpload() {
		DecodedFrame frame = ready.poll();
		if (frame == null || texture == null) {
			return;
		}
		try {
			texture.upload(frame.buffer);
			uploaded = true;
			lastFrameNanos = System.nanoTime();
		} catch (Throwable t) {
			stats.incUploadError();
		} finally {
			bufferPool.offer(frame.buffer);
		}
	}

	/** 渲染线程：检测观看者是否离开记忆维度，离开则触发停止。 */
	public void checkDimension() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.world == null || dimension == null) {
			return;
		}
		RegistryKey<World> current = client.world.getRegistryKey();
		if (!current.equals(dimension)) {
			ClientStreamManager.INSTANCE.stop(WatchStreamConfig.REASON_DIMENSION_CHANGED);
		}
	}

	public boolean isActive() {
		return running;
	}

	public boolean hasFrame() {
		return uploaded;
	}

	public boolean isInterrupted() {
		return System.nanoTime() - lastFrameNanos > WatchStreamConfig.SIGNAL_TIMEOUT_NANOS;
	}

	public Identifier textureId() {
		return textureId;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	public long streamId() {
		return streamId;
	}

	/** 客户端主线程：注销回调、停解码线程、删纹理、清状态。 */
	void stop() {
		running = false;
		// LAST 分发器是 ClientStreamManager 注册的永久监听器，这里只需让本实例失活并释放纹理；
		// 分发器读到 viewer==null / isActive()==false 后立即跳过。
		if (decoder != null) {
			decoder.shutdownNow();
			try {
				decoder.awaitTermination(500L, TimeUnit.MILLISECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			decoder = null;
		}
		ready.clear();
		bufferPool.clear();
		assembler.clear();
		VideoTexture oldTexture = texture;
		Identifier oldTextureId = textureId;
		// 先显式删除 GL 纹理（close 幂等），再从 TextureManager 注销，确保 stop 后释放。
		if (oldTexture != null) {
			try {
				oldTexture.close();
			} catch (Throwable ignored) {
				// 纹理删除失败不阻塞。
			}
		}
		if (oldTextureId != null) {
			try {
				MinecraftClient.getInstance().getTextureManager().destroyTexture(oldTextureId);
			} catch (Throwable ignored) {
				// 纹理注销失败不阻塞。
			}
		}
		texture = null;
		textureId = null;
		uploaded = false;
	}

	private record DecodedFrame(ByteBuffer buffer) {
	}
}
