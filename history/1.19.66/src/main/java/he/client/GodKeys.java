package he.client;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * 虚无神的三把钥匙：O 面板、R 轮盘、X 代打。
 *
 * <p>不和本体的 J/V/G/K/N 抢键。
 *
 * @author 长河
 * @license MIT
 */
public final class GodKeys {

	private static KeyBinding panel;
	private static KeyBinding radial;
	private static KeyBinding autoFight;

	private GodKeys() {
	}

	public static void register() {
		panel = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.god.panel",
				InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_O, "category.existence_or_nothingness"));
		radial = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.god.radial",
				InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_R, "category.existence_or_nothingness"));
		autoFight = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.god.auto_fight",
				InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_X, "category.existence_or_nothingness"));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			// 这三个键是「我们自己的」，每一 tick 都要读掉：
			// wasPressed() 会自减 timesPressed，不是神就提前 return 的话，
			// 按键会一直攒着，以后真成神时一次性全弹出来。
			boolean god = GodClientState.isGod();
			while (panel.wasPressed()) {
				if (god) {
					client.setScreen(new GodPanelScreen());
				}
			}
			while (radial.wasPressed()) {
				if (god) {
					client.setScreen(new GodRadialScreen());
				}
			}
			while (autoFight.wasPressed()) {
				if (god) {
					// 代打：随开随关，开着自己动手，关着就自己打
					GodClientState.send("auto_fight", 0, "");
				}
			}
			// 神位没了（退位 / 终局 / 换存档）：已经打开的面板 / 轮盘一起关掉
			if (!god && client.currentScreen instanceof GodPanelScreen) {
				client.setScreen(null);
			}
			if (!god && client.currentScreen instanceof GodRadialScreen) {
				client.setScreen(null);
			}
		});
	}

	/**
	 * 轮盘键现在是否按着。
	 *
	 * <p>轮盘是「按住打开、松开切换」，必须在界面里也能读到真实按键状态；
	 * 而 {@link KeyBinding#isPressed()} 在打开界面后不再刷新，所以这里直接问 GLFW。
	 */
	public static boolean radialDown(MinecraftClient client) {
		if (client == null || client.getWindow() == null || radial == null) {
			return false;
		}
		try {
			int code = InputUtil.fromTranslationKey(radial.getBoundKeyTranslationKey()).getCode();
			if (code == GLFW.GLFW_KEY_UNKNOWN) {
				return false;
			}
			return InputUtil.isKeyPressed(client.getWindow().getHandle(), code);
		} catch (Throwable t) {
			return false;
		}
	}
}
