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

	@Override
	protected void init() {
		int x0 = (width - PANEL_W) / 2;
		int y0 = (height - PANEL_H) / 2;
		int btnY = y0 + PANEL_H - 28;

		ClientWatchState.StreamInfo stream = ClientWatchState.stream();
		if (stream == null) {
			addDrawableChild(new WatchUi.Button(x0 + PANEL_W / 2 - 60, btnY, 120, 20,
					Text.translatable(WatchMessages.SCREEN_STATUS_CLOSE), false,
					b -> close()));
			return;
		}

		addDrawableChild(new WatchUi.Button(x0 + PANEL_W / 2 - 80, btnY, 160, 20,
				Text.translatable(WatchMessages.SCREEN_STATUS_STOP), true,
				b -> {
					ClientWatchState.stopFromScreen();
					close();
				}));
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		int x0 = (width - PANEL_W) / 2;
		int y0 = (height - PANEL_H) / 2;
		WatchUi.panel(context, x0, y0, PANEL_W, PANEL_H);

		WatchUi.textCentered(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_TITLE),
				x0 + PANEL_W / 2, y0 + 12, WatchUi.GOLD_HI);

		ClientWatchState.StreamInfo stream = ClientWatchState.stream();
		if (stream == null) {
			WatchUi.textCentered(context,
					Text.translatable(WatchMessages.SCREEN_STATUS_CLOSE),
					x0 + PANEL_W / 2, y0 + 90, WatchUi.MUTED);
			super.render(context, mouseX, mouseY, delta);
			return;
		}

		WatchSettings settings = stream.settings();
		if (stream.ownerRole()) {
			WatchUi.text(context,
					Text.translatable(WatchMessages.SCREEN_STATUS_ROLE_OWNER, stream.viewerName()),
					x0 + PAD, y0 + 34, WatchUi.GREEN);
		} else {
			WatchUi.text(context,
					Text.translatable(WatchMessages.SCREEN_STATUS_ROLE_VIEWER, stream.ownerName()),
					x0 + PAD, y0 + 34, WatchUi.GREEN);
		}

		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_PRESET,
						WatchMessages.presetName(settings.preset()),
						settings.preset().width(), settings.preset().height()),
				x0 + PAD, y0 + 56, WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_FPS, stream.fps()),
				x0 + PAD, y0 + 72, WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_STATUS_BANDWIDTH,
						settings.estimatedKbps(), settings.bandwidthText()),
				x0 + PAD, y0 + 88, WatchUi.TEXT2);

		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_STATUS_CHANGE_HINT),
				x0 + PAD, y0 + 112, PANEL_W - PAD * 2, WatchUi.MUTED);

		super.render(context, mouseX, mouseY, delta);
	}

	@Override
	public boolean shouldPause() {
		return false;
	}
}
