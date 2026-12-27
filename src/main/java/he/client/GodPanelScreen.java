package he.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 神谕面板：神域 / 五无 / 信标 / 传说。
 *
 * <p>重做后它只是「规则面板」：在这里改的每一条都直接发给服务端，
 * 修改即时生效，没有「预演」和「工作台」两套状态。
 *
 * <p>布局是完全响应式的：面板宽高按屏幕比例算，卡片高度按剩余空间均分，
 * 所以 GUI 缩放调大调小都不会把字挤出去。
 *
 * @author 长河
 * @license MIT
 */
public class GodPanelScreen extends Screen {

	// 数组里存 lang 键，渲染时再 translatable 解析（宽度测量也要用解析后的字符串）。
	private static final String[] TAB_LABELS = {
			"gui.existence_or_nothingness.god.panel.tab.domain",
			"gui.existence_or_nothingness.god.panel.tab.passive",
			"gui.existence_or_nothingness.god.panel.tab.beacon",
			"gui.existence_or_nothingness.god.panel.tab.legend",
			"gui.existence_or_nothingness.god.panel.tab.whitelist",
			"gui.existence_or_nothingness.god.panel.tab.erase"};
	private static final String[] PASSIVE_NAMES = {
			"gui.existence_or_nothingness.god.rule.name.0",
			"gui.existence_or_nothingness.god.rule.name.1",
			"gui.existence_or_nothingness.god.rule.name.2",
			"gui.existence_or_nothingness.god.rule.name.3",
			"gui.existence_or_nothingness.god.rule.name.4"};
	private static final String[] PASSIVE_TAGS = {
			"gui.existence_or_nothingness.god.rule.tag.0",
			"gui.existence_or_nothingness.god.rule.tag.1",
			"gui.existence_or_nothingness.god.rule.tag.2",
			"gui.existence_or_nothingness.god.rule.tag.3",
			"gui.existence_or_nothingness.god.rule.tag.4"};
	private static final String[] PASSIVE_DESCS = {
			"gui.existence_or_nothingness.god.panel.rule.desc.0",
			"gui.existence_or_nothingness.god.panel.rule.desc.1",
			"gui.existence_or_nothingness.god.panel.rule.desc.2",
			"gui.existence_or_nothingness.god.panel.rule.desc.3",
			"gui.existence_or_nothingness.god.panel.rule.desc.4"};
	/** 信标列表每行高度。 */
	private static final int BEACON_ROW_H = 18;
	/** 暗金呼吸：外框、扫光、标题都用这组不带 alpha 的底色，运行时再叠透明度。 */
	private static final int AURA_DARK_GOLD = 0x8C6B2F;
	private static final int AURA_GOLD = 0xD8B36A;
	private static final int AURA_GOLD_HI = 0xEECD8D;
	/** 呼吸最亮时的颜色：偏白的浅金，和暗金拉开色差。 */
	private static final int AURA_PALE_GOLD = 0xFFF2D79A;

	private int tab;
	private int x0;
	private int y0;
	private int pw;
	private int ph;
	private int contentX;
	private int contentY;
	private int contentW;
	private int contentH;
	private int bodyY;
	private int bodyH;
	private TextFieldWidget declarationField;
	private int lastRev = -1;
	/** 白名单页专用：只跟 {@link GodClientState#whitelistRev}，避免每秒全局 sync 重建输入框。 */
	private int lastWlRev = -1;
	private boolean needsRebuild;
	/** 下一次 tick 去拉一遍抹除名单（只拉一次，避免和 rev 重建形成死循环）。 */
	private boolean wantErasedList;
	/** 下一次 tick 去拉一遍白名单（只拉一次，同款闸门，避免 rev 重建 → 再请求的死循环）。 */
	private boolean wantWhitelistList;

	/** 抹除页：分类筛选（0 全部 / 1 方块 / 2 生物 / 3 玩家）。 */
	private int eraseFilter;
	/** 抹除页：搜索词（小写比较）。 */
	private String eraseQuery = "";
	/** 抹除页：当前页（0 起）。 */
	private int erasePage;
	/** 抹除页：搜索框。 */
	private TextFieldWidget eraseSearch;

	/** 白名单页：子页（0 玩家 / 1 鬼类型）。 */
	private int wlTab;
	/** 白名单页：玩家子页输入框缓存（重建时回填，避免 rev 重建丢字）。 */
	private String wlPlayerInput = "";
	/** 白名单页：鬼子页输入框缓存。 */
	private String wlGhostInput = "";
	/** 白名单页：输入框。 */
	private TextFieldWidget wlField;
	/** 白名单页：列表滚动偏移（行）。 */
	private int wlScroll;
	/** 白名单页：在线玩家循环选人游标（-1 = 还没选过）。 */
	private int wlOnlineCycle = -1;

	/** 左侧标签栏高度 / 行距：6 个标签时收紧，保证最小面板高度也不压页脚。 */
	private static final int TAB_H = 20;
	private static final int TAB_PITCH = 22;
	/** 白名单页布局常量（相对 contentY）。 */
	private static final int WL_SUB_Y = 13;
	private static final int WL_SUB_H = 14;
	private static final int WL_SUB_W = 62;
	private static final int WL_INPUT_Y = 29;
	private static final int WL_INPUT_H = 16;
	private static final int WL_ADD_W = 54;
	private static final int WL_LIST_TOP = 49;
	private static final int WL_FOOTER_RESERVE = 14;

	public GodPanelScreen() {
		super(Text.translatable("screen.existence_or_nothingness.god.title"));
	}

	@Override
	protected void init() {
		pw = clamp((int) (width * 0.84f), 330, 520);
		// 1.20.56：常见 427×240 逻辑分辨率下也要给卷宗正文与页脚留出足够高度（避免正文压按钮）。
		ph = clamp((int) (height * 0.92f), 196, 300);
		pw = Math.min(pw, width - 12);
		ph = Math.min(ph, height - 12);
		x0 = (width - pw) / 2;
		y0 = (height - ph) / 2;

		int headerH = 34;
		int footerH = 24;
		bodyY = y0 + headerH;
		bodyH = ph - headerH - footerH;
		int tabW = 74;
		contentX = x0 + tabW + 20;
		contentW = pw - tabW - 32;
		contentY = bodyY + 2;
		contentH = bodyH - 6;

		declarationField = null;
		eraseSearch = null;
		wlField = null;

		addDrawableChild(new GodUi.GodButton(x0 + pw - 20, y0 + 6, 14, 14,
				Text.literal("×"), false, b -> close()));

		for (int i = 0; i < TAB_LABELS.length; i++) {
			int index = i;
			addDrawableChild(new GodUi.GodTab(x0 + 8, bodyY + 4 + i * TAB_PITCH, tabW, TAB_H,
					Text.translatable(TAB_LABELS[i]).getString(), i == tab, b -> {
						tab = index;
						rebuild();
						if (tab == 2) {
							GodClientState.send("beacons", 0, "");
						} else if (tab == 4) {
							// 白名单：只在点标签时请求一次。init() 会被 rev 变化触发重建，
							// 在 init() 里请求会和「收到名单 → rev++ → 重建」形成无限包循环
							wantWhitelistList = true;
						} else if (tab == 5) {
							// 抹除页后移到索引 5，同款闸门
							wantErasedList = true;
						}
					}));
		}

		switch (tab) {
			case 0 -> initDomain();
			case 1 -> initPassives();
			case 2 -> initBeacons();
			case 3 -> initLegend();
			case 4 -> initWhitelist();
			default -> initErased();
		}
		initFooter();
	}

