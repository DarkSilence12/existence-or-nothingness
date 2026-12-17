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

	/** 视图矩阵快照（相机旋转），复用避免每帧分配。 */
	private static final Matrix4f VIEW_SCRATCH = new Matrix4f();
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
	private static volatile float frameYaw;
	private static volatile float framePitch;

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
		frameYaw = camera.getYaw();
		framePitch = camera.getPitch();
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
			drawText(textRenderer, liveLabel,
					-w / 2.0F + 0.35F * scale, h / 2.0F - 0.62F * scale, 0.04F, 0xFF55FF55, textScale);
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
