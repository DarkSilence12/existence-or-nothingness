package he.watch.control.client;

import he.ExistenceOrNothingness;
import he.watch.WatchChannels;
import he.watch.api.WatchPreset;
import he.watch.api.WatchSettings;
import he.watch.control.WatchMessages;
import he.watch.control.WatchProtocol;
import he.watch.render.PanelPlacement;
import he.watch.stream.WatchStream;
import he.watch.ui.WatchConsentScreen;
import he.watch.ui.WatchSettingsScreen;
import he.watch.ui.WatchStatusScreen;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.registry.RegistryKey;
import net.minecraft.text.Text;
import net.minecraft.world.World;

import java.util.Locale;
import java.util.UUID;

/**
 * 记忆投影 B 线客户端状态机（契约 §3）。
 *
 * <p>所有方法都在客户端主线程调用（接收器已用 {@code client.execute} 切线程）。
 * 客户端只做<b>镜像状态 + 界面 + 发包</b>，所有判定（是否在记忆世界、主人是否在线、
 * 是否正在直播、超时）都在服务端 {@code WatchServerState}。
 *
 * <h2>状态机镜像</h2>
 * <pre>
 * IDLE --S2C_PANEL--&gt; PANEL（打开 WatchSettingsScreen）
 * PANEL --申请--&gt; REQUESTING
 * REQUESTING --S2C_RESULT(同意,空原因)--&gt; CONSENT_PENDING（等待 0x07）
 * 主人侧 IDLE --S2C_CONSENT--&gt; CONSENT_PENDING（不强制开屏，聊天可点）
 * CONSENT_PENDING --S2C_START--&gt; STREAMING
 * STREAMING --S2C_STOP / 离开维度 / 断线--&gt; IDLE
 * 任意终态结果（拒绝/超时/推流未就绪）--&gt; IDLE
 * </pre>
 *
 * @author 长河
 * @license MIT
 */
public final class ClientWatchState {

	/** 契约 §3 的状态机枚举（客户端镜像）。 */
	public enum Phase {
		IDLE, PANEL, REQUESTING, CONSENT_PENDING, STREAMING, STOPPING
	}

	/** 面板数据（0x02）。 */
	public record PanelInfo(String ownerName, UUID ownerUuid, boolean ownerStreaming) {
	}

	/** 主人侧待处理征询（0x04）。 */
	public record ConsentInfo(long requestId, String viewerName, WatchSettings settings,
							  int estimatedKbps) {
	}

	/** 进行中的推流（0x07 或主人侧同意结果乐观建立）。 */
	public record StreamInfo(long streamId, UUID ownerUuid, String ownerName, String viewerName,
							 WatchSettings settings, int fps, boolean ownerRole) {
	}

	private static Phase phase = Phase.IDLE;

	private static PanelInfo panel;

	/** 观看者侧未决申请。 */
	private static long viewerRequestId = -1L;
	private static UUID viewerOwnerUuid;

	/** 主人侧待回答征询。 */
	private static ConsentInfo ownerConsent;

	/** 当前推流会话（观看者 / 主人共用）。 */
	private static StreamInfo stream;

	/** 上一次 tick 的维度，用于检测离开记忆世界。 */
	private static RegistryKey<World> lastDimension;

	private ClientWatchState() {
	}

	// ------------------------------------------------------------------
	// 包处理（由 ClientWatchControl 在 client 线程调用）
	// ------------------------------------------------------------------

	/** 0x02：收到面板数据，打开设置面板。 */
	public static void onPanel(WatchProtocol.PanelData data) {
		panel = new PanelInfo(data.ownerName(), data.ownerUuid(), data.ownerStreaming());
		phase = Phase.PANEL;
		MinecraftClient mc = MinecraftClient.getInstance();
		mc.setScreen(new WatchSettingsScreen(data.ownerName(), data.ownerUuid(),
				data.ownerStreaming()));
	}

	/** 0x04：主人收到观看征询；只存状态 + action bar 提示，不强制开屏。 */
	public static void onConsent(WatchProtocol.ConsentData data) {
		// 已在直播中又收到征询（正常服务端三重单路拦截不会发）：忽略，避免覆盖进行中会话
		if (phase == Phase.STREAMING) {
			return;
		}
		WatchSettings settings = new WatchSettings(
				WatchPreset.byOrdinal(data.presetOrdinal()), data.fps());
		ownerConsent = new ConsentInfo(data.requestId(), data.viewerName(), settings,
				data.estimatedKbps());
		phase = Phase.CONSENT_PENDING;
		// 统一入口在潜行+J 记忆面板：仅 action bar 提示；聊天栏纯文本提示由服务端下发，避免重复。
		actionBar(WatchMessages.tr(WatchMessages.MSG_CONSENT_RECEIVED, data.viewerName()));
	}

