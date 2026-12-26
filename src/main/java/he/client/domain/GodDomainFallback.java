package he.client.domain;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import he.client.domain.DomainClientState.Center;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;

import java.util.List;

/**
 * 神域 · 降级渲染（纯几何 + 原版 {@code position_color} 着色器）。
 *
 * <h2>什么时候走这里</h2>
 * <ul>
 *   <li>神域 core shader 没注册上 / 编译链接失败；</li>
 *   <li>Iris 正开着光影包（原版 core shader 会被光影管线接管，观感不可控）；</li>
 *   <li>{@code -Deon.domain.forceFallback=true}（联调验收降级路径）。</li>
 * </ul>
 *
 * <h2>观感纪律</h2>
 * 降级不是「剩一块土黄平片」：一样要有 —— 近黑墨幕的穹顶（下浓上消、竖条金栅、掠射金边）、
 * 256 段解析星形的金色光带（外沿炽金 + 内外渐隐光晕 + 流动高光）、多层同心符阵与内层小八芒、
 * 八根星芒光柱、天顶金环、域外日冕霞光、金烬 / 墨絮粒子、域内暗金暗角；
 * 全维度时同样有墨云漩涡天幕 + 神冕巨环 + 高空巨眼（椭圆金环）。
 *
 * @author 长河
 * @license MIT
 */
final class GodDomainFallback {

	/** 星形光带 / 符阵的分段：≥256，保证平滑无折线。 */
	private static final int STAR_SEGS = 256;
	private static final int DISK_SEGS = 128;

	// 调色（0..255）
	private static final int INK_R = 6, INK_G = 5, INK_B = 9;
	private static final int GOLD_R = 255, GOLD_G = 184, GOLD_B = 66;
	private static final int HOT_R = 255, HOT_G = 226, HOT_B = 160;

	private GodDomainFallback() {
	}

	// ------------------------------------------------------------------
	// 单座域
	// ------------------------------------------------------------------

