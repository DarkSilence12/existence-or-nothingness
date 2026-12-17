package he.skill.memory.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import he.skill.memory.GuimuMemoryAccess;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.PacketByteBuf;

/**
 * 统一记忆面板（潜行+J）的 C2S 动作发送器。
 *
 * <p>1.20.51 起聊天栏可点文本入口已删除，访问动作统一由
 * {@code he.client.GuimuMemoryScreen} 调用 {@link #sendAction(int, String)} 发送 C2S 自定义负载
 * {@link ModNetworking#C2S_GUIMU_MEMORY_ACCESS}，由服务端
 * {@link GuimuMemoryAccess#handleClientAction} 校验并执行。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class GuimuMemoryAccessClient {

	private GuimuMemoryAccessClient() {
	}

	/** 兼容旧入口调用；统一面板不需要注册任何客户端命令。 */
	public static void register() {
		// 1.20.51：/memaccess 客户端命令入口已随聊天按钮一并移除，交互只在潜行+J 统一面板内。
	}

	/** 发送 C2S 动作负载：byte action + 玩家名（最长 64）。 */
	public static void sendAction(int action, String target) {
		if (MinecraftClient.getInstance().player == null) {
			return;
		}
		try {
			PacketByteBuf buf = PacketByteBufs.create();
			buf.writeByte(action);
			buf.writeString(target == null ? "" : target, 64);
			ClientPlayNetworking.send(ModNetworking.C2S_GUIMU_MEMORY_ACCESS, buf);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 发送记忆访问动作失败 action={}",
					ExistenceOrNothingness.MOD_ID, action, throwable);
		}
	}
}