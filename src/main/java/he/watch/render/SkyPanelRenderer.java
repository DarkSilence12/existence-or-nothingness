package he.watch.render;

import com.mojang.blaze3d.systems.RenderSystem;
import he.watch.control.WatchMessages;
import he.watch.stream.WatchStreamConfig;
import he.watch.stream.client.Viewer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * 记忆投影天幕板渲染器（C 线 render 包）。
 *
 * <h2>布局（1.20.50 起为世界锚定 + 鼠标直接拖拽）</h2>
 * 进入观看时天幕板锚定在观看者前方 3.6 格、下移 1.30 格并面向观看者；整体缩放 0.30 →
 * 3.60×2.025 格（16:9），暗色边框 + 左上「直播中」；超过 2s 无新帧叠加半透明压暗并居中显示「信号中断」。
 * 观看过程中准星指向面板可右键拖动移动、Shift+右键拖动转向、左键复位（见 {@link PanelPlacement}）。
 *
 * <h2>渲染管线选择（重要）</h2>
 * 视频 / 边框 / 压暗用 {@link GameRenderer#getPositionColorTexProgram()} + Tessellator
 * 直接画 {@link VertexFormats#POSITION_COLOR_TEXTURE} 四边形。该 shader 只做
 * {@code texture × vertexColor}，<b>不含方向漫反射、不含雾、不依赖法线</b>，
 * 因此天幕板亮度恒定，不会因 billboard 转向而忽明忽暗（实体半透明 shader 会做
 * {@code minecraft_mix_light} 漫反射，故不采用）。文字用 {@link TextRenderer}，
 * 其 text shader 同样只乘 lightmap（传入满亮 {@code MAX_LIGHT_COORDINATE}），无漫反射。
 *
 * <h2>矩阵约定（与项目内 DomainRender 生产代码一致）</h2>
 * 1.20.1 相机旋转在 RenderSystem modelview 矩阵，相机平移由顶点写「相机相对坐标」吸收。
 * 这里把 {@code context.matrixStack()} 的视图矩阵快照进 RenderSystem modelview，
 * 顶点烘焙 {@code T(板中心-相机) · Ry(朝向) · Rx(下倾)} 模型矩阵，finally 中恢复。
 *
 * <p>本类只在 {@link Viewer} 登记的 {@code WorldRenderEvents.LAST} 回调里被调用，
 * 观看结束即注销，无常驻开销。
 *
 * @author 长河
 * @license MIT
 */
public final class SkyPanelRenderer {

	/** 项目内已验证的纯白纹理（he.client.DomainAnchorRenderer 同款），用于纯色四边形。 */
	private static final Identifier WHITE_TEXTURE =
			new Identifier("minecraft", "textures/misc/white.png");

	/** 天幕板模型矩阵（平移 + Y billboard + 下倾）。 */
	private static final Matrix4f MODEL_SCRATCH = new Matrix4f();
	/** 文字矩阵（模型矩阵 × 局部平移 × 像素缩放）。 */
	private static final Matrix4f TEXT_SCRATCH = new Matrix4f();
	/** 构造矩阵列用的临时向量（避免每帧分配）。 */
	private static final Vector4f COL_SCRATCH = new Vector4f();

	/** 文字缓冲（懒初始化，仅渲染线程使用）。 */
	private static VertexConsumerProvider.Immediate textConsumers;

	/** 当前帧视图矩阵与相机位置：由 Fabric LAST 回调捕获，供同帧 WorldRenderer RETURN 的绘制使用。 */
	private static final Matrix4f FRAME_VIEW = new Matrix4f();
	private static volatile boolean frameCaptured;
	private static volatile Vec3d frameCamPos;

	private SkyPanelRenderer() {
	}

	/**
	 * 由 {@link Viewer} 的 LAST 回调调用（渲染线程）：只做维度校验、解码帧上传与视图矩阵捕获。
	 *
	 * <p>不在 Fabric LAST 里直接绘制：联调实测（Sodium/Iris 环境）LAST 回调的 GL 绘制不进入主帧缓冲
	 * （连屏幕空间 NDC 标记也不可见）。真正绘制改在 {@link #renderFromWorldReturn} 里完成。
	 */
	public static void render(WorldRenderContext context, Viewer viewer) {
		if (viewer == null || !viewer.isActive()) {
			return;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.world == null || client.player == null) {
			return;
		}

		// 离开记忆维度会在内部触发 stop（注销本回调）；停止后立即返回，避免访问已释放纹理。
		viewer.checkDimension();
		if (!viewer.isActive()) {
			return;
		}
		viewer.pollAndUpload();

		Camera camera = context.camera();
		MatrixStack matrixStack = context.matrixStack();
		if (camera == null || matrixStack == null) {
			return;
		}
		FRAME_VIEW.set(matrixStack.peek().getPositionMatrix());
		frameCamPos = camera.getPos();
		frameCaptured = true;
	}

	/**
	 * 由 {@code WorldRendererDomainOverlayMixin} 在 {@code WorldRenderer.render} 的 RETURN 调用（渲染线程）。
	 *
	 * <p>与无视鬼黑幕同一注入点（已验证能进入主帧缓冲），仍然在世界渲染内部，投影矩阵就是本帧 3D 投影；
	 * 视图矩阵用同帧 LAST 回调捕获的 {@link #FRAME_VIEW}，顶点写相机相对坐标。
	 */
	public static void renderFromWorldReturn(MinecraftClient client, Viewer viewer) {
		if (client == null || viewer == null || !viewer.isActive() || !frameCaptured || frameCamPos == null) {
			return;
		}
		if (client.world == null || client.player == null) {
			return;
		}
		if (!viewer.hasFrame() && !viewer.isInterrupted()) {
			// 仍继续绘制：无帧时显示深色底等待首帧
		}
		PanelPlacement.ensureAnchored(client);
		buildPanelModel();

		MatrixStack modelView = RenderSystem.getModelViewStack();
		modelView.push();
		modelView.peek().getPositionMatrix().set(FRAME_VIEW);
		RenderSystem.applyModelViewMatrix();

		try {
			RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
			RenderSystem.enableBlend();
			RenderSystem.defaultBlendFunc();
			RenderSystem.disableCull();
			RenderSystem.enableDepthTest();
			RenderSystem.depthMask(false);

			float scale = (float) PanelPlacement.scale();
			float w = (float) WatchStreamConfig.PANEL_WIDTH_BLOCKS * scale;
			float h = (float) WatchStreamConfig.PANEL_HEIGHT_BLOCKS * scale;
			float border = (float) WatchStreamConfig.PANEL_BORDER_EXTRA * scale;
			float textScale = WatchStreamConfig.PANEL_TEXT_SCALE * scale;

			Tessellator tessellator = Tessellator.getInstance();
			BufferBuilder buffer = tessellator.getBuffer();

			// 1) 暗色边框（比屏幕每侧外扩 border，z=0）。
			drawQuad(tessellator, buffer, WHITE_TEXTURE,
					-w / 2.0F - border, -h / 2.0F - border,
					w / 2.0F + border, h / 2.0F + border, 0.0F,
					0.05F, 0.05F, 0.07F, 1.0F);

			// 1.20.56 冷青监视器外框：细线 + 四角 L 角标 + 闪烁 REC + 信号条，全部只画在 border 窄条内，不遮画面主体。
			drawMonitorFrame(tessellator, buffer, w, h, border, scale, viewer.isInterrupted());

			// 2) 屏幕画面：有帧用动态视频纹理，无帧用深色底。
			if (viewer.hasFrame() && viewer.textureId() != null) {
				drawQuad(tessellator, buffer, viewer.textureId(),
						-w / 2.0F, -h / 2.0F, w / 2.0F, h / 2.0F, 0.01F,
						1.0F, 1.0F, 1.0F, 1.0F);
			} else {
				drawQuad(tessellator, buffer, WHITE_TEXTURE,
						-w / 2.0F, -h / 2.0F, w / 2.0F, h / 2.0F, 0.01F,
						0.02F, 0.02F, 0.03F, 1.0F);
			}

			boolean interrupted = viewer.isInterrupted();
			// 3) 信号中断：半透明压暗（z=0.02，盖在画面上）。
			if (interrupted) {
				drawQuad(tessellator, buffer, WHITE_TEXTURE,
						-w / 2.0F, -h / 2.0F, w / 2.0F, h / 2.0F, 0.02F,
						0.0F, 0.0F, 0.0F, 0.45F);
			}

			// 4) 文字（z=0.04，最靠前）。
			TextRenderer textRenderer = client.textRenderer;
			String liveLabel = WatchMessages.tr(WatchMessages.PANEL_LIVE).getString();
			// 与冷青监视器外框同色系的高亮直播标签（位置与文本保持不变）。
			drawText(textRenderer, liveLabel,
					-w / 2.0F + 0.35F * scale, h / 2.0F - 0.62F * scale, 0.04F, 0xFFB8F4FA, textScale);
			if (interrupted) {
				String message = WatchMessages.tr(WatchMessages.PANEL_SIGNAL_LOST).getString();
				float textWidth = textRenderer.getWidth(message) * textScale;
				drawText(textRenderer, message, -textWidth / 2.0F, -0.24F * scale, 0.04F, 0xFFFFAA00,
						textScale);
			}
			flushText();
		} finally {
			// 恢复 GL / 矩阵状态，避免污染后续描边与 HUD。
			RenderSystem.depthMask(true);
			RenderSystem.enableCull();
			RenderSystem.defaultBlendFunc();
			RenderSystem.disableBlend();
			RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
			modelView.pop();
			RenderSystem.applyModelViewMatrix();
		}
	}

	/**
	 * 构造天幕板模型矩阵（相机相对坐标）：面板中心取 {@link PanelPlacement} 的世界锚点减去本帧相机位置，
	 * 朝向取 {@link PanelPlacement#normal()}（正面法线指向观看者），xAxis = worldUp × zAxis，
	 * yAxis = zAxis × xAxis，保证局部 +X 为屏幕右、+Y 为屏幕上，画面不会镜像。
	 */
	private static void buildPanelModel() {
		double cx = PanelPlacement.centerX() - frameCamPos.x;
		double cy = PanelPlacement.centerY() - frameCamPos.y;
		double cz = PanelPlacement.centerZ() - frameCamPos.z;

		Vec3d zAxis = PanelPlacement.normal();
		double zx = zAxis.x;
		double zy = zAxis.y;
		double zz = zAxis.z;

		// xAxis = normalize(worldUp × zAxis)，worldUp=(0,1,0) → (zz, 0, -zx)
		Vec3d xAxis = PanelPlacement.rightAxisOfNormal(zAxis);
		double xax = xAxis.x;
		double xaz = xAxis.z;
		// yAxis = zAxis × xAxis（xAxis 的 y 分量为 0）
		double yax = zy * xaz;
		double yay = zz * xax - zx * xaz;
		double yaz = -zy * xax;

		MODEL_SCRATCH.identity();
		MODEL_SCRATCH.setColumn(0, COL_SCRATCH.set(xax, 0.0, xaz, 0.0));
		MODEL_SCRATCH.setColumn(1, COL_SCRATCH.set(yax, yay, yaz, 0.0));
		MODEL_SCRATCH.setColumn(2, COL_SCRATCH.set(zx, zy, zz, 0.0));
		MODEL_SCRATCH.setColumn(3, COL_SCRATCH.set(cx, cy, cz, 1.0));
	}

	/**
	 * 冷青监视器外框（1.20.56）：细窄外沿线 + 四角 L 角标 + 左上 REC 红点闪烁 + 右上信号条 + 底部刻度。
	 *
	 * <p>所有装饰都限制在 {@code [-w/2-border, w/2+border] × [-h/2-border, h/2+border]} 的 border 窄条里
	 * （即屏幕画面区之外），不遮挡画面主体；z=0.005 仍处于边框层。
	 */
	private static void drawMonitorFrame(Tessellator tessellator, BufferBuilder buffer,
										 float w, float h, float border, float scale,
										 boolean interrupted) {
		float x1 = -w / 2.0F - border;
		float x2 = w / 2.0F + border;
		float y1 = -h / 2.0F - border;
		float y2 = h / 2.0F + border;
		float t = 0.04F * scale;     // 外沿线粗
		float len = 0.85F * scale;   // 角标长度
		float z = 0.005F;
		// 外沿冷青细线（四边）
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x1, y2 - t, x2, y2, z,
				0.22F, 0.62F, 0.70F, 0.85F);
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x1, y1, x2, y1 + t, z,
				0.16F, 0.45F, 0.52F, 0.75F);
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x1, y1, x1 + t, y2, z,
				0.22F, 0.62F, 0.70F, 0.85F);
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x2 - t, y1, x2, y2, z,
				0.22F, 0.62F, 0.70F, 0.85F);
		// 四角 L 角标（沿外沿加亮加长）
		float bt = t * 1.6F;
		float ca = interrupted ? 0.55F : 0.95F;
		float cr = interrupted ? 0.55F : 0.62F;
		float cg = interrupted ? 0.62F : 0.93F;
		// 左上
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x1, y2 - bt, x1 + len, y2, z, cr, cg, 0.97F, ca);
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x1, y2 - len, x1 + bt, y2, z, cr, cg, 0.97F, ca);
		// 右上
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x2 - len, y2 - bt, x2, y2, z, cr, cg, 0.97F, ca);
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x2 - bt, y2 - len, x2, y2, z, cr, cg, 0.97F, ca);
		// 左下
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x1, y1, x1 + len, y1 + bt, z, cr, cg, 0.97F, ca);
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x1, y1, x1 + bt, y1 + len, z, cr, cg, 0.97F, ca);
		// 右下
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x2 - len, y1, x2, y1 + bt, z, cr, cg, 0.97F, ca);
		drawQuad(tessellator, buffer, WHITE_TEXTURE, x2 - bt, y1, x2, y1 + len, z, cr, cg, 0.97F, ca);
		if (interrupted) {
			// 信号中断：外框只剩暗冷青，不强闪红点
			return;
		}
		// 左上 border 窄条内的 REC 红点（1.2s 周期亮 0.75s）
		double time = System.nanoTime() / 1_000_000_000.0;
		boolean recOn = (time % 1.2) < 0.75;
		float dot = 0.085F * scale;
		float dotX = x1 + 0.55F * scale;
		float dotY = h / 2.0F + border * 0.30F;
		if (recOn) {
			drawQuad(tessellator, buffer, WHITE_TEXTURE, dotX, dotY, dotX + dot, dotY + dot, z,
					1.0F, 0.28F, 0.32F, 1.0F);
		} else {
			drawQuad(tessellator, buffer, WHITE_TEXTURE, dotX, dotY, dotX + dot, dotY + dot, z,
					1.0F, 0.28F, 0.32F, 0.35F);
		}
		// 右上 border 窄条内的 3 格信号条（由低到高）
		float baseY = h / 2.0F + border * 0.72F;
		float barW = 0.045F * scale;
		for (int i = 0; i < 3; i++) {
			float bh = (0.055F + i * 0.030F) * scale;
			float bx0 = x2 - 0.72F * scale + i * 0.085F * scale;
			drawQuad(tessellator, buffer, WHITE_TEXTURE, bx0, baseY, bx0 + barW, baseY + bh, z,
					i == 2 ? 0.78F : 0.42F, i == 2 ? 0.96F : 0.82F, i == 2 ? 1.0F : 0.90F, 1.0F);
		}
		// 底部 border 窄条内的冷青刻度短线
		float tickY = y1 + border * 0.38F;
		float tickStep = 0.62F * scale;
		for (float tx = x1 + 0.55F * scale; tx < x2 - 0.55F * scale - 0.30F * scale; tx += tickStep) {
			drawQuad(tessellator, buffer, WHITE_TEXTURE, tx, tickY, tx + 0.30F * scale, tickY + t * 0.9F, z,
					0.28F, 0.70F, 0.78F, 0.65F);
		}
	}

	/** 用 PositionColorTex 程序画一个带 UV 的四边形（每次调用立即 draw）。 */
	private static void drawQuad(Tessellator tessellator, BufferBuilder buffer,
								 Identifier texture,
								 float x0, float y0, float x1, float y1, float z,
								 float r, float g, float b, float a) {
		RenderSystem.setShader(GameRenderer::getPositionColorTexProgram);
		RenderSystem.setShaderTexture(0, texture);
		buffer.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR_TEXTURE);
		emitVertex(buffer, x0, y0, z, 0.0F, 0.0F, r, g, b, a);
		emitVertex(buffer, x1, y0, z, 1.0F, 0.0F, r, g, b, a);
		emitVertex(buffer, x1, y1, z, 1.0F, 1.0F, r, g, b, a);
		emitVertex(buffer, x0, y1, z, 0.0F, 1.0F, r, g, b, a);
		tessellator.draw();
	}

	private static void emitVertex(BufferBuilder buffer, float x, float y, float z,
									float u, float v, float r, float g, float b, float a) {
		buffer.vertex(MODEL_SCRATCH, x, y, z)
				.color(r, g, b, a)
				.texture(u, v)
				.next();
	}

	/** 在天幕板局部坐标 (x,y,z) 处画一行缩放后的世界空间文字。 */
	private static void drawText(TextRenderer textRenderer, String text,
								 float x, float y, float z, int color, float textScale) {
		if (textConsumers == null) {
			textConsumers = VertexConsumerProvider.immediate(new BufferBuilder(256));
		}
		TEXT_SCRATCH.set(MODEL_SCRATCH);
		TEXT_SCRATCH.translate(x, y, z);
		TEXT_SCRATCH.scale(textScale);
		textRenderer.draw(text, 0.0F, 0.0F, color, true, TEXT_SCRATCH, textConsumers,
				TextRenderer.TextLayerType.NORMAL, 0,
				LightmapTextureManager.MAX_LIGHT_COORDINATE);
	}

	private static void flushText() {
		if (textConsumers != null) {
			textConsumers.draw();
		}
	}
}
