package he.god.domain;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.util.List;

/**
 * 神域 → 客户端的一帧同步。
 *
 * <p>只发「域长什么样」：展开度、是否全维度、几座中心、每座中心的圆心 / 半径。
 * 不发任何效果、不碰任何鬼域系统 —— 客户端拿到的只是几何。
 *
 * <p>10 次/秒（每 5 tick）发一次，够随身域跟人走；开 / 关的瞬间额外补一帧，
 * 保证「关掉就收干净」，不会留一个幽灵球在客户端。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainNet {

	public static final Identifier S2C_DOMAIN =
			new Identifier(ExistenceOrNothingness.MOD_ID, "god_domain");

	/** 旗标：本帧是「全维度」。 */
	public static final int FLAG_FULL = 0x01;

	private DomainNet() {
	}

	/** 给所有人各发一帧。 */
	public static void broadcast(MinecraftServer server) {
		if (server == null) {
			return;
		}
		List<DomainCenter> centers = DomainServer.centers(server);
		int strength = DomainState.strengthByte();
		// 「全维度」只属于随身域：总开关关着的时候，只剩信标域，不能再给全维度标记
		int flags = DomainState.enabled() && DomainState.fullDimension() ? FLAG_FULL : 0;
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			send(player, centers, strength, flags);
		}
	}

	/**
	 * 给单个玩家补一帧（刚上线时用）。
	 *
	 * <p>只看「域展开没有」：总开关关着但信标域还在时，也要把信标域补给他。
	 */
	public static void sendTo(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		if (!DomainState.open()) {
			return;
		}
		List<DomainCenter> centers = DomainServer.centers(player.getServer());
		if (centers.isEmpty()) {
			return;
		}
		int flags = DomainState.enabled() && DomainState.fullDimension() ? FLAG_FULL : 0;
		send(player, centers, DomainState.strengthByte(), flags);
	}

	private static void send(ServerPlayerEntity player, List<DomainCenter> centers,
							 int strength, int flags) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(strength);
		buf.writeByte(flags);
		int count = Math.min(centers.size(), 16);
		buf.writeByte(count);
		for (int i = 0; i < count; i++) {
			DomainCenter center = centers.get(i);
			buf.writeShort(center.radius());
			buf.writeFloat((float) center.x());
			buf.writeFloat((float) center.y());
			buf.writeFloat((float) center.z());
			buf.writeByte(center.pinned() ? 1 : 0);
			buf.writeString(center.dim(), 64);
		}
		ServerPlayNetworking.send(player, S2C_DOMAIN, buf);
	}
}
