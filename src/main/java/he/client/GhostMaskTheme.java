package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

/**
 * 鬼相（GuiXiangPanelScreen / GuiXiangHud）专用主题：暗血红裂纹 · 空脸鬼面。
 *
 * <p>视觉语言：炭黑酒红底 + 裂痕血纹断续边框 + 标题区空脸面具轮廓 + 缓慢呼吸的暗红脉搏；
 * 大面积保持暗色，只用低饱和血红勾边，避免刺眼纯红。与神谕鎏金完全区分。
 *
 * @author 长河
 * @license MIT
 */
public final class GhostMaskTheme {

	public static final int PANEL_BG = 0xF00C0809;
	public static final int PANEL_EDGE = 0xFF3B171C;
	public static final int CARD = 0xFF160D10;
	public static final int CARD_HI = 0xFF23131A;
	public static final int CARD_ON = 0xFF2C151B;
	/** 兼容旧命名：GOLD* 在鬼相主题中映射为暗血红。 */
	public static final int GOLD = 0xFF8E2F3A;
	public static final int GOLD_HI = 0xFFC2535C;
	public static final int GOLD_DIM = 0xFF55202A;
	public static final int TEXT = 0xFFE8DDD6;
	public static final int TEXT2 = 0xFFB59A9C;
	public static final int MUTED = 0xFF766064;
	public static final int RED = 0xFFB8404C;

	public static final int ABYSS = 0xFF080506;
	public static final int BONE = 0xFFE6DAD2;
	public static final int BONE_DIM = 0xFF9A8580;
	public static final int VEIN = 0xFF6E222C;
	public static final int PULSE = 0xFFA33A46;

	private GhostMaskTheme() {
	}

	// ---------------- 基础绘制 ----------------

	public static void border(DrawContext context, int x1, int y1, int x2, int y2, int color) {
		context.fill(x1, y1, x2, y1 + 1, color);
		context.fill(x1, y2 - 1, x2, y2, color);
		context.fill(x1, y1, x1 + 1, y2, color);
		context.fill(x2 - 1, y1, x2, y2, color);
	}

	public static void text(DrawContext context, String value, int x, int y, int color) {
		context.drawText(MinecraftClient.getInstance().textRenderer, value, x, y, color, false);
	}

	public static void textRight(DrawContext context, String value, int right, int y, int color) {
		context.drawText(MinecraftClient.getInstance().textRenderer, value,
				right - MinecraftClient.getInstance().textRenderer.getWidth(value), y, color, false);
	}

