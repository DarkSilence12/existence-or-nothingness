package he.watch.stream;

import he.ExistenceOrNothingness;
import net.minecraft.util.Identifier;

/**
 * C 线私有网络通道。
 *
 * <h2>为什么除了契约通道还要有一个 LIFE 通道</h2>
 * 契约 §3 的 0x07 {@code S2C_START} / 0x09 {@code S2C_STOP} 由 B 线负责，
 * B 线客户端控制接收器（ClientWatchControl）会先于 C 线
 * （{@code WatchModule.initClient()} 中 B 先 {@code registerClient()}、C 后注册）
 * 注册这两个全局接收器。Fabric 的 {@code GlobalReceiverRegistry} 对同一通道使用
 * {@code putIfAbsent}：先注册者生效，后注册者静默返回 {@code false}，不会覆盖也不会报错。
 * 因此 C 线客户端无法靠自己注册 0x07/0x09 收到启停。
 *
 * <p>为了让 C 线在<b>不修改 B 线 / WatchModule</b> 的前提下独立闭环（抓帧端能启动、
 * 天幕板能在停止时移除），C 服务端在按契约发送 0x07/0x09 的同时，额外在本通道下发
 * 一份 C 线专属的启停信号，C 客户端独占接收。载荷：
 * <pre>
 * start: VarInt opcode=1, VarInt role(0=主人/1=观看者), VarLong streamId,
 *        VarInt presetOrdinal, VarInt fps
 * stop : VarInt opcode=2, String reasonKey
 * </pre>
 *
 * <p>若总控后续在 B 线 {@code ClientWatchState.onStart/onStop} 里接入
 * {@link WatchStream#clientStartOwner(long, int, int)} /
 * {@link WatchStream#clientStart(long, int, int)} / {@link WatchStream#clientStop(String)}，
 * 本通道可整体移除；C 客户端所有入口都幂等，保留也不会重复启动 / 重复清理。
 *
 * @author 长河
 * @license MIT
 */
public final class StreamChannels {

	/** C 线私有生命周期通道（S2C）。 */
	public static final Identifier LIFE =
			new Identifier(ExistenceOrNothingness.MOD_ID, "watch_stream_life");

	private StreamChannels() {
	}
}