	/** 0x06：申请结果（同意 / 拒绝 / 超时 / 错误）。 */
	public static void onResult(WatchProtocol.ResultData data) {
		long id = data.requestId();
		String reason = data.reasonKey() == null ? "" : data.reasonKey();

		// 意图 / 申请在服务端登记前的校验失败（id=-1）：action bar 提示；
		// 若本机正处于申请 / 待同意 / 面板态，必须收回本地状态，避免卡在 REQUESTING 或残留面板
		if (id == WatchProtocol.INVALID_REQUEST_ID) {
			Text text = WatchMessages.reasonText(reason);
			actionBar(text);
			if (phase == Phase.REQUESTING || phase == Phase.CONSENT_PENDING || phase == Phase.PANEL) {
				reset();
				chat(text);
			}
			return;
		}

		// 主人侧：征询包带 requestId，优先匹配（主人结果与观看者结果可能同时存在于同一客户端）
		boolean isOwner = ownerConsent != null && id == ownerConsent.requestId();
		// 观看者侧：发申请时还不知道 requestId，结果包是第一个回传 id 的包；
		// 只要本机处于观看者未决态（REQUESTING / 等待握手），就认领该 id。
		boolean viewerActive = phase == Phase.REQUESTING || phase == Phase.CONSENT_PENDING;
		boolean isViewer = !isOwner && viewerActive
				&& (id == viewerRequestId || viewerRequestId == -1L);

		if (!isViewer && !isOwner) {
			// 过期 / 串台的结果：只在聊天栏留痕，不动当前状态
			if (!reason.isEmpty()) {
				chat(WatchMessages.reasonText(reason));
			}
			return;
		}

		if (data.accepted()) {
			if (!reason.isEmpty()) {
				// 同意但推流桥不可用（NOOP / 启动异常）：终态回 IDLE 并提示
				Text terminal = terminalText(isOwner, reason);
				reset();
				notifyTerminal(terminal);
				return;
			}
			if (isViewer) {
				// 主人已同意，等待 C 线 0x07 S2C_START
				viewerRequestId = id;
				phase = Phase.CONSENT_PENDING;
				actionBar(WatchMessages.tr(WatchMessages.MSG_ACCEPTED_WAIT_START));
			} else {
				// 主人侧：先用 settings 乐观进入直播态，0x07 到达后校正实际帧率
				WatchSettings settings = ownerConsent.settings();
				String viewerName = ownerConsent.viewerName();
				String localName = localPlayerName();
				UUID localUuid = MinecraftClient.getInstance().player != null
						? MinecraftClient.getInstance().player.getUuid() : null;
				stream = new StreamInfo(id, localUuid, localName, viewerName,
						settings, settings.fps(), true);
				ownerConsent = null;
				phase = Phase.STREAMING;
				actionBar(WatchMessages.tr(WatchMessages.MSG_OWNER_ACCEPTED, viewerName));
			}
			return;
		}

		// 拒绝 / 超时 / 取消 / 服务端错误：按角色选文案，再清理并提示
		Text terminal = terminalText(isOwner, reason);
		reset();
		notifyTerminal(terminal);
	}

	/**
	 * 终态结果的展示文本：服务端对主人 / 观看者双向发同一 reason 机器码，
	 * 客户端按本机角色换成视角正确的文案（例如主人拒绝时不能显示“对方拒绝了你”）。
	 */
	private static Text terminalText(boolean owner, String reason) {
		if (reason == null || reason.isEmpty()) {
			return null;
		}
		if (owner) {
			String viewerName = ownerConsent != null ? ownerConsent.viewerName() : "";
			if (WatchMessages.REASON_REJECTED.equals(reason)) {
				return WatchMessages.tr(WatchMessages.MSG_OWNER_DENIED, viewerName);
			}
			if (WatchMessages.REASON_TIMEOUT.equals(reason)) {
				return WatchMessages.tr(WatchMessages.MSG_OWNER_TIMEOUT);
			}
			if (WatchMessages.REASON_STREAM_UNAVAILABLE.equals(reason)) {
				return WatchMessages.tr(WatchMessages.MSG_OWNER_STREAM_UNAVAILABLE);
			}
		}
		return WatchMessages.reasonText(reason);
	}

