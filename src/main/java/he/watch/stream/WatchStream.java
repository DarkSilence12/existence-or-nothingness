package he.watch.stream;

import he.watch.stream.client.ClientStreamManager;
import he.watch.stream.client.StreamStats;
import he.watch.stream.server.WatchStreamServer;

/**
 * C 线（抓帧 / 编码 / 传输 / 解码 / 天幕板）统一入口。
 *
 * <p>{@link #registerServer()} 由 {@code WatchModule} 在专用服务端初始化时调用，
 * 内部安装 {@link he.watch.api.WatchStreamBridge} 实现并注册帧接收器 / 生命周期事件；
 * {@link #registerClient()} 由 {@code WatchModule} 在客户端初始化时调用，
 * 注册帧接收、私有生命周期通道、断线清理与天幕板渲染回调。
 *
 * <h2>与 B 线（control）的集成钩子</h2>
 * 由于 Fabric 网络接收器是 putIfAbsent，B 线先注册 0x07/0x09 后 C 线无法再收到这两个通道。
 * C 线服务端因此额外通过 {@link StreamChannels#LIFE} 下发启停，客户端独占接收，
 * 保证不改 B 线 / WatchModule 也能端到端闭环。若总控后续在 B 线
 * {@code ClientWatchState.onStart/onStop} 中接入下列静态钩子，则可移除 LIFE 通道
 * （所有入口均幂等，保留也不会重复启动 / 清理）：
 * <pre>
 * // onStart(WatchProtocol.StartData data)：
 * if (owner 分支) WatchStream.clientStartOwner(data.streamId(), data.presetOrdinal(), data.fps());
 * else            WatchStream.clientStart(data.streamId(), data.presetOrdinal(), data.fps());
 * // onStop(WatchProtocol.StopData data)：
 * WatchStream.clientStop(data.reasonKey());
 * </pre>
 *
 * @author 长河
 * @license MIT
 */
public final class WatchStream {

	private WatchStream() {
	}

	/** 服务端侧：安装 Bridge + 帧转发 + 流生命周期。 */
	public static void registerServer() {
		WatchStreamServer.INSTANCE.register();
	}

	/** 客户端侧：抓帧 / 编码 / 接收解码 / 天幕板渲染。 */
	public static void registerClient() {
		ClientStreamManager.INSTANCE.register();
	}

	/**
	 * 观看端启动钩子（供 B 线 0x07 客户端处理器调用）。
	 *
	 * @param streamId      服务端分配的递增流 id
	 * @param presetOrdinal 档位 ordinal（{@code WatchPreset.byOrdinal}）
	 * @param fps           目标帧率（20~60，内部夹紧）
	 */
	public static void clientStart(long streamId, int presetOrdinal, int fps) {
		ClientStreamManager.INSTANCE.start(
				WatchStreamConfig.ROLE_VIEWER, streamId, presetOrdinal, fps);
	}

	/** 主人推流端启动钩子（供 B 线 0x07 客户端处理器的主人分支调用）。 */
	public static void clientStartOwner(long streamId, int presetOrdinal, int fps) {
		ClientStreamManager.INSTANCE.start(
				WatchStreamConfig.ROLE_OWNER, streamId, presetOrdinal, fps);
	}

	/** 停止钩子（供 B 线 0x09 客户端处理器调用）；幂等。 */
	public static void clientStop(String reasonKey) {
		ClientStreamManager.INSTANCE.stop(reasonKey);
	}

	/** 客户端实际帧率 / 计数快照（供控制线 / 状态面板显示）。 */
	public static StreamStats clientStats() {
		return ClientStreamManager.INSTANCE.stats();
	}
}
