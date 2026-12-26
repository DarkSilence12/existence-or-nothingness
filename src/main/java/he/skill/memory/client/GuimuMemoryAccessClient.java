package he.skill.memory.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import he.skill.memory.GuimuMemoryAccess;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.PacketByteBuf;

/**
 * 统一记忆面板（潜行+J）的 C2S 动作发送器与聊天可点按钮的客户端本地命令。
 *
 * <p>1.20.51 起统一面板是主动入口；1.20.54 起为不误伤非存在异类的被申请方/被同意方，
 * 恢复聊天栏 [同意]/[拒绝]/[进入] 的客户端本地命令 {@code /memaccess allow|deny|visit <player>}。
 * 点击后发送 C2S 自定义负载 {@link ModNetworking#C2S_GUIMU_MEMORY_ACCESS}，由服务端
 * {@link GuimuMemoryAccess#handleClientAction} 二次校验并执行；不新增服务端命令根。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class GuimuMemoryAccessClient {

	private GuimuMemoryAccessClient() {
	}

	/** 注册聊天可点按钮对应的客户端本地命令。 */
	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
				dispatcher.register(ClientCommandManager.literal(GuimuMemoryAccess.CLIENT_CMD_ROOT)
						.then(ClientCommandManager.literal("allow")
								.then(ClientCommandManager.argument("player", StringArgumentType.word())
										.executes(context -> {
											sendAction(GuimuMemoryAccess.ACTION_ALLOW,
													StringArgumentType.getString(context, "player"));
											return 1;
										})))
						.then(ClientCommandManager.literal("deny")
								.then(ClientCommandManager.argument("player", StringArgumentType.word())
										.executes(context -> {
											sendAction(GuimuMemoryAccess.ACTION_DENY,
													StringArgumentType.getString(context, "player"));
											return 1;
										})))
						.then(ClientCommandManager.literal("visit")
								.then(ClientCommandManager.argument("player", StringArgumentType.word())
										.executes(context -> {
											sendAction(GuimuMemoryAccess.ACTION_VISIT,
													StringArgumentType.getString(context, "player"));
											return 1;
										})))
						.then(ClientCommandManager.literal("leave")
								.executes(context -> {
									sendAction(GuimuMemoryAccess.ACTION_LEAVE, "");
									return 1;
								}))));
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