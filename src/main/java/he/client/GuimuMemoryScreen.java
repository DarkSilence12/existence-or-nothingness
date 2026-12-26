package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import he.skill.memory.GuimuMemoryAccess;
import he.skill.memory.GuimuMemoryUi;
import he.skill.memory.client.GuimuMemoryAccessClient;
import he.watch.api.WatchSettings;
import he.watch.control.WatchMessages;
import he.watch.control.client.ClientWatchState;
import he.watch.ui.WatchSettingsScreen;
import he.watch.ui.WatchStatusScreen;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.text.Text;

import java.util.List;

/**
 * 鬼母统一记忆面板（潜行+J / 潜行袭击入口，1.20.51）。
 *
 * <p>把「记忆基地」与「记忆直播」集中在这一个界面：
 * <ul>
 *   <li>左栏：当前所在（自己的基地 / 他人基地 / 镜像副本）、进入自己的基地、离开记忆基地
 *       （自己基地与他人基地/副本均可离开）、他人基地列表与按权限显示的进入 / 请求访问 /
 *       同意 / 拒绝，以及选人「观看」；</li>
 *   <li>右栏：记忆投影当前状态（空闲 / 申请中 / 收到观看请求 / 正在观看 / 正在直播）、
 *       同意 / 拒绝、停止观看 / 停止直播、关闭投影、状态详情。</li>
 * </ul>
 * 布局按当前 GUI 逻辑分辨率自适应（默认 542×240 也能完整显示），聊天栏只保留必要提示，
 * 所有动作仍由服务端校验。
 *
 * @author 长河
 * @license MIT
 */
public class GuimuMemoryScreen extends Screen {

	private static final int MAX_W = 620;
	private static final int MAX_H = 360;
	private static final int PAD = 8;
	private static final int ROW_H = 17;
	private static final int LIST_VISIBLE = 5;

	private GuimuMemoryUi.Snapshot snapshot;
	private int page;
	private String lastWatchSig = "";

	public GuimuMemoryScreen(GuimuMemoryUi.Snapshot snapshot) {
		super(Text.literal("鬼母 · 记忆基地与直播"));
		this.snapshot = snapshot == null ? emptySnapshot() : snapshot;
	}

	/** 服务端刷新快照（保持当前面板打开，原地更新数据与按钮）。 */
	public void updateSnapshot(GuimuMemoryUi.Snapshot next) {
		if (next == null) {
			return;
		}
		this.snapshot = next;
		int pages = pages();
		if (page >= pages) {
			page = pages - 1;
		}
		clearChildren();
		init();
	}

	private static GuimuMemoryUi.Snapshot emptySnapshot() {
		return new GuimuMemoryUi.Snapshot(false, -1, false, false, "", List.of());
	}

	private int pages() {
		return Math.max(1, (snapshot.players().size() + LIST_VISIBLE - 1) / LIST_VISIBLE);
	}

	private int panelW() {
		return Math.min(MAX_W, Math.max(300, width - 12));
	}

	private int panelH() {
		return Math.min(MAX_H, Math.max(190, height - 12));
	}

	private int px() {
		return (width - panelW()) / 2;
	}

	private int py() {
		return (height - panelH()) / 2;
	}

	private int leftW() {
		return Math.min(252, Math.max(180, panelW() * 49 / 100));
	}

	/** 左栏行按钮起始 x（名字区域之后）。 */
	private int rowBtnX() {
		return px() + PAD + 80;
	}

	private int rightX() {
		return px() + leftW() + 18;
	}

	private int listTop() {
		return py() + 60;
	}

