package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;

/**
 * 五无轮盘：按住 R 打开，移动选择，松开切换。
 *
 * <p>单键、独立于神谕面板，随手就能开关一条规则。
 * 选中的判定是「鼠标离哪张卡最近」，所以手不用精确压在卡上。
 *
 * <p>松开 R 时才真正切换：中途按 ESC 是「这次不算」。
 *
 * @author 长河
 * @license MIT
 */
public class GodRadialScreen extends Screen {

	private static final String[] NAMES = {"无人见", "无人闻", "无人记", "无位", "无我"};
	private static final String[] TAGS = {"无视", "无闻", "无念", "无形", "无我"};
	private static final String[] DESCS = {"十级失明", "十级断听", "十级断念", "抹除方块", "代打模式"};

	/** 五个扇位的角度（度）：正上、右上、右下、左下、左上。 */
	private static final double[] ANGLES = {-90, -18, 54, 126, 198};

	private int selected = -1;
	private int cardW;
	private int cardH;
	private int ringRadius;
	private int cx;
	private int cy;

	public GodRadialScreen() {
		super(Text.literal("五无"));
	}

	@Override
	protected void init() {
		cx = width / 2;
		cy = height / 2 + 6;
		ringRadius = (int) (Math.min(width, height) * 0.30);
		cardW = Math.min(120, Math.max(86, width / 4));
		cardH = 30;
	}

	@Override
	public void tick() {
		super.tick();
		MinecraftClient client = MinecraftClient.getInstance();
		if (!GodKeys.radialDown(client)) {
			if (selected >= 0) {
				applyToggle(selected);
			}
			client.setScreen(null);
		}
	}

	private void applyToggle(int index) {
		if (index < 0 || index >= 5) {
			return;
		}
		GodClientState.toggles ^= 1 << index;
		GodClientState.send("toggle", index, "");
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		context.fill(0, 0, width, height, 0xC0000000);

		// 背景同心圆
		for (int i = 1; i <= 3; i++) {
			GodUi.ring(context, cx, cy, ringRadius * i / 3, 0x14D8B36A);
		}
		GodUi.ring(context, cx, cy, ringRadius + 8, 0x18D8B36A);

		context.drawCenteredTextWithShadow(textRenderer, "五 无", cx, 18, GodUi.TEXT);
		context.drawCenteredTextWithShadow(textRenderer,
				"按住 R 打开 · 移动选择 · 松开切换 · ESC 关闭", cx, 32, GodUi.MUTED);

		int hovered = hoverIndex(mouseX, mouseY);
		selected = hovered;

		for (int i = 0; i < 5; i++) {
			double angle = Math.toRadians(ANGLES[i]);
			int x = cx + (int) Math.round(Math.cos(angle) * ringRadius);
			int y = cy + (int) Math.round(Math.sin(angle) * ringRadius);
			drawCard(context, i, x, y, i == hovered);
		}

		drawCenter(context);
		context.drawCenteredTextWithShadow(textRenderer,
				"单键轮盘 · 独立于神谕面板 · 随时切换", cx, height - 26, GodUi.MUTED);
		super.render(context, mouseX, mouseY, delta);
	}

	private void drawCard(DrawContext context, int index, int centerX, int centerY, boolean hover) {
		int x1 = centerX - cardW / 2;
		int y1 = centerY - cardH / 2;
		int x2 = x1 + cardW;
		int y2 = y1 + cardH;
		boolean on = GodClientState.toggle(index);
		boolean danger = index == 4;

		context.fill(x1, y1, x2, y2, hover ? GodUi.CARD_ON : 0xD814141A);
		GodUi.border(context, x1, y1, x2, y2, hover ? GodUi.GOLD : GodUi.PANEL_EDGE);
		if (on) {
			context.fill(x1, y1, x1 + 2, y2, GodUi.GOLD);
		}

		GodUi.ring(context, x1 + 11, y1 + cardH / 2, 4, on ? GodUi.GOLD : GodUi.MUTED);
		GodUi.dot(context, x1 + 11, y1 + cardH / 2, 2, on ? GodUi.GOLD_HI : GodUi.MUTED);

		GodUi.text(context, NAMES[index], x1 + 20, y1 + 5,
				danger ? GodUi.RED : (hover ? GodUi.GOLD_HI : GodUi.TEXT));
		GodUi.text(context, TAGS[index], x1 + 20 + textRenderer.getWidth(NAMES[index]) + 4,
				y1 + 6, GodUi.MUTED);
		GodUi.text(context, DESCS[index], x1 + 20, y1 + 16, GodUi.TEXT2);

		GodUi.dot(context, x2 - 8, y1 + 7, 3, on ? GodUi.GOLD_HI : 0xFF3A3A42);
	}

	private void drawCenter(DrawContext context) {
		int on = 0;
		for (int i = 0; i < 5; i++) {
			if (GodClientState.toggle(i)) {
				on++;
			}
		}
		GodUi.ring(context, cx, cy, 34, 0x40D8B36A);
		GodUi.ring(context, cx, cy, 30, 0x28D8B36A);
		context.drawCenteredTextWithShadow(textRenderer, on + " / 5", cx, cy - 12, GodUi.GOLD_HI);
		context.drawCenteredTextWithShadow(textRenderer, on == 5 ? "全部开启" : "部分开启",
				cx, cy, GodUi.TEXT2);
		context.drawCenteredTextWithShadow(textRenderer, "无冷却 · 无代价", cx, cy + 12, GodUi.MUTED);
	}

	private int hoverIndex(int mouseX, int mouseY) {
		// 先看鼠标是不是正好压在卡上
		for (int i = 0; i < 5; i++) {
			double angle = Math.toRadians(ANGLES[i]);
			int x = cx + (int) Math.round(Math.cos(angle) * ringRadius);
			int y = cy + (int) Math.round(Math.sin(angle) * ringRadius);
			if (mouseX >= x - cardW / 2 - 8 && mouseX <= x + cardW / 2 + 8
					&& mouseY >= y - cardH / 2 - 8 && mouseY <= y + cardH / 2 + 8) {
				return i;
			}
		}
		// 没压中卡就按方向选扇位：鼠标往哪一偏，就选那一张
		double dx = mouseX - cx;
		double dy = mouseY - cy;
		if (Math.sqrt(dx * dx + dy * dy) < 16.0) {
			return -1;
		}
		double angle = Math.toDegrees(Math.atan2(dy, dx));
		int best = -1;
		double bestDelta = 360.0;
		for (int i = 0; i < 5; i++) {
			double delta = Math.abs(normalizeAngle(angle - ANGLES[i]));
			if (delta < bestDelta) {
				bestDelta = delta;
				best = i;
			}
		}
		return best;
	}

	private static double normalizeAngle(double degrees) {
		double value = degrees % 360.0;
		if (value > 180.0) {
			value -= 360.0;
		} else if (value < -180.0) {
			value += 360.0;
		}
		return value;
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		int index = hoverIndex((int) mouseX, (int) mouseY);
		if (index >= 0) {
			applyToggle(index);
			selected = -1;
			return true;
		}
		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public boolean shouldPause() {
		return false;
	}
}