	/** 0x07：推流开始（C 线发送，B 线接收）。 */
	public static void onStart(WatchProtocol.StartData data) {
		WatchSettings settings = new WatchSettings(
				WatchPreset.byOrdinal(data.presetOrdinal()), data.fps());
		// 已停止 / 未申请时收到的迟到 0x07 直接忽略，避免把已清理的状态“复活”
		// 防御性兜底：若 0x07 先于 accepted 结果到达（本机仍处 REQUESTING 且确有观看申请），
		// 直接认领，避免观看者卡在等待握手态（服务端已保证先发结果，此处仅兜底）。
		boolean claimingEarly = phase == Phase.REQUESTING && viewerOwnerUuid != null;
		if (phase != Phase.CONSENT_PENDING && phase != Phase.STREAMING && !claimingEarly) {
			return;
		}
		MinecraftClient mc = MinecraftClient.getInstance();
		if (phase == Phase.STREAMING && stream != null && stream.ownerRole()) {
			// 主人侧乐观态被握手确认，校正 streamId / 实际帧率
			stream = new StreamInfo(data.streamId(), stream.ownerUuid(), stream.ownerName(),
					stream.viewerName(), settings, data.fps(), true);
			actionBar(WatchMessages.tr(WatchMessages.MSG_STARTED_OWNER, stream.viewerName()));
		} else {
			// 观看者侧
			String ownerName = panel != null ? panel.ownerName() : "";
			String viewerName = localPlayerName();
			stream = new StreamInfo(data.streamId(), viewerOwnerUuid, ownerName, viewerName,
					settings, data.fps(), false);
			viewerRequestId = -1L;
			phase = Phase.STREAMING;
			// 观看开始时把天幕板锚定到当前视角正前方（之后由准星 + 鼠标直接操作）
			PanelPlacement.anchorToCamera(mc);
			closeSettingsAndConsent();
			actionBar(WatchMessages.tr(WatchMessages.MSG_STARTED_VIEWER));
		}
		phase = Phase.STREAMING;
	}

	/** 0x09：推流被停止（服务端主动 / 对方停止 / 断线 / 离开维度）。 */
	public static void onStop(WatchProtocol.StopData data) {
		String reason = data.reasonKey() == null ? "" : data.reasonKey();
		// 兜底：若 C 线 LIFE 停止包先到 / 丢失，B 线 0x09 到达时同样立即停掉本地抓帧或天幕板
		WatchStream.clientStop(reason.isEmpty() ? WatchMessages.REASON_STOPPED : reason);
		reset();
		if (!reason.isEmpty()) {
			notifyTerminal(WatchMessages.reasonText(reason));
		}
	}

	// ------------------------------------------------------------------
	// 聊天触发 / 面板动作
	// ------------------------------------------------------------------

	/** 客户端命令 / 聊天按钮：打开主人同意面板。 */
	public static void openConsentScreen(long requestId) {
		if (ownerConsent != null && ownerConsent.requestId() == requestId) {
			MinecraftClient.getInstance().setScreen(new WatchConsentScreen(ownerConsent));
		} else {
			actionBar(WatchMessages.tr(WatchMessages.CMD_EXPIRED));
		}
	}

	/** 面板「申请观看」。 */
	public static void requestWatch(UUID ownerUuid, WatchSettings settings) {
		viewerRequestId = -1L; // 等服务端回 S2C_RESULT 时才拿到 requestId；这里先进入请求态
		viewerOwnerUuid = ownerUuid;
		phase = Phase.REQUESTING;
		sendRequest(ownerUuid, settings.preset().ordinal(), settings.fps());
	}

	/** 主人同意 / 拒绝（聊天按钮或同意面板）。 */
	public static void reply(long requestId, boolean accepted) {
		sendConsentReply(requestId, accepted);
		closeConsentScreen();
	}

	/** 状态面板「停止观看」：复用统一的手动关闭入口。 */
	public static void stopFromScreen() {
		requestManualStop();
	}

