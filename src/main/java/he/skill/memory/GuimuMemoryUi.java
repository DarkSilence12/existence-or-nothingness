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
					if (!MemoryAccess.hasGuimu(player)) {
						player.sendMessage(Text.literal("你还没有驾驭鬼母").formatted(Formatting.GRAY), true);
						return;
					}
					GuimuMemoryBase.enter(player);
					sendSnapshot(player, buildSnapshot(player));
				}
				case ACTION_LEAVE -> {
					if (GuimuMemoryBase.isInside(player)) {
						GuimuMemoryBase.exit(player);
					} else if (GuimuMemoryAccess.isInOtherMemory(player)) {
						// A3：访客在别人的真实基地 / 镜像副本里，走访问层返回点退出
						GuimuMemoryAccess.exitOther(player);
					}
					sendSnapshot(player, buildSnapshot(player));
				}
				case ACTION_OTHER -> {
					GuimuMemoryAccess.handleOtherAction(player);
					sendSnapshot(player, buildSnapshot(player));
				}
				case ACTION_REFRESH -> {
					if (MemoryAccess.hasGuimu(player)) {
						sendSnapshot(player, buildSnapshot(player));
					}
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