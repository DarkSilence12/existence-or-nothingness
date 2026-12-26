package he.skill.memory;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 鬼母统一记忆面板的服务端入口（潜行+J / 潜行袭击打开）。
 *
 * <p>1.20.51 起「记忆基地」与「记忆直播」入口统一收进这一个面板：
 * 服务端下发 {@link Snapshot}（自身基地 / 他人基地 / 镜像副本 / 在线玩家权限与待处理申请），
 * 客户端按权限渲染按钮；面板动作走 {@code C2S_GUIMU_MEMORY_ACTION} 与
 * {@code C2S_GUIMU_MEMORY_ACCESS}，服务端校验照旧。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuMemoryUi {

	public static final byte ACTION_ENTER_OWN = 0;
	public static final byte ACTION_LEAVE = 1;
	public static final byte ACTION_OTHER = 2;
	/** 面板「刷新」：重新校验并发最新快照。 */
	public static final byte ACTION_REFRESH = 3;
	/**
	 * 面板「记忆入侵」：打开旧记忆时间线面板（{@link MemoryUi#open}）。
	 *
	 * <p>1.20.68：在此之前 {@link MemoryUi#open} 只能从聊天口令「记忆入侵」与调试命令进入，
	 * 鬼母潜行袭击 / 潜行+J 打开的本面板里没有入口。现在补一个按钮：服务端在这里再校验一次
	 * 「存在异类 + 驾驭鬼母」后转交 {@link MemoryUi#open}（内部自带
	 * {@link MemoryRecorder#isEnabled} 校验，若已在记忆中则退出并下发行动栏提示；
	 * 否则下发 {@code S2C_MEMORY_OVERVIEW}，客户端切到旧记忆时间线面板）。</p>
	 */
	public static final byte ACTION_OPEN_INVASION = 4;

	/** 他人基地行：在线玩家 + 访问权限 + 双方待处理申请。 */
	public record OtherPlayer(String name, UUID uuid, boolean allowed,
							  boolean pendingIncoming, boolean pendingOutgoing) {
	}

	/** 统一面板快照：自身 / 他人记忆状态 + 在线玩家列表。 */
	public record Snapshot(boolean insideOwn, int plotIndex, boolean inOtherBase,
						   boolean inProjection, String otherOwnerName, List<OtherPlayer> players) {
	}

	private GuimuMemoryUi() {
	}

	/** 潜行+J 打开（服务端校验鬼母 / 待复活选线后下发统一面板快照）。 */
	public static void open(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		try {
			// 1.20.54：鬼母潜行袭击仅限「存在异类」；非异类不打开面板、不分配地块、不弹选线。
			if (!MemoryAccess.requireExistenceAnomaly(player)) {
				return;
			}
			if (!MemoryAccess.hasGuimu(player)) {
				player.sendMessage(Text.literal("你还没有驾驭鬼母").formatted(Formatting.GRAY), true);
				return;
			}
			// 潜行袭击是开门动作，不是技能：把正在读条的 V/G/J 取消掉。
			he.skill.GuimuSkillController.cancelPending(player);
			// 待复活的人按 Esc 关掉选线界面后不会自动弹回来；潜行+J 是唯一的手动重开入口，
			// 所以这时不给基地面板，直接把记忆线列表再发一次（不设时间放弃，列表一直在）。
			if (MemoryLineState.isPending(player.getUuid())) {
				MemoryLineEvents.beginSelection(player);
				return;
			}
			// 打开 UI 即分配 plotIndex；顺手把自己的平台与中心建筑补齐，
			// 避免别人的只读投影复制到尚未生成的空地块（幂等，失败不影响开面板）。
			try {
				GuimuMemoryBase.ensurePlotFor(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 准备记忆基地地块失败，UI 仍然打开：{}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
			Snapshot snapshot = buildSnapshot(player);
			sendSnapshot(player, snapshot);
			ExistenceOrNothingness.LOGGER.info("[{}] 潜行袭击打开记忆面板：{}（insideOwn={}, inOther={}, projection={}, plot={}）",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(),
					snapshot.insideOwn(), snapshot.inOtherBase(), snapshot.inProjection(),
					snapshot.plotIndex());
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 打开记忆面板失败，已隔离：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), throwable);
		}
	}

	public static void handleAction(ServerPlayerEntity player, byte action) {
		if (player == null) {
			return;
		}
		try {
			switch (action) {
				case ACTION_ENTER_OWN -> {
					// 主动进入自己的记忆基地：仅存在异类可用。
					if (!MemoryAccess.requireExistenceAnomaly(player)) {
						return;
					}
					if (!MemoryAccess.hasGuimu(player)) {
						player.sendMessage(Text.literal("你还没有驾驭鬼母").formatted(Formatting.GRAY), true);
						return;
					}
					GuimuMemoryBase.enter(player);
					sendSnapshot(player, buildSnapshot(player));
				}
				case ACTION_LEAVE -> {
					// 离开属于收尾动作，不做异类门禁；非异类（如被同意后进入他人基地）也能正常退出。
					if (GuimuMemoryBase.isInside(player)) {
						GuimuMemoryBase.exit(player);
					} else if (GuimuMemoryAccess.isInOtherMemory(player)) {
						// A3：访客在别人的真实基地 / 镜像副本里，走访问层返回点退出
						GuimuMemoryAccess.exitOther(player);
					}
					// 只有存在异类才回发面板快照，避免非异类借 ACTION_LEAVE 绕过潜行+J 面板门禁。
					if (MemoryAccess.isExistenceAnomaly(player)) {
						sendSnapshot(player, buildSnapshot(player));
					}
				}
				case ACTION_OTHER -> {
					// 主动查看/申请他人记忆：仅存在异类可用（handleOtherAction 内部再兜底一次）。
					if (!MemoryAccess.requireExistenceAnomaly(player)) {
						return;
					}
					GuimuMemoryAccess.handleOtherAction(player);
					sendSnapshot(player, buildSnapshot(player));
				}
				case ACTION_REFRESH -> {
					if (!MemoryAccess.requireExistenceAnomaly(player)) {
						return;
					}
					if (MemoryAccess.hasGuimu(player)) {
						sendSnapshot(player, buildSnapshot(player));
					}
				}
				case ACTION_OPEN_INVASION -> {
					// 1.20.68 面板「记忆入侵」：与聊天口令「记忆入侵」走同一个入口 MemoryUi.open。
					// 门禁在这里再校验一次（面板打开时校验过，但动作包可能来自旧面板 / 状态已变化）：
					// 非存在异类 → 灰字提示拒绝；没有驾驭鬼母 → 提示拒绝。
					if (!MemoryAccess.requireExistenceAnomaly(player)) {
						return;
					}
					if (!MemoryAccess.hasGuimu(player)) {
						player.sendMessage(Text.literal("你还没有驾驭鬼母").formatted(Formatting.GRAY), true);
						return;
					}
					// MemoryUi.open 内部：已在记忆中 → 退出并提示「已退出记忆」；
					// 否则再校验 MemoryRecorder.isEnabled（存在异类 + 鬼母 / 调试白名单）并下发 S2C_MEMORY_OVERVIEW，
					// 客户端收到后切到 MemoryPanelScreen（旧记忆时间线）。
					MemoryUi.open(player);
					ExistenceOrNothingness.LOGGER.info("[{}] 记忆面板「记忆入侵」：{}（已转交 MemoryUi.open）",
							ExistenceOrNothingness.MOD_ID, player.getName().getString());
				}
				default -> { }
			}
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆面板动作处理失败，已隔离：action={} {}",
					ExistenceOrNothingness.MOD_ID, action, player.getName().getString(), throwable);
		}
	}

	/** 生成玩家当前统一面板快照（只读；不修改任何状态）。 */
	public static Snapshot buildSnapshot(ServerPlayerEntity player) {
		boolean insideOwn = GuimuMemoryBase.isInside(player);
		int plot = Math.max(-1, GuimuMemoryBase.plotIndex(player));
		World world = player.getWorld();
		MinecraftServer current = player.getServer();
		UUID self = player.getUuid();
		UUID otherOwner = null;
		if (GuimuBaseDimensions.isBase(world)) {
			UUID owner = GuimuBaseDimensions.ownerOf(world);
			if (owner != null && !owner.equals(self)) {
				otherOwner = owner;
			}
		} else if (MemoryProjection.isProjection(world)) {
			otherOwner = MemoryProjection.ownerOf(world);
		}
		boolean inOtherBase = GuimuBaseDimensions.isBase(world) && otherOwner != null;
		boolean inProjection = MemoryProjection.isProjection(world);
		String otherOwnerName = otherOwner == null ? ""
				: GuimuMemoryAccess.ownerDisplayName(current, otherOwner);
		List<OtherPlayer> players = new ArrayList<>();
		if (current != null) {
			for (ServerPlayerEntity other : current.getPlayerManager().getPlayerList()) {
				if (other.getUuid().equals(self)) {
					continue;
				}
				UUID otherId = other.getUuid();
				players.add(new OtherPlayer(
						other.getName().getString(),
						otherId,
						GuimuMemoryAccess.isAllowed(otherId, self),
						GuimuMemoryAccess.hasPendingAccess(self, otherId),
						GuimuMemoryAccess.hasPendingAccess(otherId, self)));
			}
		}
		return new Snapshot(insideOwn, plot, inOtherBase, inProjection, otherOwnerName, players);
	}

	/** 序列化并下发统一面板快照。 */
	public static void sendSnapshot(ServerPlayerEntity player, Snapshot snapshot) {
		if (player == null || snapshot == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		writeSnapshot(buf, snapshot);
		ServerPlayNetworking.send(player, ModNetworking.S2C_GUIMU_MEMORY_UI, buf);
	}

	public static void writeSnapshot(PacketByteBuf buf, Snapshot snapshot) {
		buf.writeBoolean(snapshot.insideOwn());
		buf.writeVarInt(snapshot.plotIndex());
		buf.writeBoolean(snapshot.inOtherBase());
		buf.writeBoolean(snapshot.inProjection());
		buf.writeString(snapshot.otherOwnerName() == null ? "" : snapshot.otherOwnerName(), 64);
		List<OtherPlayer> players = snapshot.players() == null ? List.of() : snapshot.players();
		buf.writeVarInt(players.size());
		for (OtherPlayer p : players) {
			buf.writeString(p.name() == null ? "" : p.name(), 64);
			buf.writeUuid(p.uuid());
			buf.writeBoolean(p.allowed());
			buf.writeBoolean(p.pendingIncoming());
			buf.writeBoolean(p.pendingOutgoing());
		}
	}

	public static Snapshot readSnapshot(PacketByteBuf buf) {
		boolean insideOwn = buf.readBoolean();
		int plot = buf.readVarInt();
		boolean inOtherBase = buf.readBoolean();
		boolean inProjection = buf.readBoolean();
		String otherOwnerName = buf.readString(64);
		int count = Math.max(0, Math.min(64, buf.readVarInt()));
		List<OtherPlayer> players = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			String name = buf.readString(64);
			UUID uuid = buf.readUuid();
			boolean allowed = buf.readBoolean();
			boolean pendingIncoming = buf.readBoolean();
			boolean pendingOutgoing = buf.readBoolean();
			players.add(new OtherPlayer(name, uuid, allowed, pendingIncoming, pendingOutgoing));
		}
		return new Snapshot(insideOwn, plot, inOtherBase, inProjection, otherOwnerName, players);
	}
}