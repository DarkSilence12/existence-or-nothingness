package he.client;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * 虚无神只留一把钥匙：O 神谕面板。
 *
 * <p>按用户要求，代打开关、五无轮盘、四相切换的独立键全部删掉；
 * 神域、五无、信标、抹除这些功能仍然只在 {@link GodPanelScreen} 里操作。
 *
 * @author 长河
 * @license MIT
 */
public final class GodKeys {

	private static KeyBinding panel;
	/** 上一 tick 是否为神；用于「非神→神」跳变时一次性排空成神前积压的按键。 */
	private static boolean wasGod;

	private GodKeys() {
	}

	public static void register() {
		panel = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.god.panel",
				InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_O, "category.existence_or_nothingness"));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			boolean god = GodClientState.isGod();
			// 非神时不调用 wasPressed()：不吞掉非神玩家的按键。
			// 但在「非神 -> 神」跳变的这一 tick，先把成神前积压的点击一次性排空，
			// 防止攒了一堆后成神瞬间面板连开。
			if (god && !wasGod) {
				while (panel.wasPressed()) {
				}
			}
			if (god) {
				while (panel.wasPressed()) {
					client.setScreen(new GodPanelScreen());
				}
			}
			// 神位没了（退位 / 终局 / 换存档）：已经打开的面板一起关掉
			if (!god && client.currentScreen instanceof GodPanelScreen) {
				client.setScreen(null);
			}
			wasGod = god;
		});
	}
}
