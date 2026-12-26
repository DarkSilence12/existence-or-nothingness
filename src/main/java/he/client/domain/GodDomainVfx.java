package he.client.domain;

import com.mojang.blaze3d.systems.RenderSystem;
import he.client.domain.DomainClientState.Center;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.ShaderProgram;
import net.minecraft.client.render.Camera;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.List;
import java.util.function.Supplier;

/**
 * 神域 · 旗舰渲染管线「虚无神 · 神域 —— 黑金日冕 / 八芒神冕」。
 *
 * <h2>1.20.65：全维度天空 —— 屏幕巨眼退场，改成世界空间「天空法阵」</h2>
 * <ul>
 *   <li>{@code eon_domain_sky.fsh}（全维度天幕）里的屏幕空间巨眼（eyeball / lid / iris / eyeGold / eyeInk）整段删除；
 *       墨云漩涡 + 神冕巨环保留，域外日食天幕分支不动。</li>
 *   <li>新增世界空间对象「天空法阵」({@link #drawSkyArray})：直接复用地面法阵美术（eon_domain_ground.fsh，八芒神冕 + 同心符环 +
 *       旋转符阵 + 流纹，黑金配色、内部符阵全亮），做成水平圆盘（与地面平行，从下方/上方都可见 —— 关背面剔除），
 *       圆心 = 神域拥有者正上方 {@code (owner.x, owner.y + SKY_ARRAY_HEIGHT, owner.z)}（半径 48 格、悬高 78 格），
 *       绕天顶轴缓速旋转 + 呼吸金光（shader 自带），随拥有者用 {@code renderCenter}（神的 {@code getLerpedPos(tickDelta)} /
 *       客机缓动 {@code rx,ry,rz}）逐帧平滑跟随。</li>
 *   <li>世界空间投影（XFORM 相机视图旋转 + PROJ 透视），不锁屏幕中心：抬头正对天顶时法阵在头顶正中，平视/低头看不到，
 *       转头/转身 90°/180° 它仍留在世界天顶方向；在 {@link #renderSkyLayer}（AFTER_SETUP 天空层、地形/实体之前、不写深度）
 *       里画 → 只出现在天空像素，被地形/建筑正常遮挡。开门/关门沿 openT 径向铺开/收拢（SKY_ARRAY_REVEAL_FROM → 1）。</li>
 * </ul>
 *
 * <h2>1.20.63 第 18 轮：恢复正确深度 + 域外完整冠冕 + 逐帧平滑跟随 + 屏幕效果只给域内</h2>
 * <ul>
 *   <li><b>深度测试恢复</b>（1.20.62 的 r15 为了让画面不被挡住整趟 {@code disableDepthTest()} + 画家顺序，
 *       结果在实体之后画的全屏穹顶/天幕把玩家、厉鬼、掉落物全盖掉 → 用户实机「厉鬼变纯黑剪影」）。
 *       本轮：整趟 {@code GL_LEQUAL} 深度测试 + {@code depthMask(false)}（只测不写、不清深度），
 *       域的自绘只叠在比它更远的像素上；近处地形 / 实体 / 粒子原样保留。</li>
 *   <li><b>全维度天幕只作天空层</b>：整屏 quad 贴远平面 z=1（NDC），LEQUAL 只通过清屏深度 1.0 的天空像素，
 *       有地形/实体的像素被深度挡住；且只对身处天幕内（相机在自己的随身域球内）的玩家生效。</li>
 *   <li><b>域外不再画屏幕空间天幕/暗角</b>：域外只画世界空间的冠冕（地面盘 → 穹顶外壳 → 八道星芒 → 日冕 → 金烬），
 *       深度测试负责遮挡 → 旁观者不会再看到整屏暗褐云雾。暗角只给域内 / 全维度天幕之内的玩家。</li>
 *   <li><b>域外地面盘 uv 修正</b>：1.20.62 地面顶点把「相机相对坐标 × 1/R」写进 UV0，而 shader 把它当「相对域心」的
 *       平面坐标 → 相机不在域心时（高空俯视）整张八芒符阵被平移、{@code r>1.16 discard} 也错位 → 实机「半透明方形大平板 + 锯齿星线」。
 *       本轮 UV0 改为相对域心的平面坐标 (x−cx)/R、(z−cz)/R，圆盘外缘用 smoothstep 做抗锯齿淡出。</li>
 *   <li><b>域外穹顶不再靠背面剔除</b>：深度测试恢复后前后遮挡由深度负责，去掉 cull 后任意角度都是完整闭合外壳（高空俯视不再出现「壳片分离」）。</li>
 *   <li><b>随身域逐帧平滑</b>：圆心在渲染期用 {@code player.getLerpedPos(tickDelta)}（与相机同一条插值）→ 飞行不跳台阶。</li>
 * </ul>
 *
 * <h2>1.20.62 第 17 轮：自绘 VBO 直出（绕开原版 Tessellator / BufferBuilder）</h2>
 * <ul>
 *   <li>6 个 core shader 仍是顶点属性驱动、无自定义 uniform（时间 / 开合 / 域内外 / 方位 / 仰角 / 平面坐标 /
 *       样式全部编码进 UV0 + Color 顶点属性）。</li>
 *   <li>顶点不再交给 {@code Tessellator}/{@code BufferBuilder}：Sodium 0.5.13 在场时它的顶点写入内联路径
 *       会在每帧约 1500 顶点之后把 UV/Color 属性写成 0（穹顶上半截纯黑），改为自建 VAO/VBO + glDrawArrays。</li>
 *   <li>（历史）1.20.62 r15 整趟自绘关深度测试，纯画家顺序 —— 1.20.63 已废止，见上。</li>
 * </ul>
 *
 * <p>旧版说明（历史）：</p>
 * <ul>
 *   <li>1.20.62 第 7 轮：回到原版 Tessellator 通路</li>
 *   <li>不再手写「Java 预投影 + 近平面裁剪 + NDC 直通 + 自建 VAO/VBO」那一套：
 *       全部改走原版 {@link Tessellator}/{@link BufferBuilder} → {@code BufferRenderer.drawWithGlobalProgram}，
 *       由原版 {@code VertexBuffer.draw(modelViewMatrix, projectionMatrix, shader)} 每帧自动上传内置 uniform
 *       {@code ModelViewMat} / {@code ProjMat}，GPU 自己裁剪，绝无 Java 侧裁剪/复用缓冲/共享 VBO 干扰。</li>
 *   <li>没有任何自定义 uniform：时间 / 开合 / 域内外 / 方位 / 仰角 / 平面坐标 / 样式 全部编码进顶点属性
 *       （UV0 + Color 4 字节，见各 emit 方法注释）。</li>
 *   <li>每趟绘制前把 {@code GlBlendState} 的静态去重缓存清空并显式设好混合；JSON 的 blend 写同一组值
 *       （1.20.1 的 {@code ShaderProgram.bind() → apply()} 会按 JSON blend 下发 GL 状态）。</li>
 *   <li>屏幕后处理只有「黑色 alpha 暗角」（中心 alpha=0，k→0 时整层 alpha→0，绝不发白、绝不改中心色相）。</li>
 *   <li>每座域画：地面法阵 → 穹顶域壁 → 星芒光柱 ×8 → 天顶金环（域内）/ 日冕霞光（域外）→ 金烬（圆形柔边 billboard）。</li>
 * </ul>
 *
 * <h2>多座域</h2>
 * 相机在某座域内时只画「最内层」那一座（随身域 + 信标锚域同时存在时，不让外层大域整壳盖在内层上）；域外才画全部轮廓。
 *
 * @author 长河
 * @license MIT
 */
public final class GodDomainVfx {

	/** 光柱 / 金环比色。 */
	public static final float GOLD_R = 1.00f;
	public static final float GOLD_G = 0.72f;
	public static final float GOLD_B = 0.26f;

	/** 开域动画：0 → 1 用时（秒）。1.20.64：三幕时间线（脚底起阵 → 穹顶自天顶垂落 → 收束成型），总时长 3.2s。 */
	private static final float OPEN_SECONDS = 3.2f;
	/** 关域用时（秒）：与开域同长、同一曲线 —— 关域 = 开域动画的严格倒放（openT 1→0 沿原曲线走回去）。 */
	private static final float CLOSE_SECONDS = 3.2f;
	/**
	 * 1.20.64 三幕时间线边界（单位 openT 0..1；全部画面都是 openT 的纯函数 → 倒着播就是严格反向）：
	 * <ul>
	 *   <li>幕 1 脚底起阵：0 → {@link #ACT1_END}(0.42 ≈ 1.35s) 地面法阵径向铺开到 1.22R；</li>
	 *   <li>幕 2 穹顶自天顶垂落：{@link #ACT2_START}(0.36 ≈ 1.15s) → {@link #ACT2_END}(0.88 ≈ 2.82s) 仰角阈值 π/2 → 0；</li>
	 *   <li>幕 3 收束成型：{@link #ACT3_START}(0.78 ≈ 2.50s) → 1.0(3.2s) 星芒/日冕/天顶金环/金烬/暗角/雾/法阵终亮。</li>
	 * </ul>
	 */
	private static final float ACT1_END = 0.42f;
	private static final float ACT2_START = 0.36f;
	private static final float ACT2_END = 0.88f;
	private static final float ACT3_START = 0.78f;

	/** 穹顶经纬分段（256 段：域界弧线平滑无折角）。 */
	private static final int DOME_RINGS = 14;
	/** 每环 128 段 × 6 顶点 = 768 顶点/次 draw（实测 1.20.1 单次 draw 超过约 1536 顶点会被截断，只画第一段）。 */
	private static final int DOME_SEGS = 128;
	/** 穹顶每次 draw 的段数（32 格 = 192 顶点/批，Sodium 在场也不截断）。 */
	private static final int DOME_CHUNK = 32;
	/** 1.20.68 信标域球壳：纬度环数（南纬 −90° → 北纬 +90°，步长 ≈ 5.625°；偶数 → 赤道正好是一条共用顶点环，上下半球同网格无缝）。 */
	private static final int SPHERE_RINGS = 32;
	/** 1.20.68 信标域球壳：经线分段（与穹顶同 128 段；经度 0→1 首尾同顶点）。 */
	private static final int SPHERE_SEGS = 128;
	/** 穹顶静态几何表（仰角 sin/cos + 方位角 cos/sin/形状半径，与 R/基点无关，一次性预计算）。 */
	private static final double[] DOME_SIN_E = new double[DOME_RINGS + 1];
	private static final double[] DOME_COS_E = new double[DOME_RINGS + 1];
	private static final double[] DOME_COS_A = new double[DOME_SEGS + 1];
	private static final double[] DOME_SIN_A = new double[DOME_SEGS + 1];
	private static final double[] DOME_RS = new double[DOME_SEGS + 1];
	/** 穹顶顶点位置静态 scratch（维度固定；每次调用整体覆写，不跨调用保留）。 */
	private static final float[] DOME_PX = new float[(DOME_RINGS + 1) * (DOME_SEGS + 1)];
	private static final float[] DOME_PY = new float[(DOME_RINGS + 1) * (DOME_SEGS + 1)];
	private static final float[] DOME_PZ = new float[(DOME_RINGS + 1) * (DOME_SEGS + 1)];
	/** 球壳静态几何表（纬度 sin/cos + 方位角 cos/sin）。 */
	private static final double[] SPHERE_SY = new double[SPHERE_RINGS + 1];
	private static final double[] SPHERE_CR = new double[SPHERE_RINGS + 1];
	private static final double[] SPHERE_COS_A = new double[SPHERE_SEGS + 1];
	private static final double[] SPHERE_SIN_A = new double[SPHERE_SEGS + 1];
	/** 球壳顶点位置静态 scratch。 */
	private static final float[] SPHERE_PX = new float[(SPHERE_RINGS + 1) * (SPHERE_SEGS + 1)];
	private static final float[] SPHERE_PY = new float[(SPHERE_RINGS + 1) * (SPHERE_SEGS + 1)];
	private static final float[] SPHERE_PZ = new float[(SPHERE_RINGS + 1) * (SPHERE_SEGS + 1)];

