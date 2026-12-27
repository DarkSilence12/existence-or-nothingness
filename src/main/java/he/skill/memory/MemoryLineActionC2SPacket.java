package he.skill.memory;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.network.PacketByteBuf;

/**
 * 记忆线界面 C2S 动作包：选线 / 放弃复活。
 *
 * <p>负载顺序严格照契约 1.2 表：
 * <pre>
 * byte action        0 = 选线（后接 VarInt index）；1 = 放弃复活（无后续字段）；
 *                    2 = 查看当时拥有什么（后接 VarInt index，只读预览，不改任何状态）
 * VarInt index       仅 action=0 / 2 时写入，下标对应 S2C 列表的展示顺序
 * </pre>
 *
 * <p>服务端接收器已在 {@link ModNetworking} 接好，转发到
 * {@code he.skill.memory.MemoryLineUi.handleAction(player, action, index)}；
 * 本类只负责客户端发包，不做任何服务端判定。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineActionC2SPacket {

	/** 选线：后接一个 VarInt 列表下标。 */
	public static final byte ACTION_SELECT = 0;
	/** 放弃复活：不带下标，服务端清 pending 后走正常死亡。 */
	public static final byte ACTION_ABANDON = 1;
	/** 查看当时拥有什么：后接一个 VarInt 列表下标，服务端回发背包快照（只读）。 */
	public static final byte ACTION_INVENTORY = 2;

	private MemoryLineActionC2SPacket() {
	}

	/**
	 * 二次确认后发送「选择第 index 条记忆线」。
	 *
	 * @param index 客户端列表中的全局下标（跨页连续，从 0 开始）
	 */
	public static void sendSelect(int index) {
		if (index < 0) {
			// 非法下标不发包，避免服务端按 -1 取线越界
			ExistenceOrNothingness.LOGGER.warn("[{}] 拒绝发送非法记忆线下标：{}",
					ExistenceOrNothingness.MOD_ID, index);
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(ACTION_SELECT);
		buf.writeVarInt(index);
		ClientPlayNetworking.send(ModNetworking.C2S_MEMORY_LINE_ACTION, buf);
		ExistenceOrNothingness.LOGGER.debug("[{}] 发送选线动作 index={}",
				ExistenceOrNothingness.MOD_ID, index);
	}

	/** 二次确认后发送「放弃复活」；包体只有 1 字节 action，不带下标。 */
	public static void sendAbandon() {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(ACTION_ABANDON);
		ClientPlayNetworking.send(ModNetworking.C2S_MEMORY_LINE_ACTION, buf);
		ExistenceOrNothingness.LOGGER.debug("[{}] 发送放弃复活动作", ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 请求查看第 index 条记忆线记录时刻「拥有什么」；服务端回 {@code S2C_MEMORY_LINE_INVENTORY}。
	 *
	 * @param index 客户端列表中的全局下标（跨页连续，从 0 开始）
	 */
	public static void sendInventoryRequest(int index) {
		if (index < 0) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(ACTION_INVENTORY);
		buf.writeVarInt(index);
		ClientPlayNetworking.send(ModNetworking.C2S_MEMORY_LINE_ACTION, buf);
		ExistenceOrNothingness.LOGGER.debug("[{}] 请求查看记忆线背包快照 index={}",
				ExistenceOrNothingness.MOD_ID, index);
	}
}