	/**
	 * 手动关闭记忆投影（主人侧与访客侧通用；绑键 / HUD 提示 / 状态面板都走这里）。
	 *
	 * <p>推流中：立即停掉本地 C 线渲染并发送 C2S_STOP(stopped) 进入 STOPPING，等服务端收尾；
	 * 申请中 / 待同意 / 等待开播：发送取消并复位本地状态；
	 * 空闲：不做事并返回 false（由调用方给出「当前没有投影」提示）。
	 *
	 * @return 本次调用是否关闭 / 取消了一个进行中的投影流程
	 */
	public static boolean requestManualStop() {
		switch (phase) {
			case STREAMING -> {
				if (stream == null) {
					reset();
					return false;
				}
				// 先本地停掉天幕板 / 推流，不必等服务端回包（0x09 / LIFE 随后到达会幂等 reset）
				WatchStream.clientStop(WatchMessages.REASON_STOPPED);
				sendStop(WatchMessages.REASON_STOPPED);
				phase = Phase.STOPPING;
				actionBar(WatchMessages.tr(WatchMessages.MSG_STOPPING));
				return true;
			}
			case REQUESTING, CONSENT_PENDING -> {
				WatchStream.clientStop(WatchMessages.REASON_CANCELLED);
				sendStop(WatchMessages.REASON_CANCELLED);
				reset();
				actionBar(WatchMessages.tr(WatchMessages.REASON_CANCELLED));
				return true;
			}
			case PANEL -> {
				reset();
				return true;
			}
			case STOPPING -> {
				actionBar(WatchMessages.tr(WatchMessages.MSG_STOPPING));
				return false;
			}
			default -> {
				return false;
			}
		}
	}

	/** 查看者手动关闭入口的无投影提示（绑键在空闲态按下时调用）。 */
	public static void notifyNoProjection() {
		actionBar(WatchMessages.tr(WatchMessages.MSG_NO_PROJECTION));
	}

	/** 天幕板被右键拖动移动后反馈当前世界坐标。 */
	public static void notifyPanelPlacement() {
		actionBar(WatchMessages.tr(WatchMessages.MSG_PANEL_PLACEMENT,
				String.format(Locale.ROOT, "%.2f", PanelPlacement.centerX()),
				String.format(Locale.ROOT, "%.2f", PanelPlacement.centerY()),
				String.format(Locale.ROOT, "%.2f", PanelPlacement.centerZ())));
	}

	/** 天幕板被 Shift+右键拖动转向后反馈当前法线朝向。 */
	public static void notifyPanelRotated() {
		actionBar(WatchMessages.tr(WatchMessages.MSG_PANEL_ROTATED,
				String.format(Locale.ROOT, "%.1f", PanelPlacement.normalYaw()),
				String.format(Locale.ROOT, "%.1f", PanelPlacement.normalPitch())));
	}

	/** 面板位置复位后反馈。 */
	public static void notifyPanelReset() {
		actionBar(WatchMessages.tr(WatchMessages.MSG_PANEL_RESET));
	}

	/** 当前是否处于访客观看态（天幕板位置调整只在该状态生效）。 */
	public static boolean isViewerStreaming() {
		return phase == Phase.STREAMING && stream != null && !stream.ownerRole();
	}

	// ------------------------------------------------------------------
	// 客户端 tick：离开维度检测
	// ------------------------------------------------------------------

	public static void tick(MinecraftClient client) {
		if (client.world == null) {
			lastDimension = null;
			return;
		}
		RegistryKey<World> dimension = client.world.getRegistryKey();
		if (lastDimension == null) {
			lastDimension = dimension;
			return;
		}
		if (!dimension.equals(lastDimension)) {
			lastDimension = dimension;
			if (phase != Phase.IDLE && isViewerSidePhase()) {
				// 观看者跨维度（离开主人记忆世界 / 被带离）：通知服务端停止并清理本地状态。
				// 主人（推流端）跨维度不停止：投影内容是主人当前屏幕，主人可以在任意维度继续直播
				// （服务端已不再按 owner context 判「主人离开维度」；客户端这里也必须对称放行，
				//  否则主人一换维度就会自己发 stop 导致访客看到「主人离开了记忆世界」）。
				WatchStream.clientStop(WatchMessages.REASON_DIMENSION_CHANGED);
				sendStop(WatchMessages.REASON_DIMENSION_CHANGED);
				reset();
				actionBar(WatchMessages.tr(WatchMessages.REASON_YOU_LEFT_DIMENSION));
			}
		}
	}

