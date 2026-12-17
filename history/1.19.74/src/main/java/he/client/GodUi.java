package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

/**
 * 神谕界面的一小块公共底板：配色、边框、圆环、胶囊开关。
 *
 * <p>面板 / 轮盘 / HUD 共用这里的颜色与画法，改一次三处一起变。
 * 所有按钮都是真正的 {@link ButtonWidget}，点击交给原版控件分发，
 * 不再自己算命中框 —— 上一版「看得见点不到」就是这么来的。
 *
 * @author 长河
 * @license MIT
 */
public final class GodUi {

	public static final int PANEL_BG = 0xF00C0C10;
	public static final int PANEL_EDGE = 0xFF2A2A31;
	public static final int CARD = 0xFF15151B;
	public static final int CARD_HI = 0xFF1E1E24;
	public static final int CARD_ON = 0xFF23201A;
	public static final int GOLD = 0xFFD8B36A;
	public static final int GOLD_HI = 0xFFEECD8D;
	public static final int GOLD_DIM = 0xFF7A5F2C;
	public static final int TEXT = 0xFFEFE9DC;
	public static final int TEXT2 = 0xFF9A9588;
	public static final int MUTED = 0xFF6E6A60;
	public static final int RED = 0xFFC45C4A;

	private GodUi() {
	}

	// ------------------------------------------------------------------
	// 基础
	// ------------------------------------------------------------------

	public static void border(DrawContext context, int x1, int y1, int x2, int y2, int color) {
		context.fill(x1, y1, x2, y1 + 1, color);
		context.fill(x1, y2 - 1, x2, y2, color);
		context.fill(x1, y1, x1 + 1, y2, color);
		context.fill(x2 - 1, y1, x2, y2, color);
	}

	public static void line(DrawContext context, int x1, int y1, int x2, int y2, int color) {
		context.fill(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2), Math.max(y1, y2), color);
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

	/** 十段式进度条（“失控阈值”那一排）。 */
	public static void segments(DrawContext context, int x, int y, int width, int height,
								int count, int filled, int current, int color, int colorCurrent,
								int colorEmpty) {
		int gap = 2;
		int seg = Math.max(1, (width - gap * (count - 1)) / count);
		for (int i = 0; i < count; i++) {
			int sx = x + i * (seg + gap);
			int fillColor = i < filled ? color : colorEmpty;
			if (i == current) {
				fillColor = colorCurrent;
			}
			context.fill(sx, y, sx + seg, y + height, fillColor);
		}
	}

	// ------------------------------------------------------------------
	// 控件
	// ------------------------------------------------------------------

	/** 平面按钮。 */
	public static class GodButton extends ButtonWidget {
		protected final boolean highlighted;

		public GodButton(int x, int y, int w, int h, Text label, boolean highlighted,
						 PressAction action) {
			super(x, y, w, h, label, action, DEFAULT_NARRATION_SUPPLIER);
			this.highlighted = highlighted;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered();
			context.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(),
					hover ? CARD_HI : CARD);
			border(context, getX(), getY(), getX() + getWidth(), getY() + getHeight(),
					highlighted ? GOLD : PANEL_EDGE);
			int color = highlighted ? GOLD_HI : (hover ? TEXT : TEXT2);
			textCentered(context, getMessage().getString(), getX() + getWidth() / 2,
					getY() + (getHeight() - 8) / 2, color);
		}
	}

	/** 胶囊开关：整块可点，点一下切一次。 */
	public static class GodPill extends ButtonWidget {
		private boolean on;

		public GodPill(int x, int y, int w, int h, boolean on, PressAction action) {
			super(x, y, w, h, Text.empty(), action, DEFAULT_NARRATION_SUPPLIER);
			this.on = on;
		}

		public void setOn(boolean on) {
			this.on = on;
		}

		public boolean isOn() {
			return on;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered();
			int track = on ? (hover ? GOLD : GOLD_DIM) : (hover ? 0xFF3A3A42 : 0xFF2A2A31);
			context.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), track);
			border(context, getX(), getY(), getX() + getWidth(), getY() + getHeight(),
					on ? GOLD_HI : PANEL_EDGE);
			int knob = getHeight() - 4;
			int kx = on ? getX() + getWidth() - knob - 2 : getX() + 2;
			context.fill(kx, getY() + 2, kx + knob, getY() + 2 + knob,
					on ? 0xFF15100A : 0xFF6E6A60);
		}
	}

	/** 左侧标签页：一条金色竖线 + 图标 + 名字。 */
	public static class GodTab extends ButtonWidget {
		private final boolean active;

		public GodTab(int x, int y, int w, int h, String label, boolean active, PressAction action) {
			super(x, y, w, h, Text.literal(label), action, DEFAULT_NARRATION_SUPPLIER);
			this.active = active;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = isHovered();
			if (active || hover) {
				context.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(),
						active ? CARD_ON : CARD);
			}
			if (active) {
				context.fill(getX(), getY(), getX() + 2, getY() + getHeight(), GOLD_HI);
			}
			int iconX = getX() + 14;
			int iconY = getY() + getHeight() / 2;
			ring(context, iconX, iconY, 5, active ? GOLD_HI : MUTED);
			dot(context, iconX, iconY, 2, active ? GOLD_HI : MUTED);
			text(context, getMessage().getString(), getX() + 26,
					getY() + (getHeight() - 8) / 2, active ? TEXT : TEXT2);
		}
	}
}
