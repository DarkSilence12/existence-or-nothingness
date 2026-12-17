package he.client;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;

/**
 * 开发自检专用的客户端退出入口（只在 {@code runClient} 自检时被
 * {@link he.diag.SelfTestWatchdog} 调用）。
 *
 * <p>单独放在 {@code he.client} 下，是为了不让通用代码（服务端环境也会加载）
 * 直接链接 {@link MinecraftClient} 类。这里只调 {@code scheduleStop()}：
 * 它把客户端主循环的 {@code running} 置 false，让客户端走正常停退出路径。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class SelfTestExit {

	private SelfTestExit() {
	}

	/**
	 * 请求客户端主循环退出。
	 *
	 * @return 客户端实例存在并已发出请求时为 true
	 */
	public static boolean requestStop() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client == null) {
			return false;
		}
		client.scheduleStop();
		return true;
	}
}