	static void drawCenter(double baseX, double baseY, double baseZ, double radius, float time, float open,
						   boolean skyOnly, Camera camera, boolean fullDimension) {
		double grow = 0.60 + 0.40 * GodDomainVfx.easeOutCubic(open);
		double R = radius * grow;
		float openFade = openFade(open);
		boolean camInside = baseX * baseX + baseY * baseY + baseZ * baseZ <= R * R;
		Tessellator tess = Tessellator.getInstance();
		BufferBuilder buf = tess.getBuffer();

		if (skyOnly) {
			drawSky(buf, tess, baseX, baseY, baseZ, time, open, R);
			return;
		}

		// ---------- 1) 穹顶墨幕（普通混合压暗）----------
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		int rings = 14;
		int segs = 96;
		double[][] pts = new double[(rings + 1) * (segs + 1)][];
		int k = 0;
		for (int i = 0; i <= rings; i++) {
			double v = (double) i / rings;
			double elev = v * Math.PI * 0.5;
			double sinE = Math.sin(elev), cosE = Math.cos(elev);
			for (int j = 0; j <= segs; j++) {
				double a = (double) j / segs * Math.PI * 2.0;
				double rs = GodDomainShape.radialAt(a);
				double dx = Math.cos(a) * cosE * rs * R;
				double dz = Math.sin(a) * cosE * rs * R;
				double dy = sinE * R;
				pts[k++] = new double[]{baseX + dx, baseY + dy, baseZ + dz, a, v};
			}
		}
		int stride = segs + 1;
		for (int i = 0; i < rings; i++) {
			for (int j = 0; j < segs; j++) {
				int a = i * stride + j, b = a + 1, c = a + stride, d = c + 1;
				domeVertex(buf, pts[a], open, openFade);
				domeVertex(buf, pts[c], open, openFade);
				domeVertex(buf, pts[b], open, openFade);
				domeVertex(buf, pts[b], open, openFade);
				domeVertex(buf, pts[c], open, openFade);
				domeVertex(buf, pts[d], open, openFade);
			}
		}
		tess.draw();

		// ---------- 2) 穹顶金饰（加法：竖栅 / 贴地熔金 / 掠射金边）----------
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		for (int i = 0; i < rings; i++) {
			for (int j = 0; j < segs; j++) {
				int a = i * stride + j, b = a + 1, c = a + stride, d = c + 1;
				domeGoldVertex(buf, pts[a], j, open, openFade, time, baseX, baseY, baseZ);
				domeGoldVertex(buf, pts[c], j, open, openFade, time, baseX, baseY, baseZ);
				domeGoldVertex(buf, pts[b], j, open, openFade, time, baseX, baseY, baseZ);
				domeGoldVertex(buf, pts[b], j, open, openFade, time, baseX, baseY, baseZ);
				domeGoldVertex(buf, pts[c], j, open, openFade, time, baseX, baseY, baseZ);
				domeGoldVertex(buf, pts[d], j, open, openFade, time, baseX, baseY, baseZ);
			}
		}
		tess.draw();

		// ---------- 3) 地面：星内压暗 ----------
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		int ia = Math.round(115f * open * smooth01(open / 0.45f));
		for (int j = 0; j < DISK_SEGS; j++) {
			double a0 = j * Math.PI * 2.0 / DISK_SEGS;
			double a1 = (j + 1) * Math.PI * 2.0 / DISK_SEGS;
			double r0 = GodDomainShape.radialAt(a0) * R * 0.985;
			double r1 = GodDomainShape.radialAt(a1) * R * 0.985;
			buf.vertex(baseX, baseY + 0.002, baseZ).color(20, 16, 22, ia).next();
			buf.vertex(baseX + Math.cos(a1) * r1, baseY + 0.002, baseZ + Math.sin(a1) * r1).color(20, 16, 22, ia).next();
			buf.vertex(baseX + Math.cos(a0) * r0, baseY + 0.002, baseZ + Math.sin(a0) * r0).color(20, 16, 22, ia).next();
		}
		tess.draw();

		// ---------- 4) 地面：八芒神冕金色光带（256 段，外晕/炽芯/内晕 + 流动高光 + 描线）----------
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		// 1.20.64：与自绘管线同口径 —— 贴合脚下方块顶面（原来是 +0.06，浮在脚踝上方切一条横线）
		float gy = (float) baseY + 0.004f;
		for (int j = 0; j < STAR_SEGS; j++) {
			double a0 = j * Math.PI * 2.0 / STAR_SEGS;
			double a1 = (j + 1) * Math.PI * 2.0 / STAR_SEGS;
			double r0 = GodDomainShape.radialAt(a0) * R;
			double r1 = GodDomainShape.radialAt(a1) * R;
			// 描线：沿方位扫亮
			float rev0 = reveal(open, a0);
			float rev1 = reveal(open, a1);
			if (rev0 <= 0.001f && rev1 <= 0.001f) {
				continue;
			}
			// 流动高光
			float pk0 = 0.68f + 0.45f * (float) Math.pow(0.5 + 0.5 * Math.sin(a0 * 24.0 - time * 2.1), 6.0);
			float pk1 = 0.68f + 0.45f * (float) Math.pow(0.5 + 0.5 * Math.sin(a1 * 24.0 - time * 2.1), 6.0);
			// 外晕：rs → rs + 0.075R
			bandQuad(buf, baseX, baseZ, gy, a0, a1, r0, r0 + 0.075 * R, r1, r1 + 0.075 * R,
					GOLD_R, GOLD_G, GOLD_B, 150f * rev0, 0f, GOLD_R, GOLD_G, GOLD_B, 150f * rev1, 0f, openFade);
			// 内晕：rs − 0.12R → rs
			bandQuad(buf, baseX, baseZ, gy, a0, a1, r0 - 0.12 * R, r0, r1 - 0.12 * R, r1,
					GOLD_R, GOLD_G, GOLD_B, 0f, 185f * rev0, GOLD_R, GOLD_G, GOLD_B, 0f, 185f * rev1, openFade);
			// 炽芯：rs ∓ 0.022R
			bandQuad(buf, baseX, baseZ, gy, a0, a1, r0 - 0.022 * R, r0 + 0.022 * R, r1 - 0.022 * R, r1 + 0.022 * R,
					HOT_R, HOT_G, HOT_B, 205f * pk0 * rev0, 205f * pk0 * rev0,
					HOT_R, HOT_G, HOT_B, 205f * pk1 * rev1, 205f * pk1 * rev1, openFade);
		}
		tess.draw();

		// ---------- 5) 旋转符阵：同心环 + 内层小八芒 + 辐条 ----------
		float sigOn = smooth01(open / 0.85f) * openFade;
		if (sigOn > 0.01f) {
			float pulse = 0.72f + 0.28f * (float) Math.sin(time * 1.25);
			// 三个同心环（带转动刻度）
			float[][] ringsDef = {{0.300f, 0.0045f, 120f}, {0.345f, 0.0035f, 78f}, {0.640f, 0.0035f, 55f}};
			buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
			for (float[] rd : ringsDef) {
				ringRibbon(buf, baseX, baseZ, gy, rd[0] * R, rd[1] * R, DISK_SEGS, time, rd[2] * sigOn * pulse);
			}
			// 内层小八芒（反向慢转）
			double rot = time * 0.055;
			starRibbon(buf, baseX, baseZ, gy, R * 0.50, rot, 0.012 * R, STAR_SEGS / 2, 130f * sigOn * pulse);
			// 8 条辐条
			for (int s = 0; s < 8; s++) {
				double a = s * Math.PI / 4.0 + rot;
				double c = Math.cos(a), sn = Math.sin(a);
				double r0 = 0.06 * R, r1 = 0.44 * R;
				double w = Math.max(0.03, 0.006 * R);
				int al = Math.round(56f * sigOn * pulse);
				buf.vertex(baseX + c * r0 - sn * w, gy, baseZ + sn * r0 + c * w).color(GOLD_R, GOLD_G, GOLD_B, al).next();
				buf.vertex(baseX + c * r0 + sn * w, gy, baseZ + sn * r0 - c * w).color(GOLD_R, GOLD_G, GOLD_B, al).next();
				buf.vertex(baseX + c * r1 + sn * w, gy, baseZ + sn * r1 - c * w).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
				buf.vertex(baseX + c * r0 - sn * w, gy, baseZ + sn * r0 + c * w).color(GOLD_R, GOLD_G, GOLD_B, al).next();
				buf.vertex(baseX + c * r1 + sn * w, gy, baseZ + sn * r1 - c * w).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
				buf.vertex(baseX + c * r1 - sn * w, gy, baseZ + sn * r1 + c * w).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			}
			tess.draw();
		}

		// ---------- 6) 星芒光柱 ----------
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		double pillarH = R * 0.80;
		double halfW = Math.max(0.32, R * 0.032);
		for (int k2 = 0; k2 < 8; k2++) {
			double a = k2 * Math.PI / 4.0;
			double rs = GodDomainShape.radialAt(a);
			double px = baseX + Math.cos(a) * rs * R;
			double pz = baseZ + Math.sin(a) * rs * R;
			double rx = Math.cos(a) * halfW, rz = Math.sin(a) * halfW;
			double tx = -Math.sin(a) * halfW, tz = Math.cos(a) * halfW;
			float flick = 0.80f + 0.20f * (float) Math.sin(time * 2.4 + k2 * 0.78);
			beamFallback(buf, px - tx, baseY, pz - tz, px + tx, baseY, pz + tz, pillarH, flick * openFade);
			beamFallback(buf, px - rx, baseY, pz - rz, px + rx, baseY, pz + rz, pillarH, flick * openFade);
		}
		tess.draw();

		// ---------- 7) 天顶金环（域内）----------
		if (camInside) {
			buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
			float hy = (float) (baseY + R * 0.60);
			float hr = (float) (R * 0.52);
			float hw = (float) (R * 0.075);
			int hs = 96;
			for (int j = 0; j < hs; j++) {
				double a0 = j * Math.PI * 2.0 / hs;
				double a1 = (j + 1) * Math.PI * 2.0 / hs;
				float d0 = 0.25f + 0.75f * (float) Math.pow(0.5 + 0.5 * Math.sin(a0 * 12.0 + time * 0.55), 3.0);
				float d1 = 0.25f + 0.75f * (float) Math.pow(0.5 + 0.5 * Math.sin(a1 * 12.0 + time * 0.55), 3.0);
				int a0i = Math.round(190f * d0 * openFade), a1i = Math.round(190f * d1 * openFade);
				double c0 = Math.cos(a0), s0 = Math.sin(a0), c1 = Math.cos(a1), s1 = Math.sin(a1);
				// 三列：内缘透明 / 中线亮 / 外缘透明
				buf.vertex(baseX + c0 * (hr - hw), hy, baseZ + s0 * (hr - hw)).color(HOT_R, HOT_G, HOT_B, 0).next();
				buf.vertex(baseX + c0 * hr, hy, baseZ + s0 * hr).color(HOT_R, HOT_G, HOT_B, a0i).next();
				buf.vertex(baseX + c1 * (hr - hw), hy, baseZ + s1 * (hr - hw)).color(HOT_R, HOT_G, HOT_B, 0).next();
				buf.vertex(baseX + c1 * (hr - hw), hy, baseZ + s1 * (hr - hw)).color(HOT_R, HOT_G, HOT_B, 0).next();
				buf.vertex(baseX + c0 * hr, hy, baseZ + s0 * hr).color(HOT_R, HOT_G, HOT_B, a0i).next();
				buf.vertex(baseX + c1 * hr, hy, baseZ + s1 * hr).color(HOT_R, HOT_G, HOT_B, a1i).next();
				buf.vertex(baseX + c0 * hr, hy, baseZ + s0 * hr).color(HOT_R, HOT_G, HOT_B, a0i).next();
				buf.vertex(baseX + c0 * (hr + hw), hy, baseZ + s0 * (hr + hw)).color(HOT_R, HOT_G, HOT_B, 0).next();
				buf.vertex(baseX + c1 * hr, hy, baseZ + s1 * hr).color(HOT_R, HOT_G, HOT_B, a1i).next();
				buf.vertex(baseX + c1 * hr, hy, baseZ + s1 * hr).color(HOT_R, HOT_G, HOT_B, a1i).next();
				buf.vertex(baseX + c0 * (hr + hw), hy, baseZ + s0 * (hr + hw)).color(HOT_R, HOT_G, HOT_B, 0).next();
				buf.vertex(baseX + c1 * (hr + hw), hy, baseZ + s1 * (hr + hw)).color(HOT_R, HOT_G, HOT_B, 0).next();
			}
			tess.draw();
		}

		// ---------- 8) 日冕霞光（域外）----------
		float[] basis = GodDomainVfx.cameraBasis(camera);
		if (!camInside) {
			buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
			coronaFallback(buf, baseX, baseY + R * 0.30, baseZ, R * 1.95, basis, time, openFade);
			tess.draw();
		}

		// ---------- 9) 粒子：金烬 + 墨絮 ----------
		double camDist = Math.sqrt(baseX * baseX + baseY * baseY + baseZ * baseZ);
		if (camDist < R * 3.5 + 48.0) {
			buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
			for (int i = 0; i < 72; i++) {
				float h1 = GodDomainVfx.hash01(i * 3.17f + 1.3f);
				float h2 = GodDomainVfx.hash01(i * 5.71f + 2.9f);
				float h3 = GodDomainVfx.hash01(i * 9.13f + 0.7f);
				double a = h1 * Math.PI * 2.0 + Math.sin(time * 0.4 + i) * 0.05;
				double rs = GodDomainShape.radialAt(a);
				double rr = (0.78 + 0.26 * h2) * rs * R;
				double f = GodDomainVfx.frac(h3 + time * 0.035 * (0.55 + 0.9 * h1));
				double py = baseY + 0.05 + f * 0.72 * R;
				float fade = (float) Math.sin(Math.PI * f);
				float flick = 0.55f + 0.45f * (float) Math.sin(time * (1.4 + 2.2 * h3) + i * 1.7);
				float size = (float) (0.09 + 0.16 * h2);
				sparkFallback(buf, basis, baseX + Math.cos(a) * rr, py, baseZ + Math.sin(a) * rr,
						size, GOLD_R, GOLD_G, GOLD_B, fade * flick * openFade);
			}
			tess.draw();
		}
		if (camInside) {
			// 墨絮：普通混合压暗
			RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA);
			buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
			for (int i = 0; i < 36; i++) {
				float h1 = GodDomainVfx.hash01(i * 4.37f + 11.1f);
				float h2 = GodDomainVfx.hash01(i * 6.83f + 5.3f);
				float h3 = GodDomainVfx.hash01(i * 8.29f + 3.1f);
				double a = h1 * Math.PI * 2.0 + Math.sin(time * 0.3 + i) * 0.08;
				double rs = GodDomainShape.radialAt(a);
				double rr = Math.sqrt(h2) * 0.80 * rs * R;
				double f = GodDomainVfx.frac(h3 - time * 0.026 * (0.5 + h1));
				double py = baseY + 0.05 + f * 0.62 * R;
				float fade = (float) Math.sin(Math.PI * f);
				float size = (float) (0.14 + 0.26 * h2);
				sparkFallback(buf, basis, baseX + Math.cos(a) * rr, py, baseZ + Math.sin(a) * rr,
						size, 0, 0, 0, fade * 0.55f * openFade);
			}
			tess.draw();
		}
	}

	// ------------------------------------------------------------------
	// 全维度天幕（降级版）
	// ------------------------------------------------------------------

	private static void drawSky(BufferBuilder buf, Tessellator tess, double baseX, double baseY, double baseZ,
								float time, float open, double R) {
		float reveal = smooth01((open - 0.12f) / 0.75f);
		if (reveal <= 0.001f) {
			return;
		}
		float y = (float) baseY + 46f;
		float S = 160f;
		int rings = 9;
		int segs = 32;
		// 墨云：中心浓 → 边缘散（普通混合压暗）
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		for (int i = 0; i < rings; i++) {
			double r0 = (double) i / rings * S;
			double r1 = (double) (i + 1) / rings * S;
			int a0 = Math.round(218f * (1f - (float) i / rings) * reveal);
			int a1 = Math.round(218f * (1f - (float) (i + 1) / rings) * reveal);
			for (int j = 0; j < segs; j++) {
				double t0 = j * Math.PI * 2.0 / segs;
				double t1 = (j + 1) * Math.PI * 2.0 / segs;
				// 云量随角度起伏，让边缘不是圆盘
				double w0 = 0.82 + 0.30 * Math.sin(t0 * 5.0 + time * 0.25);
				double w1 = 0.82 + 0.30 * Math.sin(t1 * 5.0 + time * 0.25);
				double q0 = r0 * w0, q1 = r1 * w1;
				float x00 = (float) (baseX + Math.cos(t0) * q0), z00 = (float) (baseZ + Math.sin(t0) * q0);
				float x10 = (float) (baseX + Math.cos(t0) * q1), z10 = (float) (baseZ + Math.sin(t0) * q1);
				float x01 = (float) (baseX + Math.cos(t1) * q0), z01 = (float) (baseZ + Math.sin(t1) * q0);
				float x11 = (float) (baseX + Math.cos(t1) * q1), z11 = (float) (baseZ + Math.sin(t1) * q1);
				buf.vertex(x00, y, z00).color(14, 11, 18, a0).next();
				buf.vertex(x10, y, z10).color(14, 11, 18, a1).next();
				buf.vertex(x11, y, z11).color(14, 11, 18, a1).next();
				buf.vertex(x00, y, z00).color(14, 11, 18, a0).next();
				buf.vertex(x11, y, z11).color(14, 11, 18, a1).next();
				buf.vertex(x01, y, z01).color(14, 11, 18, a0).next();
			}
		}
		tess.draw();

		// 神冕巨环 + 高空巨眼（加法）
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		float crownR = S * 0.58f;
		float crownW = S * 0.024f;
		int cs = 96;
		for (int j = 0; j < cs; j++) {
			double t0 = j * Math.PI * 2.0 / cs;
			double t1 = (j + 1) * Math.PI * 2.0 / cs;
			float d0 = 0.30f + 0.70f * (float) Math.pow(Math.abs(Math.cos(t0 * 4.0 + time * 0.22)), 3.0);
			float d1 = 0.30f + 0.70f * (float) Math.pow(Math.abs(Math.cos(t1 * 4.0 + time * 0.22)), 3.0);
			int a0 = Math.round(170f * d0 * reveal), a1 = Math.round(170f * d1 * reveal);
			float c0 = (float) Math.cos(t0), s0 = (float) Math.sin(t0);
			float c1 = (float) Math.cos(t1), s1 = (float) Math.sin(t1);
			buf.vertex(baseX + c0 * (crownR - crownW), y, baseZ + s0 * (crownR - crownW)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(baseX + c0 * crownR, y, baseZ + s0 * crownR).color(HOT_R, HOT_G, HOT_B, a0).next();
			buf.vertex(baseX + c1 * (crownR - crownW), y, baseZ + s1 * (crownR - crownW)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(baseX + c1 * (crownR - crownW), y, baseZ + s1 * (crownR - crownW)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(baseX + c0 * crownR, y, baseZ + s0 * crownR).color(HOT_R, HOT_G, HOT_B, a0).next();
			buf.vertex(baseX + c1 * crownR, y, baseZ + s1 * crownR).color(HOT_R, HOT_G, HOT_B, a1).next();
			buf.vertex(baseX + c0 * crownR, y, baseZ + s0 * crownR).color(HOT_R, HOT_G, HOT_B, a0).next();
			buf.vertex(baseX + c0 * (crownR + crownW), y, baseZ + s0 * (crownR + crownW)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(baseX + c1 * crownR, y, baseZ + s1 * crownR).color(HOT_R, HOT_G, HOT_B, a1).next();
			buf.vertex(baseX + c1 * crownR, y, baseZ + s1 * crownR).color(HOT_R, HOT_G, HOT_B, a1).next();
			buf.vertex(baseX + c0 * (crownR + crownW), y, baseZ + s0 * (crownR + crownW)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(baseX + c1 * (crownR + crownW), y, baseZ + s1 * (crownR + crownW)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		}
		// 巨眼：两条狭长椭圆金环（眼睑 + 虹膜）
		eyeRing(buf, baseX, baseZ, y, S * 0.30, S * 0.155, S * 0.016, 96, 190f * reveal);
		eyeRing(buf, baseX, baseZ, y, S * 0.125, S * 0.062, S * 0.012, 64, 160f * reveal);
		tess.draw();
	}

	private static void eyeRing(BufferBuilder buf, double cx, double cz, float y, double rx, double rz, double w,
								int segs, float alpha) {
		for (int j = 0; j < segs; j++) {
			double t0 = j * Math.PI * 2.0 / segs;
			double t1 = (j + 1) * Math.PI * 2.0 / segs;
			double c0 = Math.cos(t0), s0 = Math.sin(t0), c1 = Math.cos(t1), s1 = Math.sin(t1);
			// 椭圆外法向
			double n0x = s0 * rx, n0z = -c0 * rz;
			double l0 = Math.hypot(n0x, n0z);
			n0x /= l0;
			n0z /= l0;
			double n1x = s1 * rx, n1z = -c1 * rz;
			double l1 = Math.hypot(n1x, n1z);
			n1x /= l1;
			n1z /= l1;
			double p0x = cx + c0 * rx, p0z = cz + s0 * rz;
			double p1x = cx + c1 * rx, p1z = cz + s1 * rz;
			float x00 = (float) (p0x - n0x * w), z00 = (float) (p0z - n0z * w);
			float x01 = (float) (p0x + n0x * w), z01 = (float) (p0z + n0z * w);
			float x10 = (float) (p1x - n1x * w), z10 = (float) (p1z - n1z * w);
			float x11 = (float) (p1x + n1x * w), z11 = (float) (p1z + n1z * w);
			int ai = Math.round(alpha);
			buf.vertex(x00, y, z00).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(x01, y, z01).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(x10, y, z10).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(x10, y, z10).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(x01, y, z01).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(x11, y, z11).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(x01, y, z01).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(x11, y, z11).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(x00, y, z00).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(x00, y, z00).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(x11, y, z11).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(x10, y, z10).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		}
	}

	// ------------------------------------------------------------------
	// 屏幕后处理（降级版）：暗角 + 边缘金晕
	// ------------------------------------------------------------------

	static void drawOverlay(int style, float k, float time) {
		Tessellator tess = Tessellator.getInstance();
		BufferBuilder buf = tess.getBuffer();
		final int G = 10;
		// 1) 暗角：中心透明 → 边缘深琥珀黑
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE_MINUS_SRC_ALPHA);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		boolean full = style == 2;
		for (int i = 0; i < G; i++) {
			for (int j = 0; j < G; j++) {
				float x0 = -1f + 2f * i / G, x1 = -1f + 2f * (i + 1) / G;
				float y0 = -1f + 2f * j / G, y1 = -1f + 2f * (j + 1) / G;
				vigVertex(buf, x0, y0, style, k, full);
				vigVertex(buf, x1, y0, style, k, full);
				vigVertex(buf, x1, y1, style, k, full);
				vigVertex(buf, x0, y0, style, k, full);
				vigVertex(buf, x1, y1, style, k, full);
				vigVertex(buf, x0, y1, style, k, full);
			}
		}
		tess.draw();

		// 2) 边缘金晕（加法）
		RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DstFactor.ONE);
		buf.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
		for (int i = 0; i < G; i++) {
			for (int j = 0; j < G; j++) {
				float x0 = -1f + 2f * i / G, x1 = -1f + 2f * (i + 1) / G;
				float y0 = -1f + 2f * j / G, y1 = -1f + 2f * (j + 1) / G;
				rimVertex(buf, x0, y0, k, full, time);
				rimVertex(buf, x1, y0, k, full, time);
				rimVertex(buf, x1, y1, k, full, time);
				rimVertex(buf, x0, y0, k, full, time);
				rimVertex(buf, x1, y1, k, full, time);
				rimVertex(buf, x0, y1, k, full, time);
			}
		}
		tess.draw();
	}

	private static float vigAlpha(float x, float y, int style, boolean full) {
		float r = (float) Math.hypot(x, y * 0.84);
		if (full) {
			float v = clamp01((r - 0.10f) / 0.92f);
			return (0.30f + 0.62f * v) * v * (2f - v) * 0.9f + 0.10f;
		}
		float v = clamp01((r - 0.34f) / 0.78f);
		return 0.92f * v * v * (1.0f + 0.35f * v);
	}

	private static void vigVertex(BufferBuilder buf, float x, float y, int style, float k, boolean full) {
		float a = clamp01(vigAlpha(x, y, style, full) * k);
		buf.vertex(x, y, 0.0).color(9, 5, 2, Math.round(a * 255f)).next();
	}

	private static void rimVertex(BufferBuilder buf, float x, float y, float k, boolean full, float time) {
		float r = (float) Math.hypot(x, y * 0.84);
		float rim = (float) Math.pow(clamp01((r - 0.58f) / 0.62f), 1.7f);
		float a = clamp01(rim * 0.30f * k * (full ? 1.3f : 1.0f));
		float mixv = clamp01((x + 0.85f) / 1.7f);
		int rr = Math.round(255 + (230 - 255) * mixv);
		int gg = Math.round(173 + (76 - 173) * mixv);
		int bb = Math.round(66 + (30 - 66) * mixv);
		buf.vertex(x, y, 0.0).color(rr, gg, bb, Math.round(a * 255f)).next();
	}

	// ------------------------------------------------------------------
	// 小件
	// ------------------------------------------------------------------

	private static float openFade(float open) {
		return Math.min(1f, open * 1.4f) * smooth01(open / 0.25f);
	}

	private static float smooth01(float v) {
		return GodDomainVfx.smooth01(v);
	}

	private static float clamp01(float v) {
		return Math.max(0f, Math.min(1f, v));
	}

	private static float reveal(float open, double angle) {
		float sweep = GodDomainVfx.frac(angle / (Math.PI * 2.0) + 0.5);
		return smooth01((open * 1.30f - sweep) / 0.12f);
	}

	/** 穹顶墨幕顶点：h 越高越透明，底部浓墨。 */
	private static void domeVertex(BufferBuilder buf, double[] p, float open, float openFade) {
		float h = (float) p[4];
		float tear = h + 0.16f * (float) Math.sin(p[3] * 7.0 + p[4] * 5.0);
		float inkA = 0.90f + (0.07f - 0.90f) * smooth01((tear - 0.05f) / 0.82f) + (float) Math.exp(-h * 7.5) * 0.28f;
		inkA = clamp01(inkA) * openFade * smooth01(open / 0.5f);
		buf.vertex(p[0], p[1], p[2]).color(4, 4, 8, Math.round(inkA * 255f)).next();
	}

	/** 穹顶金饰顶点：竖栅（每 8 段亮 2 段）+ 贴地熔金 + 掠射金边 + 描线。 */
	private static void domeGoldVertex(BufferBuilder buf, double[] p, int seg, float open, float openFade,
									   float time, double cx, double cy, double cz) {
		float h = (float) p[4];
		int m = seg % 8;
		float stripe = (m == 0 || m == 1) ? 1f : 0f;
		float bottom = (float) Math.exp(-h * 8.0);
		// 伪法线（球面近似）→ 掠射菲涅尔
		double nx = p[0] - cx, ny = p[1] - cy, nz = p[2] - cz;
		double nl = Math.sqrt(nx * nx + ny * ny + nz * nz) + 1e-6;
		nx /= nl;
		ny /= nl;
		nz /= nl;
		double vx = -p[0], vy = -p[1], vz = -p[2];
		double vl = Math.sqrt(vx * vx + vy * vy + vz * vz) + 1e-6;
		double ndv = Math.abs((nx * vx + ny * vy + nz * vz) / vl);
		float fres = (float) Math.pow(1.0 - Math.min(1.0, ndv), 2.4);
		float breath = 0.78f + 0.22f * (float) Math.sin(time * 0.85 + p[3] * 2.0 - h * 5.0);
		float rev = reveal(open, p[3]);
		float alpha = (stripe * (0.16f + 0.42f * bottom) + bottom * 0.55f + fres * 0.62f) * breath * rev * openFade;
		alpha = clamp01(alpha);
		int hot = fres > 0.35f ? 1 : 0;
		buf.vertex(p[0], p[1], p[2]).color(hot == 1 ? HOT_R : GOLD_R, hot == 1 ? HOT_G : GOLD_G,
				hot == 1 ? HOT_B : GOLD_B, Math.round(alpha * 255f)).next();
	}

	/** 光带的一个梯形（两段之间）：a0/a1 处内外半径不同，两端各自给 alpha。 */
	private static void bandQuad(BufferBuilder buf, double cx, double cz, float y,
								 double a0, double a1, double in0, double out0, double in1, double out1,
								 int r0c, int g0c, int b0c, float aIn0, float aOut0,
								 int r1c, int g1c, int b1c, float aIn1, float aOut1, float openFade) {
		float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
		float c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);
		int ai0 = Math.max(0, Math.min(255, Math.round(aIn0 * openFade)));
		int ao0 = Math.max(0, Math.min(255, Math.round(aOut0 * openFade)));
		int ai1 = Math.max(0, Math.min(255, Math.round(aIn1 * openFade)));
		int ao1 = Math.max(0, Math.min(255, Math.round(aOut1 * openFade)));
		float x0i = (float) (cx + c0 * in0), z0i = (float) (cz + s0 * in0);
		float x0o = (float) (cx + c0 * out0), z0o = (float) (cz + s0 * out0);
		float x1i = (float) (cx + c1 * in1), z1i = (float) (cz + s1 * in1);
		float x1o = (float) (cx + c1 * out1), z1o = (float) (cz + s1 * out1);
		buf.vertex(x0i, y, z0i).color(r0c, g0c, b0c, ai0).next();
		buf.vertex(x0o, y, z0o).color(r0c, g0c, b0c, ao0).next();
		buf.vertex(x1o, y, z1o).color(r1c, g1c, b1c, ao1).next();
		buf.vertex(x0i, y, z0i).color(r0c, g0c, b0c, ai0).next();
		buf.vertex(x1o, y, z1o).color(r1c, g1c, b1c, ao1).next();
		buf.vertex(x1i, y, z1i).color(r1c, g1c, b1c, ai1).next();
	}

	/** 圆环光带（带转动刻度）：半径 rad、半宽 halfW。 */
	private static void ringRibbon(BufferBuilder buf, double cx, double cz, float y, double rad, double halfW,
								   int segs, float time, float alpha) {
		for (int j = 0; j < segs; j++) {
			double t0 = j * Math.PI * 2.0 / segs;
			double t1 = (j + 1) * Math.PI * 2.0 / segs;
			float d0 = 0.55f + 0.45f * (float) Math.sin(t0 * 12.0 + time * 0.6);
			float d1 = 0.55f + 0.45f * (float) Math.sin(t1 * 12.0 + time * 0.6);
			int a0 = Math.max(0, Math.min(255, Math.round(alpha * d0)));
			int a1 = Math.max(0, Math.min(255, Math.round(alpha * d1)));
			float c0 = (float) Math.cos(t0), s0 = (float) Math.sin(t0);
			float c1 = (float) Math.cos(t1), s1 = (float) Math.sin(t1);
			float r0 = (float) rad, w = (float) halfW;
			// 三列：内缘透明 / 中线亮 / 外缘透明
			buf.vertex(cx + c0 * (r0 - w), y, cz + s0 * (r0 - w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c0 * r0, y, cz + s0 * r0).color(HOT_R, HOT_G, HOT_B, a0).next();
			buf.vertex(cx + c1 * (r0 - w), y, cz + s1 * (r0 - w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c1 * (r0 - w), y, cz + s1 * (r0 - w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c0 * r0, y, cz + s0 * r0).color(HOT_R, HOT_G, HOT_B, a0).next();
			buf.vertex(cx + c1 * r0, y, cz + s1 * r0).color(HOT_R, HOT_G, HOT_B, a1).next();
			buf.vertex(cx + c0 * r0, y, cz + s0 * r0).color(HOT_R, HOT_G, HOT_B, a0).next();
			buf.vertex(cx + c0 * (r0 + w), y, cz + s0 * (r0 + w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c1 * r0, y, cz + s1 * r0).color(HOT_R, HOT_G, HOT_B, a1).next();
			buf.vertex(cx + c1 * r0, y, cz + s1 * r0).color(HOT_R, HOT_G, HOT_B, a1).next();
			buf.vertex(cx + c0 * (r0 + w), y, cz + s0 * (r0 + w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c1 * (r0 + w), y, cz + s1 * (r0 + w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		}
	}

	/** 沿星形轮廓的光带（内层小八芒）：radialAt(θ + rot) * scale，半宽 halfW，三段 alpha。 */
	private static void starRibbon(BufferBuilder buf, double cx, double cz, float y, double scale, double rot,
								   double halfW, int segs, float alpha) {
		int n = Math.max(32, segs);
		for (int j = 0; j < n; j++) {
			double t0 = j * Math.PI * 2.0 / n;
			double t1 = (j + 1) * Math.PI * 2.0 / n;
			double r0 = GodDomainShape.radialAt(t0 + rot + Math.PI / 8.0) * scale;
			double r1 = GodDomainShape.radialAt(t1 + rot + Math.PI / 8.0) * scale;
			float c0 = (float) Math.cos(t0), s0 = (float) Math.sin(t0);
			float c1 = (float) Math.cos(t1), s1 = (float) Math.sin(t1);
			float w = (float) halfW;
			int ai = Math.max(0, Math.min(255, Math.round(alpha)));
			// 内缘透明
			buf.vertex(cx + c0 * (r0 - w), y, cz + s0 * (r0 - w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c0 * r0, y, cz + s0 * r0).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(cx + c1 * (r1 - w), y, cz + s1 * (r1 - w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c1 * (r1 - w), y, cz + s1 * (r1 - w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c0 * r0, y, cz + s0 * r0).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(cx + c1 * r1, y, cz + s1 * r1).color(HOT_R, HOT_G, HOT_B, ai).next();
			// 外缘透明
			buf.vertex(cx + c0 * r0, y, cz + s0 * r0).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(cx + c0 * (r0 + w), y, cz + s0 * (r0 + w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c1 * r1, y, cz + s1 * r1).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(cx + c1 * r1, y, cz + s1 * r1).color(HOT_R, HOT_G, HOT_B, ai).next();
			buf.vertex(cx + c0 * (r0 + w), y, cz + s0 * (r0 + w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
			buf.vertex(cx + c1 * (r1 + w), y, cz + s1 * (r1 + w)).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		}
	}

	/** 光柱竖片（三列：边透明/中亮/边透明；顶部渐隐）。 */
	private static void beamFallback(BufferBuilder buf, double x0, double y0, double z0,
									 double x1, double y1, double z1, double h, float strength) {
		float mx = (float) ((x0 + x1) * 0.5), mz = (float) ((z0 + z1) * 0.5);
		float fx0 = (float) x0, fz0 = (float) z0, fx1 = (float) x1, fz1 = (float) z1;
		float top = (float) (y0 + h);
		float yb = (float) y0;
		int ab = Math.round(225f * strength);
		// 左半
		buf.vertex(fx0, yb, fz0).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		buf.vertex(mx, yb, mz).color(HOT_R, HOT_G, HOT_B, ab).next();
		buf.vertex(fx0, top, fz0).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		buf.vertex(fx0, top, fz0).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		buf.vertex(mx, yb, mz).color(HOT_R, HOT_G, HOT_B, ab).next();
		buf.vertex(mx, top, mz).color(HOT_R, HOT_G, HOT_B, 0).next();
		// 右半
		buf.vertex(mx, yb, mz).color(HOT_R, HOT_G, HOT_B, ab).next();
		buf.vertex(fx1, yb, fz1).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		buf.vertex(mx, top, mz).color(HOT_R, HOT_G, HOT_B, 0).next();
		buf.vertex(mx, top, mz).color(HOT_R, HOT_G, HOT_B, 0).next();
		buf.vertex(fx1, yb, fz1).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
		buf.vertex(fx1, top, fz1).color(GOLD_R, GOLD_G, GOLD_B, 0).next();
	}

	/** 日冕霞光：朝向相机的 10×10 网格，按径向 / 16 芒节律给 alpha。 */
	private static void coronaFallback(BufferBuilder buf, double cx, double cy, double cz, double s,
									   float[] basis, float time, float openFade) {
		final int G = 10;
		for (int i = 0; i < G; i++) {
			for (int j = 0; j < G; j++) {
				float u0 = -1f + 2f * i / G, u1 = -1f + 2f * (i + 1) / G;
				float v0 = -1f + 2f * j / G, v1 = -1f + 2f * (j + 1) / G;
				coronaVertex(buf, cx, cy, cz, s, basis, u0, v0, time, openFade);
				coronaVertex(buf, cx, cy, cz, s, basis, u1, v0, time, openFade);
				coronaVertex(buf, cx, cy, cz, s, basis, u1, v1, time, openFade);
				coronaVertex(buf, cx, cy, cz, s, basis, u0, v0, time, openFade);
				coronaVertex(buf, cx, cy, cz, s, basis, u1, v1, time, openFade);
				coronaVertex(buf, cx, cy, cz, s, basis, u0, v1, time, openFade);
			}
		}
	}

	private static void coronaVertex(BufferBuilder buf, double cx, double cy, double cz, double s, float[] basis,
									 float u, float v, float time, float openFade) {
		double r = Math.hypot(u, v);
		double ang = Math.atan2(v, u);
		float rays = (float) Math.pow(0.5 + 0.5 * Math.cos(ang * 16.0 + time * 0.32), 3.0);
		float ring = smooth01((float) ((r - 0.22) / 0.40)) * (1f - smooth01((float) ((r - 0.62) / 0.38)));
		float spill = (float) Math.exp(-r * r * 2.2) * (0.26f + 0.60f * rays * (float) Math.exp(-r * 1.4) + 0.16f);
		float a = clamp01(ring * spill * 1.15f * openFade);
		double wx = cx + (basis[0] * u + basis[3] * v) * s;
		double wy = cy + (basis[1] * u + basis[4] * v) * s;
		double wz = cz + (basis[2] * u + basis[5] * v) * s;
		buf.vertex(wx, wy, wz).color(HOT_R, GOLD_G, GOLD_B, Math.round(a * 255f)).next();
	}

	/** 方形微光粒子（正向 billboard，加法混合）。 */
	private static void sparkFallback(BufferBuilder buf, float[] basis, double px, double py, double pz,
									  float size, int r, int g, int b, float a) {
		float rx = basis[0] * size, ry = basis[1] * size, rz = basis[2] * size;
		float ux = basis[3] * size, uy = basis[4] * size, uz = basis[5] * size;
		float x = (float) px, y = (float) py, z = (float) pz;
		int ai = Math.max(0, Math.min(255, Math.round(a * 255f)));
		buf.vertex(x - rx - ux, y - ry - uy, z - rz - uz).color(r, g, b, ai).next();
		buf.vertex(x + rx - ux, y + ry - uy, z + rz - uz).color(r, g, b, ai).next();
		buf.vertex(x + rx + ux, y + ry + uy, z + rz + uz).color(r, g, b, ai).next();
		buf.vertex(x - rx - ux, y - ry - uy, z - rz - uz).color(r, g, b, ai).next();
		buf.vertex(x + rx + ux, y + ry + uy, z + rz + uz).color(r, g, b, ai).next();
		buf.vertex(x - rx + ux, y - ry + uy, z - rz + uz).color(r, g, b, ai).next();
	}
}