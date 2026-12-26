package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

/**
 * 神谕（GodPanel / GodHud / 神谕控件）专用主题：鎏金神谕 · 祭坛卷宗。
 *
 * <p>视觉语言：暖黑曜石底 + 羊皮纸内衬 + 古金浮雕双线框 + 四角神纹折角与鎏金铆钉，
 * 标题压祭坛铭牌，页签做成卷宗签条，按钮带内凹金线与悬停微光。与其它体系
 * （鬼相血裂鬼面 / 鬼母幽紫胶片 / 直播冷青监视器）完全独立，不再共用一套模板。
 *
 * @author 长河
 * @license MIT
 */
public final class GodUi {

	// ---- 神谕祭坛卷宗配色 ----
	public static final int PANEL_BG = 0xF00E0B0A;
	public static final int PANEL_EDGE = 0xFF3A2A18;
	public static final int CARD = 0xFF17120E;
	public static final int CARD_HI = 0xFF241B13;
	public static final int CARD_ON = 0xFF2E2315;
	public static final int GOLD = 0xFFC9963F;
	public static final int GOLD_HI = 0xFFF2D28A;
	public static final int GOLD_DIM = 0xFF6E4F22;
	public static final int TEXT = 0xFFF0E3C8;
	public static final int TEXT2 = 0xFFB29F7E;
	public static final int MUTED = 0xFF76654C;
	public static final int RED = 0xFFB9553E;

	/** 卷宗内衬（暖羊皮纸暗色）与阴影。 */
	public static final int PARCHMENT = 0xFF211A12;
	public static final int PARCHMENT_HI = 0xFF2E2418;
	public static final int INK_SHADOW = 0xFF080604;
	public static final int BRASS_DEEP = 0xFF8A6528;

	private GodUi() {
	}

	// ------------------------------------------------------------------
	// 基础绘制
	// ------------------------------------------------------------------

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

	/** 用 1px 点拼一个圆环（原版没有画圆 API）。 */
	public static void ring(DrawContext context, int cx, int cy, int radius, int color) {
		if (radius <= 0) {
			return;
		}
		int segments = Math.max(24, radius * 8);
		for (int i = 0; i < segments; i++) {
			double angle = Math.PI * 2.0 * i / segments;
			int x = (int) Math.round(cx + Math.cos(angle) * radius);
			int y = (int) Math.round(cy + Math.sin(angle) * radius);
			context.fill(x, y, x + 1, y + 1, color);
		}
	}

	/** 实心的小点。 */
	public static void dot(DrawContext context, int cx, int cy, int size, int color) {
		int half = size / 2;
		context.fill(cx - half, cy - half, cx - half + size, cy - half + size, color);
	}

	// ------------------------------------------------------------------
	// 神谕祭坛卷宗底纹
	// ------------------------------------------------------------------

	/** 绘制神谕面板底板：暗色卷宗 + 暖羊皮内衬 + 浮雕双框 + 四角神纹 + 鎏金铆钉。 */
	public static void drawOracleBackdrop(DrawContext context, int x, int y, int w, int h) {
		int x2 = x + w;
		int y2 = y + h;
		// 外投影 + 暖黑底
		context.fill(x - 2, y - 2, x2 + 2, y2 + 2, 0x66000000);
		context.fill(x, y, x2, y2, PANEL_BG);
		// 内衬羊皮纸带（上下各一条，营造卷轴铺开感）
		context.fill(x + 2, y + 2, x2 - 2, y + 4, PARCHMENT_HI);
		context.fill(x + 2, y + 4, x2 - 2, y + 22, PARCHMENT);
		context.fill(x + 2, y2 - 20, x2 - 2, y2 - 2, 0xC018120D);
		// 极淡的横竖刻线底纹
		for (int gx = x + 16; gx < x2 - 8; gx += 24) {
			context.fill(gx, y + 24, gx + 1, y2 - 22, 0x1CC9963F);
		}
		for (int gy = y + 32; gy < y2 - 24; gy += 20) {
			context.fill(x + 10, gy, x2 - 10, gy + 1, 0x14C9963F);
		}
		// 浮雕双线框：外深棕、中古金、内暗金
		border(context, x, y, x2, y2, INK_SHADOW);
		border(context, x + 1, y + 1, x2 - 1, y2 - 1, BRASS_DEEP);
		border(context, x + 3, y + 3, x2 - 3, y2 - 3, 0x80C9963F);
		border(context, x + 4, y + 4, x2 - 4, y2 - 4, 0x38F2D28A);
		// 顶部中央鎏金铭牌刻线
		int cx = x + w / 2;
		context.fill(cx - 28, y + 1, cx + 28, y + 2, GOLD_HI);
		context.fill(cx - 14, y + 2, cx + 14, y + 3, GOLD);
		// 四角神纹：双层 L 折角 + 菱形铆钉
		oracleCorner(context, x + 3, y + 3, 1, 1);
		oracleCorner(context, x2 - 4, y + 3, -1, 1);
		oracleCorner(context, x + 3, y2 - 4, 1, -1);
		oracleCorner(context, x2 - 4, y2 - 4, -1, -1);
		// 左右边条上的小菱形刻饰
		for (int sy = y + 34; sy < y2 - 24; sy += 44) {
			diamond(context, x + 5, sy, 2, 0x88C9963F);
			diamond(context, x2 - 5, sy, 2, 0x88C9963F);
		}
	}

