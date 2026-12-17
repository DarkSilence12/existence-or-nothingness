package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.class_156;
import net.minecraft.class_2540;
import net.minecraft.class_304;
import net.minecraft.class_310;
import net.minecraft.class_3675;
import org.lwjgl.glfw.GLFW;

/**
 * 铃的按键：B 切换念头 / P 记录巅峰 / X 异类四相切换。
 *
 * <h2>B 键的两种手势</h2>
 * <ul>
 *   <li><b>轻点</b>（不到 {@link #HOLD_MS} 毫秒）：老的轮转，按一下换下一个念头；</li>
 *   <li><b>按住</b>：弹出 {@link BellRadialScreen} 轮盘，鼠标指哪选哪，松手生效。</li>
 * </ul>
 *
 * <p>轮盘开着的时候 {@code KeyBinding#isPressed()} 不再刷新（这是原版的坑），
 * 所以「还按着没有」必须直接问 GLFW，见 {@link #bellDown}。
 *
 * @author 长河
 * @license MIT
 */
public final class SoulBellClient {

	/** 按住多久算「开轮盘」。 */
	public static final int HOLD_MS = 250;

	private static class_304 modeKey;
	private static class_304 peakKey;
	private static class_304 phaseKey;

	/** 当前这一趟 B 键：是否还按着、按下的时刻、是不是已经开了轮盘。 */
	private static boolean holding;
	private static long pressedAt;
	private static boolean radialOpened;

	private SoulBellClient() {
	}

	public static void register() {
		modeKey = KeyBindingHelper.registerKeyBinding(new class_304(
				"key.existence_or_nothingness.bell_mode",
				class_3675.class_307.field_1668,
				GLFW.GLFW_KEY_B,
				"category.existence_or_nothingness"));
		peakKey = KeyBindingHelper.registerKeyBinding(new class_304(
				"key.existence_or_nothingness.bell_peak",
				class_3675.class_307.field_1668,
				GLFW.GLFW_KEY_P,
				"category.existence_or_nothingness"));
		phaseKey = KeyBindingHelper.registerKeyBinding(new class_304(
				"key.existence_or_nothingness.anomaly_phase",
				class_3675.class_307.field_1668,
				GLFW.GLFW_KEY_X,
				"category.existence_or_nothingness"));
		ClientTickEvents.END_CLIENT_TICK.register(SoulBellClient::tick);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 按键注册完成：B 轻点轮转 / 按住轮盘 / P 记录巅峰 / X 四相切换",
				ExistenceOrNothingness.MOD_ID);
	}

	private static void tick(class_310 client) {
		if (client.field_1724 == null) {
			return;
		}
		while (peakKey.method_1436()) {
			// 独立键位：不再依赖「潜行 + 铃键」，改键后也能记录
			send(ModNetworking.BELL_ACTION_RECORD);
		}
		tickModeKey(client);
		while (phaseKey.method_1436()) {
			// 异类四相切换：切主鬼 + 2 秒硬直，判定全在服务端
			ClientPlayNetworking.send(ModNetworking.C2S_ANOMALY_PHASE, PacketByteBufs.create());
		}
	}

	/** B：轻点轮转 / 按住开轮盘。 */
	private static void tickModeKey(class_310 client) {
		boolean down = bellDown(client);
		long now = class_156.method_658();
		if (down) {
			if (!holding) {
				holding = true;
				pressedAt = now;
			}
			if (!radialOpened && client.field_1755 == null && now - pressedAt >= HOLD_MS) {
				radialOpened = true;
				client.method_1507(new BellRadialScreen());
			}
			return;
		}
		if (!holding) {
			return;
		}
		holding = false;
		// 没开过轮盘 = 一次轻点：走老的轮转（潜行时仍然兼容「记录巅峰」）
		if (!radialOpened && now - pressedAt < HOLD_MS) {
			boolean shift = client.field_1690.field_1832.method_1434();
			send(shift ? ModNetworking.BELL_ACTION_RECORD : ModNetworking.BELL_ACTION_CYCLE);
		}
		radialOpened = false;
	}

	/**
	 * B 键此刻是不是按着（直接问 GLFW）。
	 *
	 * <p>界开着的时候 {@code KeyBinding#isPressed()} 不刷新，
	 * 轮盘要靠这个判断「什么时候松手」。
	 */
	public static boolean bellDown(class_310 client) {
		if (client == null || modeKey == null) {
			return false;
		}
		int code = class_3675.method_15981(modeKey.method_1428()).method_1444();
		if (code < 0) {
			return false;
		}
		return class_3675.method_15987(client.method_22683().method_4490(), code);
	}

	/** 轮盘直选：把念头改成 {@link he.bell.BellMode} 的第 ordinal 个。 */
	public static void sendMode(int ordinal) {
		class_2540 buf = PacketByteBufs.create();
		buf.writeByte(ModNetworking.BELL_ACTION_SET_MODE);
		buf.writeByte(ordinal);
		ClientPlayNetworking.send(ModNetworking.C2S_BELL, buf);
	}

	private static void send(byte action) {
		class_2540 buf = PacketByteBufs.create();
		buf.writeByte(action);
		ClientPlayNetworking.send(ModNetworking.C2S_BELL, buf);
	}
}
