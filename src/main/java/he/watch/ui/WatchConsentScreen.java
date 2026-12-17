package he.watch.ui;

import he.watch.api.WatchSettings;
import he.watch.control.WatchMessages;
import he.watch.control.client.ClientWatchState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;

/**
 * 主人侧观看请求同意面板（不自动弹出；由聊天里的 {@code [面板]} 或
 * {@code /watchconsent ui <id>} 打开，聊天里的 {@code [同意]/[拒绝]} 可直接点）。
 *
 * <p>必须包含隐私说明「仅传输游戏画面，不含聊天栏/桌面」。
 *
 * @author 长河
 * @license MIT
 */
public class WatchConsentScreen extends Screen {

	private static final int PANEL_W = 340;
	private static final int PANEL_H = 252;
	private static final int PAD = 16;

	private final ClientWatchState.ConsentInfo info;

	public WatchConsentScreen(ClientWatchState.ConsentInfo info) {
		super(Text.translatable(WatchMessages.SCREEN_CONSENT_TITLE));
		this.info = info;
	}

	@Override
	protected void init() {
		int x0 = (width - PANEL_W) / 2;
		int y0 = (height - PANEL_H) / 2;
		int btnY = y0 + PANEL_H - 28;
		int btnW = 120;
		int gap = 10;
		int startX = x0 + (PANEL_W - (btnW * 2 + gap)) / 2;

		boolean active = isActive();
		addDrawableChild(new WatchUi.Button(startX, btnY, btnW, 20,
				Text.translatable(WatchMessages.SCREEN_CONSENT_ACCEPT), true,
				b -> answer(true))).active = active;
		addDrawableChild(new WatchUi.Button(startX + btnW + gap, btnY, btnW, 20,
				Text.translatable(WatchMessages.SCREEN_CONSENT_DENY), false,
				b -> answer(false))).active = active;
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		int x0 = (width - PANEL_W) / 2;
		int y0 = (height - PANEL_H) / 2;
		WatchUi.panel(context, x0, y0, PANEL_W, PANEL_H);

		WatchUi.textCentered(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_TITLE),
				x0 + PANEL_W / 2, y0 + 12, WatchUi.GOLD_HI);

		WatchSettings settings = info.settings();
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_VIEWER, info.viewerName()),
				x0 + PAD, y0 + 34, WatchUi.TEXT);

		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_PRESET,
						WatchMessages.presetName(settings.preset()),
						settings.preset().width(), settings.preset().height()),
				x0 + PAD, y0 + 54, WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_FPS, settings.fps()),
				x0 + PAD, y0 + 70, WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_BANDWIDTH, info.estimatedKbps()),
				x0 + PAD, y0 + 86, WatchUi.TEXT2);

		int loadLevel = settings.loadLevel();
		int loadColor = loadLevel == 2 ? WatchUi.RED
				: loadLevel == 1 ? WatchUi.YELLOW : WatchUi.TEXT2;
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_LOAD,
						settings.encoderLoadPercent() + "%",
						Text.translatable(WatchMessages.loadLevelKey(loadLevel))),
				x0 + PAD, y0 + 102, loadColor);

		int contentW = PANEL_W - PAD * 2;
		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_CONSENT_PRIVACY),
				x0 + PAD, y0 + 122, contentW, WatchUi.GREEN);
		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_CONSENT_HINT),
				x0 + PAD, y0 + 148, contentW, WatchUi.MUTED);

		if (!isActive()) {
			WatchUi.text(context, Text.translatable(WatchMessages.SCREEN_CONSENT_EXPIRED),
					x0 + PAD, y0 + 180, WatchUi.RED);
		}

		super.render(context, mouseX, mouseY, delta);
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	private boolean isActive() {
		ClientWatchState.ConsentInfo current = ClientWatchState.ownerConsent();
		return current != null && current.requestId() == info.requestId();
	}

	private void answer(boolean accepted) {
		ClientWatchState.reply(info.requestId(), accepted);
		close();
	}
}
