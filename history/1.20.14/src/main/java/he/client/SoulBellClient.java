package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

/**
 * 铃的按键：B 切换念头 / P 记录巅峰 / F8 异类四相切换。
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

	private static KeyBinding modeKey;
	private static KeyBinding peakKey;
	private static KeyBinding phaseKey;

	/** 当前这一趟 B 键：是否还按着、按下的时刻、是不是已经开了轮盘。 */
	private static boolean holding;
	private static long pressedAt;
	private static boolean radialOpened;

	private SoulBellClient() {
	}

	public static void register() {
		modeKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.bell_mode",
				InputUtil.Type.KEYSYM,
				GLFW.GLFW_KEY_B,
				"category.existence_or_nothingness"));
		peakKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.bell_peak",
				InputUtil.Type.KEYSYM,
				GLFW.GLFW_KEY_P,
				"category.existence_or_nothingness"));
		// X 已归 GodKeys.autoFight（神代打）；MC 的 KEY_TO_BINDINGS 是单值 Map，
		// 同键后注册者会覆盖先注册者，故异类四相改绑全包无冲突的 F8（GLFW 297）。
		phaseKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.anomaly_phase",
				InputUtil.Type.KEYSYM,
				GLFW.GLFW_KEY_F8,
				"category.existence_or_nothingness"));
		ClientTickEvents.END_CLIENT_TICK.register(SoulBellClient::tick);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 按键注册完成：B 轻点轮转 / 按住轮盘 / P 记录巅峰 / F8 四相切换",
				ExistenceOrNothingness.MOD_ID);
	}

	private static void tick(MinecraftClient client) {
		if (client.player == null) {
			return;
		}
		while (peakKey.wasPressed()) {
			// 独立键位：不再依赖「潜行 + 铃键」，改键后也能记录
			send(ModNetworking.BELL_ACTION_RECORD);
		}
		tickModeKey(client);
		while (phaseKey.wasPressed()) {
			// 异类四相切换：切主鬼 + 2 秒硬直，判定全在服务端
			ClientPlayNetworking.send(ModNetworking.C2S_ANOMALY_PHASE, PacketByteBufs.create());
		}
	}

	/** B：轻点轮转 / 按住开轮盘。 */
	private static void tickModeKey(MinecraftClient client) {
		// 门控（对齐原版 KeyBinding：界面打开时不刷新按键状态）：玩家必须在世界中，且当前
		// 没有聊天框 / 背包等非轮盘界面。这里是裸 GLFW 轮询，绕过了原版门控，不挡的话打字
		// 输入 b、或在界面里松手都会被误判成 B 手势而误发 CYCLE/RECORD 包。
		// BellRadialScreen 是本键自己的轮盘，打开期间仍需跟踪松手来生效，故放行。
		if (client.player == null
				|| (client.currentScreen != null && !(client.currentScreen instanceof BellRadialScreen))) {
			// 界面/离世界期间取消本趟手势，避免关界面后按旧的按下时刻补发轻点包。
			holding = false;
			radialOpened = false;
			return;
		}
		boolean down = bellDown(client);
		long now = Util.getMeasuringTimeMs();
		if (down) {
			if (!holding) {
				holding = true;
				pressedAt = now;
			}
			if (!radialOpened && client.currentScreen == null && now - pressedAt >= HOLD_MS) {
				radialOpened = true;
				client.setScreen(new BellRadialScreen());
			}
			return;
		}
		if (!holding) {
			return;
		}
		holding = false;
		// 没开过轮盘 = 一次轻点：走老的轮转（潜行时仍然兼容「记录巅峰」）
		if (!radialOpened && now - pressedAt < HOLD_MS) {
			boolean shift = client.options.sneakKey.isPressed();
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
	public static boolean bellDown(MinecraftClient client) {
		if (client == null || modeKey == null) {
			return false;
		}
		int code = InputUtil.fromTranslationKey(modeKey.getBoundKeyTranslationKey()).getCode();
		if (code < 0) {
			return false;
		}
		return InputUtil.isKeyPressed(client.getWindow().getHandle(), code);
	}

	/** 轮盘直选：把念头改成 {@link he.bell.BellMode} 的第 ordinal 个。 */
	public static void sendMode(int ordinal) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(ModNetworking.BELL_ACTION_SET_MODE);
		buf.writeByte(ordinal);
		ClientPlayNetworking.send(ModNetworking.C2S_BELL, buf);
	}

	private static void send(byte action) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(action);
		ClientPlayNetworking.send(ModNetworking.C2S_BELL, buf);
	}
}
