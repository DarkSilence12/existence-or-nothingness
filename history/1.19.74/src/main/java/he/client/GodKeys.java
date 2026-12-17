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
	/** 上一 tick 是否为神；用于「非神→神」跳变时一次性排空成神前积压的按键，避免成神瞬间连切。 */
	private static boolean wasGod;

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
			boolean god = GodClientState.isGod();
			// 非神时不调用 wasPressed()：不再无条件排空三个键的积压，避免吞掉非神玩家的按键
			// （X 旧默认同时是异类四相键，已改绑 F8，见 SoulBellClient）。
			// 但在「非神 -> 神」跳变的这一 tick，先把成神前积压的点击一次性排空（只清队列、不触发动作），
			// 防止攒了一堆后成神瞬间 autoFight 连切、面板/轮盘连开。
			if (god && !wasGod) {
				while (panel.wasPressed()) {
				}
				while (radial.wasPressed()) {
				}
				while (autoFight.wasPressed()) {
				}
			}
			wasGod = god;
			if (god) {
				while (panel.wasPressed()) {
					client.setScreen(new GodPanelScreen());
				}
				while (radial.wasPressed()) {
					client.setScreen(new GodRadialScreen());
				}
				while (autoFight.wasPressed()) {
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
