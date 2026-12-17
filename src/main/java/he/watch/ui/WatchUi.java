package he.watch.ui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;

import java.util.List;

/**
 * 记忆投影面板的本地样式助手（配色 / 底板 / 平面按钮）。
 *
 * <p>刻意放在 {@code he.watch.ui} 包内、不依赖 {@code he.client.GodUi}，
 * 以满足 B 线「只依赖 WatchApi + he/watch/api + WatchChannels」的约束；
 * 配色与既有神谕面板保持一致（深底 + 金描边）。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchUi {

	public static final int PANEL_BG = 0xF00C0C10;
	public static final int PANEL_EDGE = 0xFF2A2A31;
	public static final int CARD = 0xFF15151B;
	public static final int CARD_HI = 0xFF1E1E24;
	public static final int GOLD = 0xFFD8B36A;
	public static final int GOLD_HI = 0xFFEECD8D;
	public static final int TEXT = 0xFFEFE9DC;
	public static final int TEXT2 = 0xFF9A9588;
	public static final int MUTED = 0xFF6E6A60;
	public static final int RED = 0xFFC45C4A;
	public static final int YELLOW = 0xFFE0C060;
	public static final int GREEN = 0xFF7FC46A;

	/** 多行文本的行高（px）。 */
	public static final int LINE_HEIGHT = 10;

	private WatchUi() {
	}

	public static void border(DrawContext context, int x1, int y1, int x2, int y2, int color) {
		context.fill(x1, y1, x2, y1 + 1, color);
		context.fill(x1, y2 - 1, x2, y2, color);
		context.fill(x1, y1, x1 + 1, y2, color);
		context.fill(x2 - 1, y1, x2, y2, color);
	}

	public static void panel(DrawContext context, int x, int y, int w, int h) {
		context.fill(x, y, x + w, y + h, PANEL_BG);
		border(context, x, y, x + w, y + h, PANEL_EDGE);
	}

	public static void text(DrawContext context, String value, int x, int y, int color) {
		context.drawText(MinecraftClient.getInstance().textRenderer, value, x, y, color, false);
	}

	public static void text(DrawContext context, Text value, int x, int y, int color) {
		context.drawText(MinecraftClient.getInstance().textRenderer, value, x, y, color, false);
	}

	public static void textCentered(DrawContext context, String value, int cx, int y, int color) {
		context.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer,
				value, cx, y, color);
	}

	public static void textCentered(DrawContext context, Text value, int cx, int y, int color) {
		context.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer,
				value, cx, y, color);
	}

	public static void textRight(DrawContext context, String value, int right, int y, int color) {
		int width = MinecraftClient.getInstance().textRenderer.getWidth(value);
		context.drawText(MinecraftClient.getInstance().textRenderer, value,
				right - width, y, color, false);
	}

	/**
	 * 按 maxWidth 自动换行绘制文本，返回占用的总高度（每行 {@link #LINE_HEIGHT} px）。
	 * 用于英文等较长文案，避免溢出面板右边界。
	 */
	public static int textWrapped(DrawContext context, Text value, int x, int y,
								   int maxWidth, int color) {
		TextRenderer renderer = MinecraftClient.getInstance().textRenderer;
		List<OrderedText> lines = renderer.wrapLines(value, maxWidth);
		for (int i = 0; i < lines.size(); i++) {
			context.drawText(renderer, lines.get(i), x, y + i * LINE_HEIGHT, color, false);
		}
		return lines.size() * LINE_HEIGHT;
	}

	/** 平面按钮：选中态金色描边，悬停提亮。 */
	public static class Button extends ButtonWidget {

		private final boolean highlighted;

		public Button(int x, int y, int w, int h, Text label, boolean highlighted,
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
			int color = !active ? MUTED : (highlighted ? GOLD_HI : (hover ? TEXT : TEXT2));
			textCentered(context, getMessage(), getX() + getWidth() / 2,
					getY() + (getHeight() - 8) / 2, color);
		}
	}
}