	@Override
	protected void init() {
		int x0 = px();
		int y0 = py();
		List<GuimuMemoryUi.OtherPlayer> players = snapshot.players();
		int pages = pages();
		if (page >= pages) {
			page = pages - 1;
		}
		if (page < 0) {
			page = 0;
		}

		// ---------------- 左栏：基地状态与操作 ----------------
		int topBtnY = y0 + 28;
		addDrawableChild(new MemoryMistTheme.MemoryButton(x0 + PAD, topBtnY, 104, 18,
				Text.literal(snapshot.insideOwn() ? "回到我的记忆中心" : "进入我的基地"), true,
				b -> sendMemoryAction(GuimuMemoryUi.ACTION_ENTER_OWN)));
		ButtonWidget leave = addDrawableChild(new MemoryMistTheme.MemoryButton(x0 + PAD + 107, topBtnY, 92, 18,
				Text.literal("离开记忆基地"), false,
				b -> sendMemoryAction(GuimuMemoryUi.ACTION_LEAVE)));
		leave.active = canLeaveHere();
		addDrawableChild(new MemoryMistTheme.MemoryButton(x0 + PAD + 202, topBtnY, 38, 18,
				Text.literal("刷新"), false,
				b -> sendMemoryAction(GuimuMemoryUi.ACTION_REFRESH)));

		// ---------------- 左栏：他人基地列表（含观看入口） ----------------
		int bx = rowBtnX();
		int start = page * LIST_VISIBLE;
		for (int i = 0; i < LIST_VISIBLE; i++) {
			int idx = start + i;
			if (idx >= players.size()) {
				break;
			}
			GuimuMemoryUi.OtherPlayer p = players.get(idx);
			int rowY = listTop() + i * ROW_H;
			if (p.pendingIncoming()) {
				addDrawableChild(new MemoryMistTheme.MemoryButton(bx, rowY, 32, 15, Text.literal("同意"), true,
						b -> GuimuMemoryAccessClient.sendAction(
								GuimuMemoryAccess.ACTION_ALLOW, p.name())));
				addDrawableChild(new MemoryMistTheme.MemoryButton(bx + 35, rowY, 32, 15, Text.literal("拒绝"), false,
						b -> GuimuMemoryAccessClient.sendAction(
								GuimuMemoryAccess.ACTION_DENY, p.name())));
			} else if (p.pendingOutgoing()) {
				ButtonWidget wait = addDrawableChild(new MemoryMistTheme.MemoryButton(bx, rowY, 58, 15,
						Text.literal("已请求"), false, b -> { }));
				wait.active = false;
			} else if (p.allowed()) {
				ButtonWidget enter = addDrawableChild(new MemoryMistTheme.MemoryButton(bx, rowY, 58, 15,
						Text.literal("进入"), true,
						b -> GuimuMemoryAccessClient.sendAction(
								GuimuMemoryAccess.ACTION_VISIT, p.name())));
				enter.active = !snapshot.inOtherBase() && !snapshot.inProjection();
			} else {
				addDrawableChild(new MemoryMistTheme.MemoryButton(bx, rowY, 58, 15, Text.literal("请求访问"), false,
						b -> GuimuMemoryAccessClient.sendAction(
								GuimuMemoryAccess.ACTION_REQUEST, p.name())));
			}
			ButtonWidget watch = addDrawableChild(new MemoryMistTheme.MemoryButton(bx + 82, rowY, 38, 15,
					Text.literal("观看"), false,
					b -> openWatchFor(p)));
			watch.active = ClientWatchState.phase() == ClientWatchState.Phase.IDLE
					|| ClientWatchState.phase() == ClientWatchState.Phase.PANEL;
		}

		// 翻页（只在玩家多于 5 个时出现）
		int pagerY = listTop() + LIST_VISIBLE * ROW_H + 1;
		if (players.size() > LIST_VISIBLE) {
			ButtonWidget prev = addDrawableChild(new MemoryMistTheme.MemoryButton(x0 + PAD, pagerY, 50, 14,
					Text.literal("上一页"), false, b -> turnPage(-1)));
			prev.active = page > 0;
			ButtonWidget next = addDrawableChild(new MemoryMistTheme.MemoryButton(x0 + PAD + 54, pagerY, 50, 14,
					Text.literal("下一页"), false, b -> turnPage(1)));
			next.active = page < pages - 1;
		}

		// ---------------- 右栏：记忆投影 / 直播状态与动作 ----------------
		int rx = rightX();
		int btnY = y0 + 70;
		ClientWatchState.ConsentInfo consent = ClientWatchState.ownerConsent();
		ClientWatchState.StreamInfo stream = ClientWatchState.stream();
		ClientWatchState.Phase phase = ClientWatchState.phase();
		if (consent != null) {
			addDrawableChild(new MemoryMistTheme.MemoryButton(rx, btnY, 84, 18, Text.literal("同意观看"), true,
					b -> answerConsent(consent.requestId(), true)));
			addDrawableChild(new MemoryMistTheme.MemoryButton(rx + 88, btnY, 84, 18, Text.literal("拒绝观看"), false,
					b -> answerConsent(consent.requestId(), false)));
		} else if (phase == ClientWatchState.Phase.STREAMING && stream != null) {
			String stopLabel = stream.ownerRole() ? "停止直播" : "停止观看";
			addDrawableChild(new MemoryMistTheme.MemoryButton(rx, btnY, 78, 18, Text.literal(stopLabel), true,
					b -> stopProjection(false)));
			addDrawableChild(new MemoryMistTheme.MemoryButton(rx + 82, btnY, 66, 18, Text.literal("状态详情"), false,
					b -> {
						if (ClientWatchState.stream() != null) {
							MinecraftClient.getInstance().setScreen(new WatchStatusScreen());
						}
					}));
			if (!stream.ownerRole()) {
				addDrawableChild(new MemoryMistTheme.MemoryButton(rx + 152, btnY, 76, 18, Text.literal("关闭投影"), false,
						b -> stopProjection(true)));
			}
		} else if (phase == ClientWatchState.Phase.REQUESTING
				|| phase == ClientWatchState.Phase.CONSENT_PENDING) {
			addDrawableChild(new MemoryMistTheme.MemoryButton(rx, btnY, 96, 18, Text.literal("取消申请"), false,
					b -> stopProjection(false)));
		} else if (phase == ClientWatchState.Phase.STOPPING) {
			ButtonWidget stopping = addDrawableChild(new MemoryMistTheme.MemoryButton(rx, btnY, 96, 18,
					Text.literal("停止中…"), false, b -> { }));
			stopping.active = false;
		}

		// 底部关闭
		addDrawableChild(new MemoryMistTheme.MemoryButton(x0 + panelW() - PAD - 64, y0 + panelH() - 20, 64, 16,
				Text.literal("关闭"), false, b -> close()));

		// ---------------- 右栏：记忆入侵（1.20.68 新增，进入旧记忆时间线面板） ----------------
		// 位置：右栏提示文字（y0+104 / y0+115）下方、底部「关闭」上方；宽度按右栏可用宽度自适应，
		// 默认 542×240 逻辑屏（rightX=x0+270，右栏宽 272）下按钮 132×20 —— 不溢出、不压字。
		addDrawableChild(new MemoryMistTheme.MemoryButton(rx, invasionBtnY(), invasionBtnW(), 20,
				Text.literal("记忆入侵"), true,
				b -> sendMemoryAction(GuimuMemoryUi.ACTION_OPEN_INVASION)));

		lastWatchSig = watchSignature();
	}

