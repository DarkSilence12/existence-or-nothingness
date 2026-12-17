package he.watch.ui;

import he.watch.api.WatchPreset;
import he.watch.api.WatchSettings;
import he.watch.control.WatchMessages;
import he.watch.control.client.ClientWatchState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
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

	@Override
	protected void init() {
		int x0 = (width - PANEL_W) / 2;
		int y0 = (height - PANEL_H) / 2;

		// 四档按钮：2×2 网格
		int gridX = x0 + PAD;
		int gridY = y0 + 62;
		WatchPreset[] presets = WatchPreset.values();
		for (int i = 0; i < presets.length; i++) {
			WatchPreset preset = presets[i];
			int col = i % 2;
			int row = i / 2;
			int bx = gridX + col * (PRESET_BTN_W + PRESET_GAP_X);
			int by = gridY + row * (PRESET_BTN_H + PRESET_GAP_Y);
			Text label = Text.translatable(WatchMessages.SCREEN_SETTINGS_PRESET_BUTTON,
					WatchMessages.presetName(preset), preset.width(), preset.height());
			final int ordinal = preset.ordinal();
			addDrawableChild(new WatchUi.Button(bx, by, PRESET_BTN_W, PRESET_BTN_H, label,
					ordinal == selectedOrdinal, b -> {
						selectedOrdinal = ordinal;
						clearChildren();
						init();
					}));
		}

		// FPS 滑杆：20–60，步进 5
		int sliderX = x0 + PAD;
		int sliderY = y0 + 116;
		addDrawableChild(new SliderWidget(sliderX, sliderY, PANEL_W - PAD * 2, 20,
				Text.empty(), valueFromFps(fps)) {
			{
				// SliderWidget 构造函数不会调用 updateMessage，这里补一次让初始 FPS 可见
				updateMessage();
			}

			@Override
			protected void updateMessage() {
				setMessage(Text.translatable(WatchMessages.SCREEN_SETTINGS_FPS, fps));
			}

			@Override
			protected void applyValue() {
				fps = fpsFromValue(this.value);
				this.value = valueFromFps(fps);
				updateMessage();
			}
		});

		// 底部按钮
		int btnY = y0 + PANEL_H - 28;
		int applyW = 150;
		int cancelW = 100;
		int totalW = applyW + 10 + cancelW;
		int startX = x0 + (PANEL_W - totalW) / 2;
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
		int x0 = (width - PANEL_W) / 2;
		int y0 = (height - PANEL_H) / 2;
		WatchUi.panel(context, x0, y0, PANEL_W, PANEL_H);

		WatchUi.textCentered(context,
				Text.translatable(WatchMessages.SCREEN_SETTINGS_TITLE),
				x0 + PANEL_W / 2, y0 + 12, WatchUi.GOLD_HI);

		MutableText ownerLine = Text.translatable(WatchMessages.SCREEN_SETTINGS_OWNER, ownerName);
		if (ownerStreaming) {
			ownerLine.append(Text.translatable(WatchMessages.SCREEN_SETTINGS_OWNER_STREAMING)
					.formatted(Formatting.RED));
		}
		WatchUi.text(context, ownerLine, x0 + PAD, y0 + 32, WatchUi.TEXT2);

		WatchUi.text(context, Text.translatable(WatchMessages.SCREEN_SETTINGS_PRESET_LABEL),
				x0 + PAD, y0 + 50, WatchUi.TEXT2);

		WatchSettings settings = currentSettings();
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_SETTINGS_BANDWIDTH,
						settings.estimatedKbps(), settings.bandwidthText()),
				x0 + PAD, y0 + 144, WatchUi.TEXT);

		int loadLevel = settings.loadLevel();
		int loadColor = loadLevel == 2 ? WatchUi.RED
				: loadLevel == 1 ? WatchUi.YELLOW : WatchUi.TEXT2;
		WatchUi.text(context,
				Text.translatable(WatchMessages.SCREEN_SETTINGS_LOAD,
						settings.encoderLoadPercent() + "%",
						Text.translatable(WatchMessages.loadLevelKey(loadLevel))),
				x0 + PAD, y0 + 158, loadColor);

		WatchUi.textWrapped(context, Text.translatable(WatchMessages.SCREEN_SETTINGS_LOAD_HINT),
				x0 + PAD, y0 + 176, PANEL_W - PAD * 2, WatchUi.MUTED);

		if (ownerStreaming) {
			WatchUi.text(context,
					Text.translatable(WatchMessages.SCREEN_SETTINGS_OWNER_BUSY_WARN),
					x0 + PAD, y0 + 200, WatchUi.RED);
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

	/** 滑杆值 0..1 → 20..60，步进 5。 */
	private static int fpsFromValue(double value) {
		int intervals = (WatchSettings.MAX_FPS - WatchSettings.MIN_FPS) / WatchSettings.FPS_STEP;
		int step = (int) Math.round(value * intervals);
		return WatchSettings.MIN_FPS + step * WatchSettings.FPS_STEP;
	}

	private static double valueFromFps(int fps) {
		return (double) (fps - WatchSettings.MIN_FPS)
				/ (WatchSettings.MAX_FPS - WatchSettings.MIN_FPS);
	}
}
