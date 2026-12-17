package he.client;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.class_1921;
import net.minecraft.class_4588;
import net.minecraft.class_4597;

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
	public static final class FadingConsumer implements class_4588 {

		private final class_4588 delegate;
		private final float alpha;

		public FadingConsumer(class_4588 delegate, float alpha) {
			this.delegate = delegate;
			this.alpha = Math.max(0.0f, Math.min(1.0f, alpha));
		}

		@Override
		public class_4588 method_22912(double x, double y, double z) {
			this.delegate.method_22912(x, y, z);
			return this;
		}

		@Override
		public class_4588 method_1336(int red, int green, int blue, int alpha) {
			this.delegate.method_1336(red, green, blue, Math.round(alpha * this.alpha));
			return this;
		}

		@Override
		public class_4588 method_22913(float u, float v) {
			this.delegate.method_22913(u, v);
			return this;
		}

		@Override
		public class_4588 method_22917(int u, int v) {
			this.delegate.method_22917(u, v);
			return this;
		}

		@Override
		public class_4588 method_22921(int u, int v) {
			this.delegate.method_22921(u, v);
			return this;
		}

		@Override
		public class_4588 method_22914(float x, float y, float z) {
			this.delegate.method_22914(x, y, z);
			return this;
		}

		@Override
		public void method_1344() {
			this.delegate.method_1344();
		}

		@Override
		public void method_22901(int red, int green, int blue, int alpha) {
			this.delegate.method_22901(red, green, blue, Math.round(alpha * this.alpha));
		}

		@Override
		public void method_35666() {
			this.delegate.method_35666();
		}
	}

	/** 便捷包装：alpha 为 1 时原样返回。 */
	public static class_4588 wrap(class_4588 inner, float alpha) {
		if (inner == null || alpha >= 0.999f) {
			return inner;
		}
		return new FadingConsumer(inner, alpha);
	}

	/** 供 mixin 里取 provider（避免直接引用内部类时写错泛型）。 */
	public static class_4588 buffer(class_4597 provider, class_1921 layer, float alpha) {
		return wrap(provider.getBuffer(layer), alpha);
	}
}
