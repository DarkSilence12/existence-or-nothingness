package he.client;

import net.minecraft.class_310;

/**
 * 神格穿墙的<b>客户端一半</b>。
 *
 * <p>服务端把 {@code noClip} 打开只影响服务端的碰撞判定；客户端仍会按方块碰撞
 * 把自己卡在墙上，然后每一 tick 被服务端拽进去 —— 表现就是贴墙抖动 / 橡皮筋。
 * 所以客户端要读同一份同步状态（是否神 + 五无第 4 条 + 是否正在飞），一起改。
 *
 * @author 长河
 * @license MIT
 */
public final class GodFlightClient {

	private GodFlightClient() {
	}

	public static void tick(class_310 client) {
		if (client == null || client.field_1724 == null) {
			return;
		}
		boolean noclip = GodClientState.isGod()
				&& !GodClientState.ending
				&& GodClientState.toggle(3)
				&& client.field_1724.method_31549().field_7479;
		if (client.field_1724.field_5960 != noclip) {
			client.field_1724.field_5960 = noclip;
		}
	}
}
