package he.watch;

import he.ExistenceOrNothingness;
import net.minecraft.util.Identifier;

/**
 * 记忆投影的网络通道名（契约 §3 / §4）。
 *
 * <p>所有 Identifier 集中在这里，B 线（控制）与 C 线（帧）都只引用常量，
 * 避免两边各写一份字符串导致通道对不上。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchChannels {

	/** 0x01 C2S：观看意图（空载荷），服务端据此回面板数据或错误提示。 */
	public static final Identifier C2S_INTENT = id("watch_intent");
	/** 0x02 S2C：面板数据（主人名、主人 UUID、主人是否正在直播）。 */
	public static final Identifier S2C_PANEL = id("watch_panel");
	/** 0x03 C2S：观看申请（ownerUuid, preset, fps）。 */
	public static final Identifier C2S_REQUEST = id("watch_request");
	/** 0x04 S2C：向主人发起同意征询（requestId, viewerName, preset, fps, kbps）。 */
	public static final Identifier S2C_CONSENT = id("watch_consent");
	/** 0x05 C2S：主人对征询的回答（requestId, accepted）。 */
	public static final Identifier C2S_CONSENT_REPLY = id("watch_consent_reply");
	/** 0x06 S2C：申请结果（requestId, accepted, reason）。 */
	public static final Identifier S2C_RESULT = id("watch_result");
	/** 0x07 S2C：推流开始（streamId, preset, fps）。 */
	public static final Identifier S2C_START = id("watch_start");
	/** 0x08 C2S：请求停止（reason）。 */
	public static final Identifier C2S_STOP = id("watch_stop_c2s");
	/** 0x09 S2C：推流已被停止（reason）。 */
	public static final Identifier S2C_STOP = id("watch_stop_s2c");
	/** 0x10 C2S：帧分片（推流端 → 服务端）。 */
	public static final Identifier C2S_FRAME = id("watch_frame_c2s");
	/** 0x11 S2C：帧分片（服务端 → 观看端）。 */
	public static final Identifier S2C_FRAME = id("watch_frame_s2c");

	private WatchChannels() {
	}

	private static Identifier id(String path) {
		return new Identifier(ExistenceOrNothingness.MOD_ID, path);
	}
}