package he.client.domain;

import com.xie.smfs.event.KeyEventHandler;
import he.client.GodClientState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;

/**
 * 神域 · 客户端按键桥。
 *
 * <p>神域是「域」，所以它抢的应该是<b>域键</b>：玩家还是神的时候按 K，
 * 开的应该是神域，而不是身上某只鬼的鬼域。
 *
 * <p>做法是在 {@link he.mixin.KeyBindingInputMixin} 里把这个键的
 * {@code wasPressed()} 结果吞掉（本体读不到 K，就不会去开鬼 domains），
 * 这里只负责把「按了一下」转成一条 {@code domain_switch} 发给服务端。
 *
 * <p>不是神的时候什么都不拦 —— 普通玩家的 K 还是本体自己的鬼域键。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainKeys {

	private static boolean toggleRequested;

	private DomainKeys() {
	}

	/** 这个按键是不是本体的「打开 / 关闭鬼域」键。 */
	public static boolean isGhostDomainKey(KeyBinding binding) {
		return binding != null && binding == ghostDomainKey();
	}

	private static KeyBinding ghostDomainKey() {
		try {
			return KeyEventHandler.TOGGLE_GHOST_DOMAIN;
		} catch (Throwable t) {
			return null;
		}
	}

	/** 由 mixin 在吞掉按键时调用。 */
	public static void requestToggle() {
		toggleRequested = true;
	}

	/** 客户端每 tick 调一次：把请求转成一次真正的开关。 */
	public static void tick(MinecraftClient client) {
		if (client.player == null || !GodClientState.isGod()) {
			toggleRequested = false;
			return;
		}
		// 兜底：如果本体的鬼域处理链没读这个键，我们自己读一次。
		// （mixin 会把这个键吞掉并置请求，所以本体不会真的去开鬼域）
		KeyBinding key = ghostDomainKey();
		if (key != null) {
			key.wasPressed();
		}
		if (!toggleRequested) {
			return;
		}
		toggleRequested = false;
		GodClientState.domainOn = !GodClientState.domainOn;
		GodClientState.send("domain_switch", GodClientState.domainOn ? 1 : 0, "");
	}
}