	/**
	 * 当前是否处于「观看者侧」会话（离开维度需要自动收尾的一侧）：
	 * REQUESTING 必为观看者；CONSENT_PENDING 无 ownerConsent 为观看者；STREAMING 且非 owner 角色为观看者。
	 * 主人侧（收到 ownerConsent 待同意 / 正在推流）返回 false，跨维度不自动停播。
	 */
	private static boolean isViewerSidePhase() {
		if (phase == Phase.REQUESTING) {
			return true;
		}
		if (phase == Phase.CONSENT_PENDING) {
			return ownerConsent == null;
		}
		if (phase == Phase.STREAMING) {
			return stream != null && !stream.ownerRole();
		}
		return false;
	}

	/** 断线 / 换服 / 换存档：清掉全部常驻状态并关闭面板。 */
	public static void reset() {
		phase = Phase.IDLE;
		panel = null;
		viewerRequestId = -1L;
		viewerOwnerUuid = null;
		ownerConsent = null;
		stream = null;
		lastDimension = null;
		PanelPlacement.clear();
		closeWatchScreens();
	}

	// ------------------------------------------------------------------
	// HUD（主人直播状态 / 观看者状态）
	// ------------------------------------------------------------------

	public static void renderHud(DrawContext context, float tickDelta) {
		if (phase != Phase.STREAMING || stream == null) {
			return;
		}
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.player == null) {
			return;
		}
		WatchSettings settings = stream.settings();
		Text text = stream.ownerRole()
				? WatchMessages.tr(WatchMessages.HUD_OWNER, stream.viewerName(),
						settings.preset().width(), settings.preset().height(), stream.fps())
				: WatchMessages.tr(WatchMessages.HUD_VIEWER, stream.ownerName(),
						settings.preset().width(), settings.preset().height(), stream.fps());
		TextRenderer renderer = mc.textRenderer;
		String value = text.getString();
		int width = renderer.getWidth(value);
		int x = 4;
		int y = 4;
		// 1.20.56 记忆直播 HUD：冷青监视器小面板（扫描线底 + REC 红点闪烁 + 信号条 + 细框角标）
		int panelX1 = x - 2;
		int panelY1 = y - 2;
		int panelX2 = x + width + 22;
		int panelY2 = y + 11;
		context.fill(panelX1, panelY1, panelX2, panelY2, 0xC8070E11);
		for (int sy = panelY1 + 3; sy < panelY2 - 2; sy += 3) {
			context.fill(panelX1 + 2, sy, panelX2 - 2, sy + 1, 0x160E90A0);
		}
		context.fill(panelX1, panelY1, panelX2, panelY1 + 1, 0xFF4FB6C4);
		context.fill(panelX1, panelY2 - 1, panelX2, panelY2, 0xFF235660);
		context.fill(panelX1, panelY1, panelX1 + 1, panelY2, 0xFF4FB6C4);
		context.fill(panelX2 - 1, panelY1, panelX2, panelY2, 0xFF235660);
		// 左上 REC 红点闪烁
		boolean recOn = (System.nanoTime() / 1_000_000_000.0 % 1.2) < 0.75;
		context.fill(x, y + 2, x + 3, y + 5, recOn ? 0xFFFF5A5F : 0x55FF5A5F);
		// 文字（避开 REC 点）
		context.drawText(renderer, value, x + 6, y, 0xFFDFF6F8, true);
		// 右上 3 格冷青信号条
		for (int i = 0; i < 3; i++) {
			int bx = panelX2 - 13 + i * 3;
			int bh = 3 + i * 2;
			context.fill(bx, panelY2 - 2 - bh, bx + 2, panelY2 - 2,
					i == 2 ? 0xFF9EEEF5 : 0xFF4FB6C4);
		}

		// 手动关闭入口（主人 / 访客通用）：冷青监视器按键提示 + 绑键 J，调用统一 requestManualStop 流程
		String stopLabel = WatchMessages.tr(WatchMessages.HUD_STOP_BUTTON).getString();
		int stopWidth = renderer.getWidth(stopLabel);
		int boxY = y + 13;
		int boxX1 = x - 2;
		int boxX2 = x + stopWidth + 10;
		context.fill(boxX1, boxY - 1, boxX2, boxY + 12, 0xE00A171B);
		context.fill(boxX1, boxY - 1, boxX2, boxY, 0xFF4FB6C4);
		context.fill(boxX1, boxY + 11, boxX2, boxY + 12, 0xFF235660);
		context.fill(boxX1, boxY - 1, boxX1 + 1, boxY + 12, 0xFF4FB6C4);
		context.fill(boxX2 - 1, boxY - 1, boxX2, boxY + 12, 0xFF235660);
		context.fill(boxX1 + 4, boxY + 4, boxX1 + 6, boxY + 7, 0xFFFF5A5F);
		context.drawText(renderer, stopLabel, x + 4, boxY + 1, 0xFFDFF6F8, true);

