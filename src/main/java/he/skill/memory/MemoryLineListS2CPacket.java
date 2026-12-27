package he.skill.memory;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * 记忆线列表 S2C 包：死亡被取消（或重登补发）时，把该玩家的记忆线下发给客户端选线界面。
 *
 * <p>负载顺序严格照契约 1.2 表，客户端接收器按同一顺序反序列化；<b>增删字段必须两边同步改</b>：
 * <pre>
 * boolean pending
 * VarInt   count
 * 每条线（按列表顺序）：
 *   UUID    host
 *   String  hostType
 *   String  hostName
 *   String  dim
 *   double  x / y / z
 *   float   health
 *   VarInt  food
 *   VarInt  xpLevel
 *   long    day
 *   long    timeOfDay
 *   VarInt  itemCount   （记录时刻背包非空物品堆数，只用于界面概览）
 *   String  mainHand    （记录时刻主手物品 id，空手为空串）
 * </pre>
 *
 * <p>列表顺序就是客户端回传的 {@code index} 顺序：调用方必须传
 * {@link MemoryLineState#linesOf(java.util.UUID)}（按建立时间从新到旧），
 * 服务端复活时也要重新取同一份有序列表按下标取线，不能在中间重排，否则下标会错位。
 * 完整的「当时拥有什么」背包快照体积较大，不随列表下发，由界面按需请求
 * （{@code MemoryLineInventoryS2CPacket}）。
 *
 * <p>1.20.109 起本包也承担「列表变更自动刷新」：同一玩家界面已打开时，服务端再发一份
 * 最新列表，客户端原位替换条目（空列表 + pending=false 表示线全没了，自动关屏）。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineListS2CPacket {

	/** 主手物品 id 字符串上限（如 {@code minecraft:diamond_sword}，留足余量）。 */
	public static final int MAX_MAIN_HAND_LENGTH = 128;

	private MemoryLineListS2CPacket() {
	}

	/**
	 * 下发记忆线列表。
	 *
	 * @param player 收包玩家；为 {@code null} 时直接忽略
	 * @param lines  按展示顺序排列的记忆线，建议传 {@link MemoryLineState#linesOf}；为 {@code null} 按空列表处理
	 * @param pending 是否处于待复活状态（决定客户端是否显示「放弃复活」按钮）
	 */
	public static void send(ServerPlayerEntity player, List<MemoryLineState.Line> lines, boolean pending) {
		if (player == null) {
			return;
		}
		// 先滤掉空元素并据此写 count，保证 count 与实际写入条数严格一致，
		// 否则客户端按 count 循环读字段时会把后续字段错当成下一条线。
		List<MemoryLineState.Line> safe = new ArrayList<>();
		if (lines != null) {
			for (MemoryLineState.Line line : lines) {
				if (line != null) {
					safe.add(line);
				}
			}
		}

		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeBoolean(pending);
		buf.writeVarInt(safe.size());
		for (MemoryLineState.Line line : safe) {
			buf.writeUuid(line.host());
			buf.writeString(line.hostType() == null ? "" : line.hostType());
			buf.writeString(line.hostName() == null ? "" : line.hostName());
			buf.writeString(line.dimension() == null ? "" : line.dimension());
			buf.writeDouble(line.x());
			buf.writeDouble(line.y());
			buf.writeDouble(line.z());
			buf.writeFloat(line.health());
			buf.writeVarInt(line.food());
			buf.writeVarInt(line.xpLevel());
			buf.writeLong(line.day());
			buf.writeLong(line.timeOfDay());
			buf.writeVarInt(Math.max(0, line.itemCount()));
			buf.writeString(line.mainHand() == null ? "" : line.mainHand(), MAX_MAIN_HAND_LENGTH);
		}
		ServerPlayNetworking.send(player, ModNetworking.S2C_MEMORY_LINE_LIST, buf);
		ExistenceOrNothingness.LOGGER.debug("[{}] 下发记忆线列表：{} 条，pending={}",
				ExistenceOrNothingness.MOD_ID, safe.size(), pending);
	}
}
