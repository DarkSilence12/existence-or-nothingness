package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.network.PacketByteBuf;

/**
 * 鬼相 · 化相面板的客户端发包统一出口。
 *
 * <p>所有请求只负责表达意图，是否允许打开 / 化相 / 解除全部由服务端校验。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangPanelClient {

	private GuiXiangPanelClient() {
	}

	/** 请求打开鬼相·化相面板（存在异类未化相按 J / 服务端 onJ 路径）。 */
	public static void open() {
		try {
			ClientPlayNetworking.send(ModNetworking.C2S_GUIXIANG_OPEN, PacketByteBufs.create());
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼相面板打开请求发送失败",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	/** 点选名册中的某一只厉鬼。 */
	public static void select(String type) {
		if (type == null || type.isEmpty()) {
			return;
		}
		try {
			PacketByteBuf buf = PacketByteBufs.create();
			buf.writeString(type, 64);
			ClientPlayNetworking.send(ModNetworking.C2S_GUIXIANG_SELECT, buf);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼相面板选择请求发送失败：{}",
					ExistenceOrNothingness.MOD_ID, type, throwable);
		}
	}

	/** 解除化相（仅存在异类；服务端立即 end）。 */
	public static void end() {
		try {
			ClientPlayNetworking.send(ModNetworking.C2S_GUIXIANG_END, PacketByteBufs.create());
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼相面板解除请求发送失败",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	/** 面板的「对准 / 手持目标化相」入口（走原 tryBegin 门槛）。 */
	public static void target() {
		try {
			ClientPlayNetworking.send(ModNetworking.C2S_GUIXIANG_TARGET, PacketByteBufs.create());
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼相面板目标化相请求发送失败",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}
}