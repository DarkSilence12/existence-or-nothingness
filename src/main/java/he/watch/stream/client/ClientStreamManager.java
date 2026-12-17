package he.watch.stream.client;

import he.ExistenceOrNothingness;
import he.watch.WatchChannels;
import he.watch.api.WatchPreset;
import he.watch.api.WatchSettings;
import he.watch.render.SkyPanelRenderer;
import he.watch.stream.FramePacket;
import he.watch.stream.StreamChannels;
import he.watch.stream.WatchStreamConfig;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.PacketByteBuf;

/**
 * C 线客户端总管理器（单例）。
 *
 * <p>注册：
 * <ul>
 *   <li>{@link WatchChannels#S2C_FRAME}（0x11，C 线独占，必生效）；</li>
 *   <li>{@link StreamChannels#LIFE}（C 线私有启停通道，C 独占）；</li>
 *   <li>{@link WatchChannels#S2C_STOP}（0x09，防御性注册：集成环境下 B 线先注册会被
 *       Fabric putIfAbsent 忽略；独立联调时 C 也能收）；</li>
 *   <li>客户端断线事件，立即停止采集 / 移除天幕板。</li>
 * </ul>
 *
 * <p>所有 start/stop 都幂等：同一 streamId+role 重复 start 忽略，重复 stop 安全。
 *
 * @author 长河
 * @license MIT
 */
public final class ClientStreamManager {

	public static final ClientStreamManager INSTANCE = new ClientStreamManager();

	private volatile boolean active;
	private volatile long streamId = -1L;
	private volatile int role = -1;

	private Streamer streamer;
	private Viewer viewer;
	private volatile StreamStatsHolder stats = new StreamStatsHolder();

	private ClientStreamManager() {
	}

	/** 由 {@code WatchStream.registerClient()} 调用一次（幂等）。 */
	public void register() {
		registerFrameReceiver();
		registerLifeReceiver();
		registerStopReceiver();
		registerDisconnect();
		registerRenderDispatchers();
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆投影 C 线客户端已注册（抓帧 / 观看 / 天幕板）",
				ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 注册两个永久渲染分发器。
	 *
	 * <p>本工程解析到的 Fabric {@code Event}（fabric-api-base 0.4.32）只有 {@code register}、
	 * 没有 {@code unregister}（已用 javap 核实），无法在停止时注销监听器。因此每个事件只注册
	 * 一个常驻分发器：空闲时仅一次 volatile 读 + null 判断（每帧约一次空判断，开销可忽略），
	 * 抓帧 / 天幕板绘制等重活只在存在活跃 Streamer/Viewer 时执行；{@code stop()} 会立即把
	 * 引用置空并释放 FBO / 纹理 / 线程，等价达成「不观看时不渲染」的目的。
	 */
	private void registerRenderDispatchers() {
		WorldRenderEvents.END.register((WorldRenderContext context) -> {
			Streamer active = streamer;
			if (active != null) {
				active.onEnd(context);
			}
		});
		WorldRenderEvents.LAST.register((WorldRenderContext context) -> {
			Viewer active = viewer;
			if (active != null) {
				SkyPanelRenderer.render(context, active);
			}
		});
	}

	// ------------------------------------------------------------------
	// 网络接收器
	// ------------------------------------------------------------------

	private void registerFrameReceiver() {
		ClientPlayNetworking.registerGlobalReceiver(WatchChannels.S2C_FRAME,
				(client, handler, buf, sender) -> {
					FramePacket packet;
					try {
						long sid = buf.readLong();
						int seq = buf.readVarInt();
						int chunkIndex = buf.readVarInt();
						int chunkCount = buf.readVarInt();
						int width = buf.readVarInt();
						int height = buf.readVarInt();
						byte[] data = buf.readByteArray(WatchStreamConfig.MAX_CHUNK_BYTES);
						packet = new FramePacket(sid, seq, chunkIndex, chunkCount,
								width, height, data);
					} catch (Throwable t) {
						return;
					}
					client.execute(() -> onFrame(packet));
				});
	}

	private void registerLifeReceiver() {
		ClientPlayNetworking.registerGlobalReceiver(StreamChannels.LIFE,
				(client, handler, buf, sender) -> {
					int op;
					try {
						op = buf.readVarInt();
					} catch (Throwable t) {
						return;
					}
					if (op == WatchStreamConfig.LIFE_OP_START) {
						int roleValue;
						long sid;
						int ordinal;
						int fpsValue;
						try {
							roleValue = buf.readVarInt();
							sid = buf.readVarLong();
							ordinal = buf.readVarInt();
							fpsValue = buf.readVarInt();
						} catch (Throwable t) {
							return;
						}
						client.execute(() -> start(roleValue, sid, ordinal, fpsValue));
					} else if (op == WatchStreamConfig.LIFE_OP_STOP) {
						String parsed;
						try {
							parsed = buf.readString(WatchStreamConfig.MAX_STRING_LEN);
						} catch (Throwable t) {
							parsed = WatchStreamConfig.REASON_STOPPED;
						}
						final String reason = parsed;
						client.execute(() -> stop(reason));
					}
				});
	}

	/** 防御性 0x09：B 线在场时此注册会被 putIfAbsent 忽略，B 不在时由 C 自己收尾。 */
	private void registerStopReceiver() {
		ClientPlayNetworking.registerGlobalReceiver(WatchChannels.S2C_STOP,
				(client, handler, buf, sender) -> {
					String parsed;
					try {
						parsed = buf.readString(WatchStreamConfig.MAX_STRING_LEN);
					} catch (Throwable t) {
						parsed = WatchStreamConfig.REASON_STOPPED;
					}
					final String reason = parsed;
					client.execute(() -> stop(reason));
				});
	}

	private void registerDisconnect() {
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
				client.execute(() -> stop(WatchStreamConfig.REASON_OWNER_OFFLINE)));
	}

