package he.client;

import he.skill.GuiXiangPanelUi;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

import java.util.List;

/**
 * 鬼相 · 化相面板（仅存在异类，服务端 S2C_GUIXIANG_ROSTER 下发快照后打开）。
 *
 * <p>1.20.56 起改用独立的 {@link GhostMaskTheme}「暗血红裂纹 · 空脸鬼面」主题：
 * 炭黑酒红底、裂痕血纹断续边框、标题区空脸面具徽记与呼吸式暗红脉搏，
 * 与神谕鎏金 / 鬼母幽紫 / 直播冷青完全区分。功能与点击区域保持不变：
 * <ul>
 *   <li>名册列出该玩家所有化相过的厉鬼，点选任意可选项即请求服务端立即化相；</li>
 *   <li>已驾驭 / 无驾驭物 / 不可调用 / 鬼相本尊 / 当前化相条目灰置并标原因；</li>
 *   <li>底部保留「对准/手持目标化相」（收集新相，走原流程门槛）与
 *       「解除化相」（存在异类立即解除，跳过 60 秒 CD）。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public class GuiXiangPanelScreen extends Screen {

	private static final int MAX_W = 460;
	private static final int MAX_H = 320;
	private static final int MIN_W = 320;
	private static final int MIN_H = 200;
	private static final int PAD = 8;
	private static final int ROW_H = 19;
	private static final int PAGE_SIZE = 5;

	private GuiXiangPanelUi.Snapshot snapshot;
	private int page;

	public GuiXiangPanelScreen(GuiXiangPanelUi.Snapshot snapshot) {
		super(Text.translatable("gui.existence_or_nothingness.guixiang_panel.title"));
		this.snapshot = snapshot == null ? emptySnapshot() : snapshot;
	}

	private static GuiXiangPanelUi.Snapshot emptySnapshot() {
		return new GuiXiangPanelUi.Snapshot(false, "", "", 0, 0, List.of());
	}

	/** 服务端刷新快照（保持面板打开，原地更新名册与当前化相状态）。 */
	public void updateSnapshot(GuiXiangPanelUi.Snapshot next) {
		if (next == null) {
			return;
		}
		this.snapshot = next;
		int pages = pages();
		if (page >= pages) {
			page = pages - 1;
		}
		if (page < 0) {
			page = 0;
		}
		clearChildren();
		init();
	}

	private int pages() {
		return Math.max(1, (snapshot.entries().size() + PAGE_SIZE - 1) / PAGE_SIZE);
	}

	private int panelW() {
		return Math.min(MAX_W, Math.max(MIN_W, width - 12));
	}

	private int panelH() {
		return Math.min(MAX_H, Math.max(MIN_H, height - 12));
	}

	private int px() {
		return (width - panelW()) / 2;
	}

	private int py() {
		return (height - panelH()) / 2;
	}

	private int listTop() {
		return py() + 47;
	}

	private int pagerY() {
		return listTop() + PAGE_SIZE * ROW_H + 2;
	}

	@Override
	protected void init() {
		int x0 = px();
		int y0 = py();
		int pw = panelW();
		List<GuiXiangPanelUi.Entry> entries = snapshot.entries();
		int pages = pages();
		if (page >= pages) {
			page = pages - 1;
		}
		if (page < 0) {
			page = 0;
		}

		int start = page * PAGE_SIZE;
		for (int i = 0; i < PAGE_SIZE; i++) {
			int idx = start + i;
			if (idx >= entries.size()) {
				break;
			}
			GuiXiangPanelUi.Entry entry = entries.get(idx);
			boolean current = snapshot.active() && snapshot.activeType().equals(entry.type());
			boolean selectable = entry.status() == GuiXiangPanelUi.STATUS_SELECTABLE
					&& !snapshot.active();
			String reason = reasonFor(entry, current);
			RosterButton button = new RosterButton(x0 + PAD, listTop() + i * ROW_H,
					pw - PAD * 2, ROW_H - 3, Text.literal(entry.name()), current, reason,
					b -> GuiXiangPanelClient.select(entry.type()));
			button.active = selectable;
			addDrawableChild(button);
		}

		// 翻页按钮（名册超过一页时出现）
		if (entries.size() > PAGE_SIZE) {
			ButtonWidget prev = addDrawableChild(new GhostMaskTheme.GhostButton(x0 + PAD, pagerY(), 54, 14,
					Text.translatable("gui.existence_or_nothingness.guixiang_panel.prev"), false,
					b -> turnPage(-1)));
			prev.active = page > 0;
			ButtonWidget next = addDrawableChild(new GhostMaskTheme.GhostButton(x0 + PAD + 58, pagerY(), 54, 14,
					Text.translatable("gui.existence_or_nothingness.guixiang_panel.next"), false,
					b -> turnPage(1)));
			next.active = page < pages - 1;
		}

		// 底部：对准/手持目标化相（收集新相）、解除化相（仅存在异类，立即解除）、关闭
		int bottomY = y0 + panelH() - 22;
		ButtonWidget target = addDrawableChild(new GhostMaskTheme.GhostButton(x0 + PAD, bottomY, 142, 17,
				Text.translatable("gui.existence_or_nothingness.guixiang_panel.target"), true,
				b -> GuiXiangPanelClient.target()));
		target.active = !snapshot.active();
		ButtonWidget end = addDrawableChild(new GhostMaskTheme.GhostButton(x0 + PAD + 146, bottomY, 88, 17,
				Text.translatable("gui.existence_or_nothingness.guixiang_panel.end"), false,
				b -> GuiXiangPanelClient.end()));
		end.active = snapshot.active();
		addDrawableChild(new GhostMaskTheme.GhostButton(x0 + pw - PAD - 64, bottomY, 64, 17,
				Text.translatable("gui.existence_or_nothingness.guixiang_panel.close"), false,
				b -> close()));
	}

	private String reasonFor(GuiXiangPanelUi.Entry entry, boolean current) {
		if (current) {
			return tr("reason.active");
		}
		if (snapshot.active()) {
			return tr("reason.active");
		}
		return switch (entry.status()) {
			case GuiXiangPanelUi.STATUS_TAMED -> tr("reason.tamed");
			case GuiXiangPanelUi.STATUS_NO_ITEM -> tr("reason.no_item");
			case GuiXiangPanelUi.STATUS_FORBIDDEN -> tr("reason.forbidden");
			case GuiXiangPanelUi.STATUS_SELF -> tr("reason.self");
			default -> "";
		};
	}

	private static String tr(String suffix) {
		return Text.translatable("gui.existence_or_nothingness.guixiang_panel." + suffix).getString();
	}

	private static String tr(String suffix, Object... args) {
		return Text.translatable("gui.existence_or_nothingness.guixiang_panel." + suffix, args).getString();
	}

	private void turnPage(int delta) {
		page += delta;
		clearChildren();
		init();
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		int x0 = px();
		int y0 = py();
		int pw = panelW();
		int ph = panelH();
		// 鬼相主题底纹：炭黑酒红 + 裂痕血纹 + 呼吸暗红边
		GhostMaskTheme.drawBackdrop(context, x0, y0, pw, ph);

		String titleText = title.getString();
		// 空脸鬼面徽记放在标题右侧，不压文字
		int emblemX = x0 + PAD + 14 + textRenderer.getWidth(titleText) + 8;
		if (emblemX < x0 + pw - 70) {
			GhostMaskTheme.drawMaskEmblem(context, emblemX, y0 + 12);
			GhostMaskTheme.text(context, titleText, x0 + PAD + 2, y0 + 8, GhostMaskTheme.BONE);
		} else {
			GhostMaskTheme.text(context, titleText, x0 + PAD, y0 + 8, GhostMaskTheme.BONE);
		}
		GhostMaskTheme.textRight(context, tr("level", snapshot.guiXiangLevel()),
				x0 + pw - PAD, y0 + 8, GhostMaskTheme.TEXT2);

		if (snapshot.active()) {
			GhostMaskTheme.text(context, tr("active", snapshot.activeName(), snapshot.activeLevel()),
					x0 + PAD, y0 + 21, GhostMaskTheme.GOLD_HI);
		} else {
			GhostMaskTheme.text(context, tr("idle"), x0 + PAD, y0 + 21, GhostMaskTheme.TEXT);
		}
		GhostMaskTheme.text(context, tr("hint"), x0 + PAD, y0 + 34, GhostMaskTheme.MUTED);

		if (snapshot.entries().isEmpty()) {
			GhostMaskTheme.text(context, tr("empty"), x0 + PAD, listTop() + 8, GhostMaskTheme.MUTED);
		}
		if (pages() > 1) {
			GhostMaskTheme.text(context, tr("page", page + 1, pages()),
					x0 + PAD + 118, pagerY() + 3, GhostMaskTheme.MUTED);
		}
		super.render(context, mouseX, mouseY, delta);
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	/** 名册行按钮：切角暗酒红条目，禁用时灰置并在右侧标原因。 */
	private static class RosterButton extends GhostMaskTheme.GhostButton {
		private final boolean current;
		private final String reason;

		RosterButton(int x, int y, int w, int h, Text label, boolean current, String reason,
					 PressAction action) {
			super(x, y, w, h, label, current, action);
			this.current = current;
			this.reason = reason == null ? "" : reason;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			boolean hover = this.active && isHovered();
			int x1 = getX();
			int y1 = getY();
			int x2 = x1 + getWidth();
			int y2 = y1 + getHeight();
			int bg = !this.active ? 0xFF100B0C
					: current ? GhostMaskTheme.CARD_ON
					: hover ? GhostMaskTheme.CARD_HI : GhostMaskTheme.CARD;
			// 2px 斜切角条目
			context.fill(x1 + 2, y1, x2 - 2, y2, bg);
			context.fill(x1, y1 + 2, x2, y2 - 2, bg);
			context.fill(x1 + 1, y1 + 1, x1 + 2, y2 - 1, bg);
			context.fill(x2 - 2, y1 + 1, x2 - 1, y2 - 1, bg);
			int edge = current ? GhostMaskTheme.GOLD_HI : hover ? GhostMaskTheme.GOLD : GhostMaskTheme.PANEL_EDGE;
			context.fill(x1 + 2, y1, x2 - 2, y1 + 1, edge);
			context.fill(x1 + 2, y2 - 1, x2 - 2, y2, edge);
			context.fill(x1, y1 + 2, x1 + 1, y2 - 2, edge);
			context.fill(x2 - 1, y1 + 2, x2, y2 - 2, edge);
			context.fill(x1 + 1, y1 + 1, x1 + 2, y1 + 2, edge);
			context.fill(x2 - 2, y1 + 1, x2 - 1, y1 + 2, edge);
			context.fill(x1 + 1, y2 - 2, x1 + 2, y2 - 1, edge);
			context.fill(x2 - 2, y2 - 2, x2 - 1, y2 - 1, edge);
			if (current) {
				context.fill(x1 + 2, y1 + 2, x1 + 4, y2 - 2, GhostMaskTheme.GOLD_HI);
			}
			String label = getMessage().getString();
			int textColor = !this.active ? GhostMaskTheme.MUTED
					: current ? GhostMaskTheme.BONE
					: hover ? GhostMaskTheme.TEXT : GhostMaskTheme.TEXT2;
			int textY = y1 + (getHeight() - 8) / 2;
			GhostMaskTheme.text(context, label, x1 + 8, textY, textColor);
			if (!reason.isEmpty()) {
				GhostMaskTheme.textRight(context, reason, x2 - 8, textY,
						!this.active ? GhostMaskTheme.MUTED : GhostMaskTheme.GOLD);
			}
		}
	}
}