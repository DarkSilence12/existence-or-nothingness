package he.skill.memory;

import he.network.ModNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.List;
import java.util.UUID;

/**
 * 记忆线选线界面的服务端路由。
 *
 * <p>{@link he.network.ModNetworking#C2S_MEMORY_LINE_ACTION} 的接收器把
 * {@code (action, index)} 转到这里：
 * <ul>
 *   <li>{@link #ACTION_SELECT} → {@link MemoryLineRestore#restore}；</li>
 *   <li>{@link #ACTION_ABANDON} → {@link MemoryLineEvents#abandon}；</li>
 *   <li>{@link #ACTION_INVENTORY} → 按需回发该线记录时刻的背包快照
 *       （{@link MemoryLineInventoryS2CPacket}）。</li>
 * </ul>
 *
 * <p>注意与客户端屏幕 {@code he.client.MemoryLineUi} 同名不同包：
 * 这个是服务端入口，那个是 {@code Screen}。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineUi {

	/** 借用一条线（复活）。 */
	public static final byte ACTION_SELECT = 0;

	/** 放弃复活，走正常死亡。 */
	public static final byte ACTION_ABANDON = 1;

	/** 查看第 index 条线记录时刻「拥有什么」（只读预览，不改任何状态）。 */
	public static final byte ACTION_INVENTORY = 2;

	private MemoryLineUi() {
	}

	public static void handleAction(ServerPlayerEntity player, byte action, int index) {
		if (player == null) {
			return;
		}
		switch (action) {
			case ACTION_SELECT -> MemoryLineRestore.restore(player, index);
			case ACTION_ABANDON -> MemoryLineEvents.abandon(player);
			case ACTION_INVENTORY -> sendInventorySnapshot(player, index);
			default -> { }
		}
	}

	/**
	 * 按需下发某条线的背包快照。
	 *
	 * <p>只在待复活选线态响应（界面只会在此时打开）；下标越界说明列表已变，
	 * 不报错、改推一份最新列表让客户端界面原位刷新。
	 */
	private static void sendInventorySnapshot(ServerPlayerEntity player, int index) {
		UUID id = player.getUuid();
		if (!MemoryLineState.isPending(id)) {
			return;
		}
		List<MemoryLineState.Line> lines = MemoryLineState.linesOf(id);
		if (index < 0 || index >= lines.size()) {
			MemoryLineEvents.notifyLinesChanged(id);
			return;
		}
		if (!ServerPlayNetworking.canSend(player, ModNetworking.S2C_MEMORY_LINE_INVENTORY)) {
			return;
		}
		MemoryLineInventoryS2CPacket.send(player, index, lines.get(index).inventorySnbt());
	}
}