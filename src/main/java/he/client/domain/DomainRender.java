package he.client.domain;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.VertexSorter;
import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.FogShape;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Util;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/**
 * 神域 · 自己的渲染。
 *
 * <h2>它是什么</h2>
 * 一座<b>虚空球壳</b>：从外面看是一颗近黑的球，赤道上有一条金色域界；
 * 站进里面，天空和远处被吞成近黑，脚下是一圈金色域环，金色尘埃往中心飘。
 *
 * <h2>为什么不用别人的域</h2>
 * 上一版神域是「借」guiyu 的摆放域来画的：靠反射往它的域列表里塞一座域，
 * 再改玩家的鬼域等级。副作用是玩家身上别的鬼的鬼域也被点着，画面全乱。
 * 这一版从几何到颜色全部自己算，<b>画完不改任何别人的状态</b>，
 * 也就不可能带出别的鬼的鬼域。
 *
 * <h2>画法</h2>
 * 在世界渲染的最后：
 * <ol>
 *   <li>备份投影 / 模型视图，投影用这一帧的世界投影，模型视图用这一帧的相机旋转
 *       （1.20.1 的相机旋转在模型视图上，平移由顶点用相机相对坐标吸收）；</li>
 *   <li>球壳分两遍画：先背面（远墙）再正面（近墙），半透明才能前后正确；</li>
 *   <li>金边用叠加混合再画一遍，只在地平线附近亮；</li>
 *   <li>地面金环一圈 128 段，带缓慢爬行的暗纹；</li>
 *   <li>最后换单位投影画屏幕空间：域内压暗 + 边缘渐晕；</li>
 *   <li>全部状态（矩阵 / 混合 / 深度 / 雾）原样还原，不污染后面的描边和 HUD。</li>
 * </ol>
 *
 * <p>域内的「吞没感」还有一层是雾：{@code AFTER_SETUP} 里把雾压到域半径，
 * 远处的山直接化进黑里，球壳只是把地平线补上。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainRender {

	// ------------------------------------------------------------------
	// 调色 / 形状
	// ------------------------------------------------------------------

	private static final float VOID_R = 0.012f;
	private static final float VOID_G = 0.012f;
	private static final float VOID_B = 0.020f;

	private static final float GOLD_R = 0.86f;
	private static final float GOLD_G = 0.69f;
	private static final float GOLD_B = 0.39f;

	/** 球壳纬度分段。 */
	private static final int SHELL_RINGS = 22;
	/** 球壳经度分段。 */
	private static final int SHELL_SEGS = 44;
	/** 地面域环分段。 */
	private static final int RING_SEGS = 128;
	/** 屏幕渐晕的格子数。 */
	private static final int TINT_GRID = 8;

	/** 触发开域音效的强度阈值。 */
	private static final float SOUND_ON = 0.55f;
	/** 触发收域音效的强度阈值。 */
	private static final float SOUND_OFF = 0.22f;

	/** 球壳顶点缓冲：每帧复用，避免 60 帧下每秒几 MB 的垃圾。 */
	private static final int POINTS = (SHELL_RINGS + 1) * (SHELL_SEGS + 1);
	private static final float[] SHELL_X = new float[POINTS];
	private static final float[] SHELL_Y = new float[POINTS];
	private static final float[] SHELL_Z = new float[POINTS];
	private static final float[] SHELL_NY = new float[POINTS];
	private static final float[] SHELL_FRES = new float[POINTS];
	private static final boolean[] SHELL_BACK = new boolean[SHELL_RINGS * SHELL_SEGS];

	private static float lastStrength;
	private static long lastErrorAt;
	private static long lastDebugAt;
	private static boolean loggedFirst;
	/** guiyu 快照复查间隔：10 tick ≈ 500ms，用单调墙钟计时，避免跨存档 world.getTime() 回退。 */
	private static final long SNAPSHOT_CHECK_INTERVAL_MS = 500L;
	/** 「guiyu 有没有这座玩家域的快照」上次复查的单调墙钟（Util.getMeasuringTimeMs）；-1 = 还没查过。 */
	private static long snapshotCheckAt = -1;
	private static boolean snapshotCheckResult;
	private static boolean lastOwned;
	/** 这一段里把快照颜色号扳回 shenyu 的次数（只给诊断行看）。 */
	private static int paletteFixes;

	// ------------------------------------------------------------------
	// #20 热路径复用缓冲：全部只在渲染线程使用，避免每帧 / 每段 new 对象。
	// 这些对象只在单次 last()/drawNdcRing()/drawScreenTint() 调用内顺序使用，不跨调用逃逸。
	// ------------------------------------------------------------------

	/** last() 快照上下文投影矩阵的复用缓冲（等价旧的 new Matrix4f(context.projectionMatrix())）。 */
	private static final Matrix4f PROJECTION_SCRATCH = new Matrix4f();
	/** last() 快照模型视图矩阵的复用缓冲（等价旧的 new Matrix4f(context.matrixStack()...)）。 */
	private static final Matrix4f VIEW_SCRATCH = new Matrix4f();
	/** 屏幕空间绘制临时换成的单位投影矩阵（new Matrix4f() 即单位阵，每次使用前 identity() 复位）。 */
	private static final Matrix4f IDENTITY_PROJECTION = new Matrix4f();
	/** last() 保存雾色的复用缓冲（等价旧的 getShaderFogColor().clone()，按值拷贝 4 个分量）。 */
	private static final float[] FOG_COLOR_SCRATCH = new float[4];
	/** drawNdcRing 投影复用向量：project() 每次 set 后 mul，替代每段 new Vector4f（最多 768 个/帧）。 */
	private static final Vector4f PROJECT_VEC = new Vector4f();
	/** drawNdcRing 两个端点的 NDC 复用数组（替代每帧 new float[3]×2）。 */
	private static final float[] NDC_P0 = new float[3];
	private static final float[] NDC_P1 = new float[3];
	/** pinnedOnly 复用列表（delegate=true 时每帧 clear 重填，结果只在本帧迭代，不逃逸）。 */
	private static final List<DomainClientState.Center> PINNED_SCRATCH = new ArrayList<>();

	private DomainRender() {
	}

	public static void register() {
		WorldRenderEvents.AFTER_SETUP.register(context -> guarded("afterSetup",
				() -> afterSetup(context)));
		WorldRenderEvents.LAST.register(context -> guarded("last", () -> last(context)));
		ClientTickEvents.END_CLIENT_TICK.register(client -> guarded("tick", () -> tick(client)));
	}

	/**
	 * 断线 / 退出世界 / 换存档时复位跨世界残留的静态渲染决策（P2-2、P3-2）。
	 *
	 * <p>缓存键虽已改成单调墙钟，但 {@link #snapshotCheckResult} / {@link #lastOwned} /
	 * {@link #lastStrength} / {@link #loggedFirst} 仍是静态字段，不复位会把上一档的委托
	 * 决策、声音边沿、首帧介入日志带进新档。由客户端复位链
	 * {@code ExistenceOrNothingnessClient.resetClientState()} 统一调用。
	 */
	public static void reset() {
		snapshotCheckAt = -1;
		snapshotCheckResult = false;
		lastOwned = false;
		lastStrength = 0.0f;
		loggedFirst = false;
	}

	/**
	 * 渲染层任何异常都不能把游戏带崩：记一条（5 秒内只记一次）然后这一帧不画。
	 *
	 * <p>世界渲染里抛异常会直接把客户端打到桌面，神域不值得这个代价。
	 */
	private static void guarded(String where, Runnable action) {
		try {
			action.run();
		} catch (Throwable t) {
			long now = System.currentTimeMillis();
			if (now - lastErrorAt > 5000L) {
				lastErrorAt = now;
				ExistenceOrNothingness.LOGGER.error("[{}] 神域渲染异常（{}），这一帧跳过",
						ExistenceOrNothingness.MOD_ID, where, t);
			}
		}
	}

	// ------------------------------------------------------------------
	// 每 tick：粒子 + 声音
	// ------------------------------------------------------------------

	private static void tick(MinecraftClient client) {
		DomainClientState.tick(client);
		ClientPlayerEntity player = client.player;
		ClientWorld world = client.world;
		if (player == null || world == null) {
			return;
		}
		// 随身域也要黑底金边：把 guiyu 发来的快照里属于神的那条换成 shenyu 颜色号
		syncPalette();
		float strength = DomainClientState.strength();
		if (strength >= SOUND_ON && lastStrength < SOUND_ON) {
			player.playSound(SoundEvents.BLOCK_BEACON_ACTIVATE, 0.65f, 0.34f);
		} else if (strength <= SOUND_OFF && lastStrength > SOUND_OFF) {
			player.playSound(SoundEvents.BLOCK_BEACON_DEACTIVATE, 0.55f, 0.45f);
		}
		lastStrength = strength;
		if (strength <= 0.05f) {
			return;
		}
		spawnDust(client, world, player, strength);
	}

	/**
	 * 把 guiyu 客户端缓存里「神的那座域」的颜色号扳回 {@code shenyu}。
	 *
	 * <p>guiyu 每 2 tick 用服务端包把<b>整张</b>快照缓存换掉一次，而服务端是
	 * 按「神身上挂的是黑域效果」算色的 —— 颜色号 6。谁先谁后取决于包什么时候
	 * 被客户端主线程取走：只补一次 / 每 2 tick 补一次都会和它错相，
	 * 那一帧画出来是黑域、下一帧又变回 shenyu，整座域就在「黑 / 金」之间闪。
	 *
	 * <p>所以每 tick 补一次，{@link #last} 里画 guiyu 之前再补一次 ——
	 * 后者比 guiyu 的 RETURN 注入更早，保证它读缓存时颜色号一定是 8。
	 */
	private static void syncPalette() {
		String godId = he.client.GodClientState.godId;
		if (godId == null || godId.isEmpty()) {
			return;
		}
		try {
			if (GuiyuDomainCompat.repaintGodDomain(java.util.UUID.fromString(godId))) {
				paletteFixes++;
			}
		} catch (Throwable ignored) {
			// UUID 还没同步好：下一步
		}
	}

	private static void spawnDust(MinecraftClient client, ClientWorld world,
								  ClientPlayerEntity player, float strength) {
		Vec3d eye = player.getEyePos();
		List<DomainClientState.Center> centers = DomainClientState.visible(world, eye);
		if (centers.isEmpty()) {
			return;
		}
		DomainClientState.Center center = centers.get(0);
		double radius = center.visualRadius();
		double distance = Math.sqrt(center.squaredDistanceTo(eye));
		if (distance > radius * 2.5 + 32.0) {
			return;
		}
		int count = MathHelper.clamp(Math.round(strength * 5.0f), 1, 6);
		for (int i = 0; i < count; i++) {
			// 在玩家附近撒尘埃：原版粒子超过 32 格就不画了，撒在球壳上根本看不见
			double theta = world.random.nextDouble() * Math.PI * 2.0;
			double phi = Math.acos(2.0 * world.random.nextDouble() - 1.0);
			double spread = 4.0 + world.random.nextDouble() * 16.0;
			double sinPhi = Math.sin(phi);
			double x = eye.x + sinPhi * Math.cos(theta) * spread;
			double y = eye.y + Math.cos(phi) * spread;
			double z = eye.z + sinPhi * Math.sin(theta) * spread;
			double dx = center.rx - x;
			double dy = center.ry - y;
			double dz = center.rz - z;
			double length = Math.max(0.001, Math.sqrt(dx * dx + dy * dy + dz * dz));
			double speed = 0.012 + world.random.nextDouble() * 0.010;
			DustParticleEffect dust = new DustParticleEffect(
					new Vector3f(GOLD_R, GOLD_G, GOLD_B), 0.7f + world.random.nextFloat() * 0.6f);
			world.addParticle(dust, x, y, z,
					dx / length * speed, dy / length * speed + 0.004, dz / length * speed);
		}
	}

	// ------------------------------------------------------------------
	// 雾：域内把远处吞掉
	// ------------------------------------------------------------------

	private static void afterSetup(WorldRenderContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		ClientWorld world = client.world;
		if (world == null) {
			return;
		}
		float strength = DomainClientState.strength();
		if (strength <= 0.05f) {
			return;
		}
		Camera camera = context.camera();
		Vec3d pos = camera.getPos();
		DomainClientState.Center center = DomainClientState.containing(world, pos);
		if (center == null) {
			return;
		}
		// 随身域交给 guiyu 画的时候，连雾也交给它：两层雾叠一起会把画面压成纯黑。
		// 但「失去边界」的吞没雾是我们独有的，全维度时照旧由我们压。
		if (!center.pinned && !DomainClientState.fullDimension() && guiyuOwnsFollow(world)) {
			return;
		}
		float radius = (float) center.visualRadius();
		float near = radius * 0.48f;
		float far = radius * 0.96f;
		if (DomainClientState.fullDimension() && !center.pinned) {
			near = 12.0f;
			far = 96.0f;
		}
		RenderSystem.setShaderFogColor(VOID_R * 2.0f, VOID_G * 2.0f, VOID_B * 2.4f, 1.0f);
		RenderSystem.setShaderFogStart(near);
		RenderSystem.setShaderFogEnd(Math.max(near + 1.0f, far));
		RenderSystem.setShaderFogShape(FogShape.SPHERE);
	}

	// ------------------------------------------------------------------
	// 世界层
	// ------------------------------------------------------------------

	private static void last(WorldRenderContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		ClientWorld world = client.world;
		ClientPlayerEntity player = client.player;
		if (world == null || player == null) {
			return;
		}
		float strength = DomainClientState.strength();
		if (strength <= 0.01f) {
			return;
		}
		Camera camera = context.camera();
		Vec3d cam = camera.getPos();
		// guiyu 画域壳在 WorldRenderer#render 的 RETURN（mixin 优先级 1000），
		// 而我们这个 LAST 比它早 —— 在这里补一次颜色号，正好赶在它读缓存之前。
		syncPalette();
		List<DomainClientState.Center> centers = DomainClientState.visible(world, cam);
		if (centers.isEmpty()) {
			return;
		}
		// 装了 guiyu、开了新鬼域、而且它确实收到了这座玩家域的快照：球壳让给它画。
		// 快照都没有的话它连渲染循环都进不去，这时候还让位就是「开域什么都没有」。
		// 金环（地面环 + 域界环）永远是我们画的 —— 这就是「我们辅助一些」。
		boolean delegate = guiyuOwnsFollow(world);
		boolean fullDimension = DomainClientState.fullDimension();
		List<DomainClientState.Center> shells = delegate ? pinnedOnly(centers) : centers;
		if (!loggedFirst) {
			loggedFirst = true;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 神域渲染已介入：{} 座中心，强度 {}，全维度 {}，球壳交给鬼域附属 {}",
					ExistenceOrNothingness.MOD_ID, centers.size(),
					String.format(java.util.Locale.ROOT, "%.2f", strength),
					fullDimension, delegate ? "是" : "否");
		}

		// 记下这一帧的雾：画自己的东西时要把雾推开，否则球壳自己会被雾吃掉。
		// 复用静态缓冲按值拷贝（等价旧的 getShaderFogColor().clone()，但不再每帧 new float[4]）。
		float fogStart = RenderSystem.getShaderFogStart();
		float fogEnd = RenderSystem.getShaderFogEnd();
		System.arraycopy(RenderSystem.getShaderFogColor(), 0, FOG_COLOR_SCRATCH, 0, 4);
		RenderSystem.setShaderFogStart(1.0E6f);
		RenderSystem.setShaderFogEnd(1.0E6f + 1.0f);
		// 初值仅为满足 definite assignment；正常路径会在 try 内重新赋值。
		boolean inside = false;
		try {
			// 复用静态 Matrix4f 做快照拷贝（等价旧的 new Matrix4f(...)，不再每帧分配）。
			PROJECTION_SCRATCH.set(context.projectionMatrix());
			RenderSystem.backupProjectionMatrix();
			RenderSystem.setProjectionMatrix(PROJECTION_SCRATCH, VertexSorter.BY_DISTANCE);
			// 1.20.1 里「相机旋转」在模型视图矩阵上，「相机平移」由顶点直接用相机相对坐标吸收。
			// 我们照抄这一帧的世界视图矩阵，顶点写相机相对坐标，就能和地形严丝合缝地对上。
			VIEW_SCRATCH.set(context.matrixStack().peek().getPositionMatrix());
			MatrixStack view = RenderSystem.getModelViewStack();
			view.push();
			view.peek().getPositionMatrix().set(VIEW_SCRATCH);
			RenderSystem.applyModelViewMatrix();
			try {
				RenderSystem.setShader(GameRenderer::getPositionColorProgram);
				RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
				RenderSystem.enableBlend();
				RenderSystem.defaultBlendFunc();
				RenderSystem.disableCull();
				RenderSystem.enableDepthTest();
				RenderSystem.depthMask(false);

				long time = world.getTime();

				for (DomainClientState.Center center : shells) {
					if (fullDimension && !center.pinned) {
						// 全维度：随身域已经「没有边界」，不画球壳，只留吞没雾和压黑
						continue;
					}
					drawShell(center, cam, strength, time);
				}
				// 金环永远由我们画：既不会和 guiyu 的球壳打架，又是「域展开了」最直观的证据
				for (DomainClientState.Center center : centers) {
					drawGroundRing(center, cam, strength, time);
				}
			} finally {
				// 异常路径也要把 3D 段的混合/深度/裁剪、模型栈与投影恢复，避免污染后续帧（#20 P1-3）。
				// 正常路径下调用顺序与旧代码逐字一致。
				RenderSystem.depthMask(true);
				RenderSystem.disableBlend();
				RenderSystem.enableCull();
				view.pop();
				RenderSystem.applyModelViewMatrix();
				RenderSystem.restoreProjectionMatrix();
			}

			// 屏幕空间：域内压黑 + 边缘渐晕 + 保底的金色域环
			// 交给 guiyu 时不叠压黑（它自己有雾），但全维度的吞没压黑是我们独有的，照画
			inside = delegate ? false : insideAny(centers, cam);
			drawScreenTint(world, inside, strength);
			drawNdcRing(centers, cam, VIEW_SCRATCH, PROJECTION_SCRATCH, strength);
		} finally {
			// 无论绘制是否抛异常，都把雾恢复到本帧进入时的值（#20 P1-3 路径 A）。
			RenderSystem.setShaderFogStart(fogStart);
			RenderSystem.setShaderFogEnd(fogEnd);
			RenderSystem.setShaderFogColor(FOG_COLOR_SCRATCH[0], FOG_COLOR_SCRATCH[1],
					FOG_COLOR_SCRATCH[2], FOG_COLOR_SCRATCH[3]);
		}

		debugLog(world, cam, centers, strength, inside);
	}

	// ------------------------------------------------------------------
	// 保底层：把地面域环自己投影到屏幕空间再画一遍
	// ------------------------------------------------------------------

	/**
	 * 神域的「金界」不依赖 3D 管线也能看见：把域环的每个点自己乘 MVP 得到 NDC，
	 * 用屏幕空间画一条金色亮带。
	 *
	 * <p>这样做是为了兜底：万一另一条 3D 球壳在某些光影 / 模组组合下被吞掉，
	 * 玩家至少能看到脚下这一圈金环 —— 它一定在、一定亮、一定跟着域走。
	 */
	private static void drawNdcRing(List<DomainClientState.Center> centers, Vec3d cam,
									Matrix4f view, Matrix4f projection, float strength) {
		float visible = DomainClientState.Center.visibility();
		RenderSystem.backupProjectionMatrix();
		IDENTITY_PROJECTION.identity();
		RenderSystem.setProjectionMatrix(IDENTITY_PROJECTION, VertexSorter.BY_DISTANCE);
		MatrixStack stack = RenderSystem.getModelViewStack();
		stack.push();
		stack.peek().getPositionMatrix().identity();
		RenderSystem.applyModelViewMatrix();

		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
		RenderSystem.disableDepthTest();
		RenderSystem.depthMask(false);
		RenderSystem.enableBlend();
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE);

		try {
			Tessellator tessellator = Tessellator.getInstance();
			BufferBuilder buffer = tessellator.getBuffer();
			buffer.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);

			// 端点数组复用静态缓冲（#20 P1-2）；project 内部的 Vector4f 也复用 PROJECT_VEC。
			float[] p0 = NDC_P0;
			float[] p1 = NDC_P1;
			for (DomainClientState.Center center : centers) {
				double radius = center.visualRadius();
				if (radius < 1.0) {
					continue;
				}
				double cx = center.rx - cam.x;
				double cy = center.ry - cam.y + 0.06;
				double cz = center.rz - cam.z;
				int steps = 128;
				for (int i = 0; i < steps; i++) {
					double a0 = 2.0 * Math.PI * i / steps;
					double a1 = 2.0 * Math.PI * (i + 1) / steps;
					if (!project(p0, cx + Math.cos(a0) * radius, cy, cz + Math.sin(a0) * radius,
							view, projection)
							|| !project(p1, cx + Math.cos(a1) * radius, cy, cz + Math.sin(a1) * radius,
							view, projection)
							|| !onScreen(p0) || !onScreen(p1)) {
						continue;
					}
					// 细亮线 + 外面一圈宽而淡的光
					ribbon(buffer, p0, p1, 0.0035f, 0.62f * strength * visible);
					ribbon(buffer, p0, p1, 0.012f, 0.22f * strength * visible);
				}
			}
			tessellator.draw();
		} finally {
			// 异常路径同样恢复深度/混合/模型栈/投影（#20 P1-3 路径 A）；正常路径顺序与旧代码一致。
			RenderSystem.enableDepthTest();
			RenderSystem.depthMask(true);
			RenderSystem.defaultBlendFunc();
			RenderSystem.disableBlend();

			stack.pop();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.restoreProjectionMatrix();
		}
	}

	/**
	 * 世界（相机相对）坐标 → NDC；在相机后面返回 false。
	 *
	 * <p>复用静态 {@link #PROJECT_VEC}：本方法在 NDC 金环里每段调用 2 次（最多 768 次/帧），
	 * 旧实现每次 new Vector4f 是热路径分配（#20 P1-1）。调用顺序固定、结果只写 {@code out}，
	 * 复用同一向量与逐次 new 语义完全等价。
	 */
	private static boolean project(float[] out, double x, double y, double z,
								   Matrix4f view, Matrix4f projection) {
		Vector4f v = PROJECT_VEC;
		v.set((float) x, (float) y, (float) z, 1.0f);
		v.mul(view);
		v.mul(projection);
		if (v.w <= 0.05f) {
			return false;
		}
		out[0] = v.x / v.w;
		out[1] = v.y / v.w;
		out[2] = v.z / v.w;
		return true;
	}

	/**
	 * 投影点是不是还在「屏幕附近」。
	 *
	 * <p>站在域中心时，域环上贴着相机平面（w 很小但为正）的点会被透视放大到
	 * 几十上百个 NDC 单位，拿它当端点画出来的带子就是铺满屏幕的巨型三角形 ——
	 * 所以超出屏幕太多（|x|、|y| &gt; 3）的线段整段丢掉。
	 */
	private static boolean onScreen(float[] p) {
		return Math.abs(p[0]) <= 3.0f && Math.abs(p[1]) <= 3.0f;
	}

	/** 在 NDC 里把一条线段画成有厚度的带子。 */
	private static void ribbon(BufferBuilder buffer, float[] a, float[] b, float halfWidth,
							   float alpha) {
		float dx = b[0] - a[0];
		float dy = b[1] - a[1];
		float length = (float) Math.sqrt(dx * dx + dy * dy);
		float nx;
		float ny;
		if (length < 1.0E-6f) {
			nx = 0.0f;
			ny = halfWidth;
		} else {
			nx = -dy / length * halfWidth;
			ny = dx / length * halfWidth;
		}
		int r = clamp255(GOLD_R);
		int g = clamp255(GOLD_G);
		int bCol = clamp255(GOLD_B);
		int color = clamp255(alpha);
		vertexNdc(buffer, a[0] + nx, a[1] + ny, r, g, bCol, color);
		vertexNdc(buffer, a[0] - nx, a[1] - ny, r, g, bCol, color);
		vertexNdc(buffer, b[0] - nx, b[1] - ny, r, g, bCol, color);
		vertexNdc(buffer, a[0] + nx, a[1] + ny, r, g, bCol, color);
		vertexNdc(buffer, b[0] - nx, b[1] - ny, r, g, bCol, color);
		vertexNdc(buffer, b[0] + nx, b[1] + ny, r, g, bCol, color);
	}

	private static void vertexNdc(BufferBuilder buffer, float x, float y,
								  int r, int g, int b, int a) {
		buffer.vertex(x, y, 0.0).color(r, g, b, a).next();
	}

	// ------------------------------------------------------------------
	// 诊断
	// ------------------------------------------------------------------

	private static void debugLog(ClientWorld world, Vec3d cam,
								 List<DomainClientState.Center> centers,
								 float strength, boolean inside) {
		// 诊断行只给神自己的客户端：域是发给所有人的，但别的玩家没必要
		// 每 5 秒往自己日志里写一行神域坐标。
		if (!he.client.GodClientState.isGod()) {
			return;
		}
		long now = System.currentTimeMillis();
		if (now - lastDebugAt < 5000L) {
			return;
		}
		lastDebugAt = now;
		DomainClientState.Center first = centers.get(0);
		double distance = Math.sqrt(first.squaredDistanceTo(cam));
		ExistenceOrNothingness.LOGGER.info(
				"[{}] [神域] cam=({},{},{}) 最近域 d={} r={} 强度={} 内={} 全维度={} 座数={} 调色板纠正={}",
				ExistenceOrNothingness.MOD_ID,
				String.format(java.util.Locale.ROOT, "%.1f", cam.x),
				String.format(java.util.Locale.ROOT, "%.1f", cam.y),
				String.format(java.util.Locale.ROOT, "%.1f", cam.z),
				String.format(java.util.Locale.ROOT, "%.1f", distance),
				String.format(java.util.Locale.ROOT, "%.1f", first.visualRadius()),
				String.format(java.util.Locale.ROOT, "%.2f", strength),
				inside, DomainClientState.fullDimension(), centers.size(), paletteFixes);
		paletteFixes = 0;
	}

	// ------------------------------------------------------------------
	// 球壳
	// ------------------------------------------------------------------

	private static void drawShell(DomainClientState.Center center, Vec3d cam,
								 float strength, long time) {
		double radius = center.visualRadius();
		if (radius < 1.0) {
			return;
		}
		double cx = center.rx - cam.x;
		double cy = center.ry - cam.y;
		double cz = center.rz - cam.z;

		int rows = SHELL_RINGS + 1;
		int cols = SHELL_SEGS + 1;
		float[] px = SHELL_X;
		float[] py = SHELL_Y;
		float[] pz = SHELL_Z;
		float[] nY = SHELL_NY;
		float[] fres = SHELL_FRES;

		for (int i = 0; i < rows; i++) {
			double lat = Math.PI * i / SHELL_RINGS;
			double sinLat = Math.sin(lat);
			double cosLat = Math.cos(lat);
			for (int j = 0; j < cols; j++) {
				double lon = 2.0 * Math.PI * j / SHELL_SEGS;
				double nx = sinLat * Math.cos(lon);
				double ny = cosLat;
				double nz = sinLat * Math.sin(lon);
				int index = i * cols + j;
				px[index] = (float) (cx + nx * radius);
				py[index] = (float) (cy + ny * radius);
				pz[index] = (float) (cz + nz * radius);
				nY[index] = (float) ny;
				double length = Math.sqrt(px[index] * px[index] + py[index] * py[index]
						+ pz[index] * pz[index]);
				double viewDot = length < 1.0E-4 ? 0.0
						: Math.abs((nx * px[index] + ny * py[index] + nz * pz[index]) / length);
				fres[index] = (float) (1.0 - viewDot);
			}
		}

		boolean[] backFacing = SHELL_BACK;
		for (int i = 0; i < SHELL_RINGS; i++) {
			for (int j = 0; j < SHELL_SEGS; j++) {
				int a = i * cols + j;
				int b = (i + 1) * cols + j;
				int c = (i + 1) * cols + j + 1;
				int d = i * cols + j + 1;
				// 相机相对坐标下的四角中心
				double mx = (px[a] + px[b] + px[c] + px[d]) * 0.25;
				double my = (py[a] + py[b] + py[c] + py[d]) * 0.25;
				double mz = (pz[a] + pz[b] + pz[c] + pz[d]) * 0.25;
				// 球面法线方向 = 四角中心 - 球心（未归一化也能判号）
				double vx = mx - cx;
				double vy = my - cy;
				double vz = mz - cz;
				// 法线朝外且顺着「相机 → 面」的方向 = 背面（远墙）
				backFacing[i * SHELL_SEGS + j] = (vx * mx + vy * my + vz * mz) > 0.0;
			}
		}

		Tessellator tessellator = Tessellator.getInstance();
		BufferBuilder buffer = tessellator.getBuffer();

		// 本体：先背面（远墙）再正面（近墙）
		buffer.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		emitShell(buffer, px, py, pz, nY, fres, backFacing, strength, false);
		tessellator.draw();

		// 金边：叠加，只在地平线附近亮
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE);
		buffer.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		emitShell(buffer, px, py, pz, nY, fres, backFacing, strength, true);
		tessellator.draw();
		RenderSystem.defaultBlendFunc();
	}

	private static void emitShell(BufferBuilder buffer, float[] px, float[] py, float[] pz,
								  float[] nY, float[] fres, boolean[] backFacing,
								  float strength, boolean rim) {
		int cols = SHELL_SEGS + 1;
		for (int pass = 0; pass < 2; pass++) {
			boolean wantBack = pass == 0;
			for (int i = 0; i < SHELL_RINGS; i++) {
				for (int j = 0; j < SHELL_SEGS; j++) {
					if (backFacing[i * SHELL_SEGS + j] != wantBack) {
						continue;
					}
					int a = i * cols + j;
					int b = (i + 1) * cols + j;
					int c = (i + 1) * cols + j + 1;
					int d = i * cols + j + 1;
					// 两个三角
					vertex(buffer, a, px, py, pz, nY, fres, strength, rim);
					vertex(buffer, b, px, py, pz, nY, fres, strength, rim);
					vertex(buffer, c, px, py, pz, nY, fres, strength, rim);
					vertex(buffer, a, px, py, pz, nY, fres, strength, rim);
					vertex(buffer, c, px, py, pz, nY, fres, strength, rim);
					vertex(buffer, d, px, py, pz, nY, fres, strength, rim);
				}
			}
		}
	}

	/** 一个顶点：地平线附近亮金，天顶 / 天底偏虚空黑。 */
	private static void vertex(BufferBuilder buffer, int index, float[] px, float[] py, float[] pz,
							   float[] nY, float[] fres, float strength, boolean rim) {
		float ny = nY[index];
		float band = (float) Math.exp(-(ny * ny) * 10.0f);
		float core = (float) Math.exp(-(ny * ny) * 90.0f);
		float visible = DomainClientState.Center.visibility();
		float r;
		float g;
		float b;
		float alpha;
		if (rim) {
			float glow = 0.10f + 0.55f * band + 0.95f * core;
			glow *= 0.55f + 0.45f * fres[index];
			r = GOLD_R;
			g = GOLD_G;
			b = GOLD_B;
			alpha = strength * visible * glow;
		} else {
			float warm = 0.18f * band + 0.20f * core;
			r = VOID_R + GOLD_R * warm;
			g = VOID_G + GOLD_G * warm;
			b = VOID_B + GOLD_B * warm;
			alpha = strength * visible * (0.50f + 0.20f * (1.0f - band) + 0.16f * fres[index]);
		}
		buffer.vertex(px[index], py[index], pz[index])
				.color(clamp255(r), clamp255(g), clamp255(b), clamp255(alpha))
				.next();
	}

	// ------------------------------------------------------------------
	// 地面域环
	// ------------------------------------------------------------------

	private static void drawGroundRing(DomainClientState.Center center, Vec3d cam,
									   float strength, long time) {
		double radius = center.visualRadius();
		if (radius < 2.0) {
			return;
		}
		double cx = center.rx - cam.x;
		double cy = center.ry - cam.y + 0.035;
		double cz = center.rz - cam.z;

		double inner = radius - 2.6;
		double middle = radius;
		double outer = radius + 1.1;

		Tessellator tessellator = Tessellator.getInstance();
		BufferBuilder buffer = tessellator.getBuffer();
		buffer.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);

		double phase = (time + 0.0) * 0.035;
		for (int i = 0; i < RING_SEGS; i++) {
			double a0 = 2.0 * Math.PI * i / RING_SEGS;
			double a1 = 2.0 * Math.PI * (i + 1) / RING_SEGS;
			// 缓慢爬行的暗纹
			double wave0 = 0.62 + 0.38 * Math.sin(a0 * 12.0 + phase);
			double wave1 = 0.62 + 0.38 * Math.sin(a1 * 12.0 + phase);

			// 内圈（透明）→ 中圈（亮）
			ringQuad(buffer, cx, cy, cz, inner, middle, a0, a1,
					0.0f, (float) (0.55 * wave0 * strength),
					0.0f, (float) (0.55 * wave1 * strength));
			// 中圈 → 外圈（淡出）
			ringQuad(buffer, cx, cy, cz, middle, outer, a0, a1,
					(float) (0.55 * wave0 * strength), 0.0f,
					(float) (0.55 * wave1 * strength), 0.0f);
		}
		tessellator.draw();
	}

	private static void ringQuad(BufferBuilder buffer, double cx, double cy, double cz,
								 double r0, double r1, double a0, double a1,
								 float alpha0, float alpha1, float alpha2, float alpha3) {
		float x00 = (float) (cx + Math.cos(a0) * r0);
		float z00 = (float) (cz + Math.sin(a0) * r0);
		float x01 = (float) (cx + Math.cos(a0) * r1);
		float z01 = (float) (cz + Math.sin(a0) * r1);
		float x10 = (float) (cx + Math.cos(a1) * r0);
		float z10 = (float) (cz + Math.sin(a1) * r0);
		float x11 = (float) (cx + Math.cos(a1) * r1);
		float z11 = (float) (cz + Math.sin(a1) * r1);
		float y = (float) cy;

		buffer.vertex(x00, y, z00).color(clamp255(GOLD_R), clamp255(GOLD_G), clamp255(GOLD_B),
				clamp255(alpha0)).next();
		buffer.vertex(x01, y, z01).color(clamp255(GOLD_R), clamp255(GOLD_G), clamp255(GOLD_B),
				clamp255(alpha1)).next();
		buffer.vertex(x11, y, z11).color(clamp255(GOLD_R), clamp255(GOLD_G), clamp255(GOLD_B),
				clamp255(alpha3)).next();

		buffer.vertex(x00, y, z00).color(clamp255(GOLD_R), clamp255(GOLD_G), clamp255(GOLD_B),
				clamp255(alpha0)).next();
		buffer.vertex(x11, y, z11).color(clamp255(GOLD_R), clamp255(GOLD_G), clamp255(GOLD_B),
				clamp255(alpha3)).next();
		buffer.vertex(x10, y, z10).color(clamp255(GOLD_R), clamp255(GOLD_G), clamp255(GOLD_B),
				clamp255(alpha2)).next();
	}

	// ------------------------------------------------------------------
	// 屏幕空间
	// ------------------------------------------------------------------

	private static void drawScreenTint(ClientWorld world, boolean inside, float strength) {
		boolean full = DomainClientState.fullDimension() && isGodWorld(world);
		float base;
		float edge;
		if (full) {
			base = 0.26f;
			edge = 0.44f;
		} else if (inside) {
			base = 0.16f;
			edge = 0.38f;
		} else {
			return;
		}
		base *= strength;
		edge *= strength;

		RenderSystem.backupProjectionMatrix();
		IDENTITY_PROJECTION.identity();
		RenderSystem.setProjectionMatrix(IDENTITY_PROJECTION, VertexSorter.BY_DISTANCE);
		MatrixStack stack = RenderSystem.getModelViewStack();
		stack.push();
		stack.peek().getPositionMatrix().identity();
		RenderSystem.applyModelViewMatrix();

		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
		RenderSystem.disableDepthTest();
		RenderSystem.depthMask(false);
		RenderSystem.enableBlend();
		RenderSystem.defaultBlendFunc();

		try {
			Tessellator tessellator = Tessellator.getInstance();
			BufferBuilder buffer = tessellator.getBuffer();
			buffer.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);

			// 8x8 网格，逐顶点算「离屏幕中心多远」，中间的底色 + 四周的渐晕一次画完
			for (int i = 0; i < TINT_GRID; i++) {
				for (int j = 0; j < TINT_GRID; j++) {
					float x0 = -1.0f + 2.0f * i / TINT_GRID;
					float x1 = -1.0f + 2.0f * (i + 1) / TINT_GRID;
					float y0 = -1.0f + 2.0f * j / TINT_GRID;
					float y1 = -1.0f + 2.0f * (j + 1) / TINT_GRID;
					quadAlpha(buffer, x0, y0, x1, y1, base, edge);
				}
			}
			tessellator.draw();
		} finally {
			// 异常路径同样恢复深度/混合/模型栈/投影（#20 P1-3 路径 A）；正常路径顺序与旧代码一致。
			RenderSystem.enableDepthTest();
			RenderSystem.depthMask(true);
			RenderSystem.disableBlend();

			stack.pop();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.restoreProjectionMatrix();
		}
	}

	private static void quadAlpha(BufferBuilder buffer, float x0, float y0, float x1, float y1,
								  float base, float edge) {
		vertexAlpha(buffer, x0, y0, base, edge);
		vertexAlpha(buffer, x1, y0, base, edge);
		vertexAlpha(buffer, x1, y1, base, edge);
		vertexAlpha(buffer, x0, y0, base, edge);
		vertexAlpha(buffer, x1, y1, base, edge);
		vertexAlpha(buffer, x0, y1, base, edge);
	}

	private static void vertexAlpha(BufferBuilder buffer, float x, float y, float base, float edge) {
		float radial = Math.max(Math.abs(x), Math.abs(y));
		float t = MathHelper.clamp((radial - 0.45f) / 0.55f, 0.0f, 1.0f);
		float alpha = (base + edge * t) * 255.0f;
		buffer.vertex(x, y, 0.0)
				.color(0, 0, 0, clamp255(alpha / 255.0f))
				.next();
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/**
	 * 只留钉在信标上的那几座（这几座 guiyu 不画网格，得我们自己补外壳）。
	 *
	 * <p>复用静态 {@link #PINNED_SCRATCH}：结果只在本帧 {@code last()} 内顺序迭代、不逃逸，
	 * 替代 delegate=true 时每帧 new ArrayList（#20 P1-2）。
	 */
	private static List<DomainClientState.Center> pinnedOnly(List<DomainClientState.Center> centers) {
		PINNED_SCRATCH.clear();
		for (DomainClientState.Center center : centers) {
			if (center.pinned) {
				PINNED_SCRATCH.add(center);
			}
		}
		return PINNED_SCRATCH;
	}

	/**
	 * 这一帧 guiyu 是不是<b>真的</b>在画随身域。
	 *
	 * <p>光看「装了 guiyu + 开了新鬼域」不够：还得它确实收到了这座玩家域的快照。
	 * 收不到快照它连渲染循环都进不去，这时候我们还让位，画面上就什么都没有了
	 * —— 那正是「随身域根本没展开」的样子。所以每 10 tick 复查一次，
	 * 没有快照就把球壳拿回来自己画。
	 */
	private static boolean guiyuOwnsFollow(ClientWorld world) {
		if (world == null) {
			return false;
		}
		// 用单调墙钟而不是 world.getTime()：后者每存档从 0/存档值起算，同 JVM 切到时间更小的
		// 新档时差值为负，缓存会一直命中上一档决策（最坏约 50000 tick ≈ 42 分钟），期间
		// 随身域球壳既不画、guiyu 那边也无快照（P2-2）。
		long now = Util.getMeasuringTimeMs();
		if (snapshotCheckAt >= 0 && now - snapshotCheckAt < SNAPSHOT_CHECK_INTERVAL_MS) {
			return snapshotCheckResult;
		}
		snapshotCheckAt = now;
		boolean result = false;
		if (GuiyuDomainCompat.delegatesRendering()) {
			String id = he.client.GodClientState.godId;
			if (id != null && !id.isEmpty()) {
				try {
					result = GuiyuDomainCompat.hasPlayerDomainSnapshot(java.util.UUID.fromString(id));
				} catch (Throwable ignored) {
					result = false;
				}
			}
		}
		snapshotCheckResult = result;
		if (result != lastOwned) {
			lastOwned = result;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 随身域球壳：{}（guiyu 那边{}这座玩家域）",
					ExistenceOrNothingness.MOD_ID,
					result ? "交给鬼域附属" : "由本模组自己画",
					result ? "已经收到" : "还没收到");
		}
		return result;
	}

	/** 相机是不是在这几座域里的任意一座内。 */
	private static boolean insideAny(List<DomainClientState.Center> centers, Vec3d cam) {
		for (DomainClientState.Center center : centers) {
			if (center.contains(cam.x, cam.y, cam.z)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 这座维度是不是神所在的那座（用来决定「全维度 / 失去边界」的画面）。
	 *
	 * <p>判据是「本维度里有没有随身域」，而不是「我是不是神」：全维度是一座
	 * 覆盖整座维度的域，别人站在里面也要看到同样的压黑，但别人不该因此被当成神。
	 */
	private static boolean isGodWorld(ClientWorld world) {
		// 走 DomainClientState 的维度 id 缓存，避免 drawScreenTint 每帧 getValue().toString() 新建字符串。
		return world != null && DomainClientState.followingIn(DomainClientState.dimensionId(world));
	}

	private static int clamp255(float value) {
		return Math.max(0, Math.min(255, Math.round(value * 255.0f)));
	}
}