	// ------------------------------------------------------------------
	// 各页控件
	// ------------------------------------------------------------------

	private void initDomain() {
		int row = contentY + 22;
		int w = (contentW - 30) / 3;
		int[] radii = {32, 64, 128};
		for (int i = 0; i < radii.length; i++) {
			int value = radii[i];
			// 随身域半径
			addDrawableChild(new GodUi.GodButton(contentX + 26 + i * (w + 4), row, w, 18,
					Text.literal(value + ""),
					!GodClientState.fullDomain && GodClientState.radius == value, b -> {
						GodClientState.fullDomain = false;
						GodClientState.radius = value;
						GodClientState.send("domain", 0, "");
						GodClientState.send("radius", value, "");
						rebuild();
					}));
			// 信标域默认半径（每座还能在「信标」页单独改）
			addDrawableChild(new GodUi.GodButton(contentX + 26 + i * (w + 4), row + 22, w, 18,
					Text.literal(value + ""), GodClientState.beaconRadius == value, b -> {
						GodClientState.beaconRadius = value;
						GodClientState.send("beacon_radius_all", value, "");
						rebuild();
					}));
		}
		addDrawableChild(new GodUi.GodButton(contentX, row + 48, w, 18,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.full"),
				GodClientState.fullDomain, b -> {
					GodClientState.fullDomain = !GodClientState.fullDomain;
					GodClientState.send("domain", GodClientState.fullDomain ? 1 : 0, "");
					// 选全维度时如果总开关是关的，顺手打开；否则按钮亮了但不会真的扫。
					if (GodClientState.fullDomain && !GodClientState.domainOn) {
						GodClientState.domainOn = true;
						GodClientState.send("domain_switch", 1, "");
					}
					rebuild();
				}));
		addDrawableChild(new GodUi.GodPill(contentX + contentW - 26, row + 52, 22, 10,
				GodClientState.domainOn, b -> {
					GodClientState.domainOn = !GodClientState.domainOn;
					GodClientState.send("domain_switch", GodClientState.domainOn ? 1 : 0, "");
					rebuild();
				}));
		// 神域渲染模式开关：本模组自研 GLSL 管线（eon）↔ 鬼域附属 guiyu 原生鬼域渲染（guiyu）
		// 点一下立刻生效并写盘（config/existence_or_nothingness_client.json）
		addDrawableChild(new GodUi.GodButton(contentX + 84, contentY + 162, contentW - 84, 18,
				Text.translatable(he.client.EonClientConfig.isGuiyuDomainRenderMode()
						? "gui.existence_or_nothingness.god.panel.domain.render_mode_guiyu"
						: "gui.existence_or_nothingness.god.panel.domain.render_mode_eon"),
				false, b -> {
					he.client.EonClientConfig.toggleDomainRenderMode();
					rebuild();
				}));
	}

	private void initPassives() {
		int cardsTop = contentY + 26;
		int cardsH = contentH - 26;
		int cardH = Math.max(18, (cardsH - 4 * 4) / 5);
		int pillW = 22;
		int pillH = 10;
		for (int i = 0; i < 5; i++) {
			int index = i;
			int cardY = cardsTop + i * (cardH + 4);
			addDrawableChild(new GodUi.GodPill(contentX + contentW - pillW - 8,
					cardY + (cardH - pillH) / 2, pillW, pillH,
					GodClientState.toggle(i), b -> {
						GodClientState.toggles ^= 1 << index;
						GodClientState.send("toggle", index, "");
						rebuild();
					}));
		}
		// 「全部开启」总开关：全开时点一下全关，否则全开
		boolean allOn = true;
		for (int i = 0; i < 5; i++) {
			if (!GodClientState.toggle(i)) {
				allOn = false;
				break;
			}
		}
		boolean target = !allOn;
		addDrawableChild(new GodUi.GodPill(contentX + contentW - 26, contentY + 1, 22, 10,
				allOn, b -> {
					for (int i = 0; i < 5; i++) {
						if (GodClientState.toggle(i) != target) {
							GodClientState.toggles ^= 1 << i;
							GodClientState.send("toggle", i, "");
						}
					}
					rebuild();
				}));
	}

	private void initBeacons() {
		int listTop = contentY + 30;
		int rows = beaconRows();
		for (int i = 0; i < rows; i++) {
			String key = GodClientState.BEACONS.get(i);
			boolean pinned = i < GodClientState.PINNED.size() && GodClientState.PINNED.get(i);
			int rowY = listTop + i * BEACON_ROW_H;
			int index = i;
			int radius = i < GodClientState.BEACON_RADII.size()
					? GodClientState.BEACON_RADII.get(i) : GodClientState.beaconRadius;
			// 这一座信标域自己的半径：32 → 64 → 128 → 256 → 32 循环
			addDrawableChild(new GodUi.GodButton(contentX + contentW - 78, rowY + 2, 30, 14,
					Text.literal(String.valueOf(radius)), false, b -> {
						int next = radius >= 256 ? 32 : radius * 2;
						if (index < GodClientState.BEACON_RADII.size()) {
							GodClientState.BEACON_RADII.set(index, next);
						}
						GodClientState.send("beacon_radius", next, key);
						rebuild();
					}));
			addDrawableChild(new GodUi.GodButton(contentX + contentW - 40, rowY + 2, 36, 14,
					Text.translatable(pinned
							? "gui.existence_or_nothingness.god.panel.beacon.unpin"
							: "gui.existence_or_nothingness.god.panel.beacon.pin"),
					pinned, b -> {
						if (index < GodClientState.PINNED.size()) {
							GodClientState.PINNED.set(index, !pinned);
						}
						GodClientState.send(pinned ? "unpin" : "pin", 0, key);
						rebuild();
					}));
		}
	}

	/** 能列几行：按内容高度算，别压到页脚。 */
	private int beaconRows() {
		int maxRows = Math.max(1, (contentH - 34) / BEACON_ROW_H);
		return Math.min(maxRows, Math.min(6, GodClientState.BEACONS.size()));
	}

	// ---------------------------- 抹除页 ----------------------------

	/** 列表区起始 y（标题 / 搜索 / 分类 之后）。 */
	private int eraseListTop() {
		return contentY + 56;
	}

	/** 列表区能放几行。 */
	private int eraseRowCount() {
		return Math.max(1, (contentY + contentH - 22 - eraseListTop()) / BEACON_ROW_H);
	}

	/** 按当前分类 + 搜索词过滤后的下标列表（分类与搜索是「且」关系）。 */
	private List<Integer> eraseView() {
		List<Integer> view = new ArrayList<>();
		String query = eraseQuery == null ? "" : eraseQuery.trim().toLowerCase(Locale.ROOT);
		for (int i = 0; i < GodClientState.ERASED.size(); i++) {
			String key = GodClientState.ERASED.get(i);
			if (!matchesFilter(key)) {
				continue;
			}
			if (!query.isEmpty() && !key.toLowerCase(Locale.ROOT).contains(query)) {
				continue;
			}
			view.add(i);
		}
		return view;
	}