	/** 右栏「记忆入侵」按钮的 y（相对面板顶 y0）。 */
	private int invasionBtnY() {
		return py() + 134;
	}

	/** 右栏「记忆入侵」按钮宽度：右栏可用宽度内自适应（最小 88，最大 132）。 */
	private int invasionBtnW() {
		int avail = px() + panelW() - PAD - rightX();
		return Math.max(88, Math.min(132, avail));
	}

	private boolean canLeaveHere() {
		return snapshot.insideOwn() || snapshot.inOtherBase() || snapshot.inProjection();
	}

	@Override
	public void tick() {
		String sig = watchSignature();
		if (!sig.equals(lastWatchSig)) {
			lastWatchSig = sig;
			refreshWidgets();
		}
	}

	private static String watchSignature() {
		ClientWatchState.ConsentInfo c = ClientWatchState.ownerConsent();
		ClientWatchState.StreamInfo s = ClientWatchState.stream();
		return ClientWatchState.phase() + "|" + (c == null ? "-" : c.requestId() + ":" + c.viewerName())
				+ "|" + (s == null ? "-" : s.streamId() + ":" + s.ownerRole() + ":" + s.fps());
	}

	private void refreshWidgets() {
		MinecraftClient.getInstance().execute(() -> {
			if (MinecraftClient.getInstance().currentScreen == this) {
				clearChildren();
				init();
			}
		});
	}

	private void turnPage(int delta) {
		page += delta;
		clearChildren();
		init();
	}

	private void openWatchFor(GuimuMemoryUi.OtherPlayer p) {
		if (p == null) {
			return;
		}
		MinecraftClient.getInstance().setScreen(new WatchSettingsScreen(p.name(), p.uuid(), false));
	}

	private void answerConsent(long requestId, boolean accepted) {
		ClientWatchState.reply(requestId, accepted);
		refreshWidgets();
	}

