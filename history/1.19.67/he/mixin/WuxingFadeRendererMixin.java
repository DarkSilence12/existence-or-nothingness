package he.mixin;

import he.client.WuxingClientState;
import he.client.WuxingFadeRender;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 无形鬼副作用「身形逐渐消失」的<b>视觉部分</b>（仅客户端）。
 *
 * <h2>为什么不能用 shader 颜色</h2>
 * 1.20.1 的实体模型走立即模式，{@code RenderSystem.setShaderColor} 只写了全局
 * {@code shaderColor}，而实体 shader 的 {@code ColorModulator} uniform 只在画区块
 * {@code VertexBuffer} 时才会被赋值 —— 对实体模型完全不起作用。
 *
 * <h2>实际做法</h2>
 * <ol>
 *   <li>{@code getRenderLayer}：消失度 &gt; 0 时把该玩家的渲染层换成半透明层
 *       （不透光层没有混色，alpha 改了也看不出来）；</li>
 *   <li>{@code render} 的 HEAD / RETURN：把本次渲染的 alpha 交给
 *       {@link WuxingFadeRender}，RETURN 一定复位，跳过渲染的实体也不会漏给别人；</li>
 *   <li>{@code render} 里紧接着的 {@code VertexConsumerProvider#getBuffer}：
 *       用 {@link WuxingFadeRender.FadingConsumer} 包一层，
 *       把模型写进顶点色的 alpha 按比例压下去。</li>
 * </ol>
 *
 * <p>只处理「消失度 &gt; 0 的玩家」，其他实体一律原样返回。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(LivingEntityRenderer.class)
public abstract class WuxingFadeRendererMixin {

	@Inject(method = "render", at = @At("HEAD"))
	private void eon$beginRender(LivingEntity entity, float yaw, float tickDelta,
								 MatrixStack matrices, VertexConsumerProvider vertexConsumers,
								 int light, CallbackInfo ci) {
		WuxingFadeRender.setPending(eon$alpha(entity));
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void eon$endRender(LivingEntity entity, float yaw, float tickDelta,
							   MatrixStack matrices, VertexConsumerProvider vertexConsumers,
							   int light, CallbackInfo ci) {
		WuxingFadeRender.setPending(1.0f);
	}

	@Inject(method = "getRenderLayer", at = @At("RETURN"), cancellable = true)
	private void eon$fadeLayer(LivingEntity entity, boolean showBody, boolean translucent,
							   boolean showOutline, CallbackInfoReturnable<RenderLayer> cir) {
		if (eon$alpha(entity) >= 0.999f || cir.getReturnValue() == null) {
			return;
		}
		Identifier texture = eon$texture(entity);
		if (texture != null) {
			cir.setReturnValue(RenderLayer.getEntityTranslucent(texture));
		}
	}

	/**
	 * 把这次 render 里请求的顶点缓冲包一层，让顶点 alpha 跟消失度走。
	 *
	 * <p>只改 {@code LivingEntityRenderer#render} 里那一处 {@code getBuffer} 调用：
	 * 正好是玩家本体模型（护甲 / 手持物由各自的 feature 渲染器自己取 buffer，
	 * 不经过这里，所以它们不会跟着变淡）。
	 */
	@Redirect(method = "render", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/render/VertexConsumerProvider;getBuffer(Lnet/minecraft/client/render/RenderLayer;)Lnet/minecraft/client/render/VertexConsumer;"))
	private VertexConsumer eon$fadeBuffer(VertexConsumerProvider provider, RenderLayer layer) {
		float alpha = WuxingFadeRender.consume();
		return WuxingFadeRender.wrap(provider.getBuffer(layer), alpha);
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	@Unique
	private Identifier eon$texture(LivingEntity entity) {
		return ((LivingEntityRenderer) (Object) this).getTexture(entity);
	}

	/** 只对「身形有消失」的玩家返回非 1 的 alpha。 */
	@Unique
	private static float eon$alpha(LivingEntity entity) {
		if (!(entity instanceof PlayerEntity)) {
			return 1.0f;
		}
		return WuxingClientState.alpha(entity);
	}
}
