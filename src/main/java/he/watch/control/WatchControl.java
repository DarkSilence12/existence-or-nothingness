package he.watch.control;

/**
 * B 线（面板 / 同意 / 状态机）入口。
 *
 * <p>由总控的 {@code he.watch.WatchModule} 调用：
 * <ul>
 *   <li>{@link #registerServer()}：注册 0x01 / 0x03 / 0x05 / 0x08 服务端接收器、
 *       30s 超时 tick、断线清理（实现见 {@link WatchServerState}）。</li>
 *   <li>{@link #registerClient()}：注册 0x02 / 0x04 / 0x06 / 0x07 / 0x09 客户端接收器、
 *       聊天空截、客户端同意命令、HUD（实现见 {@code he.watch.control.client.ClientWatchControl}）。</li>
 * </ul>
 *
 * <p>客户端类只在客户端入口 {@code WatchModule.initClient()} 被调用时才会加载；
 * 专用服务端不会调用 {@link #registerClient()}，因此不会触碰 Minecraft 客户端类。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchControl {

	private WatchControl() {
	}

	/** 服务端接收器注册（协议 0x01 / 0x03 / 0x05 / 0x08）。 */
	public static void registerServer() {
		WatchServerState.register();
	}

	/** 客户端接收器与聊天空截注册（0x02 / 0x04 / 0x06 / 0x07 / 0x09）。 */
	public static void registerClient() {
		he.watch.control.client.ClientWatchControl.register();
	}
}
