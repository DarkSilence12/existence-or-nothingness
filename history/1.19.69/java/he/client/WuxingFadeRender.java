package he.client;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;

/**
 * 「身形消失」的渲染交接状态（仅客户端）。
 *
 * <p>1.20.1 的实体模型是立即模式画的，{@code RenderSystem.setShaderColor}
 * 并不会改到实体 shader 的 {@code ColorModulator}（实测：那个 uniform 只在
 * 画区块 {@code VertexBuffer} 时被赋值）。所以不能靠 shader 颜色做透明度，
 * 必须把 alpha 乘到<b>顶点色</b>上。
 *
 * <p>流程：{@code LivingEntityRenderer#getRenderLayer} 里按实体算出 alpha 存到这里，
 * 紧接着同一次 render 调 {@code VertexConsumerProvider#getBuffer} 时取走，
 * 用 {@link FadingVertexConsumer} 包装一层，把顶点 alpha 按比例压下去。
 *
 * <p>只影响当前这一次 render，取走后立刻复位成 1，不会漏到别的实体。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class WuxingFadeRender {

	/** 本次 render 要用的 alpha；1 = 正常。 */
	private static float pendingAlpha = 1.0f;

	private WuxingFadeRender() {
	}

	/** 由 getRenderLayer 写入。 */
	public static void setPending(float alpha) {
		pendingAlpha = Math.max(0.0f, Math.min(1.0f, alpha));
	}

	/** 取走并复位（getBuffer 用）。 */
	public static float consume() {
		float alpha = pendingAlpha;
		pendingAlpha = 1.0f;
		return alpha;
	}

	/** 读当前值，不做复位（调试用）。 */
	public static float peek() {
		return pendingAlpha;
	}

	/** 断线时复位。 */
	public static void reset() {
		pendingAlpha = 1.0f;
	}

	/** 把顶点色 alpha 乘上比例的包装。 */
	public static final class FadingConsumer implements VertexConsumer {

		private final VertexConsumer delegate;
		private final float alpha;

		public FadingConsumer(VertexConsumer delegate, float alpha) {
			this.delegate = delegate;
			this.alpha = Math.max(0.0f, Math.min(1.0f, alpha));
		}

		@Override
		public VertexConsumer vertex(double x, double y, double z) {
			this.delegate.vertex(x, y, z);
			return this;
		}

		@Override
		public VertexConsumer color(int red, int green, int blue, int alpha) {
			this.delegate.color(red, green, blue, Math.round(alpha * this.alpha));
			return this;
		}

		@Override
		public VertexConsumer texture(float u, float v) {
			this.delegate.texture(u, v);
			return this;
		}

		@Override
		public VertexConsumer overlay(int u, int v) {
			this.delegate.overlay(u, v);
			return this;
		}

		@Override
		public VertexConsumer light(int u, int v) {
			this.delegate.light(u, v);
			return this;
		}

		@Override
		public VertexConsumer normal(float x, float y, float z) {
			this.delegate.normal(x, y, z);
			return this;
		}

		@Override
		public void next() {
			this.delegate.next();
		}

		@Override
		public void fixedColor(int red, int green, int blue, int alpha) {
			this.delegate.fixedColor(red, green, blue, Math.round(alpha * this.alpha));
		}

		@Override
		public void unfixColor() {
			this.delegate.unfixColor();
		}
	}

	/** 便捷包装：alpha 为 1 时原样返回。 */
	public static VertexConsumer wrap(VertexConsumer inner, float alpha) {
		if (inner == null || alpha >= 0.999f) {
			return inner;
		}
		return new FadingConsumer(inner, alpha);
	}

	/** 供 mixin 里取 provider（避免直接引用内部类时写错泛型）。 */
	public static VertexConsumer buffer(VertexConsumerProvider provider, RenderLayer layer, float alpha) {
		return wrap(provider.getBuffer(layer), alpha);
	}
}
