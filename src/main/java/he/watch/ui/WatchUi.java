package he.watch.ui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;

import java.util.List;
import java.util.function.IntConsumer;

/**
 * 记忆直播 / 记忆投影面板的本地样式助手（1.20.56 起为冷青监视器 · 直播风独立主题）。
 *
 * <p>刻意放在 {@code he.watch.ui} 包内、不依赖 {@code he.client.GodUi}，
 * 以满足 B 线「只依赖 WatchApi + he/watch/api + WatchChannels」的约束。
 * 视觉语言：冷青黑底 + 扫描线 + 雪花噪点 + 细窄监视器边框与角标 + 闪烁 REC 红点 + 信号条；
 * 与神谕鎏金、鬼相血红裂纹、鬼母幽紫胶片完全区分。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchUi {

	public static final int PANEL_BG = 0xF0070E11;
	public static final int PANEL_EDGE = 0xFF163A42;
	public static final int CARD = 0xFF0C171B;
	public static final int CARD_HI = 0xFF13262C;
	/** 主强调色（冷青）。保留 GOLD 命名以兼容既有引用。 */
	public static final int GOLD = 0xFF4FB6C4;
	public static final int GOLD_HI = 0xFF9EEEF5;
	public static final int TEXT = 0xFFE2F1F2;
	public static final int TEXT2 = 0xFF93B4B8;
	public static final int MUTED = 0xFF5E7B80;
	public static final int RED = 0xFFFF5A5F;
	public static final int YELLOW = 0xFFE8CC6A;
	public static final int GREEN = 0xFF6FE0C0;

	public static final int SCAN = 0xFF0E2228;
	public static final int BEZEL = 0xFF04090B;
	public static final int CYAN_DIM = 0xFF235660;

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

	/** 绘制冷青监视器面板：深青黑底 + 扫描线 + 雪花噪点 + 细窄显示器边框 + 四角角标 + REC + 信号条。 */
	public static void panel(DrawContext context, int x, int y, int w, int h) {
		int x2 = x + w;
		int y2 = y + h;
		context.fill(x - 2, y - 2, x2 + 2, y2 + 2, 0x77000000);
		context.fill(x, y, x2, y2, PANEL_BG);
		// 监视器外壳：顶部/底部窄边条
		context.fill(x, y, x2, y + 3, BEZEL);
		context.fill(x, y2 - 3, x2, y2, BEZEL);
		context.fill(x + 3, y + 3, x2 - 3, y + 4, 0x55163A42);
		// 扫描线（每 3px 一条低透明度冷青线，只铺底不压正文）
		for (int sy = y + 5; sy < y2 - 4; sy += 3) {
			context.fill(x + 3, sy, x2 - 3, sy + 1, 0x100E90A0);
		}
		// 雪花噪点（确定性伪随机，微闪）
		long frame = (System.nanoTime() / 120_000_000L);
		int seed = (int) (frame * 1103515245L + 12345L);
		for (int i = 0; i < 20; i++) {
			seed = seed * 1103515245 + 12345;
			int nx = x + 6 + ((seed >>> 8) & 0x7FFFFFFF) % Math.max(1, w - 14);
			seed = seed * 1103515245 + 12345;
			int ny = y + 6 + ((seed >>> 8) & 0x7FFFFFFF) % Math.max(1, h - 14);
			context.fill(nx, ny, nx + 1, ny + 1, 0x1CA8E6EE);
		}
		// 细窄监视器框
		border(context, x, y, x2, y2, BEZEL);
		border(context, x + 2, y + 2, x2 - 2, y2 - 2, CYAN_DIM);
		border(context, x + 4, y + 4, x2 - 4, y2 - 4, 0x40163A42);
		// 四角 L 形角标
		context.fill(x + 2, y + 2, x + 12, y + 4, GOLD);
		context.fill(x + 2, y + 2, x + 4, y + 12, GOLD);
		context.fill(x2 - 12, y + 2, x2 - 2, y + 4, GOLD);
		context.fill(x2 - 4, y + 2, x2 - 2, y + 12, GOLD);
		context.fill(x + 2, y2 - 4, x + 12, y2 - 2, GOLD);
		context.fill(x + 2, y2 - 12, x + 4, y2 - 2, GOLD);
		context.fill(x2 - 12, y2 - 4, x2 - 2, y2 - 2, GOLD);
		context.fill(x2 - 4, y2 - 12, x2 - 2, y2 - 2, GOLD);
		// 左上 REC 红点闪烁
		double t = System.nanoTime() / 1_000_000_000.0;
		boolean recOn = (t % 1.2) < 0.75;
		if (recOn) {
			context.fill(x + 7, y + 8, x + 10, y + 11, RED);
			context.fill(x + 8, y + 7, x + 9, y + 12, RED);
		} else {
			context.fill(x + 7, y + 8, x + 10, y + 11, 0x55FF5A5F);
		}
		// 右上信号条（3 格递增高）
		int bx = x2 - 24;
		int base = y + 12;
		for (int i = 0; i < 3; i++) {
			int bh = 2 + i * 2;
			int col = i == 2 ? GOLD_HI : GOLD;
			context.fill(bx + i * 5, base - bh, bx + i * 5 + 3, base, col);
		}
		// 底部细线刻度
		for (int tx = x + 14; tx < x2 - 14; tx += 22) {
			context.fill(tx, y2 - 5, tx + 10, y2 - 4, 0x44A8E6EE);
		}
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

	/** 监视器按键：直角细框 + 左侧信号 LED + 悬停冷青微光；选中态加亮边与底边高亮。 */
	public static class Button extends ButtonWidget {

		private final boolean highlighted;

		public Button(int x, int y, int w, int h, Text label, boolean highlighted,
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
			int bg = !active ? 0xFF070D0F : highlighted ? CARD_HI : hover ? 0xFF102228 : CARD;
			context.fill(x1, y1, x2, y2, bg);
			if (active && (highlighted || hover)) {
				// 顶部扫描高光 + 底部冷青亮线
				context.fill(x1 + 1, y1 + 1, x2 - 1, y1 + 2, highlighted ? GOLD_HI : GOLD);
				context.fill(x1 + 1, y2 - 2, x2 - 1, y2 - 1, highlighted ? GOLD : CYAN_DIM);
			}
			int edge = !active ? 0xFF1A2A2E : highlighted ? GOLD_HI : hover ? GOLD : PANEL_EDGE;
			border(context, x1, y1, x2, y2, edge);
			if (active) {
				// 左侧信号 LED
				context.fill(x1 + 4, y1 + getHeight() / 2 - 1, x1 + 7, y1 + getHeight() / 2 + 2,
						highlighted ? RED : (hover ? GOLD_HI : CYAN_DIM));
			}
			int color = !active ? MUTED : (highlighted ? GOLD_HI : (hover ? TEXT : TEXT2));
			textCentered(context, getMessage(), x1 + getWidth() / 2,
					y1 + (getHeight() - 8) / 2, color);
		}
	}

	/**
	 * 冷青监视器 FPS 滑杆：保留原版 SliderWidget 的拖动/键盘交互，外观替换为
	 * 细框轨道 + 冷青填充 + 竖条滑块 + 顶部刻度 + 居中帧率文本。
	 */
	public static class MonitorSlider extends SliderWidget {
		private final int min;
		private final int max;
		private final int step;
		private final IntConsumer onChange;

		public MonitorSlider(int x, int y, int w, int h, int fps, int min, int max, int step,
							 IntConsumer onChange) {
			super(x, y, w, h, Text.empty(), (double) (fps - min) / Math.max(1, max - min));
			this.min = min;
			this.max = max;
			this.step = step;
			this.onChange = onChange;
			updateMessage();
		}

		private int currentFps() {
			int intervals = Math.max(1, (max - min) / step);
			int s = (int) Math.round(this.value * intervals);
			return min + Math.max(0, Math.min(intervals, s)) * step;
		}

		@Override
		protected void updateMessage() {
			setMessage(Text.translatable("watch.screen.settings.fps", currentFps()));
		}

		@Override
		protected void applyValue() {
			int intervals = Math.max(1, (max - min) / step);
			int s = (int) Math.round(this.value * intervals);
			s = Math.max(0, Math.min(intervals, s));
			this.value = (double) s / intervals;
			updateMessage();
			if (onChange != null) {
				onChange.accept(min + s * step);
			}
		}

		@Override
		public void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			int x1 = getX();
			int y1 = getY();
			int w = getWidth();
			int h = getHeight();
			int x2 = x1 + w;
			int y2 = y1 + h;
			context.fill(x1, y1, x2, y2, 0xD00A1518);
			// 细框 + 角标
			border(context, x1, y1, x2, y2, PANEL_EDGE);
			context.fill(x1 + 1, y1 + 1, x1 + 3, y1 + 3, GOLD);
			context.fill(x2 - 3, y1 + 1, x2 - 1, y1 + 3, GOLD);
			// 轨道（内缩 6px）
			int tx1 = x1 + 6;
			int tx2 = x2 - 6;
			int ty = y1 + h - 6;
			context.fill(tx1, ty, tx2, ty + 2, 0xFF143139);
			int fillW = (int) Math.round((tx2 - tx1) * this.value);
			context.fill(tx1, ty, tx1 + fillW, ty + 2, GOLD);
			// 刻度
			for (int i = 0; i <= 8; i++) {
				int mx = tx1 + (tx2 - tx1) * i / 8;
				context.fill(mx, ty - 1, mx + 1, ty, i <= Math.round(this.value * 8) ? GOLD_HI : CYAN_DIM);
			}
			// 滑块（竖条）
			int knobX = tx1 + fillW;
			context.fill(knobX - 1, y1 + 3, knobX + 2, ty + 2, GOLD_HI);
			context.fill(knobX, y1 + 4, knobX + 1, ty + 1, 0xFFE8FCFE);
			if (isHovered() || isFocused()) {
				border(context, x1, y1, x2, y2, GOLD);
			}
			textCentered(context, getMessage(), x1 + w / 2, y1 + 3, TEXT);
		}
	}
}