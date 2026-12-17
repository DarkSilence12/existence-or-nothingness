package he.client;

import he.network.ModNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.network.PacketByteBuf;

/**
 * 铃的发包口。
 *
 * <p>按用户要求，「切换铃的念头」独立键与铃轮盘已删除：
 * 现在铃的三个念头由<b>潜行 + 手持铃 + 鬼域技能键</b>操作，
 * 见 {@link WushiSkillKeys#sendDomainSkill(int, byte)}：
 * <ul>
 *   <li>技能一（V）：向前切念头</li>
 *   <li>技能二（G）：记录巅峰</li>
 *   <li>技能三（N）：向后切念头</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class SoulBellClient {

	private SoulBellClient() {
	}

	/** 把一次铃动作发给服务端（判定全在服务端）。 */
	public static void send(byte action) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(action);
		ClientPlayNetworking.send(ModNetworking.C2S_BELL, buf);
	}
}
