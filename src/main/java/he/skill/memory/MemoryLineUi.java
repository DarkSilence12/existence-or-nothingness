package he.skill.memory;

/**
 * 记忆线选线界面的服务端路由。
 *
 * <p>{@link he.network.ModNetworking#C2S_MEMORY_LINE_ACTION} 的接收器把
 * {@code (action, index)} 转到这里：选线走 {@link MemoryLineRestore#restore}，
 * 放弃复活走 {@link MemoryLineEvents#abandon}。
 *
 * <p>服务端只做路由，不再重复校验：两条路径各自都有自己的门禁
 * （{@link MemoryLineEvents#hasRevivableLine} 与 {@link MemoryLineState#isPending}），
 * 少写一层反而少一处能走偏的地方。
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

	private MemoryLineUi() {
	}

	public static void handleAction(net.minecraft.server.network.ServerPlayerEntity player, byte action, int index) {
		if (player == null) {
			return;
		}
		switch (action) {
			case ACTION_SELECT -> MemoryLineRestore.restore(player, index);
			case ACTION_ABANDON -> MemoryLineEvents.abandon(player);
			default -> { }
		}
	}
}