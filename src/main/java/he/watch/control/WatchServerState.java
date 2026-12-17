package he.watch.control;

import he.ExistenceOrNothingness;
import he.watch.WatchApi;
import he.watch.WatchChannels;
import he.watch.api.MemoryContext;
import he.watch.api.WatchPreset;
import he.watch.api.WatchSettings;
import he.watch.api.WatchStreamBridge;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 记忆投影 B 线服务端状态机（契约 §3）。
 *
 * <p>所有 Map 都只在服务端主线程读写：网络接收器先在 Netty 线程读完包，
 * 再 {@code server.execute} 切回主线程处理；tick / 断线事件也都在主线程。
 *
 * <h2>状态机（服务端视角）</h2>
 * <pre>
 * IDLE --C2S_INTENT(合法)--&gt; 下发 S2C_PANEL（客户端进 PANEL）
 * PANEL --C2S_REQUEST--&gt; 登记 PendingRequest（REQUESTING / CONSENT_PENDING）
 * CONSENT_PENDING --C2S_CONSENT_REPLY(同意)--&gt; bridge.start + S2C_RESULT(同意)
 *                                  └─ 推流线随后发 0x07 S2C_START → STREAMING
 * CONSENT_PENDING --拒绝/超时/断线--&gt; 双向 S2C_RESULT，清状态
 * STREAMING --C2S_STOP/断线/离开维度--&gt; bridge.stop + 双向 S2C_STOP → IDLE
 * </pre>
 *
 * <p>同一主人同时只允许 1 路：{@link WatchStreamBridge#isStreaming(UUID)} 与
 * {@link #streams} / {@link #ownerPending} 三重拦截。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchServerState {

	/** 一条等待主人同意的观看申请。 */
	private static final class PendingRequest {
		final long id;
		final UUID viewer;
		final String viewerName;
		final UUID owner;
		final String ownerName;
		final WatchSettings settings;
		final long createdAtTick;

		PendingRequest(long id, UUID viewer, String viewerName, UUID owner, String ownerName,
					   WatchSettings settings, long createdAtTick) {
			this.id = id;
			this.viewer = viewer;
			this.viewerName = viewerName;
			this.owner = owner;
			this.ownerName = ownerName;
			this.settings = settings;
			this.createdAtTick = createdAtTick;
		}
	}

	/** 一路进行中的推流会话（owner → viewer 一对一）。 */
	private static final class StreamSession {
		final long streamId;
		final UUID owner;
		final UUID viewer;
		final WatchSettings settings;
		final long startTick;

		StreamSession(long streamId, UUID owner, UUID viewer, WatchSettings settings, long startTick) {
			this.streamId = streamId;
			this.owner = owner;
			this.viewer = viewer;
			this.settings = settings;
			this.startTick = startTick;
		}
	}

	/** requestId / streamId 递增序列，从 1 开始（0 与 -1 保留给无效值）。 */
	private static final AtomicLong ID_SEQ = new AtomicLong(0);

	/** requestId → 待同意申请。 */
	private static final Map<Long, PendingRequest> PENDING = new HashMap<>();
	/** viewerUuid → 其未决申请（同一观看者同时只能有一个申请）。 */
	private static final Map<UUID, Long> VIEWER_PENDING = new HashMap<>();
	/** ownerUuid → 其未决征询（同一主人同时只能被征询一次）。 */
	private static final Map<UUID, Long> OWNER_PENDING = new HashMap<>();
	/** ownerUuid → 进行中的推流会话。 */
	private static final Map<UUID, StreamSession> STREAMS = new HashMap<>();
	/** viewerUuid → 正在观看的 ownerUuid（停止 / 断线反查）。 */
	private static final Map<UUID, UUID> VIEWER_STREAM = new HashMap<>();

	private WatchServerState() {
	}

	/** 注册服务端接收器与生命周期事件；由 {@link WatchControl#registerServer()} 调用一次。 */
	/** 最近一次 SERVER_STARTED 的服务器引用（供 C 线关闭回调 / 断线收尾使用）。 */
	private static volatile MinecraftServer serverRef;

	public static void register() {
		registerReceivers();
		ServerTickEvents.END_SERVER_TICK.register(WatchServerState::onEndTick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				ServerPlayerEntity player = handler.player;
				server.execute(() -> onDisconnect(server, player));
			}
		});
		// 维度切换（离开记忆世界 / 回到主世界 / 进入他人记忆维度）立即收尾对应会话与未决申请
		ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(
				(player, origin, destination) -> onPlayerWorldChange(player));
		ServerLifecycleEvents.SERVER_STARTED.register(server -> serverRef = server);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			clearAll();
			serverRef = null;
		});
	}

	private static void registerReceivers() {
		// 0x01 C2S_INTENT（空包）
		ServerPlayNetworking.registerGlobalReceiver(WatchChannels.C2S_INTENT,
				(server, player, handler, buf, sender) ->
						server.execute(() -> handleIntent(server, player)));

		// 0x03 C2S_REQUEST(ownerUuid, presetOrdinal, fps)
		ServerPlayNetworking.registerGlobalReceiver(WatchChannels.C2S_REQUEST,
				(server, player, handler, buf, sender) -> {
					WatchProtocol.RequestData data = readOrNull(buf, WatchProtocol::readRequest);
					if (data == null) {
						return;
					}
					server.execute(() -> handleRequest(server, player, data));
				});

		// 0x05 C2S_CONSENT_REPLY(requestId, accepted)
		ServerPlayNetworking.registerGlobalReceiver(WatchChannels.C2S_CONSENT_REPLY,
				(server, player, handler, buf, sender) -> {
					WatchProtocol.ConsentReplyData data =
							readOrNull(buf, WatchProtocol::readConsentReply);
					if (data == null) {
						return;
					}
					server.execute(() -> handleConsentReply(server, player, data));
				});

		// 0x08 C2S_STOP(reasonKey)
		ServerPlayNetworking.registerGlobalReceiver(WatchChannels.C2S_STOP,
				(server, player, handler, buf, sender) -> {
					WatchProtocol.StopData data = readOrNull(buf, WatchProtocol::readStop);
					if (data == null) {
						return;
					}
					server.execute(() -> handleStop(server, player, data.reasonKey()));
				});
	}

	/** 网络线程读包容错：截断 / 畸形包直接丢弃，不让异常冒到网络层。 */
	private static <T> T readOrNull(PacketByteBuf buf, java.util.function.Function<PacketByteBuf, T> reader) {
		try {
			return reader.apply(buf);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.debug("[{}] 记忆投影丢弃畸形控制包",
					ExistenceOrNothingness.MOD_ID, throwable);
			return null;
		}
	}

	// ------------------------------------------------------------------
	// 0x01 观看意图：校验身份并回面板 / 错误
	// ------------------------------------------------------------------

	private static void handleIntent(MinecraftServer server, ServerPlayerEntity player) {
		Optional<MemoryContext> contextOpt = WatchApi.context(player);
		if (contextOpt.isEmpty()) {
			// 不在任何记忆世界（A 线未注册时也走这里，属于安全兜底）
			sendResult(player, WatchProtocol.INVALID_REQUEST_ID, false,
					WatchMessages.REASON_NOT_IN_MEMORY);
			return;
		}
		MemoryContext context = contextOpt.get();
		if (context.owner()) {
			// 是主人本人：不能看自己
			sendResult(player, WatchProtocol.INVALID_REQUEST_ID, false, WatchMessages.REASON_SELF);
			return;
		}
		boolean ownerStreaming = WatchApi.stream().isStreaming(context.ownerUuid());
		PacketByteBuf buf = PacketByteBufs.create();
		WatchProtocol.writePanel(buf, context.ownerName(), context.ownerUuid(), ownerStreaming);
		ServerPlayNetworking.send(player, WatchChannels.S2C_PANEL, buf);
	}

	// ------------------------------------------------------------------
	// 0x03 观看申请
	// ------------------------------------------------------------------

	private static void handleRequest(MinecraftServer server, ServerPlayerEntity viewer,
									  WatchProtocol.RequestData data) {
		UUID ownerUuid = data.ownerUuid();
		if (ownerUuid == null) {
			sendResult(viewer, WatchProtocol.INVALID_REQUEST_ID, false,
					WatchMessages.REASON_INVALID_REQUEST);
			return;
		}

		// 1) 申请者当前必须确实在被申请主人的记忆世界里（防伪造 / 防跨维度刷申请）
		MemoryContext context = WatchApi.context(viewer).orElse(null);
		if (context == null || context.owner() || !ownerUuid.equals(context.ownerUuid())) {
			sendResult(viewer, WatchProtocol.INVALID_REQUEST_ID, false,
					WatchMessages.REASON_NOT_IN_MEMORY);
			return;
		}

		// 2) 主人必须在线
		ServerPlayerEntity owner = server.getPlayerManager().getPlayer(ownerUuid);
		if (owner == null) {
			sendResult(viewer, WatchProtocol.INVALID_REQUEST_ID, false,
					WatchMessages.REASON_OWNER_OFFLINE);
			return;
		}

		// 3) 同一主人同时只允许 1 路：正在直播 / 已有进行中会话 / 已有待同意征询
		// 自愈：若 B 线残留会话但其 C 线流已不存在（例如观看者离开维度时 C 线先关闭），
		// 先就地收尾该残留会话，避免误报「对方正在直播」导致无法重新开播。
		StreamSession stale = STREAMS.get(ownerUuid);
		if (stale != null && !WatchApi.stream().isStreaming(ownerUuid)) {
			stopSession(server, stale, WatchMessages.REASON_STOPPED);
		}
		if (WatchApi.stream().isStreaming(ownerUuid) || STREAMS.containsKey(ownerUuid)) {
			sendResult(viewer, WatchProtocol.INVALID_REQUEST_ID, false,
					WatchMessages.REASON_OWNER_STREAMING);
			return;
		}
		if (OWNER_PENDING.containsKey(ownerUuid)) {
			sendResult(viewer, WatchProtocol.INVALID_REQUEST_ID, false,
					WatchMessages.REASON_OWNER_BUSY);
			return;
		}
		// 4) 同一观看者同时只能有一个未决申请
		if (VIEWER_PENDING.containsKey(viewer.getUuid())) {
			sendResult(viewer, WatchProtocol.INVALID_REQUEST_ID, false,
					WatchMessages.REASON_VIEWER_BUSY);
			return;
		}

		WatchSettings settings = new WatchSettings(
				WatchPreset.byOrdinal(data.presetOrdinal()), data.fps());
		long requestId = ID_SEQ.incrementAndGet();
		PendingRequest request = new PendingRequest(requestId, viewer.getUuid(),
				viewer.getName().getString(), ownerUuid, owner.getName().getString(),
				settings, server.getTicks());
		PENDING.put(requestId, request);
		VIEWER_PENDING.put(viewer.getUuid(), requestId);
		OWNER_PENDING.put(ownerUuid, requestId);

		// 5) 给主人发结构化征询包（客户端据此存状态 / 开面板）
		PacketByteBuf consentBuf = PacketByteBufs.create();
		WatchProtocol.writeConsent(consentBuf, requestId, request.viewerName,
				settings.preset().ordinal(), settings.fps(), settings.estimatedKbps());
		ServerPlayNetworking.send(owner, WatchChannels.S2C_CONSENT, consentBuf);

		// 6) 给主人发可点击聊天行 + 隐私说明（[同意]/[拒绝]/[面板] 走客户端 /watchconsent；潜行+J 面板入口保留）
		owner.sendMessage(WatchMessages.consentChatLine(requestId, request.viewerName), false);
		owner.sendMessage(WatchMessages.tr(WatchMessages.CHAT_CONSENT_PRIVACY), false);

		// 7) 给观看者回「等待对方同意」
		viewer.sendMessage(
				WatchMessages.tr(WatchMessages.MSG_REQUEST_SENT, request.ownerName), true);
	}

	// ------------------------------------------------------------------
	// 0x05 主人同意 / 拒绝
	// ------------------------------------------------------------------

	private static void handleConsentReply(MinecraftServer server, ServerPlayerEntity player,
										   WatchProtocol.ConsentReplyData data) {
		long requestId = data.requestId();
		PendingRequest request = PENDING.get(requestId);
		if (request == null) {
			sendResult(player, requestId, false, WatchMessages.REASON_INVALID_REQUEST);
			return;
		}
		// 只有被征询的主人有资格回答
		if (!request.owner.equals(player.getUuid())) {
			sendResult(player, requestId, false, WatchMessages.REASON_NOT_OWNER);
			return;
		}

		removePendingMaps(request);

		if (!data.accepted()) {
			// 拒绝：双向 S2C_RESULT
			sendResult(player, requestId, false, WatchMessages.REASON_REJECTED);
			ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(request.viewer);
			if (viewer != null) {
				sendResult(viewer, requestId, false, WatchMessages.REASON_REJECTED);
			}
			return;
		}

		ServerPlayerEntity owner = server.getPlayerManager().getPlayer(request.owner);
		ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(request.viewer);
		if (owner == null || viewer == null) {
			sendResult(player, requestId, false, WatchMessages.REASON_OWNER_OFFLINE);
			if (viewer != null) {
				sendResult(viewer, requestId, false, WatchMessages.REASON_OWNER_OFFLINE);
			}
			return;
		}

		// 同意瞬间再查一次直播占用（防止两个申请在超时窗口内先后被同意）
		if (WatchApi.stream().isStreaming(request.owner) || STREAMS.containsKey(request.owner)) {
			sendResult(player, requestId, false, WatchMessages.REASON_OWNER_STREAMING);
			sendResult(viewer, requestId, false, WatchMessages.REASON_OWNER_STREAMING);
			return;
		}

		WatchStreamBridge bridge = WatchApi.stream();
		if (bridge == WatchStreamBridge.NOOP) {
			// C 线未就绪（NOOP）：给双方明确提示，便于单独联调
			sendResult(player, requestId, false, WatchMessages.REASON_STREAM_UNAVAILABLE);
			sendResult(viewer, requestId, false, WatchMessages.REASON_STREAM_UNAVAILABLE);
			return;
		}

		// 顺序契约（修复 0x07 握手倒置）：必须先回双向 accepted 结果，再由 bridge.start 发
		// 0x07 S2C_START。观看者在 REQUESTING 态收到 accepted 后才进入 CONSENT_PENDING，
		// 随后到达的 0x07 才能通过 onStart 守卫进入 STREAMING；若先发 0x07，它会在
		// REQUESTING 态被丢弃。启动异常时再发失败结果把双方复位。
		sendResult(viewer, requestId, true, "");
		sendResult(owner, requestId, true, "");

		try {
			bridge.start(owner, viewer, request.settings);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆投影 bridge.start 失败 requestId={}",
					ExistenceOrNothingness.MOD_ID, requestId, throwable);
			sendResult(player, requestId, false, WatchMessages.REASON_STREAM_UNAVAILABLE);
			sendResult(viewer, requestId, false, WatchMessages.REASON_STREAM_UNAVAILABLE);
			return;
		}

		// 登记会话；S2C_START(0x07) 由 C 线推流实现发送，B 线不代发
		StreamSession session = new StreamSession(requestId, request.owner, request.viewer,
				request.settings, server.getTicks());
		STREAMS.put(request.owner, session);
		VIEWER_STREAM.put(request.viewer, request.owner);
	}

	/**
	 * 供 {@code /guimu watch stop} 命令调用：按主人停止其当前 B 线会话。
	 *
	 * <p>必须走这里而不是只调 C 线 {@code WatchApi.stream().stop}：C 线只清 C 线登记，不会清
	 * B 线 {@link #STREAMS}/{@link #VIEWER_STREAM}。若只停 C 线，B 线会话残留会让后续申请
	 * 被单路守卫（{@code STREAMS.containsKey(owner)}）误判为「主人正在直播」而拒绝。
	 * B 线无会话时兜底只停 C 线（幂等）。
	 */
	public static void stopByOwner(ServerPlayerEntity owner, String reasonKey) {
		if (owner == null) {
			return;
		}
		MinecraftServer server = owner.getServer();
		if (server == null) {
			return;
		}
		StreamSession session = STREAMS.get(owner.getUuid());
		if (session != null) {
			stopSession(server, session, reasonKey);
			return;
		}
		try {
			WatchApi.stream().stop(owner.getUuid(),
					WatchMessages.displayText(normalizeReason(reasonKey)));
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 命令兜底 bridge.stop 失败 owner={}",
					ExistenceOrNothingness.MOD_ID, owner.getUuid(), throwable);
		}
	}

	/** 主人当前是否有 B 线直播会话（供命令反馈等只读判断）。 */
	public static boolean hasActiveSession(java.util.UUID owner) {
		return owner != null && STREAMS.containsKey(owner);
	}

	// ------------------------------------------------------------------
	// 0x08 停止（观看者或主人发起；也用于取消未决申请）
	// ------------------------------------------------------------------

	private static void handleStop(MinecraftServer server, ServerPlayerEntity player,
								   String reasonKey) {
		String reason = normalizeReason(reasonKey);
		UUID playerId = player.getUuid();

		StreamSession session = null;
		if (STREAMS.containsKey(playerId)) {
			// 主人发起
			session = STREAMS.get(playerId);
		} else {
			UUID ownerUuid = VIEWER_STREAM.get(playerId);
			if (ownerUuid != null) {
				session = STREAMS.get(ownerUuid);
			}
		}

		if (session != null) {
			String stopReason = normalizeReason(reasonKey);
			// 客户端维度切换时本地先发 C2S_STOP(dimension_changed)，这里按发起者在会话里的真实角色
			// 还原成「观看者离开 / 主人离开」，避免广播成笼统文案或把访客离开误报成主人离开。
			if (WatchMessages.REASON_DIMENSION_CHANGED.equals(stopReason)) {
				stopReason = session.owner.equals(playerId)
						? WatchMessages.REASON_OWNER_LEFT_DIMENSION
						: WatchMessages.REASON_VIEWER_LEFT_DIMENSION;
			}
			stopSession(server, session, stopReason);
			return;
		}

		// 没有进行中的推流：若该观看者有未决申请，视为取消
		Long requestId = VIEWER_PENDING.get(playerId);
		if (requestId != null) {
			PendingRequest request = PENDING.get(requestId);
			if (request != null) {
				removePendingMaps(request);
				sendResult(player, requestId, false, WatchMessages.REASON_CANCELLED);
				ServerPlayerEntity owner = server.getPlayerManager().getPlayer(request.owner);
				if (owner != null) {
					sendResult(owner, requestId, false, WatchMessages.REASON_CANCELLED);
				}
			}
			return;
		}

		// 主人侧未决征询：主人主动取消（HUD/按键手动关闭入口）
		Long ownerRequestId = OWNER_PENDING.get(playerId);
		if (ownerRequestId != null) {
			PendingRequest request = PENDING.get(ownerRequestId);
			if (request != null) {
				removePendingMaps(request);
				sendResult(player, request.id, false, WatchMessages.REASON_CANCELLED);
				ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(request.viewer);
				if (viewer != null) {
					sendResult(viewer, request.id, false, WatchMessages.REASON_CANCELLED);
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// tick：30s 超时 + 离开记忆世界的保守兜底
	// ------------------------------------------------------------------

	private static void onEndTick(MinecraftServer server) {
		long now = server.getTicks();

		// 1) 申请超时
		Iterator<PendingRequest> iterator = PENDING.values().iterator();
		while (iterator.hasNext()) {
			PendingRequest request = iterator.next();
			if (now - request.createdAtTick < WatchProtocol.REQUEST_TIMEOUT_TICKS) {
				continue;
			}
			iterator.remove();
			VIEWER_PENDING.remove(request.viewer);
			OWNER_PENDING.remove(request.owner);
			sendResultToViewer(server, request, false, WatchMessages.REASON_TIMEOUT);
			ServerPlayerEntity owner = server.getPlayerManager().getPlayer(request.owner);
			if (owner != null) {
				sendResult(owner, request.id, false, WatchMessages.REASON_TIMEOUT);
			}
		}

		// 2) 进行中会话的维度 / 链路校验（每 tick 轻量兜底巡检，只遍历内存表）：
		//    A 线已装配真实 MemoryContextApi：context 为空即不在任何记忆维度，
		//    C 线流已不存在说明会话已失效 —— 两者都立即收尾，避免留下「正在直播」幽灵会话。
		for (StreamSession session : new ArrayList<>(STREAMS.values())) {
			if (!STREAMS.containsKey(session.owner)) {
				continue;
			}
			ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(session.viewer);
			ServerPlayerEntity owner = server.getPlayerManager().getPlayer(session.owner);
			if (viewer == null) {
				stopSession(server, session, WatchMessages.REASON_VIEWER_DISCONNECT);
				continue;
			}
			if (owner == null) {
				stopSession(server, session, WatchMessages.REASON_OWNER_DISCONNECT);
				continue;
			}
			if (!WatchApi.stream().isStreaming(session.owner)) {
				stopSession(server, session, WatchMessages.REASON_STOPPED);
				continue;
			}
			MemoryContext viewerContext = WatchApi.context(viewer).orElse(null);
			if (viewerContext == null
					|| viewerContext.owner() || !session.owner.equals(viewerContext.ownerUuid())) {
				stopSession(server, session, WatchMessages.REASON_VIEWER_LEFT_DIMENSION);
				continue;
			}
			// 注意：推流主人（owner）不要求身处自己的记忆世界。投影展示的是主人当前屏幕，
			// 主人可以在主世界或别人的记忆世界里接受/继续直播；若此处按 owner context 判「离开维度」，
			// 记忆世界里的访客一发起观看就会被误报「主人离开了记忆世界，投影已停止」。
		}

		// 3) 未决申请的维度校验：任一方离开对应记忆世界即取消，防止「对方正在处理另一个观看请求」残留
		for (PendingRequest request : new ArrayList<>(PENDING.values())) {
			ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(request.viewer);
			if (viewer == null) {
				cancelPending(server, request, WatchMessages.REASON_VIEWER_DISCONNECT);
				continue;
			}
			ServerPlayerEntity owner = server.getPlayerManager().getPlayer(request.owner);
			if (owner == null) {
				cancelPending(server, request, WatchMessages.REASON_OWNER_DISCONNECT);
				continue;
			}
			MemoryContext viewerContext = WatchApi.context(viewer).orElse(null);
			if (viewerContext == null
					|| viewerContext.owner() || !request.owner.equals(viewerContext.ownerUuid())) {
				cancelPending(server, request, WatchMessages.REASON_VIEWER_LEFT_DIMENSION);
			}
			// 主人所在维度不影响申请：主人可在任何维度收到并同意观看请求。
		}
	}

	/** 维度切换事件：立即按新维度校验该玩家相关的会话与未决申请（离开记忆维度即收尾）。 */
	private static void onPlayerWorldChange(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		UUID id = player.getUuid();
		MemoryContext context = WatchApi.context(player).orElse(null);
		for (StreamSession session : new ArrayList<>(STREAMS.values())) {
			if (!STREAMS.containsKey(session.owner)) {
				continue;
			}
			if (session.viewer.equals(id)) {
				boolean ok = context != null && !context.owner()
						&& session.owner.equals(context.ownerUuid());
				if (!ok) {
					stopSession(server, session, WatchMessages.REASON_VIEWER_LEFT_DIMENSION);
				}
			}
			// 主人（推流端）切换维度不停止投影：投影内容是主人当前屏幕，主人去哪个维度都可继续直播。
		}
		for (PendingRequest request : new ArrayList<>(PENDING.values())) {
			if (request.viewer.equals(id)) {
				boolean ok = context != null && !context.owner()
						&& request.owner.equals(context.ownerUuid());
				if (!ok) {
					cancelPending(server, request, WatchMessages.REASON_VIEWER_LEFT_DIMENSION);
				}
			}
			// 主人切换维度不影响待处理申请
		}
	}

	/**
	 * C 线流被其自身生命周期（断线 / 维度变化 / 巡检）关闭时回调：同步收尾 B 线会话并通知双方。
	 * B 线主动 stopSession 先删 STREAMS 再调 bridge.stop，因此回调时已找不到会话，天然无递归。
	 */
	public static void onBridgeStreamClosed(UUID owner, String reasonKey) {
		if (owner == null) {
			return;
		}
		StreamSession session = STREAMS.get(owner);
		MinecraftServer server = serverRef;
		if (session == null || server == null) {
			return;
		}
		stopSession(server, session, reasonKey == null ? WatchMessages.REASON_STOPPED : reasonKey);
	}

	/** 取消一条未决申请并双向回结果。 */
	private static void cancelPending(MinecraftServer server, PendingRequest request, String reasonKey) {
		if (request == null || PENDING.get(request.id) != request) {
			return;
		}
		removePendingMaps(request);
		String reason = normalizeReason(reasonKey);
		ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(request.viewer);
		String ownerReason = reasonForReceiver(reason, true);
		String viewerReason = reasonForReceiver(reason, false);
		if (viewer != null) {
			sendResult(viewer, request.id, false, viewerReason);
		}
		ServerPlayerEntity owner = server.getPlayerManager().getPlayer(request.owner);
		if (owner != null) {
			sendResult(owner, request.id, false, ownerReason);
		}
	}

	// ------------------------------------------------------------------
	// 断线清理
	// ------------------------------------------------------------------

	private static void onDisconnect(MinecraftServer server, ServerPlayerEntity player) {
		UUID id = player.getUuid();

		// 1) 作为主人的进行中推流
		StreamSession owned = STREAMS.get(id);
		if (owned != null) {
			stopSession(server, owned, WatchMessages.REASON_OWNER_DISCONNECT);
		}

		// 2) 作为观看者的进行中推流
		UUID ownerUuid = VIEWER_STREAM.remove(id);
		if (ownerUuid != null) {
			StreamSession session = STREAMS.get(ownerUuid);
			if (session != null) {
				stopSession(server, session, WatchMessages.REASON_VIEWER_DISCONNECT);
			}
		}

		// 3) 作为观看者的未决申请
		Long viewerRequestId = VIEWER_PENDING.remove(id);
		if (viewerRequestId != null) {
			PendingRequest request = PENDING.remove(viewerRequestId);
			if (request != null) {
				OWNER_PENDING.remove(request.owner);
				ServerPlayerEntity owner = server.getPlayerManager().getPlayer(request.owner);
				if (owner != null) {
					sendResult(owner, request.id, false, WatchMessages.REASON_VIEWER_DISCONNECT);
				}
			}
		}

		// 4) 作为主人的未决征询
		Long ownerRequestId = OWNER_PENDING.remove(id);
		if (ownerRequestId != null) {
			PendingRequest request = PENDING.remove(ownerRequestId);
			if (request != null) {
				VIEWER_PENDING.remove(request.viewer);
				ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(request.viewer);
				if (viewer != null) {
					sendResult(viewer, request.id, false, WatchMessages.REASON_OWNER_DISCONNECT);
				}
			}
		}
	}

	private static void clearAll() {
		PENDING.clear();
		VIEWER_PENDING.clear();
		OWNER_PENDING.clear();
		STREAMS.clear();
		VIEWER_STREAM.clear();
	}

	// ------------------------------------------------------------------
	// 内部工具
	// ------------------------------------------------------------------

	private static void removePendingMaps(PendingRequest request) {
		PENDING.remove(request.id);
		VIEWER_PENDING.remove(request.viewer);
		OWNER_PENDING.remove(request.owner);
	}

	/** 停止一路会话：调 bridge.stop + 双向 S2C_STOP + 清状态。 */
	private static void stopSession(MinecraftServer server, StreamSession session, String reasonKey) {
		STREAMS.remove(session.owner);
		VIEWER_STREAM.remove(session.viewer);

		String reason = normalizeReason(reasonKey);
		try {
			WatchApi.stream().stop(session.owner, WatchMessages.displayText(reason));
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆投影 bridge.stop 失败 owner={}",
					ExistenceOrNothingness.MOD_ID, session.owner, throwable);
		}

		ServerPlayerEntity owner = server.getPlayerManager().getPlayer(session.owner);
		ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(session.viewer);
		// 按接收者视角分别发停止原因：离开维度者本人收到「你已离开」，另一方收到「访客/主人离开了」。
		if (owner != null) {
			sendStop(owner, reasonForReceiver(reason, true));
		}
		if (viewer != null) {
			sendStop(viewer, reasonForReceiver(reason, false));
		}
	}

	/**
	 * 把「谁离开了记忆世界」的原因键按接收者视角换成正确文案键：
	 * 观看者离开 → 观看者本人 you_left，主人 viewer_left；主人离开 → 主人本人 you_left，观看者 owner_left。
	 * 其它原因（断线/主动停止等）原样返回。
	 */
	private static String reasonForReceiver(String reason, boolean receiverIsOwner) {
		if (WatchMessages.REASON_VIEWER_LEFT_DIMENSION.equals(reason)) {
			return receiverIsOwner ? WatchMessages.REASON_VIEWER_LEFT_DIMENSION
					: WatchMessages.REASON_YOU_LEFT_DIMENSION;
		}
		if (WatchMessages.REASON_OWNER_LEFT_DIMENSION.equals(reason)) {
			return receiverIsOwner ? WatchMessages.REASON_YOU_LEFT_DIMENSION
					: WatchMessages.REASON_OWNER_LEFT_DIMENSION;
		}
		return reason;
	}

	private static void sendResultToViewer(MinecraftServer server, PendingRequest request,
										   boolean accepted, String reasonKey) {
		ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(request.viewer);
		if (viewer != null) {
			sendResult(viewer, request.id, accepted, reasonKey);
		}
	}

	private static void sendResult(ServerPlayerEntity player, long requestId,
								   boolean accepted, String reasonKey) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		// S2C_RESULT 的空 reason 是协议约定的「同意」信号，不能经 normalizeReason 改成
		// watch.reason.stopped（否则客户端 onResult 误判为「同意但桥不可用」而 reset，
		// 0x07 随后被守卫丢弃，表现为 B 线卡在 IDLE）。这里原样透传（null→""）；
		// normalizeReason 的「空→stopped」默认值只用于主动停止。
		WatchProtocol.writeResult(buf, requestId, accepted, reasonKey == null ? "" : reasonKey);
		ServerPlayNetworking.send(player, WatchChannels.S2C_RESULT, buf);
	}

	private static void sendStop(ServerPlayerEntity player, String reasonKey) {
		PacketByteBuf buf = PacketByteBufs.create();
		WatchProtocol.writeStop(buf, reasonKey);
		ServerPlayNetworking.send(player, WatchChannels.S2C_STOP, buf);
	}

	private static String normalizeReason(String reasonKey) {
		if (reasonKey == null || reasonKey.isEmpty()) {
			return WatchMessages.REASON_STOPPED;
		}
		return reasonKey;
	}
}
