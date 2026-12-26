package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

/**
 * 鬼母 / 记忆体系（GuimuMemoryScreen、MemoryPanelScreen、MemoryLineUi）专用主题：
 * 幽紫黑雾 · 记忆胶片裂片。
 *
 * <p>视觉语言：深紫黑底 + 低饱和幽紫雾带 + 紫青微光呼吸边 + 左右胶片齿孔条 +
 * 雾粒/碎片浮纹 + 胶片盘徽记；按钮做成带胶片孔边的记忆条目卡。
 * 与神谕鎏金、鬼相血红、直播冷青完全区分。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryMistTheme {

	public static final int PANEL_BG = 0xF0090A12;
	public static final int PANEL_EDGE = 0xFF2B2345;
	public static final int CARD = 0xFF121120;
	public static final int CARD_HI = 0xFF1C1A33;
	public static final int CARD_ON = 0xFF241D3D;
	/** 暗紫主强调。 */
	public static final int GOLD = 0xFF7A5CD6;
	/** 紫青高亮（选中/标题）。 */
	public static final int GOLD_HI = 0xFFC6B4FF;
	public static final int GOLD_DIM = 0xFF4D3C86;
	public static final int TEXT = 0xFFE8E5F5;
	public static final int TEXT2 = 0xFFA9A3C8;
	public static final int MUTED = 0xFF6E6A88;
	public static final int RED = 0xFFC45C7A;

	public static final int CYAN = 0xFF63D8E8;
	public static final int CYAN_DIM = 0xFF2C6B78;
	public static final int MIST = 0xFF3A2E63;
	public static final int MIST_LIGHT = 0xFF5B4A94;

	/** 漂浮雾粒的确定性伪随机种子（x/y 各一支，只读）。 */
	private static final int[] SEED_X = {37, 91, 143, 211, 277, 19, 67, 199};
	private static final int[] SEED_Y = {31, 72, 51, 96, 27, 108, 119, 64};

	private MemoryMistTheme() {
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

	private static int alpha(int rgb, float a) {
		int v = Math.max(0, Math.min(255, (int) (a * 255f)));
		return (v << 24) | (rgb & 0xFFFFFF);
	}

	private static float wave(double period, double phase) {
		double t = System.nanoTime() / 1_000_000_000.0;
		return (float) (0.5 + 0.5 * Math.sin(Math.PI * 2.0 * t / period + phase));
	}

	public static void diamond(DrawContext context, int cx, int cy, int r, int color) {
		for (int i = -r; i <= r; i++) {
			int span = r - Math.abs(i);
			context.fill(cx - span, cy + i, cx + span + 1, cy + i + 1, color);
		}
	}

	// ---------------- 幽紫黑雾底纹 ----------------

	/** 绘制鬼母/记忆面板底板：幽紫黑底 + 雾带 + 雾气粒子 + 碎片 + 胶片齿孔 + 紫青微光边。 */
	public static void drawBackdrop(DrawContext context, int x, int y, int w, int h) {
		int x2 = x + w;
		int y2 = y + h;
		float glow = wave(5.2, 0.0);
		context.fill(x - 2, y - 2, x2 + 2, y2 + 2, 0x66000000);
		context.fill(x, y, x2, y2, PANEL_BG);
		// 幽紫雾带：上、中、下三条低透明度横雾
		context.fill(x + 1, y + 1, x2 - 1, y + 18, 0xB0120F22);
		context.fill(x + 1, y + 18, x2 - 1, y + 30, 0x661B1533);
		int midY = y + h / 2;
		context.fill(x + 1, midY - 14, x2 - 1, midY + 10, 0x221F173A);
		context.fill(x + 1, y2 - 24, x2 - 1, y2 - 1, 0x99100C1C);
		// 胶片齿孔条：左右内缘一列小孔
		for (int py = y + 8; py < y2 - 10; py += 11) {
			context.fill(x + 2, py, x + 5, py + 5, 0xCC06060C);
			context.fill(x + 2, py, x + 5, py + 1, alpha(MIST_LIGHT, 0.55f));
			context.fill(x2 - 5, py, x2 - 2, py + 5, 0xCC06060C);
			context.fill(x2 - 5, py, x2 - 2, py + 1, alpha(MIST_LIGHT, 0.55f));
		}
		// 标题区示意胶片条（上缘）
		for (int px = x + 12; px < x2 - 12; px += 13) {
			context.fill(px, y + 2, px + 6, y + 3, alpha(CYAN_DIM, 0.35f + 0.25f * glow));
		}
		// 漂浮雾粒（确定性伪随机，随时间缓慢明灭）
		for (int i = 0; i < SEED_X.length; i++) {
			int px = x + 8 + (SEED_X[i] % Math.max(1, w - 36));
			int py = y + 14 + (SEED_Y[i] % Math.max(1, h - 34));
			float tw = wave(4.0 + (i % 3), i * 1.3);
			if (px < x2 - 8) {
				context.fill(px, py, px + 2, py + 2, alpha(CYAN, 0.10f + 0.18f * tw));
				if ((i & 1) == 0) {
					context.fill(px + 1, py + 2, px + 2, py + 3, alpha(MIST_LIGHT, 0.25f + 0.2f * tw));
				}
			}
		}
		// 右上 / 左下记忆碎片（小菱形裂片）
		diamond(context, x2 - 22, y + 16, 4, alpha(MIST_LIGHT, 0.45f + 0.25f * glow));
		diamond(context, x2 - 30, y + 24, 2, alpha(CYAN, 0.30f + 0.25f * glow));
		diamond(context, x + 20, y2 - 16, 3, alpha(MIST_LIGHT, 0.40f + 0.20f * glow));
		diamond(context, x + 28, y2 - 22, 1, alpha(CYAN_DIM, 0.6f));
		// 外框：深紫黑 + 紫边 + 紫青微光角线
		border(context, x, y, x2, y2, 0xFF05050A);
		border(context, x + 1, y + 1, x2 - 1, y2 - 1, PANEL_EDGE);
		border(context, x + 3, y + 3, x2 - 3, y2 - 3, alpha(GOLD_DIM, 0.42f));
		// 四角紫青 L 折角
		int cyanA = alpha(CYAN, 0.38f + 0.42f * glow);
		corner(context, x + 3, y + 3, 1, 1, cyanA);
		corner(context, x2 - 4, y + 3, -1, 1, cyanA);
		corner(context, x + 3, y2 - 4, 1, -1, cyanA);
		corner(context, x2 - 4, y2 - 4, -1, -1, cyanA);
	}

	private static void corner(DrawContext context, int x, int y, int dx, int dy, int color) {
		int len = 10;
		int hx1 = dx > 0 ? x : x - len;
		int hx2 = dx > 0 ? x + len : x;
		int vy1 = dy > 0 ? y : y - len;
		int vy2 = dy > 0 ? y + len : y;
		context.fill(hx1, y, hx2, y + 1, color);
		context.fill(x, vy1, x + 1, vy2, color);
		context.fill(hx1 + 3, y + dy, hx2 - 3, y + dy + 1, alpha(GOLD_HI, 0.35f));
	}

	/** 胶片盘 / 记忆碎片徽记：小圆盘 + 三孔 + 拖出一截胶片。 */
	public static void drawFilmEmblem(DrawContext context, int cx, int cy) {
		float glow = wave(5.2, 0.0);
		int ring = alpha(GOLD_HI, 0.55f + 0.30f * glow);
		ring(context, cx, cy, 5, ring);
		ring(context, cx, cy, 4, alpha(GOLD_DIM, 0.7f));
		dot(context, cx, cy, 3, alpha(CYAN, 0.55f + 0.30f * glow));
		dot(context, cx - 3, cy - 2, 1, alpha(CYAN, 0.8f));
		dot(context, cx + 3, cy + 2, 1, alpha(CYAN, 0.8f));
		// 胶片尾巴
		context.fill(cx + 6, cy - 2, cx + 13, cy + 2, alpha(PANEL_BG, 0.85f));
		context.fill(cx + 6, cy - 2, cx + 13, cy - 1, alpha(GOLD_DIM, 0.9f));
		context.fill(cx + 6, cy + 1, cx + 13, cy + 2, alpha(GOLD_DIM, 0.9f));
		context.fill(cx + 8, cy, cx + 9, cy + 1, alpha(CYAN, 0.7f));
		context.fill(cx + 11, cy, cx + 12, cy + 1, alpha(CYAN, 0.5f));
	}

	/** 分栏竖向胶片线。 */
	public static void drawFilmDivider(DrawContext context, int x, int y1, int y2) {
		context.fill(x, y1, x + 1, y2, alpha(PANEL_EDGE, 1.0f));
		context.fill(x + 1, y1, x + 2, y2, alpha(GOLD_DIM, 0.35f));
		int n = 0;
		for (int py = y1 + 4; py < y2 - 4; py += 12) {
			context.fill(x - 1, py, x + 2, py + 2, 0xAA06060C);
			if ((n++ & 1) == 0) {
				context.fill(x, py, x + 1, py + 1, alpha(CYAN_DIM, 0.7f));
			}
		}
	}

	// ---------------- 记忆胶片按钮 ----------------

	/** 记忆胶片条目卡按钮：左侧齿孔/紫青条 + 幽紫边 + 悬停紫青微光。 */
	public static class MemoryButton extends ButtonWidget {
		protected final boolean highlighted;

		public MemoryButton(int x, int y, int w, int h, Text label, boolean highlighted,
							PressAction action) {
			super(x, y, w, h, label, action, DEFAULT_NARRATION_SUPPLIER);
			this.highlighted = highlighted;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered() && active;
			float glow = wave(5.2, 0.3);
			int x1 = getX();
			int y1 = getY();
			int x2 = x1 + getWidth();
			int y2 = y1 + getHeight();
			int bg = !active ? 0xFF0D0C16 : highlighted ? CARD_ON : hover ? CARD_HI : CARD;
			context.fill(x1 + 1, y1 + 1, x2 + 1, y2 + 1, 0x44000000);
			context.fill(x1, y1, x2, y2, bg);
			// 左侧胶片边条 + 齿孔
			int strip = !active ? MUTED : highlighted ? CYAN : hover ? GOLD : GOLD_DIM;
			context.fill(x1, y1, x1 + 2, y2, strip);
			if (getHeight() >= 14) {
				for (int py = y1 + 2; py < y2 - 3; py += 5) {
					context.fill(x1 + 3, py, x1 + 5, py + 2, 0xCC06060C);
				}
				x1 += 0;
			}
			// 上下微光边 + 左右边
			int edge = !active ? PANEL_EDGE : highlighted ? alpha(GOLD_HI, 0.72f + 0.22f * glow) : hover ? GOLD : PANEL_EDGE;
			context.fill(x1, y1, x2, y1 + 1, edge);
			context.fill(x1, y2 - 1, x2, y2, edge);
			context.fill(x2 - 1, y1, x2, y2, edge);
			context.fill(x1, y1, x1 + 1, y2, edge);
			if (active && (highlighted || hover)) {
				context.fill(x1 + 1, y1 + 1, x2 - 1, y1 + 2,
						highlighted ? alpha(CYAN, 0.28f + 0.20f * glow) : alpha(GOLD_HI, 0.18f));
				// 右侧小碎片
				diamond(context, x2 - 6, y1 + getHeight() / 2, 1,
						highlighted ? CYAN : GOLD_DIM);
			}
			int color = !active ? MUTED : highlighted ? TEXT : hover ? TEXT2 : TEXT2;
			if (highlighted) {
				color = 0xFFF3EEFF;
			}
			textCentered(context, getMessage().getString(), (x1 + x2) / 2,
					y1 + (getHeight() - 8) / 2, color);
		}
	}
}