package he.client;

import he.ExistenceOrNothingness;
import he.skill.SenseState;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.VertexSorter;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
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

	/** 全屏四边形临时投影用的单位矩阵（new Matrix4f() 即单位阵，复用避免激活时每帧分配，#20 P1-2）。 */
	private static final Matrix4f IDENTITY_PROJECTION = new Matrix4f();

	/** 渲染兜底日志限流：与 DomainRender.guarded 同口径，5 秒最多一条（#20 P1-3 路径 B）。 */
	private static long lastErrorAt;

	private WushiVisionRenderer() {
	}

	/**
	 * 由 {@link he.mixin.WorldRendererDomainOverlayMixin} 在世界渲染返回前调用。
	 */
	public static void renderOverlay() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null) {
			return;
		}
		// 记忆投影天幕板：复用本 RETURN 注入点绘制（Fabric LAST 在当前管线不进主帧缓冲），
		// 自身异常全部吞掉并限流，绝不影响灵视黑幕。
		try {
			he.watch.stream.client.ClientStreamManager.INSTANCE.renderPanelOnWorldReturn();
		} catch (Throwable t) {
			long now = System.currentTimeMillis();
			if (now - lastErrorAt > 5000L) {
				lastErrorAt = now;
				ExistenceOrNothingness.LOGGER.warn("[{}] 天幕板渲染异常，本帧跳过",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		// 感受期间撤掉黑屏，改由后处理着色器去色（10 秒）
		if (WushiClientState.isPerceptionActive()) {
			return;
		}

		// 被动副作用和「失明」技能共用同一条效果，这里只读最终等级
		int level = SenseState.visionLevel(client.player);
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
		// 本方法由 WorldRendererDomainOverlayMixin 在 WorldRenderer.render 的 RETURN 直调，
		// 没有 DomainRender.guarded 那层兜底；这里自包一层，异常只记 warn 不穿出渲染管线（#20 P1-3 路径 B）。
		try {
			drawQuad(alpha);
		} catch (Throwable t) {
			long now = System.currentTimeMillis();
			if (now - lastErrorAt > 5000L) {
				lastErrorAt = now;
				ExistenceOrNothingness.LOGGER.error("[{}] 失明黑幕渲染异常，本帧跳过",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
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
		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);

		RenderSystem.backupProjectionMatrix();
		IDENTITY_PROJECTION.identity();
		RenderSystem.setProjectionMatrix(IDENTITY_PROJECTION, VertexSorter.BY_DISTANCE);

		MatrixStack stack = RenderSystem.getModelViewStack();
		stack.push();
		stack.peek().getPositionMatrix().identity();
		RenderSystem.applyModelViewMatrix();

		try {
			Tessellator tessellator = Tessellator.getInstance();
			BufferBuilder buffer = tessellator.getBuffer();
			buffer.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
			buffer.vertex(-1.0, -1.0, 0.0).color(r, g, b, a).next();
			buffer.vertex(1.0, -1.0, 0.0).color(r, g, b, a).next();
			buffer.vertex(1.0, 1.0, 0.0).color(r, g, b, a).next();
			buffer.vertex(-1.0, 1.0, 0.0).color(r, g, b, a).next();
			tessellator.draw();
		} finally {
			// 异常路径也保证模型栈弹出、投影恢复、深度/裁剪/混合还原，避免污染后续描边与 HUD（#20 P1-3 路径 B）。
			// 正常路径下调用顺序与旧代码逐字一致。
			stack.pop();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.restoreProjectionMatrix();

			RenderSystem.enableDepthTest();
			RenderSystem.depthMask(true);
			RenderSystem.enableCull();
			RenderSystem.disableBlend();
		}
	}
}