	static {
		for (int i = 0; i <= DOME_RINGS; i++) {
			double elev = ((double) i / DOME_RINGS) * (Math.PI * 0.5);
			DOME_SIN_E[i] = Math.sin(elev);
			DOME_COS_E[i] = Math.cos(elev);
		}
		for (int j = 0; j <= DOME_SEGS; j++) {
			double ang = ((double) j / DOME_SEGS) * Math.PI * 2.0;
			DOME_COS_A[j] = Math.cos(ang);
			DOME_SIN_A[j] = Math.sin(ang);
			DOME_RS[j] = GodDomainShape.radialAt(ang);
		}
		for (int i = 0; i <= SPHERE_RINGS; i++) {
			double vv = (double) i / SPHERE_RINGS;
			double lat = (vv - 0.5) * Math.PI;
			SPHERE_SY[i] = Math.sin(lat);
			SPHERE_CR[i] = Math.cos(lat);
		}
		for (int j = 0; j <= SPHERE_SEGS; j++) {
			double ang = ((double) j / SPHERE_SEGS) * Math.PI * 2.0;
			SPHERE_COS_A[j] = Math.cos(ang);
			SPHERE_SIN_A[j] = Math.sin(ang);
		}
	}
	/** 地面法阵网格（每边格数）。 */
	private static final int GROUND_N = 40;
	/** 地面法阵外延（×交圆半径）。 */
	private static final float GROUND_EXT = 1.16f;
	/**
	 * 地面法阵相对脚底（= 所踩方块顶面，baseY）的抬升量（1.20.64）。
	 *
	 * <p>1.20.63 是 {@code +0.10}：法阵浮在鞋底/脚踝上方 0.1 格，实机里在脚踝切一条横向金线、人物和地上的生物像陷进地板里。
	 * 1.20.64 改为 {@code +0.004}（4mm）：与方块顶面几乎齐平（脚底踩在面上），只留 4mm 避免与顶面严格共面；
	 * 再叠加 {@code glPolygonOffset(-1, -2)}（见 {@link #drawGroundBlock}）把地面深度稍拉近相机，远距离掠射角也不 z-fighting。</p>
	 */
	private static final float GROUND_Y_OFFSET = 0.004f;
	/**
	 * 1.20.65：全维度 · 「天空法阵」—— 把地面那枚八芒神冕法阵（ground.fsh）原样搬到神域拥有者头顶正上方的世界空间里：
	 * 水平圆盘（与地面平行、从下方可见），圆心 = 拥有者 {@code (x, y + SKY_ARRAY_HEIGHT, z)}，半径 {@link #SKY_ARRAY_RADIUS}。
	 * <ul>
	 *   <li>尺寸：半径 48 格（八芒长尖 0.985R ≈ 47.3 格），悬高 78 格 → 从拥有者脚下看，盘缘仰角 atan(78/48) ≈ 58.4°；
	 *       抬头正对天顶（仰角 90°）时法阵在天顶正中、占天空主要面积，四角仍露出墨云漩涡；平视/低头（FOV70 上缘 35°）看不到它。</li>
	 *   <li>进入/退出：跟 openT 走（{@link #SKY_ARRAY_REVEAL_FROM} → 1 由内向外铺开；关域倒放 1 → 0 收拢），复用 ground.fsh 的 rr 波前。</li>
	 *   <li>世界空间：顶点走 XFORM（相机视图旋转）+ PROJ 透视投影，不锁屏幕中心；在 {@code renderSkyLayer}（AFTER_SETUP 天空层、
	 *       地形/实体之前、不写深度）里画 → 只出现在天空像素，被地形/建筑正常遮挡。</li>
	 * </ul>
	 */
	/**
	 * 1.20.68：全维度 · 「天空法阵」放大到「覆盖整片大陆」量级（原 1.20.65 的 48 格太小，抬头只像一块悬在头顶的小法盘）。
	 *
	 * <p>几何：仍复用 {@code eon_domain_ground.fsh}（八芒神冕 + 同心符环 + 旋转符阵），水平圆盘悬在拥有者正上方
	 * {@code (x, y + SKY_ARRAY_HEIGHT, z)}：</p>
	 * <ul>
	 *   <li>半径 {@link #SKY_ARRAY_RADIUS} = <b>320 格</b>（盘面直径 640 格，外缘 1.16R ≈ 371 格）—— 比渲染视距（12 区块 = 192 格）
	 *       还大：站在地上抬头，八芒长尖/外圈金带已经伸到视距之外，整片天穹都被这枚巨阵盖住；
	 *       即使神域半径 R=128（或真实包 R=64），域外远处看到的也是「从天顶一直铺到地平线」的同一枚阵；</li>
	 *   <li>悬高 {@link #SKY_ARRAY_HEIGHT} = <b>120 格</b>：盘缘仰角 atan(120/320) ≈ 20.6°，平视略抬头起就能看到阵盘从地平线方向压下来，
	 *       正对天顶（仰角 90°）时法阵中心在头顶正中、八条星芒向四面八方射出；</li>
	 *   <li>网格 {@link #SKY_ARRAY_N} = 72（每格 ≈ 10.3 格）：只影响顶点分段/裁剪粒度，符阵本身由 ground.fsh 逐像素按 UV 求值，
	 *       不产生「折线感」；</li>
	 *   <li>线条粗细/抗锯齿：ground.fsh 的 aa = max(fwidth(r), 0.00035)（1.20.68 把下限从 0.0009 降到 0.00035）——
	 *       R=320 时近天顶每像素约 0.00036R，线宽 1.3~6.5 个 aa ≈ 0.15~0.75 格（≈2~4 像素 @1440p），远看由 fwidth 自适应变细、不粗糊；
	 *       地面法阵（R=64）处 fwidth 远大于下限，观感不变。</li>
	 * </ul>
	 */
	private static final double SKY_ARRAY_RADIUS = 320.0;
	private static final double SKY_ARRAY_HEIGHT = 120.0;
	/** 天空法阵盘面网格分段（每边格数；每格 ≈ 10.3 格，只决定顶点/裁剪粒度）。 */
	private static final int SKY_ARRAY_N = 72;
	/** 天空法阵绕自身圆心（天顶轴）缓速旋转的角速度（rad/s；≈126s 一圈）。 */
	private static final float SKY_ARRAY_SPIN = 0.05f;
	/** 天空法阵的展开进度：openT 到 0.70（≈ 全开前 1 秒）才开始从圆心铺开，openT=1 时完整终态。 */
	private static final float SKY_ARRAY_REVEAL_FROM = 0.70f;
	/** 天顶金环分段。 */
	private static final int HALO_SEGS = 128;
	/** 金烬数量（1.20.62 r10：小而稀疏，缓缓下坠）。 */
	private static final int EMBERS = 30;

	/** 调试：-Deon.domain.dbg=noov,nodome,noground,nopil,nohalo,nocor,noemb,onlydome,nodepth,log */
	private static final String DBG = System.getProperty("eon.domain.dbg", "");

	static boolean dbg(String k) {
		return DBG.contains(k);
	}