	public static void textCentered(DrawContext context, String value, int cx, int y, int color) {
		context.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer, value, cx, y, color);
	}

	public static void ring(DrawContext context, int cx, int cy, int radius, int color) {
		int segments = Math.max(24, radius * 8);
		for (int i = 0; i < segments; i++) {
			double angle = Math.PI * 2.0 * i / segments;
			int x = (int) Math.round(cx + Math.cos(angle) * radius);
			int y = (int) Math.round(cy + Math.sin(angle) * radius);
			context.fill(x, y, x + 1, y + 1, color);
		}
	}

	public static void dot(DrawContext context, int cx, int cy, int size, int color) {
		int half = size / 2;
		context.fill(cx - half, cy - half, cx - half + size, cy - half + size, color);
	}

	private static float pulse(double period, double phase) {
		double t = System.nanoTime() / 1_000_000_000.0;
		return (float) (0.5 + 0.5 * Math.sin(Math.PI * 2.0 * t / period + phase));
	}

	private static int alpha(int rgb, float a) {
		int v = Math.max(0, Math.min(255, (int) (a * 255f)));
		return (v << 24) | (rgb & 0xFFFFFF);
	}

	// ---------------- 鬼相主题底纹 ----------------

	/** 绘制鬼相面板底板：炭黑底 + 裂痕血纹断续框 + 四角断续骨白折角 + 呼吸暗红边。 */
	public static void drawBackdrop(DrawContext context, int x, int y, int w, int h) {
		int x2 = x + w;
		int y2 = y + h;
		float breath = pulse(3.8, 0.0);
		context.fill(x - 2, y - 2, x2 + 2, y2 + 2, 0x66000000);
		context.fill(x, y, x2, y2, PANEL_BG);
		// 顶部暗酒红渐层（不用大面积纯红）
		context.fill(x + 1, y + 1, x2 - 1, y + 14, 0xB0140B0E);
		context.fill(x + 1, y + 14, x2 - 1, y + 26, 0x661A0E12);
		// 底部暗影
		context.fill(x + 1, y2 - 16, x2 - 1, y2 - 1, 0x99080607);
		// 不规则裂痕血纹（只在边缘游走，不盖正文）
		int vein = alpha(VEIN, 0.55f + 0.25f * breath);
		int veinHi = alpha(PULSE, 0.35f + 0.35f * breath);
		crack(context, x + 4, y + 3, x + 46, y + 3, 1, 0, vein);
		crack(context, x + 46, y + 3, x + 56, y + 9, 1, 1, veinHi);
		crack(context, x2 - 4, y + 5, x2 - 54, y + 5, -1, 0, vein);
		crack(context, x2 - 54, y + 5, x2 - 66, y + 14, -1, 1, veinHi);
		crack(context, x + 3, y2 - 8, x + 3, y2 - 44, 0, -1, vein);
		crack(context, x + 3, y2 - 44, x + 11, y2 - 56, 1, -1, veinHi);
		crack(context, x2 - 3, y2 - 10, x2 - 3, y2 - 50, 0, -1, vein);
		crack(context, x2 - 3, y2 - 50, x2 - 13, y2 - 64, -1, -1, veinHi);
		// 外框：黑边 + 断续暗红 + 呼吸高光短段
		border(context, x, y, x2, y2, ABYSS);
		border(context, x + 1, y + 1, x2 - 1, y2 - 1, PANEL_EDGE);
		// 断续血红框线（上下左右各故意留裂口）
		int hot = alpha(PULSE, 0.25f + 0.35f * breath);
		context.fill(x + 58, y + 1, x + w / 2 - 14, y + 2, hot);
		context.fill(x + w / 2 + 14, y + 1, x2 - 58, y + 2, hot);
		context.fill(x + 20, y2 - 2, x + w / 3, y2 - 1, alpha(GOLD, 0.65f));
		context.fill(x + w * 2 / 3, y2 - 2, x2 - 20, y2 - 1, alpha(GOLD, 0.65f));
		// 四角断续骨白折角
		corner(context, x + 3, y + 3, 1, 1, BONE_DIM);
		corner(context, x2 - 4, y + 3, -1, 1, BONE_DIM);
		corner(context, x + 3, y2 - 4, 1, -1, BONE_DIM);
		corner(context, x2 - 4, y2 - 4, -1, -1, BONE_DIM);
	}

	private static void corner(DrawContext context, int x, int y, int dx, int dy, int color) {
		int len = 8;
		int hx1 = dx > 0 ? x : x - len;
		int hx2 = dx > 0 ? x + len : x;
		int vy1 = dy > 0 ? y : y - len;
		int vy2 = dy > 0 ? y + len : y;
		context.fill(hx1, y, hx2, y + 1, color);
		context.fill(x, vy1, x + 1, vy2, color);
		context.fill(hx1 + 2, y + 1, hx2 - 2, y + 2, alpha(GOLD, 0.6f));
	}

	/** 1px 折线裂痕。 */
	private static void crack(DrawContext context, int x0, int y0, int x1, int y1,
							  int sx, int sy, int color) {
		int steps = Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0));
		for (int i = 0; i <= steps; i++) {
			float t = steps == 0 ? 0 : (float) i / steps;
			int x = Math.round(x0 + (x1 - x0) * t);
			int y = Math.round(y0 + (y1 - y0) * t);
			context.fill(x, y, x + 1, y + 1, color);
			if ((i & 7) == 3 && sx != 0) {
				context.fill(x + sx, y, x + sx + 1, y + 1, color);
			}
			if ((i & 9) == 5 && sy != 0) {
				context.fill(x, y + sy, x + 1, y + sy + 1, color);
			}
		}
	}

	/** 标题区空脸鬼面轮廓（不填整脸，保留空脸意象；随脉搏呼吸）。 */
	public static void drawMaskEmblem(DrawContext context, int cx, int cy) {
		float breath = pulse(3.8, 0.0);
		int outline = alpha(BONE, 0.38f + 0.34f * breath);
		int glow = alpha(VEIN, 0.22f + 0.28f * breath);
		// 外层暗红气息椭圆
		ellipse(context, cx, cy, 12, 10, glow);
		// 面具轮廓（椭圆 9×7）
		ellipse(context, cx, cy, 9, 7, outline);
		ellipse(context, cx, cy, 8, 6, alpha(PANEL_BG, 0.96f));
		// 空眼窝：两道微微上挑的斜裂
		int eye = alpha(PULSE, 0.60f + 0.30f * breath);
		context.fill(cx - 6, cy - 1, cx - 2, cy + 1, eye);
		context.fill(cx - 7, cy - 2, cx - 5, cy - 1, eye);
		context.fill(cx + 2, cy - 1, cx + 6, cy + 1, eye);
		context.fill(cx + 5, cy - 2, cx + 7, cy - 1, eye);
		// 额心向下的裂痕
		int cr = alpha(BONE_DIM, 0.7f);
		context.fill(cx, cy - 7, cx + 1, cy - 3, cr);
		context.fill(cx + 1, cy - 3, cx + 2, cy, cr);
		context.fill(cx, cy + 3, cx + 1, cy + 6, cr);
	}

	private static void ellipse(DrawContext context, int cx, int cy, int rx, int ry, int color) {
		int seg = 56;
		for (int i = 0; i < seg; i++) {
			double a = Math.PI * 2.0 * i / seg;
			int x = (int) Math.round(cx + Math.cos(a) * rx);
			int y = (int) Math.round(cy + Math.sin(a) * ry);
			context.fill(x, y, x + 1, y + 1, color);
		}
	}

	// ---------------- 鬼相按钮 ----------------

	/** 鬼面切角按钮：2px 斜切角 + 暗血红边 + 高亮左侧血条 + 呼吸悬停微光。 */
	public static class GhostButton extends ButtonWidget {
		protected final boolean highlighted;

		public GhostButton(int x, int y, int w, int h, Text label, boolean highlighted,
						   PressAction action) {
			super(x, y, w, h, label, action, DEFAULT_NARRATION_SUPPLIER);
			this.highlighted = highlighted;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered() && active;
			float breath = pulse(3.8, 0.4);
			int x1 = getX();
			int y1 = getY();
			int w = getWidth();
			int h = getHeight();
			int x2 = x1 + w;
			int y2 = y1 + h;
			int bg = !active ? 0xFF100B0C : highlighted ? CARD_ON : hover ? CARD_HI : CARD;
			// 切角主体（2px 斜切）
			context.fill(x1 + 2, y1, x2 - 2, y2, bg);
			context.fill(x1, y1 + 2, x2, y2 - 2, bg);
			context.fill(x1 + 1, y1 + 1, x1 + 2, y2 - 1, bg);
			context.fill(x2 - 2, y1 + 1, x2 - 1, y2 - 1, bg);
			// 边框（切角像素 + 四边）
			int edge = !active ? 0xFF2A1E20
					: highlighted ? alpha(PULSE, 0.78f + 0.18f * breath)
					: hover ? GOLD : PANEL_EDGE;
			context.fill(x1 + 2, y1, x2 - 2, y1 + 1, edge);
			context.fill(x1 + 2, y2 - 1, x2 - 2, y2, edge);
			context.fill(x1, y1 + 2, x1 + 1, y2 - 2, edge);
			context.fill(x2 - 1, y1 + 2, x2, y2 - 2, edge);
			context.fill(x1 + 1, y1 + 1, x1 + 2, y1 + 2, edge);
			context.fill(x2 - 2, y1 + 1, x2 - 1, y1 + 2, edge);
			context.fill(x1 + 1, y2 - 2, x1 + 2, y2 - 1, edge);
			context.fill(x2 - 2, y2 - 2, x2 - 1, y2 - 1, edge);
			if (active && (highlighted || hover)) {
				// 左侧血条
				int bar = highlighted ? alpha(PULSE, 0.80f + 0.20f * breath) : GOLD;
				context.fill(x1 + 2, y1 + 3, x1 + 4, y2 - 3, bar);
				// 顶部细高光
				context.fill(x1 + 4, y1 + 1, x2 - 4, y1 + 2, alpha(BONE, 0.12f));
				// 右下小缺口刻痕
				context.fill(x2 - 8, y2 - 3, x2 - 4, y2 - 2, alpha(VEIN, 0.7f));
			}
			int color = !active ? MUTED : highlighted ? BONE : hover ? TEXT : TEXT2;
			textCentered(context, getMessage().getString(), (x1 + x2) / 2,
					y1 + (h - 8) / 2, color);
		}
	}
}