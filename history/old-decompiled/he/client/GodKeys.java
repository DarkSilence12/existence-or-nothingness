package he.client;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.class_304;
import net.minecraft.class_310;
import net.minecraft.class_3675;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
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

	private static class_304 panel;
	private static class_304 radial;
	private static class_304 autoFight;

	private GodKeys() {
	}

	public static void register() {
		panel = KeyBindingHelper.registerKeyBinding(new class_304(
				"key.existence_or_nothingness.god.panel",
				class_3675.class_307.field_1668, GLFW.GLFW_KEY_O, "category.existence_or_nothingness"));
		radial = KeyBindingHelper.registerKeyBinding(new class_304(
				"key.existence_or_nothingness.god.radial",
				class_3675.class_307.field_1668, GLFW.GLFW_KEY_R, "category.existence_or_nothingness"));
		autoFight = KeyBindingHelper.registerKeyBinding(new class_304(
				"key.existence_or_nothingness.god.auto_fight",
				class_3675.class_307.field_1668, GLFW.GLFW_KEY_X, "category.existence_or_nothingness"));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			// 这三个键是「我们自己的」，每一 tick 都要读掉：
			// wasPressed() 会自减 timesPressed，不是神就提前 return 的话，
			// 按键会一直攒着，以后真成神时一次性全弹出来。
			boolean god = GodClientState.isGod();
			while (panel.method_1436()) {
				if (god) {
					client.method_1507(new GodPanelScreen());
				}
			}
			while (radial.method_1436()) {
				if (god) {
					client.method_1507(new GodRadialScreen());
				}
			}
			while (autoFight.method_1436()) {
				if (god) {
					// 代打：随开随关，开着自己动手，关着就自己打
					GodClientState.send("auto_fight", 0, "");
				}
			}
			// 神位没了（退位 / 终局 / 换存档）：已经打开的面板 / 轮盘一起关掉
			if (!god && client.field_1755 instanceof GodPanelScreen) {
				client.method_1507(null);
			}
			if (!god && client.field_1755 instanceof GodRadialScreen) {
				client.method_1507(null);
			}
		});
	}

	/**
	 * 轮盘键现在是否按着。
	 *
	 * <p>轮盘是「按住打开、松开切换」，必须在界面里也能读到真实按键状态；
	 * 而 {@link class_304#method_1434()} 在打开界面后不再刷新，所以这里直接问 GLFW。
	 */
	public static boolean radialDown(class_310 client) {
		if (client == null || client.method_22683() == null || radial == null) {
			return false;
		}
		try {
			int code = class_3675.method_15981(radial.method_1428()).method_1444();
			if (code == GLFW.GLFW_KEY_UNKNOWN) {
				return false;
			}
			return class_3675.method_15987(client.method_22683().method_4490(), code);
		} catch (Throwable t) {
			return false;
		}
	}
}