	private boolean matchesFilter(String key) {
		return switch (eraseFilter) {
			case 1 -> isBlockEntry(key);
			case 2 -> !isBlockEntry(key) && !key.startsWith("player:");
			case 3 -> key.startsWith("player:");
			default -> true;
		};
	}

	private int maxErasePage() {
		int rows = eraseRowCount();
		int total = eraseView().size();
		return Math.max(0, (total - 1) / Math.max(1, rows));
	}

	private void initErased() {
		// 搜索框是这一页唯一的「真控件」：行内按钮全部手绘手点，
		// 这样筛选 / 翻页 / 输入都不会触发控件重建（不会丢焦点）。
		eraseSearch = new TextFieldWidget(textRenderer, contentX, contentY + 18,
				contentW, 16, Text.translatable("gui.existence_or_nothingness.god.panel.erase.search_label"));
		eraseSearch.setMaxLength(64);
		eraseSearch.setText(eraseQuery);
		eraseSearch.setPlaceholder(Text.translatable("gui.existence_or_nothingness.god.panel.erase.search_placeholder"));
		eraseSearch.setChangedListener(value -> {
			// setText() 也会触发监听：值没变就别把页码重置了
			if (value == null || value.equals(eraseQuery)) {
				return;
			}
			eraseQuery = value;
			erasePage = 0;
		});
		addDrawableChild(eraseSearch);
	}

	// ---------------------------- 白名单页 ----------------------------

	private void initWhitelist() {
		// 本次重建已对齐到最新白名单版本，避免 init 后立刻又因计数不一致再重建一次
		lastWlRev = GodClientState.whitelistRev;
		String initial = wlTab == 0 ? wlPlayerInput : wlGhostInput;
		wlField = new TextFieldWidget(textRenderer, contentX, contentY + WL_INPUT_Y,
				contentW - WL_ADD_W - 4, WL_INPUT_H,
				Text.translatable(wlTab == 0
						? "gui.existence_or_nothingness.god.panel.whitelist.player_placeholder"
						: "gui.existence_or_nothingness.god.panel.whitelist.ghost_placeholder"));
		wlField.setMaxLength(128);
		wlField.setText(initial);
		wlField.setPlaceholder(Text.translatable(wlTab == 0
				? "gui.existence_or_nothingness.god.panel.whitelist.player_placeholder"
				: "gui.existence_or_nothingness.god.panel.whitelist.ghost_placeholder"));
		wlField.setChangedListener(value -> {
			if (value == null) {
				return;
			}
			if (wlTab == 0) {
				wlPlayerInput = value;
			} else {
				wlGhostInput = value;
			}
		});
		addDrawableChild(wlField);
		addDrawableChild(new GodUi.GodButton(contentX + contentW - WL_ADD_W, contentY + WL_INPUT_Y,
				WL_ADD_W, WL_INPUT_H,
				Text.translatable("gui.existence_or_nothingness.god.panel.whitelist.add"), false,
				b -> submitWhitelistAdd()));
	}

	/** 点「添加」：把输入框内容发给服务端；先清本地缓存，成功回包 rev 重建后输入框为空，失败不重建、控件保留原文。 */
	private void submitWhitelistAdd() {
		if (wlField == null) {
			return;
		}
		String value = wlField.getText().trim();
		if (value.isEmpty()) {
			return;
		}
		if (wlTab == 0) {
			GodClientState.send("whitelist_player_add", 0, value);
			wlPlayerInput = "";
		} else {
			GodClientState.send("whitelist_ghost_add", 0, value);
			wlGhostInput = "";
		}
	}

	/** 切子页：不重建控件，直接换输入框文本与占位符，避免丢焦点。 */
	private void switchWlSubTab(int next) {
		if (wlTab == next) {
			return;
		}
		wlTab = next;
		wlScroll = 0;
		wlOnlineCycle = -1;
		if (wlField != null) {
			String saved = wlTab == 0 ? wlPlayerInput : wlGhostInput;
			wlField.setText(saved);
			wlField.setPlaceholder(Text.translatable(wlTab == 0
					? "gui.existence_or_nothingness.god.panel.whitelist.player_placeholder"
					: "gui.existence_or_nothingness.god.panel.whitelist.ghost_placeholder"));
		}
	}

	private int wlTotal() {
		return wlTab == 0 ? GodClientState.WHITELIST_PLAYERS.size()
				: GodClientState.WHITELIST_GHOSTS.size();
	}

	private int wlListTop() {
		return contentY + WL_LIST_TOP;
	}

	private int wlRowCount() {
		int bottom = contentY + contentH - WL_FOOTER_RESERVE;
		return Math.max(1, (bottom - wlListTop()) / BEACON_ROW_H);
	}

	private int wlMaxScroll() {
		return Math.max(0, wlTotal() - wlRowCount());
	}

	private Box wlSubBox(int i) {
		return new Box(contentX + i * (WL_SUB_W + 4), contentY + WL_SUB_Y, WL_SUB_W, WL_SUB_H);
	}

	private Box wlRemoveBox(int rowY) {
		return new Box(contentX + contentW - 34, rowY + 2, 34, 14);
	}

	/** 白名单玩家子页右上角的「选在线玩家」按钮热区。 */
	private Box wlOnlineBox() {
		return new Box(contentX + contentW - 68, contentY + WL_SUB_Y, 68, WL_SUB_H);
	}

	/** 循环把下一个尚未在白名单里的在线玩家名填进输入框，再点「添加」即可。 */
	private void pickNextOnlinePlayer() {
		if (wlField == null || GodClientState.ONLINE_PLAYERS.isEmpty()) {
			return;
		}
		int size = GodClientState.ONLINE_PLAYERS.size();
		for (int tried = 0; tried < size; tried++) {
			wlOnlineCycle = (wlOnlineCycle + 1) % size;
			GodClientState.WhitelistPlayer candidate = GodClientState.ONLINE_PLAYERS.get(wlOnlineCycle);
			boolean already = false;
			for (GodClientState.WhitelistPlayer existing : GodClientState.WHITELIST_PLAYERS) {
				if (existing.uuid() != null && existing.uuid().equals(candidate.uuid())) {
					already = true;
					break;
				}
			}
			if (already || candidate.name() == null || candidate.name().isEmpty()) {
				continue;
			}
			wlField.setText(candidate.name());
			wlField.setCursorToEnd();
			wlPlayerInput = candidate.name();
			return;
		}
	}

	private void renderWhitelist(DrawContext context, int mouseX, int mouseY) {
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.whitelist.header").getString(),
				contentX, contentY, GodUi.GOLD_HI);

		String[] subs = {
				"gui.existence_or_nothingness.god.panel.whitelist.sub.players",
				"gui.existence_or_nothingness.god.panel.whitelist.sub.ghosts"};
		for (int i = 0; i < subs.length; i++) {
			drawMiniButton(context, wlSubBox(i),
					Text.translatable(subs[i]).getString(), wlTab == i, mouseX, mouseY);
		}
		if (wlTab == 0) {
			drawMiniButton(context, wlOnlineBox(),
					Text.translatable("gui.existence_or_nothingness.god.panel.whitelist.pick_online").getString(),
					false, mouseX, mouseY);
		}

