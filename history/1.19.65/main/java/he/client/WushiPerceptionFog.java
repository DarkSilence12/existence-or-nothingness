package he.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.xie.smfs.registry.ModEffects;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

/**
 * 感受期间的「观测范围」覆盖。
 *
 * <p>本体黑域会把雾的终点压到 16 格（TARGET 版本），感受本来就是为了
 * 「看清鬼域内的一切」，16 格显然不够。这里在
 * {@link WorldRenderEvents#AFTER_SETUP} 里把雾推远，
 * 让 32 格鬼域范围内的东西都清晰可见（配合服务端给的夜视）。
 *
 * <h2>为什么在 CLIENT_STARTED 里注册</h2>
 * 本体的 {@code EffectRenderHandler} 每帧都会在 AFTER_SETUP 里重设黑域雾，
 * 谁后注册谁后执行。等所有客户端初始化完成再注册，才能稳定覆盖它的值。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiPerceptionFog {

	/** 观测范围：比 32 格鬼域再远一些，留出余量。 */
	private static final float FOG_START = 64.0F;
	private static final float FOG_END = 192.0F;

	private WushiPerceptionFog() {
	}

	public static void register() {
		ClientLifecycleEvents.CLIENT_STARTED.register(client ->
				WorldRenderEvents.AFTER_SETUP.register(WushiPerceptionFog::afterSetup));
	}

	private static void afterSetup(WorldRenderContext context) {
		ClientPlayerEntity player = MinecraftClient.getInstance().player;
		if (player == null || !WushiClientState.isPerceptionActive()) {
			return;
		}
		// 只在无视鬼的黑域里生效，别干扰本体其它鬼域
		if (!player.hasStatusEffect(ModEffects.BLACK_GHOST_DOMAIN)) {
			return;
		}
		RenderSystem.setShaderFogStart(FOG_START);
		RenderSystem.setShaderFogEnd(FOG_END);
	}
}