	private static void oracleCorner(DrawContext context, int x, int y, int dx, int dy) {
		int len = 10;
		int hx1 = dx > 0 ? x : x - len;
		int hx2 = dx > 0 ? x + len : x;
		int vy1 = dy > 0 ? y : y - len;
		int vy2 = dy > 0 ? y + len : y;
		context.fill(hx1, y, hx2, y + 2, GOLD_HI);
		context.fill(x, vy1, x + 2, vy2, GOLD_HI);
		context.fill(hx1 + 2, y + 2, hx2 - 2, y + 3, 0x88C9963F);
		context.fill(x + 2, vy1 + 2, x + 3, vy2 - 2, 0x88C9963F);
		diamond(context, x + dx * 7, y + dy * 7, 2, GOLD);
	}

	/** 小菱形（神谕角饰 / 选页标记）。 */
	public static void diamond(DrawContext context, int cx, int cy, int r, int color) {
		for (int i = -r; i <= r; i++) {
			int span = r - Math.abs(i);
			if (span == 0) {
				context.fill(cx, cy + i, cx + 1, cy + i + 1, color);
			} else {
				context.fill(cx - span, cy + i, cx + span + 1, cy + i + 1, color);
			}
		}
	}

	/** 标题祭坛铭牌：深底金框 + 两端小菱形。 */
	public static void drawOraclePlacard(DrawContext context, int x, int y, int w, int h) {
		context.fill(x, y, x + w, y + h, 0xD01A140E);
		border(context, x, y, x + w, y + h, GOLD_DIM);
		context.fill(x + 1, y + 1, x + w - 1, y + 2, 0x55F2D28A);
		context.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, 0x44C9963F);
		diamond(context, x + 4, y + h / 2, 2, GOLD);
		diamond(context, x + w - 5, y + h / 2, 2, GOLD);
	}

	/** 卷宗签条分隔线（带中央菱形）。 */
	public static void drawOracleDivider(DrawContext context, int x1, int y, int x2) {
		context.fill(x1, y, x2, y + 1, 0xAA3A2A18);
		context.fill(x1, y + 1, x2, y + 2, 0x22F2D28A);
		int cx = (x1 + x2) / 2;
		diamond(context, cx, y, 2, GOLD_DIM);
	}

	// ------------------------------------------------------------------
	// 控件（神谕专用：浮雕金框 / 卷宗签条 / 圣晷开关）
	// ------------------------------------------------------------------

	/** 神谕浮雕按钮：双线金框 + 四角金铆钉 + 悬停内发光。 */
	public static class GodButton extends ButtonWidget {
		protected final boolean highlighted;

		public GodButton(int x, int y, int w, int h, Text label, boolean highlighted,
						 PressAction action) {
			super(x, y, w, h, label, action, DEFAULT_NARRATION_SUPPLIER);
			this.highlighted = highlighted;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered() && active;
			int x1 = getX();
			int y1 = getY();
			int x2 = x1 + getWidth();
			int y2 = y1 + getHeight();
			context.fill(x1 + 1, y1 + 1, x2 + 1, y2 + 1, 0x55000000);
			context.fill(x1, y1, x2, y2, !active ? 0xFF120F0C : hover ? CARD_HI : CARD);
			// 顶部羊皮纸高光 + 底部暗影，形成浮雕
			context.fill(x1 + 1, y1 + 1, x2 - 1, y2 - 1,
					highlighted ? CARD_ON : 0x1AF2D28A);
			context.fill(x1 + 1, y2 - 2, x2 - 1, y2 - 1, 0x44000000);
			border(context, x1, y1, x2, y2, !active ? MUTED : highlighted ? GOLD : PANEL_EDGE);
			if (active && (highlighted || hover)) {
				border(context, x1 + 2, y1 + 2, x2 - 2, y2 - 2,
						highlighted ? 0x88F2D28A : 0x44C9963F);
				// 两端小菱形铆钉
				diamond(context, x1 + 5, y1 + getHeight() / 2, 1, highlighted ? GOLD_HI : GOLD);
				if (getWidth() > 34) {
					diamond(context, x2 - 6, y1 + getHeight() / 2, 1, highlighted ? GOLD_HI : GOLD);
				}
			}
			int color = !active ? MUTED : highlighted ? GOLD_HI : hover ? TEXT : TEXT2;
			textCentered(context, getMessage().getString(), (x1 + x2) / 2,
					y1 + (getHeight() - 8) / 2, color);
		}
	}

	/** 圣晷胶囊开关：黄铜轨道 + 日月滑块。 */
	public static class GodPill extends ButtonWidget {
		private boolean on;

		public GodPill(int x, int y, int w, int h, boolean on, PressAction action) {
			super(x, y, w, h, Text.empty(), action, DEFAULT_NARRATION_SUPPLIER);
			this.on = on;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered() && active;
			int x1 = getX();
			int y1 = getY();
			int x2 = x1 + getWidth();
			int y2 = y1 + getHeight();
			context.fill(x1, y1, x2, y2, on ? (hover ? BRASS_DEEP : GOLD_DIM) : (hover ? 0xFF322A20 : 0xFF211A14));
			// 内凹线
			context.fill(x1 + 1, y1 + 1, x2 - 1, y1 + 2, 0x66000000);
			border(context, x1, y1, x2, y2, on ? GOLD_HI : PANEL_EDGE);
			int knob = Math.max(4, getHeight() - 4);
			int kx = on ? x2 - knob - 2 : x1 + 2;
			diamond(context, kx + knob / 2, y1 + getHeight() / 2, Math.max(2, knob / 2),
					on ? 0xFFF2E2B8 : 0xFF6E6454);
		}
	}

	/** 卷宗签条页签：左侧签条缺口 + 鎏金竖脊 + 菱形印记。 */
	public static class GodTab extends ButtonWidget {
		private final boolean active;

		public GodTab(int x, int y, int w, int h, String label, boolean active, PressAction action) {
			super(x, y, w, h, Text.literal(label), action, DEFAULT_NARRATION_SUPPLIER);
			this.active = active;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered() && active;
			int x1 = getX();
			int y1 = getY();
			int x2 = x1 + getWidth();
			int y2 = y1 + getHeight();
			if (active || hover) {
				context.fill(x1, y1, x2, y2, active ? 0xFF2A2015 : 0xFF1E1710);
				// 签条上下切边
				context.fill(x1 + 2, y1, x2 - 2, y1 + 1, active ? GOLD : 0x66C9963F);
				context.fill(x1 + 2, y2 - 1, x2 - 2, y2, active ? BRASS_DEEP : 0x44C9963F);
			}
			if (active) {
				// 左侧鎏金脊 + 右侧签条压痕
				context.fill(x1, y1, x1 + 3, y2, GOLD_HI);
				context.fill(x1 + 3, y1, x1 + 4, y2, BRASS_DEEP);
				context.fill(x2 - 1, y1, x2, y2, 0x88C9963F);
				// 右侧小菱形书签
				diamond(context, x2 - 10, y1 + getHeight() / 2, 2, GOLD);
			}
			int iconX = x1 + 16;
			int iconY = y1 + getHeight() / 2;
			diamond(context, iconX, iconY, active ? 4 : 3, active ? GOLD_HI : MUTED);
			if (active) {
				dot(context, iconX, iconY, 2, 0xFF3A260E);
			}
			text(context, getMessage().getString(), x1 + 28,
					y1 + (getHeight() - 8) / 2, active ? TEXT : TEXT2);
		}
	}
}