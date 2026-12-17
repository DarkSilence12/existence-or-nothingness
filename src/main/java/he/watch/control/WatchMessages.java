package he.watch.control;

import he.watch.api.WatchPreset;
import he.watch.api.WatchSettings;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/**
 * 记忆投影 B 线的全部文案键与文本构造（契约 §5：文案走 lang 键或集中常量）。
 *
 * <p>服务端发包 / 聊天、客户端面板 / HUD 都从这里取键，lang 文件里只追加 {@code watch.*}。
 * 网络包里的 {@code reason} 字段统一传<b>本类的 reason 键</b>（稳定机器码），
 * 客户端收到后再 {@link #reasonText(String)} 翻译，避免把中文直接写进协议。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchMessages {

	// ---------------- 拒绝 / 状态原因键（同时是 0x06 / 0x09 的 reason 载荷） ----------------
	public static final String REASON_NOT_IN_MEMORY = "watch.reason.not_in_memory";
	public static final String REASON_SELF = "watch.reason.self";
	public static final String REASON_OWNER_OFFLINE = "watch.reason.owner_offline";
	public static final String REASON_OWNER_STREAMING = "watch.reason.owner_streaming";
	public static final String REASON_OWNER_BUSY = "watch.reason.owner_busy";
	public static final String REASON_VIEWER_BUSY = "watch.reason.viewer_busy";
	public static final String REASON_TIMEOUT = "watch.reason.timeout";
	public static final String REASON_REJECTED = "watch.reason.rejected";
	public static final String REASON_CANCELLED = "watch.reason.cancelled";
	public static final String REASON_STREAM_UNAVAILABLE = "watch.reason.stream_unavailable";
	public static final String REASON_STREAM_FAILED = "watch.reason.stream_failed";
	public static final String REASON_NOT_OWNER = "watch.reason.not_owner";
	public static final String REASON_INVALID_REQUEST = "watch.reason.invalid_request";
	public static final String REASON_VIEWER_LEFT_DIMENSION = "watch.reason.viewer_left_dimension";
	public static final String REASON_OWNER_LEFT_DIMENSION = "watch.reason.owner_left_dimension";
	/** 离开维度者本人（无论主人/访客）收到的视角文案：是你自己离开了，而不是「主人/观看者」离开了。 */
	public static final String REASON_YOU_LEFT_DIMENSION = "watch.reason.you_left_dimension";
	public static final String REASON_DIMENSION_CHANGED = "watch.reason.dimension_changed";
	public static final String REASON_VIEWER_DISCONNECT = "watch.reason.viewer_disconnect";
	public static final String REASON_OWNER_DISCONNECT = "watch.reason.owner_disconnect";
	public static final String REASON_STOPPED = "watch.reason.stopped";
	public static final String REASON_UNKNOWN = "watch.reason.unknown";

	// ---------------- 即时提示键 ----------------
	public static final String MSG_REQUEST_SENT = "watch.msg.request_sent";
	/** 主人收到观看请求时的纯文本提示（兼容旧入口；当前聊天栏发送可点击同意行）。 */
	public static final String MSG_OWNER_CONSENT_HINT = "watch.msg.owner_consent_hint";
	public static final String MSG_CONSENT_RECEIVED = "watch.msg.consent_received";
	public static final String MSG_ACCEPTED_WAIT_START = "watch.msg.accepted_wait_start";
	public static final String MSG_OWNER_ACCEPTED = "watch.msg.owner_accepted";
	public static final String MSG_STARTED_VIEWER = "watch.msg.started_viewer";
	public static final String MSG_STARTED_OWNER = "watch.msg.started_owner";
	public static final String MSG_STOPPED = "watch.msg.stopped";
	public static final String MSG_REQUEST_IN_PROGRESS = "watch.msg.request_in_progress";
	public static final String MSG_STREAMING_HINT = "watch.msg.streaming_hint";
	/** 主人视角：自己拒绝了申请（服务端双向回同一 reason，客户端按角色换文案）。 */
	public static final String MSG_OWNER_DENIED = "watch.msg.owner_denied";
	/** 主人视角：申请超时。 */
	public static final String MSG_OWNER_TIMEOUT = "watch.msg.owner_timeout";
	/** 主人视角：已同意但推流桥未就绪。 */
	public static final String MSG_OWNER_STREAM_UNAVAILABLE = "watch.msg.owner_stream_unavailable";
	/** 停止中（防止重复点击再发 C2S_STOP）。 */
	public static final String MSG_STOPPING = "watch.msg.stopping";
	/** 面板被鼠标拖动移动后的坐标反馈（x / y / z）。 */
	public static final String MSG_PANEL_PLACEMENT = "watch.msg.panel_placement";
	/** 面板被 Shift+右键拖动转向后的朝向反馈（偏航 / 俯仰）。 */
	public static final String MSG_PANEL_ROTATED = "watch.msg.panel_rotated";
	/** 面板位置复位反馈。 */
	public static final String MSG_PANEL_RESET = "watch.msg.panel_reset";
	/** 空闲态按关闭键的提示。 */
	public static final String MSG_NO_PROJECTION = "watch.msg.no_projection";

	// ---------------- 主人侧聊天同意行 ----------------
	public static final String CHAT_CONSENT_PREFIX = "watch.chat.consent_prefix";
	public static final String CHAT_BTN_ACCEPT = "watch.chat.btn_accept";
	public static final String CHAT_BTN_DENY = "watch.chat.btn_deny";
	public static final String CHAT_BTN_PANEL = "watch.chat.btn_panel";
	public static final String CHAT_CONSENT_PRIVACY = "watch.chat.consent_privacy";
	public static final String CHAT_HOVER_ACCEPT = "watch.chat.hover_accept";
	public static final String CHAT_HOVER_DENY = "watch.chat.hover_deny";
	public static final String CHAT_HOVER_PANEL = "watch.chat.hover_panel";

	// ---------------- HUD ----------------
	public static final String HUD_OWNER = "watch.hud.owner";
	public static final String HUD_VIEWER = "watch.hud.viewer";
	/** HUD 上的「关闭投影」按钮样式提示（主人 / 访客通用，绑键 F9）。 */
	public static final String HUD_STOP_BUTTON = "watch.hud.stop_button";
	/** HUD 上的天幕板鼠标操作提示（仅访客观看时显示）。 */
	public static final String HUD_PANEL_HINT = "watch.hud.panel_hint";
	/** 天幕板左上角「直播中」角标。 */
	public static final String PANEL_LIVE = "watch.panel.live";
	/** 天幕板超时压暗时居中显示的「信号中断」。 */
	public static final String PANEL_SIGNAL_LOST = "watch.panel.signal_lost";

	// ---------------- 面板键 ----------------
	public static final String SCREEN_SETTINGS_TITLE = "watch.screen.settings.title";
	public static final String SCREEN_SETTINGS_OWNER = "watch.screen.settings.owner";
	public static final String SCREEN_SETTINGS_OWNER_STREAMING = "watch.screen.settings.owner_streaming";
	public static final String SCREEN_SETTINGS_PRESET_LABEL = "watch.screen.settings.preset_label";
	public static final String SCREEN_SETTINGS_PRESET_BUTTON = "watch.screen.settings.preset_button";
	public static final String SCREEN_SETTINGS_FPS = "watch.screen.settings.fps";
	public static final String SCREEN_SETTINGS_BANDWIDTH = "watch.screen.settings.bandwidth";
	public static final String SCREEN_SETTINGS_LOAD = "watch.screen.settings.load";
	public static final String SCREEN_SETTINGS_LOAD_HINT = "watch.screen.settings.load_hint";
	public static final String SCREEN_SETTINGS_APPLY = "watch.screen.settings.apply";
	public static final String SCREEN_SETTINGS_CANCEL = "watch.screen.settings.cancel";
	public static final String SCREEN_SETTINGS_OWNER_BUSY_WARN = "watch.screen.settings.owner_busy_warn";

	public static final String SCREEN_CONSENT_TITLE = "watch.screen.consent.title";
	public static final String SCREEN_CONSENT_VIEWER = "watch.screen.consent.viewer";
	public static final String SCREEN_CONSENT_PRESET = "watch.screen.consent.preset";
	public static final String SCREEN_CONSENT_FPS = "watch.screen.consent.fps";
	public static final String SCREEN_CONSENT_BANDWIDTH = "watch.screen.consent.bandwidth";
	public static final String SCREEN_CONSENT_LOAD = "watch.screen.consent.load";
	public static final String SCREEN_CONSENT_PRIVACY = "watch.screen.consent.privacy";
	public static final String SCREEN_CONSENT_HINT = "watch.screen.consent.hint";
	public static final String SCREEN_CONSENT_ACCEPT = "watch.screen.consent.accept";
	public static final String SCREEN_CONSENT_DENY = "watch.screen.consent.deny";
	public static final String SCREEN_CONSENT_EXPIRED = "watch.screen.consent.expired";

	public static final String SCREEN_STATUS_TITLE = "watch.screen.status.title";
	public static final String SCREEN_STATUS_ROLE_VIEWER = "watch.screen.status.role_viewer";
	public static final String SCREEN_STATUS_ROLE_OWNER = "watch.screen.status.role_owner";
	public static final String SCREEN_STATUS_PRESET = "watch.screen.status.preset";
	public static final String SCREEN_STATUS_FPS = "watch.screen.status.fps";
	public static final String SCREEN_STATUS_BANDWIDTH = "watch.screen.status.bandwidth";
	public static final String SCREEN_STATUS_CHANGE_HINT = "watch.screen.status.change_hint";
	public static final String SCREEN_STATUS_STOP = "watch.screen.status.stop";
	public static final String SCREEN_STATUS_CLOSE = "watch.screen.status.close";

	public static final String LOAD_NORMAL = "watch.load.normal";
	public static final String LOAD_HIGH = "watch.load.high";
	public static final String LOAD_VERY_HIGH = "watch.load.very_high";

	public static final String CMD_EXPIRED = "watch.cmd.expired";
	public static final String CMD_UNKNOWN = "watch.cmd.unknown";

	private WatchMessages() {
	}

	/** 构造可翻译文本。 */
	public static MutableText tr(String key, Object... args) {
		return Text.translatable(key, args);
	}

	/** 把网络传来的 reason 键翻译成当前客户端语言；未知键原样返回，避免空白提示。 */
	public static Text reasonText(String reasonKey) {
		if (reasonKey == null || reasonKey.isEmpty()) {
			return Text.empty();
		}
		return Text.translatable(reasonKey);
	}

	/** 服务端 / 桥日志用：把 reason 键解析成服务端语言下的纯文本。 */
	public static String displayText(String reasonKey) {
		if (reasonKey == null || reasonKey.isEmpty()) {
			return "";
		}
		try {
			return Text.translatable(reasonKey).getString();
		} catch (Throwable ignored) {
			return reasonKey;
		}
	}

	/** 档位 → lang 键（不直接用 {@link WatchPreset#displayName()} 的硬编码中文）。 */
	public static String presetNameKey(WatchPreset preset) {
		return switch (preset) {
			case SMOOTH -> "watch.preset.smooth";
			case BALANCED -> "watch.preset.balanced";
			case CLEAR -> "watch.preset.clear";
			case HD -> "watch.preset.hd";
		};
	}

	public static Text presetName(WatchPreset preset) {
		return Text.translatable(presetNameKey(preset));
	}

	/** 负载等级 → lang 键（0 正常 / 1 偏高 / 2 很高，与 {@link WatchSettings#loadLevel()} 对齐）。 */
	public static String loadLevelKey(int level) {
		return switch (level) {
			case 1 -> LOAD_HIGH;
			case 2 -> LOAD_VERY_HIGH;
			default -> LOAD_NORMAL;
		};
	}

	/**
	 * 主人侧聊天同意行：前缀 + {@code [同意]} / {@code [拒绝]} / {@code [面板]}。
	 *
	 * <p>点击事件走 {@code /watchconsent ...} 客户端本地命令（见
	 * {@code he.watch.control.client.ClientWatchControl}），<b>不新增服务端命令根</b>。
	 */
	public static MutableText consentChatLine(long requestId, String viewerName) {
		MutableText line = Text.translatable(CHAT_CONSENT_PREFIX, viewerName);
		line.append(chatButton(CHAT_BTN_ACCEPT,
				WatchProtocol.clientCommand(WatchProtocol.CMD_ACCEPT, requestId),
				Formatting.GREEN, CHAT_HOVER_ACCEPT));
		line.append(Text.literal(" "));
		line.append(chatButton(CHAT_BTN_DENY,
				WatchProtocol.clientCommand(WatchProtocol.CMD_DENY, requestId),
				Formatting.RED, CHAT_HOVER_DENY));
		line.append(Text.literal(" "));
		line.append(chatButton(CHAT_BTN_PANEL,
				WatchProtocol.clientCommand(WatchProtocol.CMD_UI, requestId),
				Formatting.GOLD, CHAT_HOVER_PANEL));
		return line;
	}

	private static MutableText chatButton(String labelKey, String command, Formatting color,
										   String hoverKey) {
		return Text.translatable(labelKey).styled(style -> style
				.withColor(color)
				.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
				.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
						Text.translatable(hoverKey))));
	}
}
