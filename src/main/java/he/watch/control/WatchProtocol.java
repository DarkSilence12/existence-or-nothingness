package he.watch.control;

import net.minecraft.network.PacketByteBuf;

import java.util.UUID;

/**
 * 记忆投影 B 线（控制流）的线格式与常量（契约 §3）。
 *
 * <p>本类只放<b>双方共用</b>的东西：触发词、超时、客户端命令名、各包的读写顺序。
 * 服务端 {@link WatchServerState} 与客户端 {@code he.watch.control.client.ClientWatchState}
 * 都必须走这里的读写方法，避免两边字段顺序对不上。
 *
 * <h2>0x07 S2C_START 的线格式（C 线发送，B 线接收）</h2>
 * <pre>
 * long   streamId      （VarLong；B 线用 requestId 作为 streamId）
 * int    presetOrdinal （VarInt；{@link he.watch.api.WatchPreset#ordinal()}）
 * int    fps           （VarInt；20–60）
 * </pre>
 * C 线实现 {@code WatchStreamBridge} 后，发送 0x07 时必须严格按此顺序写入，
 * 否则 B 线客户端会读错。其余 0x01–0x06 / 0x08 / 0x09 由 B 线自己收发，格式见各方法。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchProtocol {

	/** 聊天栏触发词：输入内容恰好等于它（允许首尾空白）时拦截，不发送。 */
	public static final String TRIGGER_WORD = "观看";

	/** 观看申请等待主人同意的超时时间（tick）：30 秒 × 20 tick/s。 */
	public static final int REQUEST_TIMEOUT_TICKS = 30 * 20;

	/** 无效 / 无对应申请的 requestId（例如意图校验失败的 S2C_RESULT）。 */
	public static final long INVALID_REQUEST_ID = -1L;

	/** 客户端本地命令根（只在客户端注册，<b>不新增服务端命令根</b>）。 */
	public static final String CLIENT_COMMAND_ROOT = "watchconsent";
	public static final String CMD_ACCEPT = "accept";
	public static final String CMD_DENY = "deny";
	public static final String CMD_UI = "ui";

	/** 字符串字段的最大长度，防止超长包撑爆缓冲区。 */
	public static final int MAX_STRING_LEN = 128;

	private WatchProtocol() {
	}

	/** 拼出点击聊天按钮时执行的客户端命令，例如 {@code /watchconsent accept 7}。 */
	public static String clientCommand(String subCommand, long requestId) {
		return "/" + CLIENT_COMMAND_ROOT + " " + subCommand + " " + requestId;
	}

	// ------------------------------------------------------------------
	// 0x02 S2C_PANEL
	// ------------------------------------------------------------------

	public static void writePanel(PacketByteBuf buf, String ownerName, UUID ownerUuid,
								   boolean ownerStreaming) {
		buf.writeString(ownerName == null ? "" : ownerName, MAX_STRING_LEN);
		buf.writeUuid(ownerUuid);
		buf.writeBoolean(ownerStreaming);
	}

	public static PanelData readPanel(PacketByteBuf buf) {
		return new PanelData(buf.readString(MAX_STRING_LEN), buf.readUuid(), buf.readBoolean());
	}

	public record PanelData(String ownerName, UUID ownerUuid, boolean ownerStreaming) {
	}

	// ------------------------------------------------------------------
	// 0x03 C2S_REQUEST
	// ------------------------------------------------------------------

	public static void writeRequest(PacketByteBuf buf, UUID ownerUuid, int presetOrdinal, int fps) {
		buf.writeUuid(ownerUuid);
		buf.writeVarInt(presetOrdinal);
		buf.writeVarInt(fps);
	}

	public static RequestData readRequest(PacketByteBuf buf) {
		return new RequestData(buf.readUuid(), buf.readVarInt(), buf.readVarInt());
	}

	public record RequestData(UUID ownerUuid, int presetOrdinal, int fps) {
	}

	// ------------------------------------------------------------------
	// 0x04 S2C_CONSENT
	// ------------------------------------------------------------------

	public static void writeConsent(PacketByteBuf buf, long requestId, String viewerName,
									int presetOrdinal, int fps, int estimatedKbps) {
		buf.writeVarLong(requestId);
		buf.writeString(viewerName == null ? "" : viewerName, MAX_STRING_LEN);
		buf.writeVarInt(presetOrdinal);
		buf.writeVarInt(fps);
		buf.writeVarInt(estimatedKbps);
	}

	public static ConsentData readConsent(PacketByteBuf buf) {
		return new ConsentData(buf.readVarLong(), buf.readString(MAX_STRING_LEN),
				buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
	}

	public record ConsentData(long requestId, String viewerName, int presetOrdinal,
							  int fps, int estimatedKbps) {
	}

	// ------------------------------------------------------------------
	// 0x05 C2S_CONSENT_REPLY
	// ------------------------------------------------------------------

	public static void writeConsentReply(PacketByteBuf buf, long requestId, boolean accepted) {
		buf.writeVarLong(requestId);
		buf.writeBoolean(accepted);
	}

	public static ConsentReplyData readConsentReply(PacketByteBuf buf) {
		return new ConsentReplyData(buf.readVarLong(), buf.readBoolean());
	}

	public record ConsentReplyData(long requestId, boolean accepted) {
	}

	// ------------------------------------------------------------------
	// 0x06 S2C_RESULT
	// ------------------------------------------------------------------

	public static void writeResult(PacketByteBuf buf, long requestId, boolean accepted,
								   String reasonKey) {
		buf.writeVarLong(requestId);
		buf.writeBoolean(accepted);
		buf.writeString(reasonKey == null ? "" : reasonKey, MAX_STRING_LEN);
	}

	public static ResultData readResult(PacketByteBuf buf) {
		return new ResultData(buf.readVarLong(), buf.readBoolean(),
				buf.readString(MAX_STRING_LEN));
	}

	public record ResultData(long requestId, boolean accepted, String reasonKey) {
	}

	// ------------------------------------------------------------------
	// 0x07 S2C_START（C 线发送，B 线接收；格式见类注释）
	// ------------------------------------------------------------------

	public static void writeStart(PacketByteBuf buf, long streamId, int presetOrdinal, int fps) {
		buf.writeVarLong(streamId);
		buf.writeVarInt(presetOrdinal);
		buf.writeVarInt(fps);
	}

	public static StartData readStart(PacketByteBuf buf) {
		return new StartData(buf.readVarLong(), buf.readVarInt(), buf.readVarInt());
	}

	public record StartData(long streamId, int presetOrdinal, int fps) {
	}

	// ------------------------------------------------------------------
	// 0x08 C2S_STOP / 0x09 S2C_STOP
	// ------------------------------------------------------------------

	public static void writeStop(PacketByteBuf buf, String reasonKey) {
		buf.writeString(reasonKey == null ? "" : reasonKey, MAX_STRING_LEN);
	}

	public static StopData readStop(PacketByteBuf buf) {
		return new StopData(buf.readString(MAX_STRING_LEN));
	}

	public record StopData(String reasonKey) {
	}
}
