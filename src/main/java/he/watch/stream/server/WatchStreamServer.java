package he.watch.stream.server;

import he.ExistenceOrNothingness;
import he.watch.WatchApi;
import he.watch.WatchChannels;
import he.watch.api.MemoryContext;
import he.watch.api.WatchSettings;
import he.watch.api.WatchStreamBridge;
import he.watch.control.WatchServerState;
import he.watch.stream.FramePacket;
import he.watch.stream.StreamChannels;
import he.watch.stream.WatchStreamConfig;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * C 线服务端：实现 {@link WatchStreamBridge}，负责流登记、C2S_FRAME 校验转发、
 * 生命周期清理与启停通知。
 *
 * <h2>线程模型</h2>
 * 网络接收器在 Netty 线程只做「有界读取 + 拷贝」，随后 {@code server.execute}
 * 切回服务端主线程做校验 / 转发 / 改 Map；断线、维度、tick 事件本身都在主线程。
 *
 * <h2>校验链（契约 §4 / 任务硬约束）</h2>
 * <ol>
 *   <li>分包长度：{@code readByteArray(MAX_CHUNK_BYTES)} 上限 30KB，超限直接丢弃并计数；</li>
 *   <li>发送者必须就是该 streamId 的 owner，否则丢弃并计 {@code invalidOwnerPackets}；</li>
 *   <li>viewer 必须在线，且 {@link WatchApi#context} 显示其仍在 owner 的记忆维度；</li>
 *   <li>通过后原样转发给 viewer（重新编码相同字段）。</li>
 * </ol>
 *
 * @author 长河
 * @license MIT
 */
public final class WatchStreamServer implements WatchStreamBridge {

	public static final WatchStreamServer INSTANCE = new WatchStreamServer();

	/** streamId 递增序列（从 1 开始）。 */
	private final AtomicLong idSeq = new AtomicLong(WatchStreamConfig.STREAM_ID_START - 1L);

	/** ownerUuid -> 流（同主人只允许 1 路）。 */
	private final Map<UUID, ServerStream> byOwner = new ConcurrentHashMap<>();

	/** streamId -> 流（帧包查找）。 */
	private final Map<Long, ServerStream> byId = new ConcurrentHashMap<>();

	private final AtomicLong invalidOwnerPackets = new AtomicLong();
	private final AtomicLong malformedPackets = new AtomicLong();
	private final AtomicLong forwardedFrames = new AtomicLong();

	private volatile MinecraftServer server;
	private volatile boolean registered;

	private WatchStreamServer() {
	}

	/** 由 {@code WatchStream.registerServer()} 调用一次（幂等）。 */
	public void register() {
		if (registered) {
			return;
		}
		registered = true;
		WatchApi.installStreamBridge(this);
		registerFrameReceiver();
		registerLifecycle();
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆投影 C 线服务端已注册（帧转发 + 生命周期）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// WatchStreamBridge
	// ------------------------------------------------------------------

	@Override
	public void start(ServerPlayerEntity owner, ServerPlayerEntity viewer, WatchSettings settings) {
		if (owner == null || viewer == null || settings == null) {
			return;
		}
		UUID ownerId = owner.getUuid();
		// 同主人只允许 1 路：兜底关闭旧流（正常由 B 线状态机拦截）。
		ServerStream existing = byOwner.get(ownerId);
		if (existing != null) {
			closeStream(existing, WatchStreamConfig.REASON_STOPPED);
		}

		long streamId = idSeq.incrementAndGet();
		ServerStream stream = new ServerStream(streamId, ownerId, viewer.getUuid(), settings,
				owner.getServer() == null ? 0L : owner.getServer().getTicks());
		byOwner.put(ownerId, stream);
		byId.put(streamId, stream);

		// 契约 0x07（B 线客户端接收，线格式见 WatchProtocol.writeStart）
		sendStartContract(owner, viewer, stream);
		// C 线私有生命周期通道（C 客户端独占，绕过 0x07/0x09 先注册冲突）
		sendLifeStart(owner, WatchStreamConfig.ROLE_OWNER, stream);
		sendLifeStart(viewer, WatchStreamConfig.ROLE_VIEWER, stream);

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 推流开始 streamId={} owner={} viewer={} preset={} fps={}",
				ExistenceOrNothingness.MOD_ID, streamId, ownerId, viewer.getUuid(),
				settings.preset(), settings.fps());
	}

	@Override
	public void stop(UUID owner, String reason) {
		if (owner == null) {
			return;
		}
		ServerStream stream = byOwner.get(owner);
		if (stream != null) {
			closeStream(stream, WatchStreamConfig.REASON_STOPPED);
		}
	}

	@Override
	public boolean isStreaming(UUID owner) {
		return owner != null && byOwner.containsKey(owner);
	}

	/**
	 * 供总控挂到 {@code /guimu watch stop}：按主人玩家停止其当前推流（幂等；无流时 no-op）。
	 *
	 * <p>C 线<b>不注册任何命令根</b>（避免与 A 线 {@code /guimu basedim} 自检命令冲突），
	 * 命令注册由总控统一完成；总控在命令执行处调用本静态方法即可。
	 */
	public static void stopByOwner(ServerPlayerEntity owner) {
		if (owner == null) {
			return;
		}
		INSTANCE.stop(owner.getUuid(), WatchStreamConfig.REASON_STOPPED);
	}

	// ------------------------------------------------------------------
	// C2S_FRAME 接收与转发
	// ------------------------------------------------------------------

	private void registerFrameReceiver() {
		ServerPlayNetworking.registerGlobalReceiver(WatchChannels.C2S_FRAME,
				(server, player, handler, buf, sender) -> {
					// Netty 线程：只做有界读取与拷贝，绝不触碰世界 / Map 主线程结构。
					FramePacket packet;
					try {
						long streamId = buf.readLong();
						int seq = buf.readVarInt();
						int chunkIndex = buf.readVarInt();
						int chunkCount = buf.readVarInt();
						int width = buf.readVarInt();
						int height = buf.readVarInt();
						// 超过 30KB 会抛 DecoderException，被下面 catch 计数丢弃。
						byte[] data = buf.readByteArray(WatchStreamConfig.MAX_CHUNK_BYTES);
						packet = new FramePacket(streamId, seq, chunkIndex, chunkCount,
								width, height, data);
					} catch (Throwable t) {
						malformedPackets.incrementAndGet();
						return;
					}
					server.execute(() -> handleFrame(server, player, packet));
				});
	}

	private void handleFrame(MinecraftServer server, ServerPlayerEntity sender, FramePacket p) {
		ServerStream stream = byId.get(p.streamId());
		if (stream == null) {
			// 流已停止 / 伪造 streamId：静默丢弃。
			return;
		}

		// 硬校验：发送者必须就是该 streamId 的 owner。
		if (!stream.owner.equals(sender.getUuid())) {
			invalidOwnerPackets.incrementAndGet();
			return;
		}

		// 分包合法性（防越界 / 防超大 chunkCount）。
		if (p.chunkCount() <= 0 || p.chunkCount() > WatchStreamConfig.MAX_CHUNKS_PER_FRAME
				|| p.chunkIndex() < 0 || p.chunkIndex() >= p.chunkCount()
				|| p.width() <= 0 || p.height() <= 0
				|| p.data() == null || p.data().length > WatchStreamConfig.MAX_CHUNK_BYTES) {
			malformedPackets.incrementAndGet();
			return;
		}

		ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(stream.viewer);
		if (viewer == null) {
			closeStream(stream, WatchStreamConfig.REASON_VIEWER_OFFLINE);
			return;
		}

		// viewer 必须仍在 owner 的记忆维度（A 线 context 校验 ownerUuid 一致）。
		Optional<MemoryContext> context = WatchApi.context(viewer);
		if (context.isEmpty() || !stream.owner.equals(context.get().ownerUuid())) {
			// 离开维度：本帧不转发；维度事件 / tick 巡检会关闭整条流。
			return;
		}

		// 原样转发给 viewer（相同字段重新编码，保证线格式一致）。
		PacketByteBuf out = PacketByteBufs.create();
		out.writeLong(p.streamId());
		out.writeVarInt(p.seq());
		out.writeVarInt(p.chunkIndex());
		out.writeVarInt(p.chunkCount());
		out.writeVarInt(p.width());
		out.writeVarInt(p.height());
		out.writeByteArray(p.data());
		ServerPlayNetworking.send(viewer, WatchChannels.S2C_FRAME, out);

		stream.lastFrameTick = server.getTicks();
		if (p.chunkIndex() == 0) {
			stream.frameCount++;
		}
		forwardedFrames.incrementAndGet();
	}

	// ------------------------------------------------------------------
	// 生命周期：断线 / 维度变化 / 停服 / tick 兜底
	// ------------------------------------------------------------------

	private void registerLifecycle() {
		ServerLifecycleEvents.SERVER_STARTED.register(s -> this.server = s);
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
			this.server = null;
			for (ServerStream stream : new ArrayList<>(byOwner.values())) {
				closeStream(stream, WatchStreamConfig.REASON_SERVER_STOPPED);
			}
			byOwner.clear();
			byId.clear();
		});

		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				UUID id = handler.player.getUuid();
				server.execute(() -> onPlayerDisconnect(server, id));
			}
		});

		ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(
				(player, origin, destination) -> onWorldChange(player));

		ServerTickEvents.END_SERVER_TICK.register(this::onEndTick);
	}

	private void onPlayerDisconnect(MinecraftServer server, UUID id) {
		ServerStream asOwner = byOwner.get(id);
		if (asOwner != null) {
			closeStream(asOwner, WatchStreamConfig.REASON_OWNER_OFFLINE);
		}
		for (ServerStream stream : new ArrayList<>(byOwner.values())) {
			if (stream.viewer.equals(id)) {
				closeStream(stream, WatchStreamConfig.REASON_VIEWER_OFFLINE);
			}
		}
	}

	private void onWorldChange(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		UUID id = player.getUuid();
		// 维度切换事件在切换完成后触发，此时 context 反映目标维度；
		// 离开主人记忆维度（context 为空或 ownerUuid 不符）即关闭对应流。
		for (ServerStream stream : new ArrayList<>(byOwner.values())) {
			MemoryContext context = WatchApi.context(player).orElse(null);
			boolean inOwnerMemory = context != null
					&& stream.owner.equals(context.ownerUuid());
			// 只校验观看者是否仍在主人记忆世界；主人（推流端）切换维度不停止投影。
			if (stream.viewer.equals(id) && !inOwnerMemory) {
				closeStream(stream, WatchStreamConfig.REASON_VIEWER_LEFT_DIMENSION);
			}
		}
	}

	private void onEndTick(MinecraftServer server) {
		if (server.getTicks() % WatchStreamConfig.LIFECYCLE_TICK_INTERVAL != 0) {
			return;
		}
		for (ServerStream stream : new ArrayList<>(byOwner.values())) {
			ServerPlayerEntity owner = server.getPlayerManager().getPlayer(stream.owner);
			ServerPlayerEntity viewer = server.getPlayerManager().getPlayer(stream.viewer);
			if (owner == null) {
				closeStream(stream, WatchStreamConfig.REASON_OWNER_OFFLINE);
				continue;
			}
			if (viewer == null) {
				closeStream(stream, WatchStreamConfig.REASON_VIEWER_OFFLINE);
				continue;
			}
			// 巡检只在 context 明确存在但 ownerUuid 不符时关闭，避免 A 线尚未注册时
			// EMPTY 兜底被误判为「离开维度」；真正的离开由维度切换事件即时处理。
			// 先校验观看者：访客离开时优先按 viewer_left 收尾，避免同 tick 被误报成主人离开。
			MemoryContext viewerContext = WatchApi.context(viewer).orElse(null);
			if (viewerContext != null
					&& !stream.owner.equals(viewerContext.ownerUuid())) {
				closeStream(stream, WatchStreamConfig.REASON_VIEWER_LEFT_DIMENSION);
			}
			// 主人所在维度不参与校验（投影展示主人当前屏幕，主人可在任意维度直播）。
		}
	}

	/**
	 * 关闭一路流：从两张表幂等移除，向双方发 0x09 + LIFE stop，删除全部中间状态。
	 * 同一流只发一次停止通知（{@code stopNotified}），避免 C 线自身重复刷屏；
	 * B 线也会发 0x09，客户端按 streamId / 活跃态幂等去重。
	 */
	private void closeStream(ServerStream stream, String reasonKey) {
		if (stream == null) {
			return;
		}
		// remove(key, value) 保证只有真正移除的那一次继续，天然幂等。
		if (!byOwner.remove(stream.owner, stream)) {
			return;
		}
		byId.remove(stream.streamId, stream);
		if (stream.stopNotified) {
			return;
		}
		stream.stopNotified = true;

		MinecraftServer s = this.server;
		ServerPlayerEntity owner = s == null ? null : s.getPlayerManager().getPlayer(stream.owner);
		ServerPlayerEntity viewer = s == null ? null : s.getPlayerManager().getPlayer(stream.viewer);

		// S2C_STOP(0x09) 只由 B 线 WatchServerState.stopSession 单点发送（含本回调触发的收尾），
		// 避免 C/B 两线各发一包导致客户端每次停止收到两条重复提示；C 线仍发 LIFE stop 让
		// 观看/推流端停止抓帧与天幕板渲染。
		sendLifeStop(owner, reasonKey);
		sendLifeStop(viewer, reasonKey);

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 推流结束 streamId={} reason={} frames={}",
				ExistenceOrNothingness.MOD_ID, stream.streamId, reasonKey, stream.frameCount);
		// 同步收尾 B 线控制会话：C 线自身生命周期（断线 / 维度变化 / 巡检）关闭流时，
		// 若不同步清掉 B 线的 STREAMS / 待决申请，会留下「正在直播」幽灵状态阻止重新开播。
		try {
			WatchServerState.onBridgeStreamClosed(stream.owner, reasonKey);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 通知控制线收尾失败 owner={}",
					ExistenceOrNothingness.MOD_ID, stream.owner, throwable);
		}
	}

	// ------------------------------------------------------------------
	// 发包
	// ------------------------------------------------------------------

	/** 0x07 S2C_START：long streamId + int presetOrdinal + int fps（与 WatchProtocol 对齐）。 */
	private void sendStartContract(ServerPlayerEntity owner, ServerPlayerEntity viewer,
								   ServerStream stream) {
		for (ServerPlayerEntity player : new ServerPlayerEntity[]{owner, viewer}) {
			if (player == null) {
				continue;
			}
			PacketByteBuf buf = PacketByteBufs.create();
			buf.writeVarLong(stream.streamId);
			buf.writeVarInt(stream.settings.preset().ordinal());
			buf.writeVarInt(stream.settings.fps());
			ServerPlayNetworking.send(player, WatchChannels.S2C_START, buf);
		}
	}

	/** LIFE start：opcode + role + streamId + presetOrdinal + fps。 */
	private void sendLifeStart(ServerPlayerEntity player, int role, ServerStream stream) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(WatchStreamConfig.LIFE_OP_START);
		buf.writeVarInt(role);
		buf.writeVarLong(stream.streamId);
		buf.writeVarInt(stream.settings.preset().ordinal());
		buf.writeVarInt(stream.settings.fps());
		ServerPlayNetworking.send(player, StreamChannels.LIFE, buf);
	}

	/** LIFE stop：opcode + reasonKey。 */
	private void sendLifeStop(ServerPlayerEntity player, String reasonKey) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(WatchStreamConfig.LIFE_OP_STOP);
		buf.writeString(reasonKey == null ? WatchStreamConfig.REASON_STOPPED : reasonKey,
				WatchStreamConfig.MAX_STRING_LEN);
		ServerPlayNetworking.send(player, StreamChannels.LIFE, buf);
	}

	// ------------------------------------------------------------------
	// 调试 / 统计
	// ------------------------------------------------------------------

	public long invalidOwnerPackets() {
		return invalidOwnerPackets.get();
	}

	public long malformedPackets() {
		return malformedPackets.get();
	}

	public long forwardedFrames() {
		return forwardedFrames.get();
	}
}
