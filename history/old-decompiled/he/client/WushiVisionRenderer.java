package he.client;

import he.ExistenceOrNothingness;
import he.skill.SenseState;
import net.minecraft.class_287;
import net.minecraft.class_289;
import net.minecraft.class_290;
import net.minecraft.class_293;
import net.minecraft.class_310;
import net.minecraft.class_4587;
import net.minecraft.class_757;
import net.minecraft.class_8251;
import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Matrix4f;

/**
 * 失明 / 视力丧失的<b>世界层</b>叠加。
 *
 * <h2>为什么不在 HUD 画</h2>
 * HUD 是在世界渲染完全结束之后才画的，盖上去连「发光描边」一起糊掉。
 * 而本体的发光描边是在 {@code WorldRenderer.render()} 返回之后由
 * {@code GameRenderer} 调 {@code drawEntityOutlinesFramebuffer()} 叠上去的。
 * 所以必须在 {@code WorldRenderer.render()} 的<b>最后一行</b>画整屏色块 ——
 * <b>描边随后盖在我们的黑幕之上</b>，完全失明时依然能看见生物发光的轮廓，
 * 这正是鬼域透视要的效果。
 *
 * <h2>由谁调用</h2>
 * 入口是 {@link he.mixin.WorldRendererDomainOverlayMixin}，它在
 * {@code WorldRenderer#render} 的 {@code RETURN} 上以 priority 1500 注入，
 * 保证排在鬼域附属（guiyu，priority 1000）的「新鬼域」之后执行。
 * 不用 {@code WorldRenderEvents.END} 的原因见那个类。
 *
 * <h2>画法</h2>
 * 世界渲染结束时投影矩阵还是 3D 相机矩阵，这里临时换成单位矩阵，
 * 直接用 NDC 坐标 {@code (-1,-1) ~ (1,1)} 贴一张全屏四边形，
 * 画完把所有矩阵和 GL 状态还原，不污染后面的描边与 HUD。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiVisionRenderer {

	/** 调试探针：只在等级变化时打一行日志。 */
	private static int lastLevel = -1;

	private WushiVisionRenderer() {
	}

	/**
	 * 由 {@link he.mixin.WorldRendererDomainOverlayMixin} 在世界渲染返回前调用。
	 */
	public static void renderOverlay() {
		class_310 client = class_310.method_1551();
		if (client.field_1724 == null) {
			return;
		}
		// 感受期间撤掉黑屏，改由后处理着色器去色（10 秒）
		if (WushiClientState.isPerceptionActive()) {
			return;
		}

		// 被动副作用和「失明」技能共用同一条效果，这里只读最终等级
		int level = SenseState.visionLevel(client.field_1724);
		if (level != lastLevel) {
			lastLevel = level;
			ExistenceOrNothingness.LOGGER.info("[EON] 客户端「视力损失」等级 -> {}", level);
		}
		if (level <= 0) {
			return;
		}
		int alpha = alphaForLevel(level);
		if (alpha <= 0) {
			return;
		}
		drawQuad(alpha);
	}

	/**
	 * 按等级曲线算不透明度：一级只是轻微压暗，十级吃满。
	 * 全程只有<b>黑色</b>，没有「先变白再变黑」的中间态。
	 */
	private static int alphaForLevel(int level) {
		int lv = Math.max(1, Math.min(SenseState.MAX_LEVEL, level));
		double t = (double) lv / (double) SenseState.MAX_LEVEL;
		return (int) Math.round(255.0 * Math.pow(t, 1.25));
	}

	private static void drawQuad(int alpha) {
		final float r = 0.0f;
		final float g = 0.0f;
		final float b = 0.0f;
		float a = alpha / 255.0f;

		RenderSystem.disableDepthTest();
		RenderSystem.depthMask(false);
		RenderSystem.disableCull();
		RenderSystem.enableBlend();
		RenderSystem.defaultBlendFunc();
		RenderSystem.setShader(class_757::method_34540);
		RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);

		RenderSystem.backupProjectionMatrix();
		RenderSystem.setProjectionMatrix(new Matrix4f(), class_8251.field_43360);

		class_4587 stack = RenderSystem.getModelViewStack();
		stack.method_22903();
		stack.method_23760().method_23761().identity();
		RenderSystem.applyModelViewMatrix();

		class_289 tessellator = class_289.method_1348();
		class_287 buffer = tessellator.method_1349();
		buffer.method_1328(class_293.class_5596.field_27382, class_290.field_1576);
		buffer.method_22912(-1.0, -1.0, 0.0).method_22915(r, g, b, a).method_1344();
		buffer.method_22912(1.0, -1.0, 0.0).method_22915(r, g, b, a).method_1344();
		buffer.method_22912(1.0, 1.0, 0.0).method_22915(r, g, b, a).method_1344();
		buffer.method_22912(-1.0, 1.0, 0.0).method_22915(r, g, b, a).method_1344();
		tessellator.method_1350();

		stack.method_22909();
		RenderSystem.applyModelViewMatrix();
		RenderSystem.restoreProjectionMatrix();

		RenderSystem.enableDepthTest();
		RenderSystem.depthMask(true);
		RenderSystem.enableCull();
		RenderSystem.disableBlend();
	}
}