	private void stopProjection(boolean closeAfter) {
		ClientWatchState.requestManualStop();
		if (closeAfter) {
			close();
		} else {
			refreshWidgets();
		}
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		int x0 = px();
		int y0 = py();
		int pw = panelW();
		int ph = panelH();
		// 鬼母记忆主题底纹：幽紫黑雾 + 胶片齿孔 + 紫青微光边
		MemoryMistTheme.drawBackdrop(context, x0, y0, pw, ph);

		String titleText = "鬼母 · 记忆基地与直播";
		MemoryMistTheme.text(context, titleText, x0 + PAD, y0 + 4, MemoryMistTheme.GOLD_HI);
		// 标题右侧胶片盘徽记（避开标题文字）
		int emblemX = x0 + PAD + textRenderer.getWidth(titleText) + 14;
		if (emblemX < rightX() - 20) {
			MemoryMistTheme.drawFilmEmblem(context, emblemX, y0 + 9);
		}

		// 左栏状态
		String loc;
		if (snapshot.insideOwn()) {
			loc = "自己在记忆基地内";
		} else if (snapshot.inOtherBase()) {
			loc = "在 " + snapshot.otherOwnerName() + " 的记忆基地";
		} else if (snapshot.inProjection()) {
			loc = "在 " + snapshot.otherOwnerName() + " 的记忆副本（只读）";
		} else {
			loc = "未进入记忆基地";
		}
		MemoryMistTheme.text(context, "当前：" + loc, x0 + PAD, y0 + 16, MemoryMistTheme.TEXT);
		MemoryMistTheme.textRight(context, snapshot.plotIndex() >= 0
						? "第 " + (snapshot.plotIndex() + 1) + " 块地"
						: "尚未分配地块",
				x0 + PAD + leftW(), y0 + 16, MemoryMistTheme.MUTED);
		MemoryMistTheme.text(context, "他人基地 / 在线玩家（选人「观看」）", x0 + PAD, y0 + 49, MemoryMistTheme.TEXT2);
		drawPlayerRows(context, x0, y0);

		int hintY = Math.min(y0 + ph - 31, listTop() + LIST_VISIBLE * ROW_H + 20);
		MemoryMistTheme.text(context, "他人基地/镜像副本也可点「离开记忆基地」", x0 + PAD, hintY, MemoryMistTheme.MUTED);

		// 右栏：投影状态
		int rx = rightX();
		MemoryMistTheme.drawFilmDivider(context, rx - 9, y0 + 14, y0 + ph - 24);
		MemoryMistTheme.text(context, "记忆投影 / 直播", rx, y0 + 4, MemoryMistTheme.GOLD_HI);
		drawWatchStatus(context, rx, y0);
		int hintBase = Math.min(y0 + ph - 46, y0 + 104);
		MemoryMistTheme.text(context, "观看前需身处对方记忆世界；", rx, hintBase, MemoryMistTheme.MUTED);
		MemoryMistTheme.text(context, "请求由对方在本面板同意后开播。", rx, hintBase + 11, MemoryMistTheme.MUTED);
		// 1.20.68：右栏「记忆入侵」按钮说明（按钮本体在 init() 里，服务端 ACTION_OPEN_INVASION=4）
		if (invasionBtnW() >= 120) {
			MemoryMistTheme.text(context, "记忆入侵：打开旧记忆时间线，", rx, invasionBtnY() + 24, MemoryMistTheme.MUTED);
			MemoryMistTheme.text(context, "可回看并进入自己的过去。", rx, invasionBtnY() + 35, MemoryMistTheme.MUTED);
		} else {
			MemoryMistTheme.text(context, "旧记忆时间线", rx, invasionBtnY() + 24, MemoryMistTheme.MUTED);
		}

		super.render(context, mouseX, mouseY, delta);
	}

	private void drawPlayerRows(DrawContext context, int x0, int y0) {
		List<GuimuMemoryUi.OtherPlayer> players = snapshot.players();
		if (players.isEmpty()) {
			MemoryMistTheme.text(context, "当前没有其他在线玩家", x0 + PAD, listTop() + 4, MemoryMistTheme.MUTED);
			return;
		}
		int start = page * LIST_VISIBLE;
		for (int i = 0; i < LIST_VISIBLE; i++) {
			int idx = start + i;
			if (idx >= players.size()) {
				break;
			}
			GuimuMemoryUi.OtherPlayer p = players.get(idx);
			int rowY = listTop() + i * ROW_H;
			context.fill(x0 + PAD - 3, rowY - 1, x0 + PAD + leftW(), rowY + 15, MemoryMistTheme.CARD);
			String name = p.name();
			if (name.length() > 10) {
				name = name.substring(0, 10) + "…";
			}
			MemoryMistTheme.text(context, name, x0 + PAD, rowY + 3,
					p.allowed() ? MemoryMistTheme.GOLD_HI : MemoryMistTheme.TEXT);
			if (p.pendingIncoming()) {
				MemoryMistTheme.text(context, "!", rowBtnX() - 9, rowY + 3, MemoryMistTheme.GOLD);
			}
		}
	}