		// 访客观看时附带天幕板位置调整提示（半透明冷青细条）
		if (!stream.ownerRole()) {
			String hint = WatchMessages.tr(WatchMessages.HUD_PANEL_HINT).getString();
			int hintY = boxY + 15;
			int hintWidth = renderer.getWidth(hint);
			context.fill(x - 2, hintY - 2, x + hintWidth + 6, hintY + 10, 0x7A070E11);
			context.fill(x - 2, hintY - 2, x - 1, hintY + 10, 0xFF4FB6C4);
			context.drawText(renderer, hint, x + 2, hintY, 0xFFA9D6DA, true);
		}
	}

	// ------------------------------------------------------------------
	// 访问器（供 Screen 使用）
	// ------------------------------------------------------------------

	public static Phase phase() {
		return phase;
	}

	public static PanelInfo panel() {
		return panel;
	}

	public static ConsentInfo ownerConsent() {
		return ownerConsent;
	}

	public static StreamInfo stream() {
		return stream;
	}

	// ------------------------------------------------------------------
	// 发包
	// ------------------------------------------------------------------

	public static void sendIntent() {
		send(WatchChannels.C2S_INTENT, PacketByteBufs.create());
	}

	private static void sendRequest(UUID ownerUuid, int presetOrdinal, int fps) {
		PacketByteBuf buf = PacketByteBufs.create();
		WatchProtocol.writeRequest(buf, ownerUuid, presetOrdinal, fps);
		send(WatchChannels.C2S_REQUEST, buf);
	}

	private static void sendConsentReply(long requestId, boolean accepted) {
		PacketByteBuf buf = PacketByteBufs.create();
		WatchProtocol.writeConsentReply(buf, requestId, accepted);
		send(WatchChannels.C2S_CONSENT_REPLY, buf);
	}

	public static void sendStop(String reasonKey) {
		PacketByteBuf buf = PacketByteBufs.create();
		WatchProtocol.writeStop(buf,
				reasonKey == null ? WatchMessages.REASON_STOPPED : reasonKey);
		send(WatchChannels.C2S_STOP, buf);
	}

	private static void send(net.minecraft.util.Identifier channel, PacketByteBuf buf) {
		try {
			ClientPlayNetworking.send(channel, buf);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆投影客户端发包失败 channel={}",
					ExistenceOrNothingness.MOD_ID, channel, throwable);
		}
	}

	// ------------------------------------------------------------------
	// 界面 / 提示工具
	// ------------------------------------------------------------------

	public static void actionBar(Text text) {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.player != null && text != null) {
			mc.player.sendMessage(text, true);
		}
	}

	public static void chat(Text text) {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.inGameHud != null && text != null) {
			mc.inGameHud.getChatHud().addMessage(text);
		}
	}

	private static void closeConsentScreen() {
		MinecraftClient mc = MinecraftClient.getInstance();
		if (mc.currentScreen instanceof WatchConsentScreen) {
			mc.setScreen(null);
		}
	}

	private static void closeSettingsAndConsent() {
		MinecraftClient mc = MinecraftClient.getInstance();
		Screen current = mc.currentScreen;
		if (current instanceof WatchSettingsScreen || current instanceof WatchConsentScreen) {
			mc.setScreen(null);
		}
	}

	private static void closeWatchScreens() {
		MinecraftClient mc = MinecraftClient.getInstance();
		Screen current = mc.currentScreen;
		if (current instanceof WatchSettingsScreen
				|| current instanceof WatchConsentScreen
				|| current instanceof WatchStatusScreen) {
			mc.setScreen(null);
		}
	}

	private static void notifyTerminal(Text text) {
		if (text == null) {
			return;
		}
		chat(text);
		actionBar(text);
	}

	private static String localPlayerName() {
		MinecraftClient mc = MinecraftClient.getInstance();
		return mc.player != null ? mc.player.getName().getString() : "";
	}
}
