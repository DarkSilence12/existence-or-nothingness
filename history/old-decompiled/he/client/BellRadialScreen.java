package he.client;

import he.bell.BellMode;
import net.minecraft.class_2561;
import net.minecraft.class_310;
import net.minecraft.class_332;
import net.minecraft.class_437;

/**
 * 铃的五个念头轮盘：<b>按住 B</b> 打开，鼠标指哪选哪，松开生效。
 *
 * <h2>为什么单独做一轮</h2>
 * 原来只能按 B 一个个轮转，五个念头要按到想要的那个得数好几下；
 * 尤其是「唤回自我」在最后一位，实战里根本来不及。
 *
 * <p>交互和 {@link GodRadialScreen} 完全一致：单手按着 B 拖，松手才切；
 * 中途 ESC 是「这次不算」。轻点 B（不到 {@link SoulBellClient#HOLD_MS} 毫秒）
 * 仍然是老的轮转，肌肉记忆不用改。
 *
 * <p>名字 / 说明直接从 {@link BellMode#displayName()} 拿，
 * 这样和铃的 tooltip 用的是同一套翻译键。
 *
 * @author 长河
 * @license MIT
 */
public class BellRadialScreen extends class_437 {

	/** 五个扇位的角度（度）：正上、右上、右下、左下、左上。 */
	private static final double[] ANGLES = {-90, -18, 54, 126, 198};

	/** 和 BellMode 的顺序一一对应（VISION / HEARING / BODY / FIFTH / SELF）。 */
	private static final String[] DESCS = {
			"黑暗中看见鬼", "听不见就不会被找上", "身体自己动", "鬼硬直 3 秒", "10 铃魂换 30 自我"
	};

	private int selected = -1;
	private int cardW;
	private int cardH;
	private int ringRadius;
	private int cx;
	private int cy;

	public BellRadialScreen() {
		super(class_2561.method_43470("念头"));
	}

	@Override
	protected void method_25426() {
		cx = field_22789 / 2;
		cy = field_22790 / 2 + 6;
		ringRadius = (int) (Math.min(field_22789, field_22790) * 0.30);
		cardW = Math.min(126, Math.max(92, field_22789 / 4));
		cardH = 30;
	}

	@Override
	public void method_25393() {
		super.method_25393();
		class_310 client = class_310.method_1551();
		// 松开 B：鼠标停在哪张卡上就切哪个念头（没停在任何卡上就维持原样）
		if (!SoulBellClient.bellDown(client)) {
			if (selected >= 0) {
				apply(selected);
			}
			client.method_1507(null);
		}
	}

	/** 切换到一个念头（服务端做校验 / 提示）。 */
	private void apply(int index) {
		BellMode[] values = BellMode.values();
		if (index < 0 || index >= values.length) {
			return;
		}
		SoulBellClient.sendMode(values[index].ordinal());
	}

	/** 当前铃上挂着的念头序号，没有铃返回 -1。 */
	private static int currentMode() {
		class_310 client = class_310.method_1551();
		if (client.field_1724 == null) {
			return -1;
		}
		BellMode mode = BellMode.get(client.field_1724.method_6047());
		return mode == null ? -1 : mode.ordinal();
	}

	@Override
	public void method_25394(class_332 context, int mouseX, int mouseY, float delta) {
		context.method_25294(0, 0, field_22789, field_22790, 0xC0000000);

		for (int i = 1; i <= 3; i++) {
			GodUi.ring(context, cx, cy, ringRadius * i / 3, 0x14D8B36A);
		}
		GodUi.ring(context, cx, cy, ringRadius + 8, 0x18D8B36A);

		context.method_25300(field_22793, "念 头", cx, 18, GodUi.TEXT);
		context.method_25300(field_22793,
				"按住 B 打开 · 移动选择 · 松开切换 · ESC 关闭", cx, 32, GodUi.MUTED);

		int hovered = hoverIndex(mouseX, mouseY);
		selected = hovered;

		BellMode[] values = BellMode.values();
		int current = currentMode();
		for (int i = 0; i < values.length && i < ANGLES.length; i++) {
			double angle = Math.toRadians(ANGLES[i]);
			int x = cx + (int) Math.round(Math.cos(angle) * ringRadius);
			int y = cy + (int) Math.round(Math.sin(angle) * ringRadius);
			drawCard(context, i, values[i], x, y, i == hovered, i == current);
		}

		drawCenter(context);
		context.method_25300(field_22793,
				"轻点 B 仍是老的轮转", cx, field_22790 - 26, GodUi.MUTED);
		super.method_25394(context, mouseX, mouseY, delta);
	}