	private void drawWatchStatus(DrawContext context, int rx, int y0) {
		ClientWatchState.Phase phase = ClientWatchState.phase();
		ClientWatchState.ConsentInfo consent = ClientWatchState.ownerConsent();
		ClientWatchState.StreamInfo stream = ClientWatchState.stream();
		if (consent != null) {
			MemoryMistTheme.text(context, "收到观看请求：" + consent.viewerName(), rx, y0 + 16, MemoryMistTheme.GOLD_HI);
			WatchSettings s = consent.settings();
			MemoryMistTheme.text(context, WatchMessages.presetName(s.preset()).getString()
					+ " " + s.preset().width() + "×" + s.preset().height() + " · " + s.fps() + "fps",
					rx, y0 + 28, MemoryMistTheme.TEXT2);
			MemoryMistTheme.text(context, "预估带宽 " + consent.estimatedKbps() + " kbps", rx, y0 + 40, MemoryMistTheme.TEXT2);
			MemoryMistTheme.text(context, "仅传输游戏画面，不含聊天/桌面", rx, y0 + 52, MemoryMistTheme.TEXT2);
			return;
		}
		if (phase == ClientWatchState.Phase.STREAMING && stream != null) {
			WatchSettings s = stream.settings();
			if (stream.ownerRole()) {
				MemoryMistTheme.text(context, "正在直播：观众 " + stream.viewerName(), rx, y0 + 16, MemoryMistTheme.GOLD_HI);
			} else {
				MemoryMistTheme.text(context, "正在观看：" + stream.ownerName(), rx, y0 + 16, MemoryMistTheme.GOLD_HI);
			}
			MemoryMistTheme.text(context, WatchMessages.presetName(s.preset()).getString()
					+ " " + s.preset().width() + "×" + s.preset().height() + " · " + stream.fps() + "fps",
					rx, y0 + 28, MemoryMistTheme.TEXT2);
			MemoryMistTheme.text(context, "预估带宽 " + s.estimatedKbps() + " kbps", rx, y0 + 40, MemoryMistTheme.TEXT2);
			return;
		}
		switch (phase) {
			case REQUESTING -> {
				String owner = ClientWatchState.panel() != null
						? ClientWatchState.panel().ownerName() : "对方";
				MemoryMistTheme.text(context, "已向 " + owner + " 发出观看申请", rx, y0 + 16, MemoryMistTheme.GOLD_HI);
				MemoryMistTheme.text(context, "等待对方在记忆面板同意…", rx, y0 + 28, MemoryMistTheme.TEXT2);
			}
			case CONSENT_PENDING -> {
				MemoryMistTheme.text(context, "等待推流建立…", rx, y0 + 16, MemoryMistTheme.GOLD_HI);
				MemoryMistTheme.text(context, "对方已同意，正在建立投影", rx, y0 + 28, MemoryMistTheme.TEXT2);
			}
			case STOPPING -> MemoryMistTheme.text(context, "正在停止投影…", rx, y0 + 16, MemoryMistTheme.TEXT2);
			case PANEL -> MemoryMistTheme.text(context, "正在申请观看…", rx, y0 + 16, MemoryMistTheme.TEXT2);
			default -> {
				MemoryMistTheme.text(context, "状态：空闲（未观看 / 未直播）", rx, y0 + 16, MemoryMistTheme.TEXT2);
				MemoryMistTheme.text(context, "左栏选玩家点「观看」发起请求，", rx, y0 + 30, MemoryMistTheme.MUTED);
				MemoryMistTheme.text(context, "对方收到后可在同一面板同意/拒绝。", rx, y0 + 42, MemoryMistTheme.MUTED);
			}
		}
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	private void sendMemoryAction(int action) {
		try {
			PacketByteBuf buf = PacketByteBufs.create();
			buf.writeByte(action);
			ClientPlayNetworking.send(ModNetworking.C2S_GUIMU_MEMORY_ACTION, buf);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆面板动作发包失败：action={}",
					ExistenceOrNothingness.MOD_ID, action, throwable);
		}
	}
}