	// ------------------------------------------------------------------
	// 1.20.66 诊断：GL / 状态缓存探针（-Deon.domain.dbg=gl 时每帧打印 [D66-GL]）
	// ------------------------------------------------------------------
	static String glProbe() {
		StringBuilder s = new StringBuilder(240);
		try {
			int[] cm = new int[4];
			org.lwjgl.opengl.GL11.glGetIntegerv(org.lwjgl.opengl.GL11.GL_COLOR_WRITEMASK, cm);
			int[] dm = new int[1];
			org.lwjgl.opengl.GL11.glGetIntegerv(org.lwjgl.opengl.GL11.GL_DEPTH_WRITEMASK, dm);
			s.append("blend=").append(org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_BLEND) ? 1 : 0);
			s.append(" bf=").append(glInt(0x80C9)).append('>').append(glInt(0x80C8)).append('/')
					.append(glInt(0x80CB)).append('>').append(glInt(0x80CA));
			s.append(" dep=").append(org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_DEPTH_TEST) ? 1 : 0);
			s.append(" dfn=").append(glInt(org.lwjgl.opengl.GL11.GL_DEPTH_FUNC));
			s.append(" dmk=").append(dm[0]);
			s.append(" cull=").append(org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_CULL_FACE) ? 1 : 0);
			s.append(" poff=").append(org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL) ? 1 : 0);
			s.append(" cm=").append(cm[0]).append(cm[1]).append(cm[2]).append(cm[3]);
			s.append(" prog=").append(glInt(0x8B8D));
		} catch (Throwable t) {
			s.append("glErr:").append(t);
		}
		try {
			Object v = GodDomainShaders.debugActiveBlend();
			s.append(" | cBlend=").append(v == null ? "null" : String.valueOf(v.hashCode() & 0xFFFF));
		} catch (Throwable ignored) {
			s.append(" | cBlend=?");
		}
		try {
			Integer glref = GodDomainShaders.debugActiveProgramGlRef();
			s.append(" cProg=").append(glref == null ? "null" : glref);
		} catch (Throwable ignored) {
			s.append(" cProg=?");
		}
		try {
			Class<?> gs = Class.forName("com.mojang.blaze3d.platform.GlStateManager");
			java.lang.reflect.Field dep = gs.getDeclaredField("DEPTH");
			dep.setAccessible(true);
			Object d = dep.get(null);
			Class<?> dc = d.getClass();
			java.lang.reflect.Field m = dc.getDeclaredField("mask");
			m.setAccessible(true);
			java.lang.reflect.Field fn = dc.getDeclaredField("func");
			fn.setAccessible(true);
			java.lang.reflect.Field cs = dc.getDeclaredField("capState");
			cs.setAccessible(true);
			Object cap = cs.get(d);
			java.lang.reflect.Field st = cap.getClass().getDeclaredField("state");
			st.setAccessible(true);
			s.append(" | gsmDep(en=").append(st.getBoolean(cap)).append(",fn=").append(fn.getInt(d)).append(",mk=")
					.append(m.getBoolean(d)).append(')');
		} catch (Throwable t) {
			s.append(" | gsmDep=?");
		}
		return s.toString();
	}

	private static int glInt(int p) {
		return org.lwjgl.opengl.GL11.glGetInteger(p);
	}

	/** 1.20.66 诊断：读主帧缓冲几个点的像素（中心 / 上中 / 左下 / 下中），看世界上色是否已经黑。 */
	static String pxProbe() {
		try {
			net.minecraft.client.MinecraftClient mc = net.minecraft.client.MinecraftClient.getInstance();
			int w = Math.max(1, mc.getWindow().getFramebufferWidth());
			int h = Math.max(1, mc.getWindow().getFramebufferHeight());
			int[][] pts = {{w / 2, h / 2}, {w / 2, h * 3 / 4}, {w / 4, h / 4}, {w / 2, h / 5}};
			StringBuilder sb = new StringBuilder("px=");
			java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(4);
			for (int[] p : pts) {
				buf.clear();
				org.lwjgl.opengl.GL11.glReadPixels(p[0], p[1], 1, 1, org.lwjgl.opengl.GL11.GL_RGBA,
						org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
				sb.append(buf.get(0) & 0xFF).append(',').append(buf.get(1) & 0xFF).append(',')
						.append(buf.get(2) & 0xFF).append(';');
			}
			return sb.toString();
		} catch (Throwable t) {
			return "px=err:" + t;
		}
	}

	/** 顶点预乘矩阵：若原版管线里 ModelViewMat 是单位阵，就由我们把相机视图矩阵乘进顶点；否则给单位阵（交给 shader 的 ModelViewMat）。 */
	private static final Matrix4f XFORM = new Matrix4f();
	private static final Matrix4f PROJ = new Matrix4f();

	/** 开合进度（0 关 → 1 全开），每帧推进。 */
	private static float openT;
	private static long lastFrameNanos;
	private static int dbgTick;
	/** 关域淡出用的最后一座域。 */
	private static boolean fadeValid;
	private static double fadeX, fadeY, fadeZ, fadeR;
	/** 淡出的最后一座域是不是全维度天幕型（未锚定随身域）。 */
	private static boolean fadeSky;
	/** 1.20.68：关域倒放期间沿用最后一座域的类型（true = 信标域 → 继续画闭合球壳退场，不突然换成半球+平底）。 */
	private static boolean fadePinned;
	/** 1.20.72 诊断日志节拍计数器（FADE 跟随）。 */
	private static int dbgFadeTick;
	/** 本帧的顶点模式：true = 顶点已在 Java 端乘过视图矩阵（shader 的 ModelViewMat 为单位阵）。 */
	private static boolean preMv;
	/** 1.20.65 诊断：最近一帧「天空法阵」世界锚点 (x, y+SKY_ARRAY_HEIGHT, z) 与展开进度 P（-1 = 本帧天空层未跑；0 = 天幕在但法阵未展开；>0 = 已画）。 */
	private static double dbgSkyAx = Double.NaN, dbgSkyAy = Double.NaN, dbgSkyAz = Double.NaN;
	private static float dbgSkyP = -1f;

	/** 1.20.65 诊断（只读，供实机验证/回归探针）：{锚点 x, 锚点 y, 锚点 z, 展开进度 P}。 */
	public static double[] skyArrayDebug() {
		return new double[]{dbgSkyAx, dbgSkyAy, dbgSkyAz, dbgSkyP};
	}

	private GodDomainVfx() {
	}

	public static void reset() {
		openT = 0.0f;
		lastFrameNanos = 0L;
		fadeValid = false;
	}

	public static float openT() {
		return openT;
	}

	/** 是否还有画面要画（含关域淡出中）。 */
	public static boolean active() {
		return openT > 0.001f;
	}

	// ------------------------------------------------------------------
	// 1.20.64：三幕开域时间线（纯 openT 函数 —— 开域正放，关域倒放即严格反向）
	// ------------------------------------------------------------------

	static float clamp01(float v) {
		return v < 0f ? 0f : (v > 1f ? 1f : v);
	}

	/** smootherstep（5 次）：两端一阶 / 二阶导都为 0，起步与收尾都慢。 */
	static float smoother(float t) {
		float c = clamp01(t);
		return c * c * c * (c * (c * 6f - 15f) + 10f);
	}

	static float easeInOutSine(float t) {
		float c = clamp01(t);
		return 0.5f - 0.5f * (float) Math.cos(Math.PI * c);
	}

	/** 幕 1 · 脚底起阵：地面法阵径向铺开进度 0→1（openT 0 → ACT1_END）。 */
	public static float act1(float t) {
		return smoother(t / ACT1_END);
	}

	/** 幕 2 · 穹顶自天顶垂落：0→1（openT ACT2_START → ACT2_END；0 = 天顶未落，1 = 落地闭合）。 */
	public static float act2(float t) {
		return easeInOutSine((t - ACT2_START) / (ACT2_END - ACT2_START));
	}

	/** 幕 3 · 收束成型：0→1（openT ACT3_START → 1；星芒/日冕/天顶金环/金烬/暗角/雾/法阵终亮）。 */
	public static float act3(float t) {
		return easeOutCubic((t - ACT3_START) / (1f - ACT3_START));
	}

	public static float act3Now() {
		return act3(openT);
	}

	/** 关域淡出（openT 倒放）中：最后一座域被冻住的圆心 / 半径是否有效。 */
	public static boolean fadeValidNow() {
		return fadeValid;
	}

	/** 关域淡出中冻结的最后一座域：{x, y, z, R}。 */
	public static double[] fadeSphere() {
		return new double[]{fadeX, fadeY, fadeZ, fadeR};
	}

	/** 淡出的最后一座域是不是全维度天幕型（未锚定随身域）。 */
	public static boolean fadeSkyHere() {
		return fadeSky;
	}

	// ------------------------------------------------------------------
	// 主入口
	// ------------------------------------------------------------------

	public static void render(WorldRenderContext context, List<Center> centers, float strength) {
		MinecraftClient client = MinecraftClient.getInstance();
		ClientWorld world = client.world;
		if (world == null) {
			return;
		}
		if (dbg("gl")) {
			System.out.println("[D66-GL] in " + glProbe() + " | openT=" + f3(openT) + " n=" + centers.size() + " " + pxProbe());
		}
		long now = System.nanoTime();
		float dt = lastFrameNanos == 0L ? 0.016f : Math.min(0.10f, (now - lastFrameNanos) / 1.0e9f);
		lastFrameNanos = now;

		boolean anyLive = !centers.isEmpty();
		// 1.20.65：关域倒放期间 centers 已空、但最后那座域是全维度天幕型（fadeSky）→ 继续按全维度口径退场：
		// 只收天幕 / 天空法阵 / 暗角，不会在 openT 1→0 的半途冒出世界空间穹顶与地面。
		boolean fullDimension = DomainClientState.fullDimension() || (!anyLive && fadeValid && fadeSky);
		if (anyLive) {
			openT = Math.min(1.0f, openT + dt / OPEN_SECONDS);
		} else {
			openT = Math.max(0.0f, openT - dt / CLOSE_SECONDS);
		}
		if (openT <= 0.001f && !anyLive) {
			fadeValid = false;
			return;
		}

		Camera camera = context.camera();
		Vec3d cam = camera.getPos();
		float tickDelta = context.tickDelta();
		float time = (float) ((now % 36_000_000_000_000L) / 1.0e9);

		// ---- 矩阵：ProjMat 用当前投影；视图矩阵由我们把 context.matrixStack()（含相机旋转）预乘进顶点 ----
		// （r17 起自绘 VBO：shader 的 ModelViewMat 固定传单位阵，不再依赖 RenderSystem 里的模型视图矩阵）
		Matrix4f ctxM = context.matrixStack().peek().getPositionMatrix();
		PROJ.set(context.projectionMatrix());
		if (!isIdentity(ctxM)) {
			XFORM.set(ctxM);
		} else {
			XFORM.set(new Matrix4f()
					.rotateX((float) Math.toRadians(camera.getPitch()))
					.rotateY((float) Math.toRadians(camera.getYaw() + 180f)));
		}
		preMv = true;

		// 记下要画的域（关域淡出用最后一座）；圆心一律取「平滑后的本帧圆心」（随身域 = 玩家插值脚底位置）
		boolean useFade = false;
		if (anyLive) {
			double[] p0 = renderCenter(centers.get(0), client, tickDelta);
			fadeValid = true;
			fadeX = p0[0];
			fadeY = p0[1];
			fadeZ = p0[2];
			fadeR = centers.get(0).visualRadius();
			fadeSky = fullDimension && !centers.get(0).pinned;
			fadePinned = centers.get(0).pinned;
		} else if (fadeValid) {
			// 1.20.73：收回/收敛动画期间，非 pinned 的随身神域每一帧以「玩家当前插值脚底」为圆心收缩并淡出（跟脚）。
			// 只改淡出圆心，造型仍是 1.20.70 的黑金穹顶 + 地面法阵片；pinned 信标域圆心冻结在碑位，不跟随玩家。
			useFade = true;
			if (!fadePinned && client.player != null) {
				Vec3d lf = client.player.getLerpedPos(tickDelta);
				fadeX = lf.x;
				fadeY = lf.y;
				fadeZ = lf.z;
			}
		} else {
			return;
		}

		// 1.20.73：收回跟脚诊断（-Deon.domain.dbg=log；约每 10 帧一条）。
		// center = 本帧实际淡出圆心；playerFeet = 玩家插值脚底；pinned=1 时 center 冻结属预期。
		if (dbg("log")) {
			if (dbgFadeTick++ % 10 == 0) {
				double px = fadeX, py = fadeY, pz = fadeZ;
				if (client.player != null) {
					Vec3d lp = client.player.getLerpedPos(tickDelta);
					px = lp.x;
					py = lp.y;
					pz = lp.z;
				}
				System.out.println("[EON][GODVFX-FADE] t=" + f3(openT)
						+ " center=(" + f3(fadeX) + "," + f3(fadeY) + "," + f3(fadeZ) + ")"
						+ " playerFeet=(" + f3(px) + "," + f3(py) + "," + f3(pz) + ")"
						+ " r=" + f3(fadeR) + " pinned=" + fadePinned + " mode=" + (useFade ? "fade" : "live"));
			}
		}

		// ---- 域内外判定：只有相机真的在某座域的球内才算「域内」（全维度天幕 = 相机在失去边界的那座随身域球内） ----
		boolean insideAny = false;
		boolean fullSkyHere = false;
		if (useFade) {
			double dx = fadeX - cam.x, dy = fadeY - cam.y, dz = fadeZ - cam.z;
			insideAny = !fullDimension && (dx * dx + dy * dy + dz * dz) <= fadeR * fadeR;
		} else {
			for (Center c : centers) {
				double[] p = renderCenter(c, client, tickDelta);
				double dx = p[0] - cam.x, dy = p[1] - cam.y, dz = p[2] - cam.z;
				double r = c.visualRadius();
				if (dx * dx + dy * dy + dz * dz > r * r) {
					continue;
				}
				if (fullDimension && !c.pinned) {
					fullSkyHere = true;
				} else {
					insideAny = true;
				}
			}
		}
		// 屏幕空间效果（暗角）只给域内玩家：域内风格 0 / 全维度天幕之内风格 1；域外旁观者不压暗、不调色。
		boolean inside = insideAny || fullSkyHere;
		float vigStyle = fullSkyHere && !insideAny ? 1f : 0f;
		// 1.20.64：暗角只在幕 3（收束成型）淡入 —— 关域倒放时它就是第一个收掉的层（幕 3 先撤）。
		float kOpen = act3(openT);

		boolean useShader = GodDomainShaders.ready();

		try {
			RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
			RenderSystem.disableCull();
			// 1.20.63 第 18 轮：恢复正确深度 —— 整趟 GL_LEQUAL 深度测试 + depthMask(false)（只测不写、不清深度）。
			// 自绘发生在 WorldRenderer.render RETURN（全部地形/实体/粒子之后），深度测试保证只叠在比它更远的像素上：
			// 玩家、厉鬼、掉落物、粒子、近处地形原样保留，不再被穹顶/天幕盖掉或涂成黑剪影。
			RenderSystem.enableDepthTest();
			org.lwjgl.opengl.GL11.glDepthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
			RenderSystem.depthMask(false);

			if (useShader) {
				try {
					// 1) 每座域（域内只画最内层那座）
					List<Center> drawList = centers;
					if (!useFade && centers.size() > 1) {
						// 1.20.64：半径不再随开域进度缩放（目标半径直接用完整 R）—— 只按完整 R 判「相机在哪座域里」
						int best = -1;
						double bestR = Double.MAX_VALUE;
						for (int i = 0; i < centers.size(); i++) {
							Center c = centers.get(i);
							double[] p = renderCenter(c, client, tickDelta);
							double rr = c.visualRadius();
							double dx = p[0] - cam.x, dy = p[1] - cam.y, dz = p[2] - cam.z;
							if (dx * dx + dy * dy + dz * dz <= rr * rr && rr < bestR) {
								bestR = rr;
								best = i;
							}
						}
						if (best >= 0) {
							drawList = java.util.List.of(centers.get(best));
						}
					}
					for (int i = 0; i < (useFade ? 1 : drawList.size()); i++) {
						Center c = useFade ? null : drawList.get(i);
						double cx, cy, cz, R;
						boolean pinned;
						if (useFade) {
							cx = fadeX;
							cy = fadeY;
							cz = fadeZ;
							R = fadeR;
							pinned = false;
						} else {
							double[] p = renderCenter(c, client, tickDelta);
							cx = p[0];
							cy = p[1];
							cz = p[2];
							R = c.visualRadius();
							pinned = c.pinned;
						}
						boolean sky = fullDimension && !pinned;
						boolean pinnedHere = useFade ? fadePinned : pinned;
						drawCenterShader(cx, cy, cz, R, cam, time, sky, camera, pinnedHere);
					}
					// 2) 暗角层：只对身处域内的玩家（域内 / 全维度天幕之内）生效；域外旁观者不压暗、不调色。
					if (!dbg("noov") && inside && kOpen > 0.01f) {
						drawVignette(vigStyle, kOpen);
					}
				} catch (Throwable t) {
					// 自绘管线抛异常：整帧改画降级版
					RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
					RenderSystem.disableBlend();
					RenderSystem.enableDepthTest();
					RenderSystem.depthMask(false);
					drawFallbackAll(centers, useFade, cam, time, fullDimension, world, strength, camera);
					useShader = false;
					GodDomainShaders.markBroken(t);
				}
			} else {
				RenderSystem.enableBlend();
				RenderSystem.defaultBlendFunc();
				drawFallbackAll(centers, useFade, cam, time, fullDimension, world, strength, camera);
			}
			} finally {
			RenderSystem.depthMask(true);
			RenderSystem.enableDepthTest();
			RenderSystem.enableCull();
			RenderSystem.disableBlend();
			RenderSystem.defaultBlendFunc();
			RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
			// 1.20.66：自绘结束必须把 GlBlendState 静态缓存复位回原版标准态，否则预乘程序留下的缓存
			// 会让随后原版程序每次 bind 都重下发 blendFunc → 冲掉原版自定义混合（vignette 乘法暗角变 alpha → 整屏黑）
			GodDomainShaders.restoreVanillaBlendCache();
			if (dbg("gl")) {
				System.out.println("[D66-GL] out " + glProbe() + " | openT=" + f3(openT) + " shader=" + useShader + " " + pxProbe());
			}
		}
	}

	// ------------------------------------------------------------------
	// 着色器管线 · 单座域
	// ------------------------------------------------------------------

	private static void drawCenterShader(double cx, double cy, double cz, double radius, Vec3d cam,
										 float time, boolean skyOnly, Camera camera, boolean pinnedShell) {
		double baseX = cx - cam.x;
		double baseY = cy - cam.y;
		double baseZ = cz - cam.z;
		// 1.20.64：目标半径直接用完整 R（不再用 strength / openT 缩放整座域 —— 开域过程改由三幕各自的进度控制）。
		double R = radius;
		boolean camInside = cameraInside(baseX, baseY, baseZ, R);

		int tHi = timeHi(time);
		int tLo = timeLo(time);
		int openByte = Math.max(0, Math.min(255, Math.round(openT * 255f)));
		// 1.20.64 三幕进度（纯 openT 函数，关域倒放自动严格反向）：
		float a1 = act1(openT);   // 幕 1：地面法阵径向铺开 0→1
		float a2 = act2(openT);   // 幕 2：穹顶自天顶垂落 0→1（仰角阈值 π/2 → 0）
		float a3 = act3(openT);   // 幕 3：收束成型 0→1（星芒 / 日冕 / 天顶金环 / 金烬 / 暗角 / 雾）
		int groundOpenByte = Math.max(0, Math.min(255, Math.round(a1 * 255f)));
		int domeOpenByte = Math.max(0, Math.min(255, Math.round(a2 * 255f)));
		int insideByte = camInside ? 255 : 0;
		// 1.20.64：穹顶外壳不透明度字节（dome.fsh 的 aShell）—— 域外/贴边界时外壳半透，不再是一堵 alpha=1 的墨黑墙。
		double camToCenter = Math.sqrt(baseX * baseX + baseY * baseY + baseZ * baseZ);
		int domeByte = domeShellByte(camToCenter - R, R, camInside);
		if (dbg("log") && (dbgTick++ % 45 == 0)) {
			System.out.println("[EON-DMG] in=" + camInside + " R=" + R + " base=" + baseX + "," + baseY + "," + baseZ
					+ " t=" + time + " tHi=" + tHi + " tLo=" + tLo + " openByte=" + openByte + " skyOnly=" + skyOnly + " GL=" + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER) + "/" + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION));
		}

		if (skyOnly) {
			// ---------- 全维度：天幕已改为「天空层」，这里不再画 ----------
			// 1.20.63 第 19 轮：实测全维度时天空像素的深度缓冲值是 0.9997569（本机神身上挂着的本体第 8 层鬼域壳在
			// 160 格左右写过深度），整屏 quad 贴 z=1 的 LEQUAL 必被挡掉 → q132/q133 s15 天幕不显示。
			// 不再和深度缓冲较劲：天幕改由 {@link #renderSkyLayer} 在 WorldRenderEvents.AFTER_SETUP
			// （原版清屏 + 天空之后、地形/实体之前）画成纯背景层 —— 之后画的地形/实体/粒子天然覆盖它，
			// 永远是「天空」，绝不可能盖住世界，也不需要任何深度技巧。
			return;
		}

		// 1.20.63：域外「整屏日食天幕 quad」已移除 —— 屏幕空间天幕会把同维度的旁观者整屏染成暗褐云雾（用户实机④）。
		// 域外只画世界空间的冠冕（地面盘 → 穹顶外壳 → 八道星芒 → 日冕 → 金烬），由深度测试正常遮挡。

		// 1.20.68：信标域（pinned）= 完整闭合球壳（上/下半球同一张无缝网格：赤道是一条连续的纬线环，没有平底圆盘、
		// 没有折线接缝）。域内是内壁墨金天幕（近壁渐隐，看得见世界）；域外是半透黑金球壳（远望/高空都是球体轮廓）。
		// 只属于半球穹顶的星芒尖塔 / 天顶金环 / 日冕 / 金烬不再叠加到球壳上。
		if (pinnedShell) {
			if (domeOpenByte > 0) {
				drawSphereBlock(baseX, baseY, baseZ, R, tHi, tLo, domeOpenByte, domeByte);
			}
			return;
		}

		// ---------- 1.20.72 回滚：随身域几何恢复 1.20.70 原黑金「上半球穹顶 + 脚底地面法阵片」（不再改成完整球/球∩地面交圆/悬空闭合壳） ----------
		// 幕 1 地面法阵（径向铺开）→ 幕 2 穹顶（自天顶垂落）；pinned 信标域仍走上方的闭合球壳分支。
		if (groundOpenByte > 0) {
			drawGroundBlock(baseX, baseY, baseZ, R, tHi, tLo, groundOpenByte, insideByte);
		}
		if (domeOpenByte > 0) {
			drawDomeBlock(baseX, baseY, baseZ, R, tHi, tLo, domeOpenByte, insideByte, false);
		}

		// ---------- 3) 八道星芒尖塔（域外是「从域界升起的尖塔」，域内是细金柱）—— 幕 3：自地面升起并点亮 ----------
		if (!dbg("nopil") && !dbg("onlydome") && a3 > 0.002f) {
			useProgram(GodDomainShaders::glow);
			blendAdd();
			Batch bb = beginTri();
			double halfW = Math.max(0.10, R * 0.0065);
			float rise = a3;
			int pilAlpha = Math.max(1, Math.min(255, Math.round(255f * Math.min(1f, rise * 1.25f))));
			for (int k = 0; k < 8; k++) {
				double a = k * (Math.PI / 4.0);
				double rs = GodDomainShape.radialAt(a);
				double x = baseX + Math.cos(a) * rs * R;
				double z = baseZ + Math.sin(a) * rs * R;
				double y = baseY;
				// r18：域外尖塔按星芒长短分高：长尖（0.985R）约 1.18R 高，戳出穹顶轮廓成冠冕尖；中尖 0.94R
				// 1.20.64：幕 3 从地面「长出来」（高度随之抬升）
				double pillarH = (camInside ? (R * 0.96) : (R * rs * 1.20)) * (0.10 + 0.90 * rise);
				double bw = camInside ? halfW : Math.max(0.14, R * 0.0105);
				double rx = Math.cos(a) * bw, rz = Math.sin(a) * bw;
				double tx = -Math.sin(a) * bw, tz = Math.cos(a) * bw;
				if (camInside) {
					emitBeamQuad(bb, x - tx, y, z - tz, x + tx, y, z + tz, pillarH, tHi, tLo, pilAlpha);
					emitBeamQuad(bb, x - rx, y, z - rz, x + rx, y, z + rz, pillarH, tHi, tLo, pilAlpha);
				} else {
					// 域外：两片交叉的三角尖塔（底宽 → 顶尖收束）
					emitSpireTri(bb, x - tx, y, z - tz, x + tx, y, z + tz, pillarH, tHi, tLo, pilAlpha);
					emitSpireTri(bb, x - rx, y, z - rz, x + rx, y, z + rz, pillarH, tHi, tLo, pilAlpha);
				}
			}
			drawTri(GodDomainShaders::glow);
		}

		// ---------- 4) 天顶金环（域内才画）—— 幕 3：由小到大展开 + 淡入 ----------
		if (camInside && !dbg("nohalo") && !dbg("onlydome") && a3 > 0.002f) {
			int haloAlpha = Math.max(1, Math.min(255, Math.round(32f * a3)));
			useProgram(GodDomainShaders::glow);
			blendAdd();
			Batch bb = beginTri();
			float hy = (float) (baseY + R * 0.60);
			float hr = (float) (R * (0.26 + 0.26 * a3));
			float hw = (float) (R * 0.075);
			float hx = (float) baseX, hz = (float) baseZ;
			for (int j = 0; j < HALO_SEGS; j++) {
				float a0 = (float) (j * 2.0 * Math.PI / HALO_SEGS);
				float a1h = (float) ((j + 1) * 2.0 * Math.PI / HALO_SEGS);
				float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
				float c1 = (float) Math.cos(a1h), s1 = (float) Math.sin(a1h);
				float u0 = (float) j / HALO_SEGS, u1 = (float) (j + 1) / HALO_SEGS;
				float x0i = hx + c0 * (hr - hw), z0i = hz + s0 * (hr - hw);
				float x0o = hx + c0 * (hr + hw), z0o = hz + s0 * (hr + hw);
				float x1i = hx + c1 * (hr - hw), z1i = hz + s1 * (hr - hw);
				float x1o = hx + c1 * (hr + hw), z1o = hz + s1 * (hr + hw);
				vtx(bb, x0i, hy, z0i, -1f, u0, 32, tHi, tLo, haloAlpha);
				vtx(bb, x0o, hy, z0o, 1f, u0, 32, tHi, tLo, haloAlpha);
				vtx(bb, x1o, hy, z1o, 1f, u1, 32, tHi, tLo, haloAlpha);
				vtx(bb, x0i, hy, z0i, -1f, u0, 32, tHi, tLo, haloAlpha);
				vtx(bb, x1o, hy, z1o, 1f, u1, 32, tHi, tLo, haloAlpha);
				vtx(bb, x1i, hy, z1i, -1f, u1, 32, tHi, tLo, haloAlpha);
			}
			drawTri(GodDomainShaders::glow);
		}

		// ---------- 4b) 落地闭合脉冲（1.20.64 幕 3 开场）：穹顶垂到地平线闭合的瞬间，一道金环沿域界（八芒轮廓外缘）扩散 ----------
		if (!dbg("nohalo") && !dbg("onlydome")) {
			float pk = clamp01((openT - (ACT2_END - 0.02f)) / 0.18f);
			if (pk > 0.001f && pk < 0.999f) {
				float pulseA = (float) Math.pow(Math.sin(Math.PI * pk), 0.8);
				int pa = Math.max(1, Math.min(255, Math.round(255f * pulseA)));
				useProgram(GodDomainShaders::glow);
				blendAdd();
				Batch bb = beginTri();
				float py0 = (float) (baseY + 0.02);
				double kk = 1.004 + 0.15 * pk;
				float hwid = 0.032f;
				for (int j = 0; j < HALO_SEGS; j++) {
					double a0 = j * 2.0 * Math.PI / HALO_SEGS;
					double a1p = (j + 1) * 2.0 * Math.PI / HALO_SEGS;
					double rs0 = GodDomainShape.radialAt(a0);
					double rs1 = GodDomainShape.radialAt(a1p);
					float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
					float c1 = (float) Math.cos(a1p), s1 = (float) Math.sin(a1p);
					float u0 = (float) j / HALO_SEGS, u1 = (float) (j + 1) / HALO_SEGS;
					float r00 = (float) (rs0 * R * kk), r01 = r00 * (1f - hwid), r02 = r00 * (1f + hwid);
					float r10 = (float) (rs1 * R * kk), r11 = r10 * (1f - hwid), r12 = r10 * (1f + hwid);
					float bx = (float) baseX, bz = (float) baseZ;
					vtx(bb, bx + c0 * r01, py0, bz + s0 * r01, -1f, u0, 32, tHi, tLo, pa);
					vtx(bb, bx + c0 * r02, py0, bz + s0 * r02, 1f, u0, 32, tHi, tLo, pa);
					vtx(bb, bx + c1 * r12, py0, bz + s1 * r12, 1f, u1, 32, tHi, tLo, pa);
					vtx(bb, bx + c0 * r01, py0, bz + s0 * r01, -1f, u0, 32, tHi, tLo, pa);
					vtx(bb, bx + c1 * r12, py0, bz + s1 * r12, 1f, u1, 32, tHi, tLo, pa);
					vtx(bb, bx + c1 * r11, py0, bz + s1 * r11, -1f, u1, 32, tHi, tLo, pa);
				}
				drawTri(GodDomainShaders::glow);
			}
		}

		// ---------- 5) 日冕霞光（域外：贴着穹顶轮廓的日冕金环 + 向天空外溢的柔光 + 放射日芒）—— 幕 3 淡入 ----------
		if (!camInside && !dbg("nocor") && !dbg("onlydome") && a3 > 0.002f) {
			useProgram(GodDomainShaders::glow);
			blendAdd();
			Batch bb = beginTri();
			float[] basis = cameraBasis(camera);
			// r18b：billboard 以穹顶底面中心 (baseY + 0.05R) 为中心、半宽 1.9R；shader 里日冕环画在 r=0.55（≈穹顶轮廓 R/1.9R），
// 且只画 p.y > 0 的上半环（下半环＝地下，不画，避免地平线下出现一圈「盘」）。
			float bcx = (float) baseX, bcy = (float) (baseY + R * 0.05), bcz = (float) baseZ;
			float s2 = (float) (R * 1.90);
			int coronaAlpha = Math.max(1, Math.min(255, Math.round(200f * a3)));
			emitBillboard(bb, bcx, bcy, bcz, basis[0], basis[1], basis[2], basis[3], basis[4], basis[5], s2,
					64, tHi, tLo, coronaAlpha);
			drawTri(GodDomainShaders::glow);
		}

		// ---------- 6) 粒子：金烬（1.20.62 r10：小而稀疏，沿域壁缓缓下坠，圆形柔边 billboard）—— 幕 3 淡入 ----------
		if (!dbg("noemb") && !dbg("onlydome") && a3 > 0.01f) {
			float[] basis = cameraBasis(camera);
			double camDist = Math.sqrt(baseX * baseX + baseY * baseY + baseZ * baseZ);
			if (camDist < R * 3.5 + 48.0) {
				useProgram(GodDomainShaders::soft);
				blendAdd();
				Batch bb = beginTri();
				for (int i = 0; i < EMBERS; i++) {
					float h1 = hash01(i * 3.17f + 1.3f);
					float h2 = hash01(i * 5.71f + 2.9f);
					float h3 = hash01(i * 9.13f + 0.7f);
					double a = h1 * Math.PI * 2.0 + time * 0.04 * (h2 - 0.5) + Math.sin(time * 0.4 + i) * 0.05;
					double rs = GodDomainShape.radialAt(a);
					double rr = (0.70 + 0.24 * h2) * rs * R;
					// 下坠：f 从 1 递减到 0（越低越接近地面），到底/到顶都淡出
					double f = 1.0 - frac(h3 + time * 0.016 * (0.55 + 0.9 * h1));
					double py = baseY + 0.20 + f * 0.82 * R;
					double px = baseX + Math.cos(a) * rr;
					double pz = baseZ + Math.sin(a) * rr;
					float fade = (float) Math.pow(Math.sin(Math.PI * f), 1.2);
					float flick = 0.55f + 0.45f * (float) Math.sin(time * (1.2 + 1.8 * h3) + i * 1.7);
					float size = (float) (0.075 + 0.13 * h2);
					float al = fade * flick * 0.55f * a3;
					emitSpark(bb, basis, px, py, pz, size, 1.00f, 0.74f, 0.30f, al);
				}
				drawTri(GodDomainShaders::soft);
			}
		}
	}

	/**
	 * 1.20.64：穹顶外壳不透明度字节（dome.fsh 的 aShell）。
	 *
	 * <ul>
	 *   <li>域外（gap = 相机到域心距离 − R &gt; 0）：单层 0.052 → 0.239（双面各叠一次 → 合成 0.10 → 0.42）。
	 *       刚出界几乎透明（R=128 的巨壳站在壳边不再糊满一屏墨黑），越远越浓保留黑金冠冕轮廓，但永远半透 → 世界透得出来。</li>
	 *   <li>域内（gap ≤ 0）：深处 1.0（域内暗金穹顶 1.20.63 观感不变）；贴近内壁 zone（≤10 格）内渐隐到 0.10 → 贴边往外看不是一堵黑墙。</li>
	 * </ul>
	 */
	private static int domeShellByte(double gap, double R, boolean camInside) {
		if (camInside) {
			double zone = Math.max(2.0, Math.min(10.0, R * 0.12));
			double t = Math.max(0.0, Math.min(1.0, (-gap) / zone));
			double s = t * t * (3.0 - 2.0 * t);
			double alpha = 0.10 + 0.90 * s;
			int b = 128 + (int) Math.round(Math.max(0.0, Math.min(1.0, (alpha - 0.10) / 0.90)) * 127.0);
			return Math.max(128, Math.min(255, b));
		}
		double span = Math.max(10.0, R * 0.22);
		double t = Math.max(0.0, Math.min(1.0, gap / span));
		double s = t * t * (3.0 - 2.0 * t);
		double target = 0.10 + (0.42 - 0.10) * s;               // 双面合成后的目标不透明度
		double surf = 1.0 - Math.sqrt(1.0 - target);            // 单层值：1-(1-surf)^2 = target
		int b = (int) Math.round(Math.max(0.0, Math.min(1.0, (surf - 0.04) / 0.22)) * 127.0);
		return Math.max(0, Math.min(127, b));
	}

	/**
	 * 穹顶域壁：不透明墨幕 + 熔金极光幕/符纹/裂纹（r11：域内先画、域外后画）。
	 *
	 * <p>1.20.64：{@code openByte} 改为「幕 2 自天顶垂落进度」字节（dome.fsh 用它在仰角上切阈值 elevMin = π/2·(1−p)，
	 * 未扫到的区域不画；扫过的下边界有一圈亮金流动幕沿）。</p>
	 */
	private static void drawDomeBlock(double baseX, double baseY, double baseZ, double R, int tHi, int tLo, int openByte, int insideByte, boolean writeDepth) {
		if (dbg("nodome")) {
			return;
		}
		useProgram(GodDomainShaders::dome);
		blendPremult();
		// 先把每环顶点位置算好（相机相对坐标），再按格发射两个三角形
		float[] px = DOME_PX;
		float[] py = DOME_PY;
		float[] pz = DOME_PZ;
		double Rgeo = R;
		for (int i = 0; i <= DOME_RINGS; i++) {
			double yy = DOME_SIN_E[i] * Rgeo;
			double rad = DOME_COS_E[i] * Rgeo;
			for (int j = 0; j <= DOME_SEGS; j++) {
				double rs = DOME_RS[j];
				int k = i * (DOME_SEGS + 1) + j;
				px[k] = (float) (baseX + DOME_COS_A[j] * rad * rs);
				py[k] = (float) (baseY + yy);
				pz[k] = (float) (baseZ + DOME_SIN_A[j] * rad * rs);
			}
		}
		// r17: 整个穹顶一次性装进自绘顶点批（自己的 VBO，绕开 Tessellator/Sodium 顶点写入内联 bug）
		Batch bb = beginTri();
		for (int i = 0; i < DOME_RINGS; i++) {
			float v0 = (float) i / DOME_RINGS;
			float v1 = (float) (i + 1) / DOME_RINGS;
			for (int j = 0; j < DOME_SEGS; j++) {
				int a = i * (DOME_SEGS + 1) + j;
				int b = a + 1;
				int c = a + (DOME_SEGS + 1);
				int d = c + 1;
				float u0 = (float) j / DOME_SEGS;
				float u1 = (float) (j + 1) / DOME_SEGS;
				vtx(bb, px[a], py[a], pz[a], u0, v0, tHi, tLo, openByte, insideByte);
				vtx(bb, px[c], py[c], pz[c], u0, v1, tHi, tLo, openByte, insideByte);
				vtx(bb, px[b], py[b], pz[b], u1, v0, tHi, tLo, openByte, insideByte);
				vtx(bb, px[b], py[b], pz[b], u1, v0, tHi, tLo, openByte, insideByte);
				vtx(bb, px[c], py[c], pz[c], u0, v1, tHi, tLo, openByte, insideByte);
				vtx(bb, px[d], py[d], pz[d], u1, v1, tHi, tLo, openByte, insideByte);
			}
		}
		drawTri(GodDomainShaders::dome);
	}

	/**
	 * 1.20.68 信标域球壳：完整闭合球（南纬 −90° → 北纬 +90° 一张经纬网格）。
	 *
	 * <ul>
	 *   <li>几何：{@link #SPHERE_RINGS} 环（纬度步长 ≈ 5.6°）× {@link #SPHERE_SEGS} 段经线；赤道正好落在第
	 *       RINGS/2 环上、相邻两环共用同一排顶点 → 上/下半球是同一条网格，不存在「上下半球拼缝」；经度 0→1 首尾同顶点
	 *       （顶点取 cos/sin，u 只作插值参数），片元里所有噪声都用 (cos ang, sin ang) 的周期坐标 → 赤道无缝、经线接缝无跳变。</li>
	 *   <li>深度：沿用外层 GL_LEQUAL + depthMask(false)（只测不写）＋ global disableCull → 域外远看能同时看到前后壳叠成半透球，
	 *       域内看到内壁、比球壳近的地形/实体/生物正常盖在上面（内部世界可见，不糊成黑幕）。</li>
	 *   <li>幕 2 进度字节 {@code openByte}：球壳自北极向下织出（vCut 1 → −0.05），织沿一圈亮金流苏；关域倒放自动收回。</li>
	 *   <li>壳不透明度字节 {@code shellByte}：同穹顶（域内深处 ≈1，贴内壁渐隐到 0.10；域外 0.04..0.26，双面叠加后 0.10..0.42）。</li>
	 * </ul>
	 */
	private static void drawSphereBlock(double baseX, double baseY, double baseZ, double R, int tHi, int tLo,
										int openByte, int shellByte) {
		if (dbg("nodome")) {
			return;
		}
		useProgram(GodDomainShaders::sphere);
		blendPremult();
		int rings = SPHERE_RINGS;
		int segs = SPHERE_SEGS;
		float[] px = SPHERE_PX;
		float[] py = SPHERE_PY;
		float[] pz = SPHERE_PZ;
		for (int i = 0; i <= rings; i++) {
			double sy = SPHERE_SY[i];
			double cr = SPHERE_CR[i];
			for (int j = 0; j <= segs; j++) {
				int k = i * (segs + 1) + j;
				px[k] = (float) (baseX + SPHERE_COS_A[j] * cr * R);
				py[k] = (float) (baseY + sy * R);
				pz[k] = (float) (baseZ + SPHERE_SIN_A[j] * cr * R);
			}
		}
		Batch bb = beginTri();
		for (int i = 0; i < rings; i++) {
			float v0 = (float) i / rings;
			float v1 = (float) (i + 1) / rings;
			for (int j = 0; j < segs; j++) {
				int a = i * (segs + 1) + j;
				int b = a + 1;
				int c = a + (segs + 1);
				int d = c + 1;
				float u0 = (float) j / segs;
				float u1 = (float) (j + 1) / segs;
				vtx(bb, px[a], py[a], pz[a], u0, v0, tHi, tLo, openByte, shellByte);
				vtx(bb, px[c], py[c], pz[c], u0, v1, tHi, tLo, openByte, shellByte);
				vtx(bb, px[b], py[b], pz[b], u1, v0, tHi, tLo, openByte, shellByte);
				vtx(bb, px[b], py[b], pz[b], u1, v0, tHi, tLo, openByte, shellByte);
				vtx(bb, px[c], py[c], pz[c], u0, v1, tHi, tLo, openByte, shellByte);
				vtx(bb, px[d], py[d], pz[d], u1, v1, tHi, tLo, openByte, shellByte);
			}
		}
		drawTri(GodDomainShaders::sphere);
	}

	/**
	 * 地面法阵：八芒神冕金带 + 旋转符阵（不透明墨底 + 金线）。深度测试 LEQUAL、不写深度；只叠在比它远的像素上。
	 *
	 * <p>1.20.64：{@code openByte} 改为「幕 1 脚底起阵径向铺开进度」字节（ground.fsh 用它在半径上切 reveal 半径
	 * rr = mix(0.035R, 1.22R, p)，rr 以内才画、已铺开区域由内向外点亮，rr 处有一道亮金波前光环）。
	 * </p>
	 */
	private static void drawGroundBlock(double baseX, double baseY, double baseZ, double R,
										int tHi, int tLo, int openByte, int insideByte) {
		if (dbg("noground") || dbg("onlydome")) {
			return;
		}
		useProgram(GodDomainShaders::ground);
		blendPremult();
		// 1.20.63：深度测试已恢复（见 render()）：地面只叠在比它远的地形/实体上（正确遮挡）。
		// 1.20.72 回滚：地面法阵恢复为「以域心/玩家脚底为圆心、完整半径 R × GROUND_EXT 的地面片」，
		// 平面固定在脚底高度 +GROUND_Y_OFFSET（原 1.20.70 表现，不做地面探测、不做球∩地面交圆）。
		float gy = (float) baseY + GROUND_Y_OFFSET;
		float eR = (float) (R * GROUND_EXT);
		float gx = (float) baseX;
		float gz = (float) baseZ;
		float step = 2f * eR / GROUND_N;
		float invR = (float) (1.0 / R);
		// r17: 整张地面一次性装进自绘顶点批
		// r18: vCol.a = 域内外标记（域外把内部符阵压暗，只留边界金带 → 不再是「金盘子」，而是冠冕底座的墨玉盘+金边）
		// 1.20.63：UV0 = 相对「域心」的平面坐标 (x−cx)/sealR、(z−cz)/sealR（1.20.62 误用相机相对坐标 → 相机不在域心时
		// 符阵整体平移、r>1.16 的圆盘裁切也错位 → 高空俯视呈现「方形大平板 + 锯齿星线」）。
		Batch bb = beginTri();
		for (int iz = 0; iz < GROUND_N; iz++) {
			for (int ix = 0; ix < GROUND_N; ix++) {
				float lx0 = -eR + step * ix, lx1 = lx0 + step;
				float lz0 = -eR + step * iz, lz1 = lz0 + step;
				vtx(bb, gx + lx0, gy, gz + lz0, lx0 * invR, lz0 * invR, tHi, tLo, openByte, insideByte);
				vtx(bb, gx + lx0, gy, gz + lz1, lx0 * invR, lz1 * invR, tHi, tLo, openByte, insideByte);
				vtx(bb, gx + lx1, gy, gz + lz0, lx1 * invR, lz0 * invR, tHi, tLo, openByte, insideByte);
				vtx(bb, gx + lx1, gy, gz + lz0, lx1 * invR, lz0 * invR, tHi, tLo, openByte, insideByte);
				vtx(bb, gx + lx0, gy, gz + lz1, lx0 * invR, lz1 * invR, tHi, tLo, openByte, insideByte);
				vtx(bb, gx + lx1, gy, gz + lz1, lx1 * invR, lz1 * invR, tHi, tLo, openByte, insideByte);
			}
		}
		// 1.20.64：与方块顶面只差 4mm，远距离掠射角可能落进同一深度量化格 → 画地面时开 GL_POLYGON_OFFSET_FILL，
		// 负偏移把地面深度稍拉近相机（≈1 像素深度当量），保证压过共面的方块顶面、不 z-fighting；
		// 画完立即还原，不影响穹顶 / 金柱 / 实体 / 后续帧。仍走 LEQUAL 深度测试，不写深度（depthMask 在外层为 false）。
		org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL);
		org.lwjgl.opengl.GL11.glPolygonOffset(-1.0f, -2.0f);
		try {
			drawTri(GodDomainShaders::ground);
		} finally {
			org.lwjgl.opengl.GL11.glPolygonOffset(0.0f, 0.0f);
			org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL);
		}
	}

	/**
	 * 全维度天幕 · 天空层（1.20.63 第 19 轮）。
	 *
	 * <p>由 {@link DomainRender} 在 {@code WorldRenderEvents.AFTER_SETUP} 调用 —— 此刻原版已经清屏并画完天空，
	 * 地形 / 实体 / 粒子 / 云还没画。这里关深度测试铺一张整屏天幕 quad（不改深度缓冲），
	 * 随后地形与实体照常画在上面 → 天幕永远只在「天空像素」里露出来，世界完整可见。</p>
	 *
	 * <p>只对「身处全维度天幕之内」（本地神的随身域球内）的玩家生效；域外旁观者不画。</p>
	 */
	public static void renderSkyLayer(WorldRenderContext context, List<Center> centers, float strength) {
		dbgSkyP = -1f;
		if (!GodDomainShaders.ready() || dbg("nosky")) {
			return;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		ClientWorld world = client.world;
		if (world == null || openT <= 0.004f) {
			return;
		}
		// 1.20.64：关域倒放期间（centers 已空、strength 已归零）用冻结的最后一座域继续画天幕，让它随 openT 一起退场
		boolean fadeMode = centers.isEmpty();
		if (fadeMode) {
			if (!fadeValid || !fadeSky) {
				return;
			}
		} else if (!DomainClientState.fullDimension() || strength <= 0.05f) {
			return;
		}
		Vec3d cam = context.camera().getPos();
		float tickDelta = context.tickDelta();
		boolean inside = false;
		// 1.20.65：天空法阵的锚点 = 神域拥有者（随身域中心，与域心同一条平滑坐标 renderCenter → 神的 getLerpedPos(tickDelta) / 客机缓动 rx,ry,rz）
		double ownerX = fadeX, ownerY = fadeY, ownerZ = fadeZ;
		if (fadeMode) {
			double dx = fadeX - cam.x, dy = fadeY - cam.y, dz = fadeZ - cam.z;
			inside = dx * dx + dy * dy + dz * dz <= fadeR * fadeR;
		} else {
			for (Center c : centers) {
				if (c.pinned) {
					continue;
				}
				double[] p = renderCenter(c, client, tickDelta);
				double dx = p[0] - cam.x, dy = p[1] - cam.y, dz = p[2] - cam.z;
				double r = c.visualRadius();
				if (dx * dx + dy * dy + dz * dz <= r * r) {
					inside = true;
					ownerX = p[0];
					ownerY = p[1];
					ownerZ = p[2];
					break;
				}
			}
		}
		if (!inside) {
			return;
		}
		int fbW = Math.max(1, client.getWindow().getFramebufferWidth());
		int fbH = Math.max(1, client.getWindow().getFramebufferHeight());
		float asp = Math.max(1.0f, Math.min(2.6f, (float) fbW / (float) fbH));
		int openByte = Math.max(0, Math.min(255, Math.round(openT * 255f)));
		if (openByte <= 0) {
			return;
		}
		long now = System.nanoTime();
		float time = (float) ((now % 36_000_000_000_000L) / 1.0e9);
		int tHi = timeHi(time);
		int tLo = timeLo(time);
		if (dbg("gl")) {
			System.out.println("[D66-GL] skyIn " + glProbe() + " | openT=" + f3(openT) + " fade=" + fadeMode);
		}
		try {
			RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
			RenderSystem.disableDepthTest();
			RenderSystem.depthMask(false);
			RenderSystem.disableCull();
			drawSkyQuad(asp, tHi, tLo, openByte, 255);
			// 1.20.65：世界空间「天空法阵」—— 悬在神域拥有者头顶正上方（AFTER_SETUP 天空层：仍关深度、不写深度 → 之后地形/建筑正常遮挡）
			drawSkyArray(context, ownerX, ownerY, ownerZ, cam, time, tHi, tLo);
		} catch (Throwable t) {
			GodDomainShaders.markBroken(t);
		} finally {
			RenderSystem.depthMask(true);
			RenderSystem.enableDepthTest();
			RenderSystem.enableCull();
			RenderSystem.disableBlend();
			RenderSystem.defaultBlendFunc();
			RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
			// 1.20.66：天空层（预乘 sky 程序）画完同样复位混合缓存，见 GodDomainShaders.restoreVanillaBlendCache()
			GodDomainShaders.restoreVanillaBlendCache();
			if (dbg("gl")) {
				System.out.println("[D66-GL] skyOut " + glProbe() + " | openT=" + f3(openT));
			}
		}
	}

	/** 整屏天幕 quad：Position 直接写 NDC（sky vsh 不用矩阵），z=0（调用方关深度测试，纯背景层）。 */
	private static void drawSkyQuad(float asp, int tHi, int tLo, int openByte, int styleByte) {
		useProgram(GodDomainShaders::sky);
		blendPremult();
		Batch bb = beginTri();
		// 1.20.63 第 19 轮：天空层由调用方关深度测试铺底（NDC z=0），不再依赖深度缓冲里有什么。
		vtxNdc(bb, -1f, -1f, 0f, -asp, -1f, tHi, tLo, openByte, styleByte);
		vtxNdc(bb, 1f, -1f, 0f, asp, -1f, tHi, tLo, openByte, styleByte);
		vtxNdc(bb, 1f, 1f, 0f, asp, 1f, tHi, tLo, openByte, styleByte);
		vtxNdc(bb, -1f, -1f, 0f, -asp, -1f, tHi, tLo, openByte, styleByte);
		vtxNdc(bb, 1f, 1f, 0f, asp, 1f, tHi, tLo, openByte, styleByte);
		vtxNdc(bb, -1f, 1f, 0f, -asp, 1f, tHi, tLo, openByte, styleByte);
		drawTri(GodDomainShaders::sky);
	}

	// ------------------------------------------------------------------
	// 1.20.65：全维度 · 世界空间「天空法阵」（悬在神域拥有者头顶正上方）
	// ------------------------------------------------------------------

	/**
	 * 1.20.65：世界空间「天空法阵」—— 全维度天幕下悬在神域拥有者头顶正上方的巨大水平法阵盘。
	 *
	 * <p>美术直接复用地面法阵（eon_domain_ground.fsh / {@link GodDomainShaders#ground}）：八芒神冕星形 + 同心符环 + 旋转符阵 +
	 * 流纹，黑金配色；{@code insideByte = 255} → ins=1 → 内部符阵全亮；{@code pByte} 走 ground.fsh 的径向铺开
	 * （rr = mix(0.035R, 1.22R, P)），openT 到 1 时 P=1 → rr=1.22、done=1、lit=1 → 完整法阵终态
	 * （缓呼吸 breath、rotA/rotB 符阵旋转都在 shader 里，与地面终态同一套曲线）。</p>
	 *
	 * <p>几何：以拥有者 (ox, oy, oz) 为轴的水平圆盘，圆心 {@code (ox, oy + SKY_ARRAY_HEIGHT, oz)}；
	 * 顶点 = 世界坐标 − 相机坐标，先经 {@link #vtx} 乘 XFORM（相机视图旋转矩阵）再做 PROJ 透视投影
	 * （与 render() 里地面/穹顶同一口径；顶点是相机相对坐标）。调用方（{@link #renderSkyLayer}）此刻已关深度测试、
	 * 关背面剔除、depthMask(false) —— 从下往上看、从上往下看都可见盘面（不靠绕序/剔除）；不写深度 → 之后画的地形/建筑
	 * 照常盖在它上面（只在天空像素里露出来）。</p>
	 *
	 * <p>绕自身圆心缓速旋转：把 shader 的平面 UV 预旋一个 spin 角（世界 XZ 平面内），盘面网格本身保持轴对齐。
	 * 拥有者位置由调用方用 {@link #renderCenter}（神的 getLerpedPos(tickDelta) / 客机缓动 rx,ry,rz）传入 → 逐帧平滑跟随。</p>
	 */
	private static void drawSkyArray(WorldRenderContext context, double ox, double oy, double oz, Vec3d cam, float time, int tHi, int tLo) {
		if (dbg("noskyarr") || dbg("noground") || dbg("onlydome")) {
			return;
		}
		float p = (openT - SKY_ARRAY_REVEAL_FROM) / (1.0f - SKY_ARRAY_REVEAL_FROM);
		if (p <= 0.004f) {
			dbgSkyP = 0f;
			return;
		}
		p = Math.min(1.0f, p);
		// 展开/收拢缓入缓出（关域倒放时 openT 1→0，法阵沿同一条曲线由外向内收拢回圆心）
		float ps = p * p * (3.0f - 2.0f * p);
		dbgSkyAx = ox;
		dbgSkyAy = oy + SKY_ARRAY_HEIGHT;
		dbgSkyAz = oz;
		dbgSkyP = ps;
		int pByte = Math.max(1, Math.min(255, Math.round(ps * 255.0f)));
		// AFTER_SETUP 阶段 render() 还没跑：这里自己把本帧的视图/投影矩阵重新设好（同 render() 口径）
		if (!prepareWorldMatrices(context)) {
			return;
		}
		float gx = (float) (ox - cam.x);
		float gy = (float) (oy + SKY_ARRAY_HEIGHT - cam.y);
		float gz = (float) (oz - cam.z);
		float R = (float) SKY_ARRAY_RADIUS;
		float eR = R * GROUND_EXT;
		// 1.20.68：天空法阵用独立网格 SKY_ARRAY_N（地面法阵仍用 GROUND_N=40，互不影响）
		float step = 2.0f * eR / SKY_ARRAY_N;
		float invR = 1.0f / R;
		float spin = time * SKY_ARRAY_SPIN;
		float cs = (float) Math.cos(spin);
		float sn = (float) Math.sin(spin);
		int insideByte = 255;
		useProgram(GodDomainShaders::ground);
		blendPremult();
		Batch bb = beginTri();
		for (int iz = 0; iz < SKY_ARRAY_N; iz++) {
			for (int ix = 0; ix < SKY_ARRAY_N; ix++) {
				float lx0 = -eR + step * ix, lx1 = lx0 + step;
				float lz0 = -eR + step * iz, lz1 = lz0 + step;
				skyArrayVert(bb, gx + lx0, gy, gz + lz0, lx0, lz0, invR, cs, sn, tHi, tLo, pByte, insideByte);
				skyArrayVert(bb, gx + lx0, gy, gz + lz1, lx0, lz1, invR, cs, sn, tHi, tLo, pByte, insideByte);
				skyArrayVert(bb, gx + lx1, gy, gz + lz0, lx1, lz0, invR, cs, sn, tHi, tLo, pByte, insideByte);
				skyArrayVert(bb, gx + lx1, gy, gz + lz0, lx1, lz0, invR, cs, sn, tHi, tLo, pByte, insideByte);
				skyArrayVert(bb, gx + lx0, gy, gz + lz1, lx0, lz1, invR, cs, sn, tHi, tLo, pByte, insideByte);
				skyArrayVert(bb, gx + lx1, gy, gz + lz1, lx1, lz1, invR, cs, sn, tHi, tLo, pByte, insideByte);
			}
		}
		drawTri(GodDomainShaders::ground);
	}

	private static void skyArrayVert(Batch bb, float x, float y, float z, float lx, float lz, float invR,
									 float cs, float sn, int tHi, int tLo, int pByte, int insideByte) {
		// 平面 UV 绕域心旋转（天顶轴）：u = (cs·lx + sn·lz)/R，v = (−sn·lx + cs·lz)/R
		float u = (cs * lx + sn * lz) * invR;
		float v = (-sn * lx + cs * lz) * invR;
		vtx(bb, x, y, z, u, v, tHi, tLo, pByte, insideByte);
	}

	/**
	 * 1.20.65：在任意渲染事件里（如 AFTER_SETUP 天空层）重建本帧世界空间自绘用的 XFORM / PROJ。
	 * 口径与 {@link #render} 完全一致：ProjMat = {@code context.projectionMatrix()}；
	 * XFORM = {@code context.matrixStack()} 的位置矩阵（含相机旋转），若取不到或为单位阵则按相机 yaw/pitch 兜底构造。
	 */
	private static boolean prepareWorldMatrices(WorldRenderContext context) {
		Matrix4f proj;
		Matrix4f ctxM = null;
		try {
			proj = context.projectionMatrix();
			if (context.matrixStack() != null) {
				ctxM = context.matrixStack().peek().getPositionMatrix();
			}
		} catch (Throwable t) {
			return false;
		}
		if (proj == null) {
			return false;
		}
		PROJ.set(proj);
		if (ctxM != null && !isIdentity(ctxM)) {
			XFORM.set(ctxM);
		} else {
			Camera cam = context.camera();
			XFORM.set(new Matrix4f()
					.rotateX((float) Math.toRadians(cam.getPitch()))
					.rotateY((float) Math.toRadians(cam.getYaw() + 180f)));
		}
		preMv = true;
		return true;
	}

	// ------------------------------------------------------------------
	// 屏幕暗角层（黑色 alpha：中心 0 → 边缘 ~0.65；k→0 淡出）
	// ------------------------------------------------------------------

	private static void drawVignette(float style, float k) {
		// 屏幕空间后处理（NDC z=0）：临时关深度测试画完立刻恢复 —— 不影响世界空间几何的深度遮挡。
		RenderSystem.disableDepthTest();
		try {
			useProgram(GodDomainShaders::overlay);
			blendAlpha();
			int kByte = Math.max(0, Math.min(255, Math.round(k * 255f)));
			int sByte = Math.max(0, Math.min(255, Math.round(style)));
			Batch bb = beginTri();
			vtxNdc(bb, -1f, -1f, 0f, -1f, -1f, kByte, sByte, 0, 255);
			vtxNdc(bb, 1f, -1f, 0f, 1f, -1f, kByte, sByte, 0, 255);
			vtxNdc(bb, 1f, 1f, 0f, 1f, 1f, kByte, sByte, 0, 255);
			vtxNdc(bb, -1f, -1f, 0f, -1f, -1f, kByte, sByte, 0, 255);
			vtxNdc(bb, 1f, 1f, 0f, 1f, 1f, kByte, sByte, 0, 255);
			vtxNdc(bb, -1f, 1f, 0f, -1f, 1f, kByte, sByte, 0, 255);
			drawTri(GodDomainShaders::overlay);
		} finally {
			RenderSystem.enableDepthTest();
			org.lwjgl.opengl.GL11.glDepthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
		}
	}

	/**
	 * 本帧该域的圆心（渲染用）。
	 *
	 * <p>1.20.63：随身域（本地神的、未锚定的域）圆心在渲染期用 {@code player.getLerpedPos(tickDelta)}
	 * 取「上一 tick → 当前 tick」的插值脚底位置 —— 与 {@code Camera.getPos()} 同一条插值，
	 * 创造飞行上下/水平移动时域心与镜头逐帧锁死，不再一帧一个 tick 台阶（1.20.62 是在 tick 里把 rx/ry/rz 硬钉成
	 * player.getX()，渲染时相机却用插值位置 → 一顿一顿像 TP）。锚定域保持静止（用 tick 缓动后的 rx/ry/rz）。</p>
	 */
	private static double[] renderCenter(Center c, MinecraftClient client, float tickDelta) {
		if (c.followLocal && client.player != null) {
			Vec3d lp = client.player.getLerpedPos(tickDelta);
			return new double[]{lp.x, lp.y, lp.z};
		}
		return new double[]{c.rx, c.ry, c.rz};
	}

	// ------------------------------------------------------------------
	// 降级路径汇总
	// ------------------------------------------------------------------

	private static void drawFallbackAll(List<Center> centers, boolean useFade, Vec3d cam, float time,
										boolean fullDimension, ClientWorld world, float strength, Camera camera) {
		RenderSystem.setShader(net.minecraft.client.render.GameRenderer::getPositionColorProgram);
		RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
		int n = useFade ? 1 : centers.size();
		MinecraftClient fbClient = MinecraftClient.getInstance();
		float fbDelta = fbClient != null ? fbClient.getTickDelta() : 1.0f;
		for (int i = 0; i < n; i++) {
			Center c = useFade ? null : centers.get(i);
			double cx, cy, cz, R;
			boolean pinned;
			if (useFade) {
				cx = fadeX;
				cy = fadeY;
				cz = fadeZ;
				R = fadeR;
				pinned = false;
			} else {
				double[] p = renderCenter(c, fbClient, fbDelta);
				cx = p[0];
				cy = p[1];
				cz = p[2];
				R = c.visualRadius();
				pinned = c.pinned;
			}
			boolean sky = fullDimension && !pinned;
			if (sky) {
				// 1.20.63 第 19 轮：全维度天幕只在天空层（AFTER_SETUP）由主着色器管线铺底；
				// 降级路径在 RETURN 画整屏 quad 会盖住世界，这里直接跳过。
				continue;
			}
			GodDomainFallback.drawCenter(cx - cam.x, cy - cam.y, cz - cam.z, R, time, openT, sky, camera,
					fullDimension);
		}
	}

	// ------------------------------------------------------------------
	// 顶点缓冲 / 混合状态（原版 Tessellator 通路）
	// ------------------------------------------------------------------

	// ------------------------------------------------------------------
	// 顶点缓冲（1.20.62 r17：自绘 VBO，不再走原版 Tessellator / BufferBuilder）
	//
	// Sodium 0.5.13 在场时，BufferBuilder 的顶点写入被它的 "intrinsics / fastDelegate" 接管，
	// 每帧累积写到约 1500 顶点之后 UV/Color 属性会全变成 0（q114 实测：穹顶上半截 vUv/vCol 全 0 → 纯黑，
	// 而位置属性正常 → 纯色测试 shader 能铺满整屏）。原版 Tessellator 通路因此不可靠。
	// 这里自己建 VAO/VBO，直接 glBufferData + glDrawArrays，属性布局固定：
	//   loc(Position) 3f | loc(UV0) 2f | loc(Color) 4f（已归一化的 0..1），stride 36 字节。
	// ------------------------------------------------------------------

	private static final class Batch {
		float[] d = new float[9 * 1024];
		int n;

		void add(float x, float y, float z, float u, float v, float r, float g, float b, float a) {
			int i = n * 9;
			if (i + 9 > d.length) {
				d = java.util.Arrays.copyOf(d, d.length * 2);
			}
			d[i] = x; d[i + 1] = y; d[i + 2] = z;
			d[i + 3] = u; d[i + 4] = v;
			d[i + 5] = r; d[i + 6] = g; d[i + 7] = b; d[i + 8] = a;
			n++;
		}
	}

	private static final Batch BATCH = new Batch();
	private static final Matrix4f XFORM_ID = new Matrix4f();
	private static int eonVao = -1;
	private static int eonVbo = -1;
	private static java.nio.FloatBuffer eonVbuf;
	/** attribute location 按 glRef 缓存（-2 = 未解析哨兵；location 合法可为 -1）。 */
	private static int eonGlRef = -1;
	private static int eonLp = -2;
	private static int eonLu = -2;
	private static int eonLc = -2;

	private static void useProgram(Supplier<ShaderProgram> s) {
		GodDomainShaders.forceBind();
		RenderSystem.setShader(s);
	}

	private static Batch beginTri() {
		BATCH.n = 0;
		return BATCH;
	}

	/** 相机空间顶点：经 XFORM（视图旋转矩阵）预乘，shader 的 ModelViewMat 固定给单位阵。 */
	private static void vtx(Batch bb, float x, float y, float z, float u, float v, int r, int g, int b, int a) {
		Matrix4f m = XFORM;
		float tx = m.m00() * x + m.m10() * y + m.m20() * z + m.m30();
		float ty = m.m01() * x + m.m11() * y + m.m21() * z + m.m31();
		float tz = m.m02() * x + m.m12() * y + m.m22() * z + m.m32();
		bb.add(tx, ty, tz, u, v, r / 255f, g / 255f, b / 255f, a / 255f);
	}

	/** 屏幕空间顶点（NDC 直出，sky / overlay 用）：不经任何矩阵。 */
	private static void vtxNdc(Batch bb, float x, float y, float z, float u, float v, int r, int g, int b, int a) {
		bb.add(x, y, z, u, v, r / 255f, g / 255f, b / 255f, a / 255f);
	}

	/** 把当前批画出去：绑定我们的程序 + VAO/VBO，直传矩阵 uniform，glDrawArrays。 */
	private static void drawTri(Supplier<ShaderProgram> sup) {
		Batch bb = BATCH;
		if (bb.n == 0) {
			return;
		}
		ShaderProgram prog = sup.get();
		if (prog == null) {
			bb.n = 0;
			return;
		}
		// 1) MC 程序绑定：1.20.69 起每次 draw 前都清一次静态绑定缓存（生产环境里 Iris/Sodium/其他模组
// 直接 glUseProgram 但不会更新 activeProgramGlRef；不清的话 prog.bind() 会误判「已绑定」而跳过 glUseProgram，
// 几何/矩阵落到别人的程序里 → 整屏黑/画面抽风）。之前只在 useProgram() 里清，且生产反射失效形同空操作。
		GodDomainShaders.forceBind();
		prog.bind();
		// 2) 矩阵 uniform 我们自己传：ModelViewMat = 单位阵（顶点已在 Java 侧乘过 XFORM），ProjMat = 当前投影
		if (prog.modelViewMat != null && prog.modelViewMat.getLocation() != -1) {
			prog.modelViewMat.set(XFORM_ID);
			prog.modelViewMat.upload();
		}
		if (prog.projectionMat != null && prog.projectionMat.getLocation() != -1) {
			prog.projectionMat.set(PROJ);
			prog.projectionMat.upload();
		}
		// 3) 自己的 VAO / VBO
		if (eonVao < 0) {
			eonVao = org.lwjgl.opengl.GL30.glGenVertexArrays();
			eonVbo = org.lwjgl.opengl.GL15.glGenBuffers();
		}
		int count = bb.n * 9;
		if (eonVbuf == null || eonVbuf.capacity() < count) {
			eonVbuf = org.lwjgl.BufferUtils.createFloatBuffer(Math.max(count, 9 * 4096));
		}
		eonVbuf.clear();
		eonVbuf.put(bb.d, 0, count);
		eonVbuf.flip();
		org.lwjgl.opengl.GL30.glBindVertexArray(eonVao);
		org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, eonVbo);
		org.lwjgl.opengl.GL15.glBufferData(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, eonVbuf, org.lwjgl.opengl.GL15.GL_STREAM_DRAW);
		int glRef = prog.getGlRef();
		int lp, lu, lc;
		if (glRef == eonGlRef && eonLp != -2) {
			lp = eonLp;
			lu = eonLu;
			lc = eonLc;
		} else {
			lp = org.lwjgl.opengl.GL20.glGetAttribLocation(glRef, "Position");
			lu = org.lwjgl.opengl.GL20.glGetAttribLocation(glRef, "UV0");
			lc = org.lwjgl.opengl.GL20.glGetAttribLocation(glRef, "Color");
			eonGlRef = glRef;
			eonLp = lp;
			eonLu = lu;
			eonLc = lc;
		}
		int stride = 9 * 4;
		if (lp >= 0) {
			org.lwjgl.opengl.GL20.glEnableVertexAttribArray(lp);
			org.lwjgl.opengl.GL20.glVertexAttribPointer(lp, 3, org.lwjgl.opengl.GL11.GL_FLOAT, false, stride, 0L);
		}
		if (lu >= 0) {
			org.lwjgl.opengl.GL20.glEnableVertexAttribArray(lu);
			org.lwjgl.opengl.GL20.glVertexAttribPointer(lu, 2, org.lwjgl.opengl.GL11.GL_FLOAT, false, stride, 12L);
		}
		if (lc >= 0) {
			org.lwjgl.opengl.GL20.glEnableVertexAttribArray(lc);
			org.lwjgl.opengl.GL20.glVertexAttribPointer(lc, 4, org.lwjgl.opengl.GL11.GL_FLOAT, false, stride, 20L);
		}
		org.lwjgl.opengl.GL11.glDrawArrays(org.lwjgl.opengl.GL11.GL_TRIANGLES, 0, bb.n);
		if (lp >= 0) { org.lwjgl.opengl.GL20.glDisableVertexAttribArray(lp); }
		if (lu >= 0) { org.lwjgl.opengl.GL20.glDisableVertexAttribArray(lu); }
		if (lc >= 0) { org.lwjgl.opengl.GL20.glDisableVertexAttribArray(lc); }
		org.lwjgl.opengl.GL30.glBindVertexArray(0);
		org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, 0);
		bb.n = 0;
	}

	/**
	 * 1.20.1 的 ShaderProgram.bind() → apply() 会按 JSON blend 下发 GlBlendState（带静态去重缓存）。
	 * 这里先显式设一遍 GL 混合（不依赖缓存），再把缓存清空，保证随后 bind() 一定按 JSON 同一组值重新下发。
	 */
	private static void blendPremult() {
		GodDomainShaders.resetBlendCache();
		RenderSystem.enableBlend();
		RenderSystem.blendFuncSeparate(com.mojang.blaze3d.platform.GlStateManager.SrcFactor.ONE,
				com.mojang.blaze3d.platform.GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA,
				com.mojang.blaze3d.platform.GlStateManager.SrcFactor.ONE,
				com.mojang.blaze3d.platform.GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA);
	}

	private static void blendAdd() {
		GodDomainShaders.resetBlendCache();
		RenderSystem.enableBlend();
		RenderSystem.blendFuncSeparate(com.mojang.blaze3d.platform.GlStateManager.SrcFactor.ONE,
				com.mojang.blaze3d.platform.GlStateManager.DstFactor.ONE,
				com.mojang.blaze3d.platform.GlStateManager.SrcFactor.ONE,
				com.mojang.blaze3d.platform.GlStateManager.DstFactor.ONE);
	}

	private static void blendAlpha() {
		GodDomainShaders.resetBlendCache();
		RenderSystem.enableBlend();
		RenderSystem.blendFuncSeparate(com.mojang.blaze3d.platform.GlStateManager.SrcFactor.SRC_ALPHA,
				com.mojang.blaze3d.platform.GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA,
				com.mojang.blaze3d.platform.GlStateManager.SrcFactor.ONE,
				com.mojang.blaze3d.platform.GlStateManager.DstFactor.ZERO);
	}

	// ------------------------------------------------------------------
	// 顶点属性编码
	// ------------------------------------------------------------------

	private static int timeHi(float time) {
		float p = (time % 16f) / 16f;
		return Math.min(255, (int) (p * 255f));
	}

	private static int timeLo(float time) {
		float p = (time % 16f) / 16f;
		float f = p * 255f;
		return Math.min(255, (int) ((f - (int) f) * 255f));
	}

	/** 相机朝向 billboard 四边形（uv ∈ [-1,1]²），style 字节写在 r 通道（glow 用）。 */
	private static void emitBillboard(Batch bb, float cx, float cy, float cz,
									  float rx, float ry, float rz, float ux, float uy, float uz, float s,
									  int styleByte, int tHi, int tLo, int alphaByte) {
		vtx(bb, cx - rx * s - ux * s, cy - ry * s - uy * s, cz - rz * s - uz * s, -1f, -1f, styleByte, tHi, tLo, alphaByte);
		vtx(bb, cx + rx * s - ux * s, cy + ry * s - uy * s, cz + rz * s - uz * s, 1f, -1f, styleByte, tHi, tLo, alphaByte);
		vtx(bb, cx + rx * s + ux * s, cy + ry * s + uy * s, cz + rz * s + uz * s, 1f, 1f, styleByte, tHi, tLo, alphaByte);
		vtx(bb, cx - rx * s - ux * s, cy - ry * s - uy * s, cz - rz * s - uz * s, -1f, -1f, styleByte, tHi, tLo, alphaByte);
		vtx(bb, cx + rx * s + ux * s, cy + ry * s + uy * s, cz + rz * s + uz * s, 1f, 1f, styleByte, tHi, tLo, alphaByte);
		vtx(bb, cx - rx * s + ux * s, cy - ry * s + uy * s, cz - rz * s + uz * s, -1f, 1f, styleByte, tHi, tLo, alphaByte);
	}

	/** 光柱竖片：底边两点 → 向上 pillarH，uv.x=-1/+1，uv.y=0→1（style 0）。 */
	private static void emitBeamQuad(Batch bb, double x0, double y0, double z0,
									 double x1, double y1, double z1, double h, int tHi, int tLo, int alphaByte) {
		float top = (float) (y0 + h);
		float fx0 = (float) x0, fy0 = (float) y0, fz0 = (float) z0;
		float fx1 = (float) x1, fy1 = (float) y1, fz1 = (float) z1;
		vtx(bb, fx0, fy0, fz0, -1f, 0f, 0, tHi, tLo, alphaByte);
		vtx(bb, fx1, fy1, fz1, 1f, 0f, 0, tHi, tLo, alphaByte);
		vtx(bb, fx1, top, fz1, 1f, 1f, 0, tHi, tLo, alphaByte);
		vtx(bb, fx0, fy0, fz0, -1f, 0f, 0, tHi, tLo, alphaByte);
		vtx(bb, fx1, top, fz1, 1f, 1f, 0, tHi, tLo, alphaByte);
		vtx(bb, fx0, top, fz0, -1f, 1f, 0, tHi, tLo, alphaByte);
	}

	/** 星芒尖塔片（域外，r18）：底边两点 → 顶尖（底边中点上方 h），uv.x 底 -1/+1、顶尖 0；uv.y 0→1（style 0）。 */
	private static void emitSpireTri(Batch bb, double x0, double y0, double z0,
									 double x1, double y1, double z1, double h, int tHi, int tLo, int alphaByte) {
		float top = (float) (y0 + h);
		float fx0 = (float) x0, fy0 = (float) y0, fz0 = (float) z0;
		float fx1 = (float) x1, fy1 = (float) y1, fz1 = (float) z1;
		float mx = (fx0 + fx1) * 0.5f, mz = (fz0 + fz1) * 0.5f;
		vtx(bb, fx0, fy0, fz0, -1f, 0f, 0, tHi, tLo, alphaByte);
		vtx(bb, fx1, fy1, fz1, 1f, 0f, 0, tHi, tLo, alphaByte);
		vtx(bb, mx, top, mz, 0f, 1f, 0, tHi, tLo, alphaByte);
	}

	/** 粒子软圆片：相机朝向 billboard，uv ∈ [-1,1]²，颜色写进顶点色（soft 用）。 */
	private static void emitSpark(Batch bb, float[] basis, double px, double py, double pz,
								  float size, float r, float g, float b, float a) {
		int ri = Math.max(0, Math.min(255, Math.round(r * 255f)));
		int gi = Math.max(0, Math.min(255, Math.round(g * 255f)));
		int bi = Math.max(0, Math.min(255, Math.round(b * 255f)));
		int ai = Math.max(0, Math.min(255, Math.round(a * 255f)));
		float rx = basis[0] * size, ry = basis[1] * size, rz = basis[2] * size;
		float ux = basis[3] * size, uy = basis[4] * size, uz = basis[5] * size;
		float x = (float) px, y = (float) py, z = (float) pz;
		vtx(bb, x - rx - ux, y - ry - uy, z - rz - uz, -1f, -1f, ri, gi, bi, ai);
		vtx(bb, x + rx - ux, y + ry - uy, z + rz - uz, 1f, -1f, ri, gi, bi, ai);
		vtx(bb, x + rx + ux, y + ry + uy, z + rz + uz, 1f, 1f, ri, gi, bi, ai);
		vtx(bb, x - rx - ux, y - ry - uy, z - rz - uz, -1f, -1f, ri, gi, bi, ai);
		vtx(bb, x + rx + ux, y + ry + uy, z + rz + uz, 1f, 1f, ri, gi, bi, ai);
		vtx(bb, x - rx + ux, y - ry + uy, z - rz + uz, -1f, 1f, ri, gi, bi, ai);
	}

	/** 相机基向量：返回 {right(x,y,z), up(x,y,z)}。 */
	static float[] cameraBasis(Camera camera) {
		double yaw = Math.toRadians(camera.getYaw());
		double pitch = Math.toRadians(camera.getPitch());
		double fx = -Math.sin(yaw) * Math.cos(pitch);
		double fy = -Math.sin(pitch);
		double fz = Math.cos(yaw) * Math.cos(pitch);
		double rx = -Math.cos(yaw);
		double rz = -Math.sin(yaw);
		double ux = -rz * fy;
		double uy = rz * fx - rx * fz;
		double uz = rx * fy;
		return new float[]{(float) rx, 0f, (float) rz, (float) ux, (float) uy, (float) uz};
	}

	static float hash01(float n) {
		float x = (float) Math.sin(n * 12.9898f) * 43758.5453f;
		return x - (float) Math.floor(x);
	}

	static float frac(double v) {
		return (float) (v - Math.floor(v));
	}

	static float smooth01(float v) {
		float c = Math.max(0f, Math.min(1f, v));
		return c * c * (3f - 2f * c);
	}

	static float easeOutCubic(float t) {
		float c = Math.max(0f, Math.min(1f, t));
		float inv = 1f - c;
		return 1f - inv * inv * inv;
	}

	private static boolean cameraInside(double baseX, double baseY, double baseZ, double R) {
		double d2 = baseX * baseX + baseY * baseY + baseZ * baseZ;
		return d2 <= R * R;
	}

	private static boolean isIdentity(Matrix4f m) {
		float eps = 1.0e-4f;
		return Math.abs(m.m00() - 1f) < eps && Math.abs(m.m11() - 1f) < eps && Math.abs(m.m22() - 1f) < eps && Math.abs(m.m33() - 1f) < eps
				&& Math.abs(m.m01()) < eps && Math.abs(m.m02()) < eps && Math.abs(m.m03()) < eps
				&& Math.abs(m.m10()) < eps && Math.abs(m.m12()) < eps && Math.abs(m.m13()) < eps
				&& Math.abs(m.m20()) < eps && Math.abs(m.m21()) < eps && Math.abs(m.m23()) < eps
				&& Math.abs(m.m30()) < eps && Math.abs(m.m31()) < eps && Math.abs(m.m32()) < eps;
	}

	private static String f3(float v) {
		return String.format(java.util.Locale.ROOT, "%.3f", v);
	}

	/** 1.20.72：double 版诊断格式化（诊断字段多为 double，避免逐处强转）。 */
	private static String f3(double v) {
		return f3((float) v);
	}
}