	// ------------------------------------------------------------------
	// 生命周期（均在客户端主线程执行）
	// ------------------------------------------------------------------

	/**
	 * 启动一路流。
	 *
	 * @param role         {@link WatchStreamConfig#ROLE_OWNER} 或 {@link WatchStreamConfig#ROLE_VIEWER}
	 * @param streamId     服务端分配的递增 id
	 * @param presetOrdinal 档位 ordinal
	 * @param fpsValue     目标帧率（会夹紧到 20~60）
	 */
	public void start(int role, long streamId, int presetOrdinal, int fpsValue) {
		WatchPreset preset = WatchPreset.byOrdinal(presetOrdinal);
		int safeFps = Math.max(WatchSettings.MIN_FPS,
				Math.min(WatchSettings.MAX_FPS, fpsValue));

		// 幂等：同流同角色重复 start 直接忽略。
		if (active && this.streamId == streamId && this.role == role) {
			return;
		}
		// 不同流 / 不同角色：先彻底停掉旧的。
		if (active) {
			stop(WatchStreamConfig.REASON_STOPPED);
		}

		this.active = true;
		this.streamId = streamId;
		this.role = role;
		this.stats = new StreamStatsHolder();

		if (role == WatchStreamConfig.ROLE_OWNER) {
			streamer = new Streamer(streamId, preset, safeFps, stats);
			streamer.start();
		} else {
			viewer = new Viewer(streamId, preset, stats);
			viewer.start();
		}
	}

	/** 停止当前流并释放全部资源；幂等。 */
	public void stop(String reason) {
		if (!active) {
			return;
		}
		active = false;
		long sid = streamId;

		Streamer oldStreamer = streamer;
		Viewer oldViewer = viewer;
		streamer = null;
		viewer = null;
		streamId = -1L;
		role = -1;

		if (oldStreamer != null) {
			try {
				oldStreamer.stop();
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 停止推流端异常", ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (oldViewer != null) {
			try {
				oldViewer.stop();
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 停止观看端异常", ExistenceOrNothingness.MOD_ID, t);
			}
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 客户端流已停止 streamId={} reason={}",
				ExistenceOrNothingness.MOD_ID, sid, reason);
	}

	/**
	 * 由 {@code WushiVisionRenderer}（WorldRenderer.render RETURN 注入点）每帧回调：
	 * 有活跃观看端时绘制天幕板。Fabric LAST 回调只负责捕获视图矩阵 / 上传纹理。
	 */
	public void renderPanelOnWorldReturn() {
		Viewer active = viewer;
		if (active == null || !active.isActive()) {
			return;
		}
		SkyPanelRenderer.renderFromWorldReturn(MinecraftClient.getInstance(), active);
	}

	private void onFrame(FramePacket packet) {
		if (!active || viewer == null || role != WatchStreamConfig.ROLE_VIEWER) {
			return;
		}
		if (packet.streamId() != streamId) {
			return;
		}
		viewer.onFrame(packet);
	}

	/** 供控制线 / 面板查询实际帧率与计数（静态入口见 {@link WatchStream#clientStats()}）。 */
	public StreamStats stats() {
		return stats.snapshot();
	}

	public boolean isActive() {
		return active;
	}
}
