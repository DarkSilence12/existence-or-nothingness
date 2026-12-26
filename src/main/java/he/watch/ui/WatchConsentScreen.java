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
 * 1.20.56：冷青监视器主题 + 按窗口大小等比收缩布局（小 GUI 缩放 / 窄窗口不溢出）。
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

	private int pw() {
		return Math.min(PANEL_W, Math.max(180, width - 12));
	}

	private int ph() {
		return Math.min(PANEL_H, Math.max(160, height - 12));
	}

	private int px() {
		return (width - pw()) / 2;
	}

	private int py() {
		return (height - ph()) / 2;
	}

	/** 相对原 340×252 设计的缩放系数（≤1），文字字号不变，只压缩留白与坐标。 */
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
		int gap = 10;
		int btnW = Math.min(120, (panelW - pad() * 2 - gap) / 2);
		int startX = x0 + (panelW - (btnW * 2 + gap)) / 2;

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
		int x0 = px();
		int y0 = py();
		int panelW = pw();
		int panelH = ph();
		int textX = x0 + pad();
		WatchUi.panel(context, x0, y0, panelW, panelH);

		WatchUi.textCentered(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_TITLE),
				x0 + panelW / 2, oy(12), WatchUi.GOLD_HI);

		WatchSettings settings = info.settings();
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_VIEWER, info.viewerName()),
				textX, oy(34), WatchUi.TEXT);

		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_PRESET,
						WatchMessages.presetName(settings.preset()),
						settings.preset().width(), settings.preset().height()),
				textX, oy(54), WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_FPS, settings.fps()),
				textX, oy(70), WatchUi.TEXT2);
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_BANDWIDTH, info.estimatedKbps()),
				textX, oy(86), WatchUi.TEXT2);

		int loadLevel = settings.loadLevel();
		int loadColor = loadLevel == 2 ? WatchUi.RED
				: loadLevel == 1 ? WatchUi.YELLOW : WatchUi.TEXT2;
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_CONSENT_LOAD,
						settings.encoderLoadPercent() + "%",
						Text.translatable(WatchMessages.loadLevelKey(loadLevel))),
				textX, oy(102), loadColor);

		int contentW = panelW - pad() * 2;
		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_CONSENT_PRIVACY),
				textX, oy(122), contentW, WatchUi.GREEN);
		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_CONSENT_HINT),
				textX, oy(148), contentW, WatchUi.MUTED);

		if (!isActive()) {
			// 过期提示不压到底部按钮
			int expiredY = Math.min(oy(180), y0 + panelH - 42);
			WatchUi.text(context, Text.translatable(WatchMessages.SCREEN_CONSENT_EXPIRED),
					textX, expiredY, WatchUi.RED);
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