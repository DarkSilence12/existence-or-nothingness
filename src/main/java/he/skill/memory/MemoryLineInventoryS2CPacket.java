package he.skill.memory;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 记忆线「当时拥有什么」背包快照 S2C 包：玩家在选线确认弹窗里点「查看当时物品」时按需下发。
 *
 * <p>负载顺序（客户端接收器逐项同步反序列化）：
 * <pre>
 * VarInt index   列表下标（与选线列表同一份顺序；客户端用它丢弃过期回包）
 * String snbt    记录时刻背包 41 格 SNBT（{@code PlayerInventory.writeNbt} 输出）；空串表示当时空手
 * </pre>
 *
 * <p>快照只用于展示，不参与复活结算；不随列表包下发，避免线多时列表包膨胀。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineInventoryS2CPacket {

	/** 背包 SNBT 字符串上限：1 MiB，足够装下满背包带 NBT 物品。 */
	public static final int MAX_SNBT_LENGTH = 1 << 20;

	private MemoryLineInventoryS2CPacket() {
	}

	/**
	 * 下发一条记忆线记录时刻的背包快照。
	 *
	 * @param player 收包玩家
	 * @param index  该线在列表中的下标
	 * @param snbt   背包 SNBT；{@code null} 按空串处理
	 */
	public static void send(ServerPlayerEntity player, int index, String snbt) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(index);
		buf.writeString(snbt == null ? "" : snbt, MAX_SNBT_LENGTH);
		ServerPlayNetworking.send(player, ModNetworking.S2C_MEMORY_LINE_INVENTORY, buf);
		ExistenceOrNothingness.LOGGER.debug("[{}] 下发记忆线背包快照 index={} length={}",
				ExistenceOrNothingness.MOD_ID, index, snbt == null ? 0 : snbt.length());
	}
}