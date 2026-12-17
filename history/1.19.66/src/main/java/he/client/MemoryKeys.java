package he.client;

import he.network.ModNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

/**
 * 记忆面板入口/退出键（默认 F9）。
 *
 * <p>客户端不知道服务端有没有鬼母，所以按键只发「请求打开」；
 * 服务端校验后把玩家 → 时间段索引发回来，客户端再开面板。
 * 玩家已经在记忆里时，同一个请求会被服务端当成退出：直接结算回现实。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryKeys {

	private static KeyBinding panel;

	private MemoryKeys() {
	}

	public static void register() {
		panel = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.existence_or_nothingness.memory.panel",
				InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F9, "category.existence_or_nothingness"));
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			// 每一 tick 都读掉按键，没驾驭鬼母时也只让服务端回一句提示。
			while (panel.wasPressed()) {
				if (client.currentScreen == null) {
					ClientPlayNetworking.send(ModNetworking.C2S_MEMORY_OPEN, PacketByteBufs.create());
				}
			}
		});
	}
}
