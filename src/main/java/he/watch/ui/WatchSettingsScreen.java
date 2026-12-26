package he.watch.ui;

import he.watch.api.WatchPreset;
import he.watch.api.WatchSettings;
import he.watch.control.WatchMessages;
import he.watch.control.client.ClientWatchState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.UUID;

/**
 * 记忆投影设置面板（0x02 S2C_PANEL 到达后打开）。
 *
 * <p>四档画质（320×180 / 480×270 / 854×480 / 1280×720）+ 20–60fps 步进 5 滑杆，
 * 实时显示 {@link WatchSettings#estimatedKbps()} 预估带宽与
 * {@link WatchSettings#encoderLoadPercent()} 推流端负载；负载 1 级标黄、2 级标红但仍允许申请。
 * 1.20.56：冷青监视器主题 + 按窗口大小等比收缩布局（小 GUI 缩放 / 窄窗口不溢出）。
 *
 * @author 长河
 * @license MIT
 */
public class WatchSettingsScreen extends Screen {

	private static final int PANEL_W = 380;
	private static final int PANEL_H = 256;
	private static final int PAD = 16;
	private static final int PRESET_BTN_W = 172;
	private static final int PRESET_BTN_H = 20;
	private static final int PRESET_GAP_X = 8;
	private static final int PRESET_GAP_Y = 6;

	private final String ownerName;
	private final UUID ownerUuid;
	private final boolean ownerStreaming;

	private int selectedOrdinal = WatchPreset.BALANCED.ordinal();
	private int fps = WatchSettings.DEFAULT_FPS;

	public WatchSettingsScreen(String ownerName, UUID ownerUuid, boolean ownerStreaming) {
		super(Text.translatable(WatchMessages.SCREEN_SETTINGS_TITLE));
		this.ownerName = ownerName == null ? "" : ownerName;
		this.ownerUuid = ownerUuid;
		this.ownerStreaming = ownerStreaming;
	}

	private int pw() {
		return Math.min(PANEL_W, Math.max(240, width - 12));
	}

	private int ph() {
		return Math.min(PANEL_H, Math.max(180, height - 12));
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

	private int presetBtnW() {
		int gap = Math.max(4, Math.round(PRESET_GAP_X * scale()));
		int available = pw() - pad() * 2 - gap;
		return Math.min(PRESET_BTN_W, Math.max(80, available / 2));
	}

	private int presetGapX() {
		return Math.max(4, Math.round(PRESET_GAP_X * scale()));
	}

	private int presetButtonH() {
		return Math.round(PRESET_BTN_H * Math.min(1.0F, Math.max(0.82F, scale())));
	}

	@Override
	protected void init() {
		int x0 = px();
		int gridX = x0 + pad();
		int gridY = oy(62);
		int bw = presetBtnW();
		int bh = presetButtonH();
		int gapX = presetGapX();
		int gapY = Math.max(4, Math.round(PRESET_GAP_Y * scale()));

		// 四档按钮：2×2 网格
		WatchPreset[] presets = WatchPreset.values();
		for (int i = 0; i < presets.length; i++) {
			WatchPreset preset = presets[i];
			int col = i % 2;
			int row = i / 2;
			int bx = gridX + col * (bw + gapX);
			int by = gridY + row * (bh + gapY);
			Text label = Text.translatable(WatchMessages.SCREEN_SETTINGS_PRESET_BUTTON,
					WatchMessages.presetName(preset), preset.width(), preset.height());
			final int ordinal = preset.ordinal();
			addDrawableChild(new WatchUi.Button(bx, by, bw, bh, label,
					ordinal == selectedOrdinal, b -> {
						selectedOrdinal = ordinal;
						clearChildren();
						init();
					}));
		}

		// FPS 滑杆：20–60，步进 5（冷青监视器主题 MonitorSlider）
		int sliderX = x0 + pad();
		int sliderY = oy(116);
		addDrawableChild(new WatchUi.MonitorSlider(sliderX, sliderY, pw() - pad() * 2, 20,
				fps, WatchSettings.MIN_FPS, WatchSettings.MAX_FPS, WatchSettings.FPS_STEP,
				value -> fps = value));

		// 底部按钮
		int btnY = py() + ph() - 28;
		int availableW = pw() - pad() * 2;
		int applyW = Math.min(150, Math.max(80, availableW - 10 - 90));
		int cancelW = Math.min(100, Math.max(70, availableW - 10 - applyW));
		int totalW = applyW + 10 + cancelW;
		int startX = x0 + (pw() - totalW) / 2;
		ButtonWidget apply = addDrawableChild(new WatchUi.Button(startX, btnY, applyW, 20,
				Text.translatable(WatchMessages.SCREEN_SETTINGS_APPLY), true, b -> apply()));
		// 主人正在直播时服务端必然拒绝，客户端先禁用，避免无效申请
		apply.active = !ownerStreaming;
		addDrawableChild(new WatchUi.Button(startX + applyW + 10, btnY, cancelW, 20,
				Text.translatable(WatchMessages.SCREEN_SETTINGS_CANCEL), false,
				b -> close()));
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
				Text.translatable(WatchMessages.SCREEN_SETTINGS_TITLE),
				x0 + panelW / 2, oy(12), WatchUi.GOLD_HI);

		MutableText ownerLine = Text.translatable(WatchMessages.SCREEN_SETTINGS_OWNER, ownerName);
		if (ownerStreaming) {
			ownerLine.append(Text.translatable(WatchMessages.SCREEN_SETTINGS_OWNER_STREAMING)
					.formatted(Formatting.RED));
		}
		WatchUi.text(context, ownerLine, textX, oy(32), WatchUi.TEXT2);

		WatchUi.text(context, Text.translatable(WatchMessages.SCREEN_SETTINGS_PRESET_LABEL),
				textX, oy(50), WatchUi.TEXT2);

		WatchSettings settings = currentSettings();
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_SETTINGS_BANDWIDTH,
						settings.estimatedKbps(), settings.bandwidthText()),
				textX, oy(144), WatchUi.TEXT);

		int loadLevel = settings.loadLevel();
		int loadColor = loadLevel == 2 ? WatchUi.RED
				: loadLevel == 1 ? WatchUi.YELLOW : WatchUi.TEXT2;
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_SETTINGS_LOAD,
						settings.encoderLoadPercent() + "%",
						Text.translatable(WatchMessages.loadLevelKey(loadLevel))),
				textX, oy(158), loadColor);

		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_SETTINGS_LOAD_HINT),
				textX, oy(176), panelW - pad() * 2, WatchUi.MUTED);

		if (ownerStreaming) {
			int warnY = Math.min(oy(200), y0 + panelH - 42);
			WatchUi.text(context,
					Text.translatable(WatchMessages.SCREEN_SETTINGS_OWNER_BUSY_WARN),
					textX, warnY, WatchUi.RED);
		}

		super.render(context, mouseX, mouseY, delta);
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	private WatchSettings currentSettings() {
		return new WatchSettings(WatchPreset.byOrdinal(selectedOrdinal), fps);
	}

	private void apply() {
		if (ownerUuid == null) {
			close();
			return;
		}
		ClientWatchState.requestWatch(ownerUuid, currentSettings());
		close();
	}
}