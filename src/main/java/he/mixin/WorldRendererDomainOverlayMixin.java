package he.mixin;

import he.client.WushiVisionRenderer;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把无视鬼的黑幕画在<b>世界渲染的最后一步</b>。
 *
 * <h2>为什么不直接用 {@code WorldRenderEvents.END}</h2>
 * 鬼域附属（guiyu）把它的「新鬼域」注入在 {@code WorldRenderer#render} 的
 * {@code RETURN} 上，而 Fabric 的 {@code END} 也在同一个返回点。
 * 两者先后取决于 mixin 应用顺序，实测鬼域附属的画面会盖在我们的黑幕之上，
 * 表现就是「张开鬼域以后还能看见东西」。
 *
 * <h2>本类的做法</h2>
 * 自己也在 {@code RETURN} 注入，但把 <b>priority 提到 1500</b>（鬼域附属是 1000）。
 * Mixin 按优先级从低到高应用，晚应用的注入点排在返回指令更靠前的位置，
 * 因此本回调一定在鬼域附属之后执行 —— 黑幕稳定压在新鬼域之上。
 *
 * <p>仍然在 {@code WorldRenderer.render} 内部画，所以本体的发光描边
 * （在世界渲染之后由 {@code GameRenderer} 叠加）依然盖在黑幕上，
 * 完全失明时能看见生物轮廓，鬼域透视效果不受影响。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = WorldRenderer.class, priority = 1500)
public abstract class WorldRendererDomainOverlayMixin {

	/**
	 * 1.20.64：神域雾兜底 —— 在真正画地形层之前（{@code renderLayer} 的 HEAD，一定在全部
	 * {@code WorldRenderEvents.AFTER_SETUP} 监听器之后）把本帧的雾决定再写一次。
	 *
	 * <p>原因：本体 smfs 的 {@code EffectRenderHandler} 也挂在 {@code AFTER_SETUP}，本地玩家身上有
	 * {@code BLACK_GHOST_DOMAIN(_TARGET)} 时无条件设 0.5→16/48 格的 (0.05,0.05,0.05) 黑雾；两个监听器谁后跑
	 * 取决于 mod 注册顺序，真实整合包实测它盖过了本模组 → 一跨出神域边界整屏纯黑（与距离无关）。</p>
	 */
	@Inject(method = "renderLayer", at = @At("HEAD"))
	private void eon$reassertDomainFog(RenderLayer layer, MatrixStack matrices, double x, double y, double z,
									   Matrix4f matrix, CallbackInfo ci) {
		he.client.domain.DomainRender.reassertFogOverride();
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void eon$drawDomainOverlay(CallbackInfo ci) {
		WushiVisionRenderer.renderOverlay();
		// 1.20.62：神域自绘也从这里出（LAST 只做快照）——本 mixin priority 1500 晚于 guiyu 的 1000，
		// 所以 guiyu 的「新鬼域」先画、我们的黑金穹顶后画，盖住它的米黄膜（q116 实测 guiyu 在场时整屏米黄）。
		he.client.domain.DomainRender.drawDeferred();
	}
}
