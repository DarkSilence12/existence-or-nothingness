package he.watch.ui;

import he.watch.api.WatchSettings;
import he.watch.control.WatchMessages;
import he.watch.control.client.ClientWatchState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;

/**
 * 观看中再次输入「观看」打开的状态面板：档位 / 实际帧率 / 预估带宽 / 停止按钮。
 *
 * <p>改设置需要先停止再重新申请（面板内说明）。
 * 1.20.56：冷青监视器主题 + 按窗口大小等比收缩布局（小 GUI 缩放 / 窄窗口不溢出）。
 *
 * @author 长河
 * @license MIT
 */
public class WatchStatusScreen extends Screen {

	private static final int PANEL_W = 320;
	private static final int PANEL_H = 214;
	private static final int PAD = 16;

	public WatchStatusScreen() {
		super(Text.translatable(WatchMessages.SCREEN_STATUS_TITLE));
	}

	private int pw() {
		return Math.min(PANEL_W, Math.max(180, width - 12));
	}

	private int ph() {
		return Math.min(PANEL_H, Math.max(150, height - 12));
	}

	private int px() {
		return (width - pw()) / 2;
	}

	private int py() {
		return (height - ph()) / 2;
	}

	private float scale() {
		return Math.min(1.0F, Math.min(pw() / (float) PANEL_W, ph() / (float) PANEL_H));
	}

	private int oy(int base) {
		return py() + Math.round(base * scale());
	}

	private int pad() {
		return Math.round(PAD * scale());
	}

	@Override
	protected void init() {
		int x0 = px();
		int y0 = py();
		int panelW = pw();
		int panelH = ph();
		int btnY = y0 + panelH - 28;

		ClientWatchState.StreamInfo stream = ClientWatchState.stream();
		if (stream == null) {
			int bw = Math.min(120, panelW - pad() * 2);
			addDrawableChild(new WatchUi.Button(x0 + panelW / 2 - bw / 2, btnY, bw, 20,
					Text.translatable(WatchMessages.SCREEN_STATUS_CLOSE), false,
					b -> close()));
			return;
		}

		int bw = Math.min(160, panelW - pad() * 2);
		addDrawableChild(new WatchUi.Button(x0 + panelW / 2 - bw / 2, btnY, bw, 20,
				Text.translatable(WatchMessages.SCREEN_STATUS_STOP), true,
				b -> {
					ClientWatchState.stopFromScreen();
					close();
				}));
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		int x0 = px();
		int y0 = py();
		int panelW = pw();
		int panelH = ph();
		int textX = x0 + pad();
		WatchUi.panel(context, x0, y0, panelW, panelH);

		WatchUi.textCentered(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_TITLE),
				x0 + panelW / 2, oy(12), WatchUi.GOLD_HI);

		ClientWatchState.StreamInfo stream = ClientWatchState.stream();
		if (stream == null) {
			WatchUi.textCentered(context,
					Text.translatable(WatchMessages.SCREEN_STATUS_CLOSE),
					x0 + panelW / 2, y0 + panelH / 2 - 12, WatchUi.MUTED);
			super.render(context, mouseX, mouseY, delta);
			return;
		}

		WatchSettings settings = stream.settings();
		if (stream.ownerRole()) {
			WatchUi.text(context,
					Text.translatable(WatchMessages.SCREEN_STATUS_ROLE_OWNER, stream.viewerName()),
					textX, oy(34), WatchUi.GREEN);
		} else {
			WatchUi.text(context,
					Text.translatable(WatchMessages.SCREEN_STATUS_ROLE_VIEWER, stream.ownerName()),
					textX, oy(34), WatchUi.GREEN);
		}

		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_PRESET,
						WatchMessages.presetName(settings.preset()),
						settings.preset().width(), settings.preset().height()),
				textX, oy(56), WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_FPS, stream.fps()),
				textX, oy(72), WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_BANDWIDTH,
						settings.estimatedKbps(), settings.bandwidthText()),
				textX, oy(88), WatchUi.TEXT2);

		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_STATUS_CHANGE_HINT),
				textX, oy(112), panelW - pad() * 2, WatchUi.MUTED);

		super.render(context, mouseX, mouseY, delta);
	}

	@Override
	public boolean shouldPause() {
		return false;
	}
}