		int total = wlTotal();
		int rows = wlRowCount();
		if (wlScroll > wlMaxScroll()) {
			wlScroll = wlMaxScroll();
		}
		int listTop = wlListTop();
		if (total == 0) {
			GodUi.text(context, Text.translatable(wlTab == 0
					? "gui.existence_or_nothingness.god.panel.whitelist.empty_players"
					: "gui.existence_or_nothingness.god.panel.whitelist.empty_ghosts").getString(),
					contentX, listTop + 4, GodUi.MUTED);
		} else {
			for (int r = 0; r < rows; r++) {
				int index = wlScroll + r;
				if (index >= total) {
					break;
				}
				int rowY = listTop + r * BEACON_ROW_H;
				context.fill(contentX, rowY, contentX + contentW, rowY + BEACON_ROW_H - 2,
						GodUi.CARD);
				GodUi.border(context, contentX, rowY, contentX + contentW,
						rowY + BEACON_ROW_H - 2, GodUi.PANEL_EDGE);
				GodUi.dot(context, contentX + 8, rowY + 8, 3, GodUi.GOLD_DIM);
				String label = wlTab == 0 ? wlPlayerLabel(index) : wlGhostLabel(index);
				GodUi.text(context, textRenderer.trimToWidth(label, contentW - 92),
						contentX + 16, rowY + 4, GodUi.TEXT2);
				drawMiniButton(context, wlRemoveBox(rowY),
						Text.translatable("gui.existence_or_nothingness.god.panel.whitelist.remove").getString(),
						false, mouseX, mouseY);
			}
		}
		GodUi.text(context, Text.translatable(
				"gui.existence_or_nothingness.god.panel.whitelist.count", total).getString(),
				contentX, contentY + contentH - 12, GodUi.MUTED);
	}

	/** 玩家行显示名：有服务端解析名用名字；离线无缓存（空串）时退化为 UUID 前 8 位。 */
	private String wlPlayerLabel(int index) {
		GodClientState.WhitelistPlayer player = GodClientState.WHITELIST_PLAYERS.get(index);
		String shown;
		if (player.name() != null && !player.name().isEmpty()) {
			shown = player.name();
		} else {
			String uuid = player.uuid() == null ? "" : player.uuid().toString();
			shown = uuid.length() >= 8 ? uuid.substring(0, 8) : uuid;
		}
		return Text.translatable(
				"gui.existence_or_nothingness.god.panel.whitelist.player_prefix", shown).getString();
	}

	/** 鬼类型行显示名：客户端用注册表把 ID 翻译成实体名；翻译不到（未注册 / 缺 lang / 旧版裸 path）就显示原始 ID。 */
	private String wlGhostLabel(int index) {
		String raw = GodClientState.WHITELIST_GHOSTS.get(index);
		try {
			net.minecraft.entity.EntityType<?> type = null;
			net.minecraft.util.Identifier id = net.minecraft.util.Identifier.tryParse(raw);
			if (id != null && net.minecraft.registry.Registries.ENTITY_TYPE.containsId(id)) {
				type = net.minecraft.registry.Registries.ENTITY_TYPE.get(id);
			} else if (raw.indexOf(':') < 0) {
				// 兼容旧命令只存 path（如 wushi_ghost）的条目：按 path 在注册表里反查完整 ID
				for (net.minecraft.util.Identifier registered
						: net.minecraft.registry.Registries.ENTITY_TYPE.getIds()) {
					if (registered.getPath().equals(raw)) {
						type = net.minecraft.registry.Registries.ENTITY_TYPE.get(registered);
						break;
					}
				}
			}
			if (type != null) {
				String translationKey = type.getTranslationKey();
				String resolved = type.getName().getString();
				// 缺 lang 时 translatable 会原样返回翻译键，这种情况也算「翻译不到」，退回原始 ID
				if (resolved != null && !resolved.isEmpty() && !resolved.equals(translationKey)) {
					return resolved;
				}
			}
		} catch (Throwable ignored) {
			// 任何异常都退回原始 ID，绝不让面板崩
		}
		return raw;
	}

	/** 白名单页手绘热区点击：子页切换 / 行移除；返回是否吃掉事件。 */
	private boolean handleWhitelistClick(double mouseX, double mouseY) {
		for (int i = 0; i < 2; i++) {
			if (wlSubBox(i).inside(mouseX, mouseY)) {
				switchWlSubTab(i);
				return true;
			}
		}
		if (wlTab == 0 && wlOnlineBox().inside(mouseX, mouseY)) {
			pickNextOnlinePlayer();
			return true;
		}
		int rows = wlRowCount();
		int listTop = wlListTop();
		for (int r = 0; r < rows; r++) {
			int index = wlScroll + r;
			if (index >= wlTotal()) {
				break;
			}
			int rowY = listTop + r * BEACON_ROW_H;
			if (wlRemoveBox(rowY).inside(mouseX, mouseY)) {
				if (wlTab == 0) {
					GodClientState.WhitelistPlayer player =
							GodClientState.WHITELIST_PLAYERS.get(index);
					GodClientState.send("whitelist_player_remove", 0, player.uuid().toString());
				} else {
					GodClientState.send("whitelist_ghost_remove", 0,
							GodClientState.WHITELIST_GHOSTS.get(index));
				}
				return true;
			}
		}
		return false;
	}

	private void renderErased(DrawContext context, int mouseX, int mouseY) {
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.erase.header").getString(),
				contentX, contentY, GodUi.GOLD_HI);

		// 世界抹除总开关
		drawMiniButton(context, sweepToggleBox(),
				Text.translatable(GodClientState.sweepOnLoad
						? "gui.existence_or_nothingness.god.panel.erase.sweep_on"
						: "gui.existence_or_nothingness.god.panel.erase.sweep_off").getString(),
				GodClientState.sweepOnLoad, mouseX, mouseY);

		// 分类：全部 / 方块 / 生物 / 玩家（数组存 lang 键）
		String[] filters = {
				"gui.existence_or_nothingness.god.panel.erase.filter.all",
				"gui.existence_or_nothingness.god.panel.erase.filter.block",
				"gui.existence_or_nothingness.god.panel.erase.filter.mob",
				"gui.existence_or_nothingness.god.panel.erase.filter.player"};
		for (int i = 0; i < filters.length; i++) {
			drawMiniButton(context, filterBox(i),
					Text.translatable(filters[i]).getString(), eraseFilter == i, mouseX, mouseY);
		}

		List<Integer> view = eraseView();
		int rows = eraseRowCount();
		int maxPage = Math.max(0, (view.size() - 1) / Math.max(1, rows));
		if (erasePage > maxPage) {
			erasePage = maxPage;
		}
		int start = erasePage * rows;
		int listTop = eraseListTop();

		if (view.isEmpty()) {
			GodUi.text(context, Text.translatable(GodClientState.ERASED.isEmpty()
					? "gui.existence_or_nothingness.god.panel.erase.empty_all"
					: "gui.existence_or_nothingness.god.panel.erase.empty_filtered").getString(),
					contentX, listTop + 4, GodUi.MUTED);
			GodUi.text(context,
					Text.translatable("gui.existence_or_nothingness.god.panel.erase.hint").getString(),
					contentX, listTop + 18, GodUi.TEXT2);
		} else {
			for (int r = 0; r < rows && start + r < view.size(); r++) {
				int index = view.get(start + r);
				String key = GodClientState.ERASED.get(index);
				boolean swept = index < GodClientState.SWEPT.size()
						&& GodClientState.SWEPT.get(index);
				int rowY = listTop + r * BEACON_ROW_H;
				context.fill(contentX, rowY, contentX + contentW, rowY + BEACON_ROW_H - 2,
						GodUi.CARD);
				GodUi.border(context, contentX, rowY, contentX + contentW,
						rowY + BEACON_ROW_H - 2, GodUi.PANEL_EDGE);
				boolean player = key.startsWith("player:");
				GodUi.dot(context, contentX + 8, rowY + 8, 3,
						player ? GodUi.RED : (swept ? GodUi.GOLD_HI : GodUi.GOLD_DIM));
				GodUi.text(context, shortEntry(key), contentX + 16, rowY + 4,
						swept ? GodUi.GOLD_HI : GodUi.TEXT2);
				if (isBlockEntry(key)) {
					drawMiniButton(context, typeSweepBox(rowY),
							Text.translatable(swept
									? "gui.existence_or_nothingness.god.panel.erase.stop_trace"
									: "gui.existence_or_nothingness.god.panel.erase.trace").getString(),
							swept, mouseX, mouseY);
				}
				drawMiniButton(context, removeBox(rowY),
						Text.translatable("gui.existence_or_nothingness.god.panel.erase.unbind").getString(),
						false, mouseX, mouseY);
			}
		}

		// 页脚：页码 + 翻页（参数化 lang 键，占位符顺序与原拼接一致）
		GodUi.text(context, Text.translatable("gui.existence_or_nothingness.god.panel.erase.page",
						erasePage + 1, maxPage + 1, view.size()).getString(),
				contentX, contentY + contentH - 13, GodUi.MUTED);
		drawMiniButton(context, pageBox(false), "<", false, mouseX, mouseY);
		drawMiniButton(context, pageBox(true), ">", false, mouseX, mouseY);
	}

	/** 清单里一条的显示名：去掉命名空间，太长截断，别压到右侧按钮上。 */
	private String shortEntry(String key) {
		String text;
		if (key.startsWith("player:")) {
			String id = key.substring("player:".length());
			String shown = id.length() > 8 ? id.substring(0, 8) : id;
			text = Text.translatable("gui.existence_or_nothingness.god.panel.erase.player_prefix",
					shown).getString();
		} else {
			int colon = key.indexOf(':');
			text = colon >= 0 ? key.substring(colon + 1) : key;
		}
		return textRenderer.trimToWidth(text, contentW - 92);
	}

	/** 这一条是不是方块类型（只有方块才有「追溯 / 停追」这一项）。 */
	private static boolean isBlockEntry(String key) {
		if (key == null || key.isEmpty() || key.startsWith("player:")) {
			return false;
		}
		try {
			net.minecraft.block.Block block = net.minecraft.registry.Registries.BLOCK
					.get(new net.minecraft.util.Identifier(key));
			return block != null && block != net.minecraft.block.Blocks.AIR;
		} catch (Throwable t) {
			return false;
		}
	}

	// ---------------------------- 抹除页的热区 ----------------------------

	/** 一块矩形热区。 */
	private record Box(int x, int y, int w, int h) {
		boolean inside(double mx, double my) {
			return mx >= x && mx < x + w && my >= y && my < y + h;
		}
	}

	private Box sweepToggleBox() {
		return new Box(contentX + contentW - 96, contentY - 1, 96, 14);
	}

	private Box filterBox(int i) {
		int w = Math.max(24, (contentW - 9) / 4);
		return new Box(contentX + i * (w + 3), contentY + 38, w, 14);
	}

	private Box typeSweepBox(int rowY) {
		return new Box(contentX + contentW - 72, rowY + 2, 34, 14);
	}

	private Box removeBox(int rowY) {
		return new Box(contentX + contentW - 34, rowY + 2, 34, 14);
	}

	private Box pageBox(boolean next) {
		return new Box(contentX + contentW - (next ? 20 : 40), contentY + contentH - 16, 18, 13);
	}

	/** 「无我」卡上的攻速按钮：位置和 initPassives 的卡片尺寸同一口径。 */
	private Box autoSpeedBox() {
		int cardsTop = contentY + 26;
		int cardsH = contentH - 26;
		int cardH = Math.max(18, (cardsH - 4 * 4) / 5);
		int cardY = cardsTop + 4 * (cardH + 4);
		return new Box(contentX + contentW - 132, cardY + 2, 56, 13);
	}

	private static String autoSpeedLabel() {
		int ticks = GodClientState.autoFightInterval;
		return "攻速 " + String.format("%.1fs", Math.max(1, ticks) / 20.0f);
	}

	private static int nextAutoSpeed(int current) {
		if (current < 20) {
			return 20;
		}
		if (current < 40) {
			return 40;
		}
		return 10;
	}

	/** 手绘小按钮（不参与控件树，所以筛选 / 翻页不会重建控件）。 */
	private void drawMiniButton(DrawContext context, Box box, String label, boolean active,
								int mouseX, int mouseY) {
		boolean hover = box.inside(mouseX, mouseY);
		int bg = active ? GodUi.CARD_ON : GodUi.CARD_HI;
		if (hover) {
			bg = active ? 0xFF322A18 : 0xFF262632;
		}
		context.fill(box.x(), box.y(), box.x() + box.w(), box.y() + box.h(), bg);
		GodUi.border(context, box.x(), box.y(), box.x() + box.w(), box.y() + box.h(),
				active ? GodUi.GOLD_DIM : GodUi.PANEL_EDGE);
		GodUi.textCentered(context, label, box.x() + box.w() / 2, box.y() + 3,
				active ? GodUi.GOLD_HI : (hover ? GodUi.TEXT : GodUi.TEXT2));
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		// 先让控件（搜索框 / 页脚按钮）处理，没吃掉的再看手绘热区
		if (super.mouseClicked(mouseX, mouseY, button)) {
			return true;
		}
		if (tab == 1 && button == 0 && autoSpeedBox().inside(mouseX, mouseY)) {
			int next = nextAutoSpeed(GodClientState.autoFightInterval);
			GodClientState.autoFightInterval = next;
			GodClientState.send("auto_speed", next, "");
			rebuild();
			return true;
		}
		// 白名单页（索引 4）：子页切换 / 行移除是手绘热区；输入框与「添加」按钮已由 super 处理
		if (tab == 4 && button == 0) {
			return handleWhitelistClick(mouseX, mouseY);
		}
		// 抹除页后移到索引 5
		if (tab != 5 || button != 0) {
			return false;
		}
		if (sweepToggleBox().inside(mouseX, mouseY)) {
			GodClientState.send("sweep", GodClientState.sweepOnLoad ? 0 : 1, "");
			return true;
		}
		for (int i = 0; i < 4; i++) {
			if (filterBox(i).inside(mouseX, mouseY)) {
				eraseFilter = i;
				erasePage = 0;
				return true;
			}
		}
		if (pageBox(false).inside(mouseX, mouseY) && erasePage > 0) {
			erasePage--;
			return true;
		}
		if (pageBox(true).inside(mouseX, mouseY) && erasePage < maxErasePage()) {
			erasePage++;
			return true;
		}
		List<Integer> view = eraseView();
		int rows = eraseRowCount();
		int start = erasePage * rows;
		int listTop = eraseListTop();
		for (int r = 0; r < rows && start + r < view.size(); r++) {
			int index = view.get(start + r);
			String key = GodClientState.ERASED.get(index);
			int rowY = listTop + r * BEACON_ROW_H;
			if (removeBox(rowY).inside(mouseX, mouseY)) {
				GodClientState.send("unerase", 0, key);
				return true;
			}
			if (isBlockEntry(key) && typeSweepBox(rowY).inside(mouseX, mouseY)) {
				boolean swept = index < GodClientState.SWEPT.size()
						&& GodClientState.SWEPT.get(index);
				GodClientState.send("sweep_type", swept ? 0 : 1, key);
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		if (tab == 5 && mouseY >= eraseListTop() && mouseY < contentY + contentH - 16) {
			int next = clamp(erasePage + (amount < 0 ? 1 : -1), 0, maxErasePage());
			if (next != erasePage) {
				erasePage = next;
				return true;
			}
		}
		if (tab == 4 && mouseY >= wlListTop() && mouseY < contentY + contentH - WL_FOOTER_RESERVE) {
			int next = clamp(wlScroll + (amount < 0 ? 1 : -1), 0, wlMaxScroll());
			if (next != wlScroll) {
				wlScroll = next;
				return true;
			}
		}
		return super.mouseScrolled(mouseX, mouseY, amount);
	}

	private void initLegend() {
		declarationField = new TextFieldWidget(textRenderer, contentX, contentY + 40,
				contentW - 60, 18, Text.translatable("gui.existence_or_nothingness.god.panel.legend.declaration"));
		declarationField.setMaxLength(30);
		declarationField.setText(GodClientState.declaration);
		addDrawableChild(declarationField);
		addDrawableChild(new GodUi.GodButton(contentX + contentW - 54, contentY + 40, 54, 18,
				Text.translatable("gui.existence_or_nothingness.god.panel.legend.rewrite"), false, b -> {
					GodClientState.declaration = declarationField.getText();
					GodClientState.send("declare", 0, declarationField.getText());
				}));
	}

	private void initFooter() {
		int footerY = y0 + ph - 20;
		addDrawableChild(new GodUi.GodButton(x0 + pw - 56, footerY, 48, 16,
				Text.translatable("gui.existence_or_nothingness.god.panel.footer.apply"), true, b -> {
					GodClientState.send("beacons", 0, "");
					close();
				}));
		addDrawableChild(new GodUi.GodButton(x0 + pw - 138, footerY, 78, 16,
				Text.translatable("gui.existence_or_nothingness.god.panel.footer.add_max_beacon"), false, b ->
				GodClientState.send("place_beacon", 0, "")));
		addDrawableChild(new GodUi.GodButton(x0 + pw - 186, footerY, 44, 16,
				Text.translatable("gui.existence_or_nothingness.god.panel.footer.reset"), false, b -> resetDefaults()));
	}

	private void resetDefaults() {
		for (int i = 0; i < 5; i++) {
			// 和第 5 条 / 第 4 条的默认值一致：无位（抹方块）、无我（代打）默认关
			boolean want = i < 3;
			if (GodClientState.toggle(i) != want) {
				GodClientState.toggles ^= 1 << i;
				GodClientState.send("toggle", i, "");
			}
		}
		GodClientState.radius = 64;
		GodClientState.fullDomain = false;
		GodClientState.domainOn = true;
		GodClientState.send("radius", 64, "");
		GodClientState.send("domain", 0, "");
		GodClientState.send("domain_switch", 1, "");
		rebuild();
	}

	private void rebuild() {
		// 按钮回调里直接清控件会在原版遍历子元素时动到列表，推迟到下一 tick 再重建
		needsRebuild = true;
	}

	@Override
	public void tick() {
		super.tick();
		if (wantWhitelistList) {
			wantWhitelistList = false;
			GodClientState.send("whitelist_list", 0, "");
		}
		if (wantErasedList) {
			wantErasedList = false;
			GodClientState.send("erased_list", 0, "");
		}
		if (needsRebuild) {
			needsRebuild = false;
			clearChildren();
			init();
			return;
		}
		if (tab == 3) {
			// 传说页有宣言输入框，全局 rev 重建会丢焦点，不跟随
			return;
		}
		if (tab == 4) {
			// 白名单页只跟白名单列表回包重建：服务端每秒的 S2C_SYNC 也会 rev++，
			// 若跟随全局 rev，输入框会每秒被重建而丢焦点；专用计数只在列表变化时自增
			if (GodClientState.whitelistRev != lastWlRev) {
				lastWlRev = GodClientState.whitelistRev;
				rebuild();
			}
			return;
		}
		if (GodClientState.rev != lastRev) {
			lastRev = GodClientState.rev;
			rebuild();
		}
	}

	// ------------------------------------------------------------------
	// 绘制
	// ------------------------------------------------------------------

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		context.fill(x0 - 1, y0 - 1, x0 + pw + 1, y0 + ph + 1, 0x88000000);
		// 1.20.56 神谕祭坛卷宗主题：暗色卷宗底 + 羊皮内衬 + 鎏金浮雕双框 / 四角神纹。
		GodUi.drawOracleBackdrop(context, x0, y0, pw, ph);

		double auraT = auraClock();
		float auraBreath = auraPulse(auraT, 3.4, 0);
		renderAuraFrame(context, auraT, auraBreath);
		// 顶部那道金线不再固定：呼吸时从 30px 长到 50px，颜色在暗金与亮金之间来回。
		int accentW = 30 + (int) (20 * auraBreath);
		context.fill(x0 + 1, y0 + 1, x0 + 1 + accentW, y0 + 2,
				auraBlend(AURA_DARK_GOLD, AURA_PALE_GOLD, 0.20f + 0.80f * auraBreath));

		// 标题祭坛铭牌（卷宗签头）
		GodUi.drawOraclePlacard(context, x0 + 7, y0 + 5, Math.min(pw - 34, 210), 21);
		renderHeader(context);
		GodUi.drawOracleDivider(context, x0 + 8, bodyY - 1, x0 + pw - 8);
		context.fill(x0 + 7, bodyY, x0 + 8, bodyY + bodyH, GodUi.GOLD_DIM);
		GodUi.drawOracleDivider(context, x0 + 8, y0 + ph - 24, x0 + pw - 8);

		switch (tab) {
			case 0 -> renderDomain(context);
			case 1 -> renderPassives(context, mouseX, mouseY);
			case 2 -> renderBeacons(context);
			case 3 -> renderLegend(context);
			case 4 -> renderWhitelist(context, mouseX, mouseY);
			default -> renderErased(context, mouseX, mouseY);
		}
		// 扫光放在内容之后：卡片和文字也会被极淡地镀一层金，才看得出“反光”。
		renderAuraShimmer(context, auraT, auraBreath);
		renderFooter(context);
		super.render(context, mouseX, mouseY, delta);
	}

	private void renderHeader(DrawContext context) {
		double t = auraClock();
		float shine = auraPulse(t, 2.6, 0.4);
		String title = Text.translatable("gui.existence_or_nothingness.god.panel.header.oracle").getString();
		context.getMatrices().push();
		context.getMatrices().translate(x0 + 14, y0 + 9, 0);
		context.getMatrices().scale(1.5f, 1.5f, 1f);
		// 先铺两层低透明度的暗金，让标题像在呼吸，而不是硬切颜色。
		int glow = auraColor(AURA_GOLD, 0.12f + 0.20f * shine);
		GodUi.text(context, title, 1, 1, glow);
		GodUi.text(context, title, -1, 0, glow);
		GodUi.text(context, title, 0, 0,
				auraBlend(AURA_DARK_GOLD, AURA_PALE_GOLD, 0.25f + 0.65f * shine));
		context.getMatrices().pop();
	}

	private void renderFooter(DrawContext context) {
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.footer.hint").getString(),
				x0 + 14, y0 + ph - 16, GodUi.MUTED);
	}

	private void renderDomain(DrawContext context) {
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.header").getString(),
				contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.motto").getString(),
				contentX + 46, contentY + 1, GodUi.MUTED);

		int row = contentY + 22;
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.carried").getString(),
				contentX, row + 5, GodUi.MUTED);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.beacon").getString(),
				contentX, row + 27, GodUi.MUTED);

		boolean on = GodClientState.domainOn;
		GodUi.textRight(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.carried_switch").getString(),
				contentX + contentW - 30, row + 54, GodUi.MUTED);
		GodUi.dot(context, contentX + 4, contentY + 98, 4, on ? GodUi.GOLD_HI : GodUi.MUTED);
		GodUi.text(context, Text.translatable(on
						? "gui.existence_or_nothingness.god.panel.domain.carried_on"
						: "gui.existence_or_nothingness.god.panel.domain.carried_off").getString(),
				contentX + 12, contentY + 94, on ? GodUi.GOLD_HI : GodUi.MUTED);
		String strength = String.format(java.util.Locale.ROOT, "%.0f%%",
				he.client.domain.DomainClientState.strength() * 100.0f);
		GodUi.textRight(context, strength, contentX + contentW - 32, contentY + 94, GodUi.TEXT2);

		int infoY = contentY + 110;
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.form").getString(),
				contentX, infoY, GodUi.MUTED);
		String formText = GodClientState.fullDomain
				? Text.translatable("gui.existence_or_nothingness.god.panel.domain.form_full").getString()
				: Text.translatable("gui.existence_or_nothingness.god.panel.domain.form_sphere",
						GodClientState.radius).getString();
		formText += Text.translatable("gui.existence_or_nothingness.god.panel.domain.beacon_default",
				GodClientState.beaconRadius).getString();
		GodUi.text(context, formText, contentX + 28, infoY, GodUi.TEXT2);

		int lineY = infoY + 14;
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.tip_ghost").getString(),
				contentX, lineY, GodUi.TEXT2);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.tip_player").getString(),
				contentX, lineY + 12, GodUi.TEXT2);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.tip_beacon").getString(),
				contentX, lineY + 24, GodUi.GOLD_DIM);

		// 渲染模式：左边标签，右边按钮（按钮在 initDomain 里加）
		int modeY = contentY + 167;
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.render_mode").getString(),
				contentX, modeY, GodUi.MUTED);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.domain.render_mode_tip").getString(),
				contentX, modeY + 22, GodUi.GOLD_DIM);
	}

	private void renderPassives(DrawContext context, int mouseX, int mouseY) {
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.rule.header").getString(),
				contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.passive.subtitle").getString(),
				contentX + 46, contentY + 1, GodUi.MUTED);

		boolean allOn = true;
		for (int i = 0; i < 5; i++) {
			if (!GodClientState.toggle(i)) {
				allOn = false;
				break;
			}
		}
		GodUi.textRight(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.passive.all_on").getString(),
				contentX + contentW - 36, contentY + 1, GodUi.MUTED);
		GodUi.textRight(context, Text.translatable(allOn
						? "gui.existence_or_nothingness.god.panel.passive.all_open"
						: "gui.existence_or_nothingness.god.panel.passive.partial_closed").getString(),
				contentX + contentW - 36, contentY + 11, allOn ? GodUi.GOLD : GodUi.TEXT2);

		int cardsTop = contentY + 26;
		int cardsH = contentH - 26;
		int cardH = Math.max(18, (cardsH - 4 * 4) / 5);
		for (int i = 0; i < 5; i++) {
			int cardY = cardsTop + i * (cardH + 4);
			boolean on = GodClientState.toggle(i);
			boolean red = i == 4;
			context.fill(contentX, cardY, contentX + contentW, cardY + cardH,
					on ? GodUi.CARD_ON : GodUi.CARD);
			GodUi.border(context, contentX, cardY, contentX + contentW, cardY + cardH,
					on ? GodUi.GOLD_DIM : GodUi.PANEL_EDGE);
			GodUi.ring(context, contentX + 11, cardY + cardH / 2, 5,
					on ? GodUi.GOLD : GodUi.MUTED);
			GodUi.dot(context, contentX + 11, cardY + cardH / 2, 2,
					on ? GodUi.GOLD_HI : GodUi.MUTED);
			int nameColor = red ? GodUi.RED : GodUi.TEXT;
			String passiveName = Text.translatable(PASSIVE_NAMES[i]).getString();
			GodUi.text(context, passiveName, contentX + 22, cardY + 4, nameColor);
			int nameW = textRenderer.getWidth(passiveName);
			GodUi.text(context, Text.translatable(PASSIVE_TAGS[i]).getString(),
					contentX + 22 + nameW + 5, cardY + 5, GodUi.MUTED);
			if (cardH >= 24) {
				String desc = Text.translatable(PASSIVE_DESCS[i]).getString();
				if (i == 4) {
					int maxW = autoSpeedBox().x() - (contentX + 22) - 4;
					if (textRenderer.getWidth(desc) > maxW) {
						desc = textRenderer.trimToWidth(desc, Math.max(10, maxW - 6)) + "…";
					}
				}
				GodUi.text(context, desc, contentX + 22, cardY + 15, GodUi.TEXT2);
			}
			// 「无我」卡右上角：代打攻速，点一下 0.5s → 1s → 2s 循环
			if (i == 4) {
				drawMiniButton(context, autoSpeedBox(), autoSpeedLabel(),
						on, mouseX, mouseY);
			}
		}
	}

	private void renderBeacons(DrawContext context) {
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.beacon.header").getString(),
				contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context, Text.translatable(
						"gui.existence_or_nothingness.god.panel.beacon.summary",
						GodClientState.BEACONS.size()).getString(),
				contentX + 46, contentY + 1, GodUi.MUTED);

		int listTop = contentY + 30;
		if (GodClientState.BEACONS.isEmpty()) {
			GodUi.text(context,
					Text.translatable("gui.existence_or_nothingness.god.panel.beacon.empty").getString(),
					contentX, listTop + 4, GodUi.MUTED);
			GodUi.text(context,
					Text.translatable("gui.existence_or_nothingness.god.panel.beacon.empty_hint").getString(),
					contentX, listTop + 18, GodUi.TEXT2);
			return;
		}
		int rows = beaconRows();
		for (int i = 0; i < rows; i++) {
			String key = GodClientState.BEACONS.get(i);
			boolean pinned = i < GodClientState.PINNED.size() && GodClientState.PINNED.get(i);
			int rowY = listTop + i * BEACON_ROW_H;
			context.fill(contentX, rowY, contentX + contentW, rowY + BEACON_ROW_H - 2,
					pinned ? GodUi.CARD_ON : GodUi.CARD);
			GodUi.border(context, contentX, rowY, contentX + contentW, rowY + BEACON_ROW_H - 2,
					pinned ? GodUi.GOLD_DIM : GodUi.PANEL_EDGE);
			GodUi.dot(context, contentX + 8, rowY + 8, 3, pinned ? GodUi.GOLD_HI : GodUi.MUTED);
			GodUi.text(context, shortKey(key), contentX + 16, rowY + 4, GodUi.TEXT2);
		}
		if (GodClientState.BEACONS.size() > rows) {
			GodUi.text(context, Text.translatable(
							"gui.existence_or_nothingness.god.panel.beacon.more",
							GodClientState.BEACONS.size() - rows).getString(),
					contentX + 116, contentY + contentH - 15, GodUi.MUTED);
		}
	}

	private void renderLegend(DrawContext context) {
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.legend.header").getString(),
				contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.legend.subtitle").getString(),
				contentX + 46, contentY + 1, GodUi.MUTED);
		GodUi.text(context,
				Text.translatable("gui.existence_or_nothingness.god.panel.legend.declaration").getString(),
				contentX, contentY + 28, GodUi.GOLD);
		GodUi.text(context, Text.translatable(
						"gui.existence_or_nothingness.god.panel.legend.erased_count",
						GodClientState.erasedCount).getString(),
				contentX, contentY + 68, GodUi.TEXT2);
		GodUi.text(context, Text.translatable(GodClientState.ending
						? "gui.existence_or_nothingness.god.panel.legend.vacating"
						: "gui.existence_or_nothingness.god.panel.legend.you").getString(),
				contentX, contentY + 84, GodClientState.ending ? GodUi.RED : GodUi.MUTED);
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	private String shortKey(String key) {
		String[] parts = key.split("\\|");
		if (parts.length != 4) {
			return key;
		}
		String dim = parts[0].substring(parts[0].indexOf(':') + 1);
		return dim + " " + parts[1] + " " + parts[2] + " " + parts[3];
	}

	// ---------------------------- 暗金呼吸特效 ----------------------------

	/** 面板打开期间连续走的秒数；用 double 而不是 long，避免呼吸/扫光在整分钟处跳一下。 */
	private static double auraClock() {
		return System.nanoTime() / 1_000_000_000.0;
	}

	/** 0..1 的呼吸值。period 是完整一轮秒数，phase 用来错开四个角。 */
	private static float auraPulse(double t, double period, double phase) {
		return (float) (0.5 + 0.5 * Math.sin(Math.PI * 2.0 * t / period + phase));
	}

	/** 把不带 alpha 的 RGB 叠上运行时透明度。 */
	private static int auraColor(int rgb, float alpha) {
		int a = Math.max(0, Math.min(255, (int) (alpha * 255f)));
		return (a << 24) | (rgb & 0xFFFFFF);
	}

	/** 两色线性插值，返回不透明色；用于顶部金线和标题。 */
	private static int auraBlend(int from, int to, float k) {
		float f = Math.max(0f, Math.min(1f, k));
		int r = (int) (((from >> 16) & 0xFF) * (1 - f) + ((to >> 16) & 0xFF) * f);
		int g = (int) (((from >> 8) & 0xFF) * (1 - f) + ((to >> 8) & 0xFF) * f);
		int b = (int) ((from & 0xFF) * (1 - f) + (to & 0xFF) * f);
		return 0xFF000000 | (r << 16) | (g << 8) | b;
	}

	/** 面板外沿的三层暗金呼吸框 + 四角错相位折角。 */
	private void renderAuraFrame(DrawContext context, double t, float breath) {
		GodUi.border(context, x0 - 3, y0 - 3, x0 + pw + 3, y0 + ph + 3,
				auraColor(AURA_DARK_GOLD, 0.10f + 0.22f * breath));
		GodUi.border(context, x0 - 2, y0 - 2, x0 + pw + 2, y0 + ph + 2,
				auraColor(AURA_GOLD_HI, 0.12f + 0.26f * breath));
		GodUi.border(context, x0 - 1, y0 - 1, x0 + pw + 1, y0 + ph + 1,
				auraColor(AURA_PALE_GOLD, 0.18f + 0.32f * breath));

		float[] phase = {0f, 1.7f, 3.4f, 5.1f};
		int len = 12;
		for (int i = 0; i < 4; i++) {
			int cx = (i == 0 || i == 3) ? x0 - 4 : x0 + pw + 4;
			int cy = (i < 2) ? y0 - 4 : y0 + ph + 4;
			int dx = (i == 0 || i == 3) ? 1 : -1;
			int dy = (i < 2) ? 1 : -1;
			float glint = auraPulse(t, 2.2, phase[i]);
			int color = auraColor(AURA_PALE_GOLD, 0.15f + 0.60f * glint);
			auraCorner(context, cx, cy, dx, dy, len, color);
		}
	}

	/** 画一个 L 形折角；x/y 是拐点，dx/dy 决定向哪边伸。 */
	private static void auraCorner(DrawContext context, int x, int y,
								   int dx, int dy, int len, int color) {
		int hx1 = dx > 0 ? x : x - len;
		int hx2 = dx > 0 ? x + len : x;
		int vy1 = dy > 0 ? y : y - len;
		int vy2 = dy > 0 ? y + len : y;
		context.fill(hx1, y, hx2, y + 1, color);
		context.fill(x, vy1, x + 1, vy2, color);
	}

	/**
	 * 一条从右往左缓慢扫过的暗金竖光。
	 *
	 * <p>不铺满整个面板，最大透明度只有 8% 左右，只让底板有一层“金属反光”，
	 * 不盖住字，也不影响按钮可读性。靠数学裁切，不依赖 scissor。
	 */
	private void renderAuraShimmer(DrawContext context, double t, float breath) {
		int band = 30;
		int travel = pw + band * 2;
		int sx = x0 - band + (int) ((t * 24.0) % travel);
		int from = Math.max(x0 + 1, sx);
		int to = Math.min(x0 + pw - 1, sx + band);
		if (to <= from) {
			return;
		}
		float center = sx + band / 2f;
		float half = band / 2f;
		for (int x = from; x < to; x++) {
			float edge = 1f - Math.abs(x - center) / half;
			if (edge <= 0f) {
				continue;
			}
			edge *= edge;
			float alpha = (0.030f + 0.075f * breath) * edge;
			context.fill(x, y0 + 2, x + 1, y0 + ph - 2, auraColor(AURA_PALE_GOLD, alpha));
		}
	}

	/** 数值夹取。 */
	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	@Override
	public boolean shouldPause() {
		return false;
	}
}