	private void drawCard(class_332 context, int index, BellMode mode,
						  int centerX, int centerY, boolean hover, boolean current) {
		int x1 = centerX - cardW / 2;
		int y1 = centerY - cardH / 2;
		int x2 = x1 + cardW;
		int y2 = y1 + cardH;

		context.method_25294(x1, y1, x2, y2, hover ? GodUi.CARD_ON : 0xD814141A);
		GodUi.border(context, x1, y1, x2, y2, hover ? GodUi.GOLD : GodUi.PANEL_EDGE);
		if (current) {
			context.method_25294(x1, y1, x1 + 2, y2, GodUi.GOLD);
		}

		GodUi.ring(context, x1 + 11, y1 + cardH / 2, 4, current ? GodUi.GOLD : GodUi.MUTED);
		GodUi.dot(context, x1 + 11, y1 + cardH / 2, 2, current ? GodUi.GOLD_HI : GodUi.MUTED);

		GodUi.text(context, mode.displayName().getString(), x1 + 20, y1 + 5,
				hover ? GodUi.GOLD_HI : GodUi.TEXT);
		GodUi.text(context, index < DESCS.length ? DESCS[index] : "", x1 + 20, y1 + 16,
				GodUi.TEXT2);

		GodUi.dot(context, x2 - 8, y1 + 7, 3, current ? GodUi.GOLD_HI : 0xFF3A3A42);
	}

	private void drawCenter(class_332 context) {
		int current = currentMode();
		String name = "未持铃";
		if (current >= 0) {
			name = BellMode.values()[current].displayName().getString();
		}
		GodUi.ring(context, cx, cy, 34, 0x40D8B36A);
		GodUi.ring(context, cx, cy, 30, 0x28D8B36A);
		context.method_25300(field_22793, name, cx, cy - 8, GodUi.GOLD_HI);
		context.method_25300(field_22793, "当前念头", cx, cy + 6, GodUi.MUTED);
	}

	private int hoverIndex(int mouseX, int mouseY) {
		BellMode[] values = BellMode.values();
		// 先看鼠标是不是正好压在卡上
		for (int i = 0; i < values.length; i++) {
			double angle = Math.toRadians(ANGLES[i]);
			int x = cx + (int) Math.round(Math.cos(angle) * ringRadius);
			int y = cy + (int) Math.round(Math.sin(angle) * ringRadius);
			if (mouseX >= x - cardW / 2 - 8 && mouseX <= x + cardW / 2 + 8
					&& mouseY >= y - cardH / 2 - 8 && mouseY <= y + cardH / 2 + 8) {
				return i;
			}
		}
		// 没压中卡就按方向选扇位
		double dx = mouseX - cx;
		double dy = mouseY - cy;
		if (Math.sqrt(dx * dx + dy * dy) < 16.0) {
			return -1;
		}
		double angle = Math.toDegrees(Math.atan2(dy, dx));
		int best = -1;
		double bestDelta = 360.0;
		for (int i = 0; i < values.length; i++) {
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
	public boolean method_25402(double mouseX, double mouseY, int button) {
		int index = hoverIndex((int) mouseX, (int) mouseY);
		if (index >= 0) {
			apply(index);
			selected = -1;
			return true;
		}
		return super.method_25402(mouseX, mouseY, button);
	}

	@Override
	public boolean method_25421() {
		return false;
	}
}
