package he.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.class_2561;
import net.minecraft.class_332;
import net.minecraft.class_342;
import net.minecraft.class_437;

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
public class GodPanelScreen extends class_437 {

	private static final String[] TAB_LABELS = {"神域", "五无", "信标", "传说", "抹除"};
	private static final String[] PASSIVE_NAMES = {"无人见", "无人闻", "无人记", "无位", "无我"};
	private static final String[] PASSIVE_TAGS = {"无视", "无闻", "无念", "无形", "无我"};
	private static final String[] PASSIVE_DESCS = {
			"神域内所有生物无条件十级失明",
			"神域内所有生物无条件十级断听",
			"神域内所有生物无条件十级断念",
			"攻击抹除方块 · 飞行时穿墙",
			"代打模式 · 自动攻击最近的活物（X）"
	};
	/** 信标列表每行高度。 */
	private static final int BEACON_ROW_H = 18;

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
	private class_342 declarationField;
	private int lastRev = -1;
	private boolean needsRebuild;
	/** 下一次 tick 去拉一遍抹除名单（只拉一次，避免和 rev 重建形成死循环）。 */
	private boolean wantErasedList;

	/** 抹除页：分类筛选（0 全部 / 1 方块 / 2 生物 / 3 玩家）。 */
	private int eraseFilter;
	/** 抹除页：搜索词（小写比较）。 */
	private String eraseQuery = "";
	/** 抹除页：当前页（0 起）。 */
	private int erasePage;
	/** 抹除页：搜索框。 */
	private class_342 eraseSearch;

	public GodPanelScreen() {
		super(class_2561.method_43470("神谕"));
	}

	@Override
	protected void method_25426() {
		pw = clamp((int) (field_22789 * 0.84f), 330, 520);
		ph = clamp((int) (field_22790 * 0.78f), 196, 300);
		pw = Math.min(pw, field_22789 - 12);
		ph = Math.min(ph, field_22790 - 12);
		x0 = (field_22789 - pw) / 2;
		y0 = (field_22790 - ph) / 2;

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

		method_37063(new GodUi.GodButton(x0 + pw - 20, y0 + 6, 14, 14,
				class_2561.method_43470("×"), false, b -> method_25419()));

		for (int i = 0; i < TAB_LABELS.length; i++) {
			int index = i;
			method_37063(new GodUi.GodTab(x0 + 8, bodyY + 4 + i * 24, tabW, 22,
					TAB_LABELS[i], i == tab, b -> {
						tab = index;
						rebuild();
						if (tab == 2) {
							GodClientState.send("beacons", 0, "");
						} else if (tab == 4) {
							// 只在这里请求一次：init() 会被 rev 变化触发重建，
							// 在 init() 里请求会和「收到名单 → rev++ → 重建」形成无限包循环
							wantErasedList = true;
						}
					}));
		}

		switch (tab) {
			case 0 -> initDomain();
			case 1 -> initPassives();
			case 2 -> initBeacons();
			case 3 -> initLegend();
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
			method_37063(new GodUi.GodButton(contentX + 26 + i * (w + 4), row, w, 18,
					class_2561.method_43470(value + ""),
					!GodClientState.fullDomain && GodClientState.radius == value, b -> {
						GodClientState.fullDomain = false;
						GodClientState.radius = value;
						GodClientState.send("domain", 0, "");
						GodClientState.send("radius", value, "");
						rebuild();
					}));
			// 信标域默认半径（每座还能在「信标」页单独改）
			method_37063(new GodUi.GodButton(contentX + 26 + i * (w + 4), row + 22, w, 18,
					class_2561.method_43470(value + ""), GodClientState.beaconRadius == value, b -> {
						GodClientState.beaconRadius = value;
						GodClientState.send("beacon_radius_all", value, "");
						rebuild();
					}));
		}
		method_37063(new GodUi.GodButton(contentX, row + 48, w, 18,
				class_2561.method_43470("全维度"), GodClientState.fullDomain, b -> {
					GodClientState.fullDomain = !GodClientState.fullDomain;
					GodClientState.send("domain", GodClientState.fullDomain ? 1 : 0, "");
					rebuild();
				}));
		method_37063(new GodUi.GodPill(contentX + contentW - 26, row + 52, 22, 10,
				GodClientState.domainOn, b -> {
					GodClientState.domainOn = !GodClientState.domainOn;
					GodClientState.send("domain_switch", GodClientState.domainOn ? 1 : 0, "");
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
			method_37063(new GodUi.GodPill(contentX + contentW - pillW - 8,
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
		method_37063(new GodUi.GodPill(contentX + contentW - 26, contentY + 1, 22, 10,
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
			method_37063(new GodUi.GodButton(contentX + contentW - 78, rowY + 2, 30, 14,
					class_2561.method_43470(String.valueOf(radius)), false, b -> {
						int next = radius >= 256 ? 32 : radius * 2;
						if (index < GodClientState.BEACON_RADII.size()) {
							GodClientState.BEACON_RADII.set(index, next);
						}
						GodClientState.send("beacon_radius", next, key);
						rebuild();
					}));
			method_37063(new GodUi.GodButton(contentX + contentW - 40, rowY + 2, 36, 14,
					class_2561.method_43470(pinned ? "拔" : "钉"), pinned, b -> {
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
		eraseSearch = new class_342(field_22793, contentX, contentY + 18,
				contentW, 16, class_2561.method_43470("搜索"));
		eraseSearch.method_1880(64);
		eraseSearch.method_1852(eraseQuery);
		eraseSearch.method_47404(class_2561.method_43470("搜索 id / 名称…"));
		eraseSearch.method_1863(value -> {
			// setText() 也会触发监听：值没变就别把页码重置了
			if (value == null || value.equals(eraseQuery)) {
				return;
			}
			eraseQuery = value;
			erasePage = 0;
		});
		method_37063(eraseSearch);
	}

	private void renderErased(class_332 context, int mouseX, int mouseY) {
		GodUi.text(context, "抹 除", contentX, contentY, GodUi.GOLD_HI);

		// 世界抹除总开关
		drawMiniButton(context, sweepToggleBox(),
				GodClientState.sweepOnLoad ? "世界抹除：开" : "世界抹除：关",
				GodClientState.sweepOnLoad, mouseX, mouseY);

		// 分类：全部 / 方块 / 生物 / 玩家
		String[] filters = {"全部", "方块", "生物", "玩家"};
		for (int i = 0; i < filters.length; i++) {
			drawMiniButton(context, filterBox(i), filters[i], eraseFilter == i, mouseX, mouseY);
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
			GodUi.text(context, GodClientState.ERASED.isEmpty() ? "名单是空的。" : "没有匹配的条目。",
					contentX, listTop + 4, GodUi.MUTED);
			GodUi.text(context, "攻击生物 / 破坏方块以后，这里会列出被抹掉的存在。", contentX,
					listTop + 18, GodUi.TEXT2);
		} else {
			for (int r = 0; r < rows && start + r < view.size(); r++) {
				int index = view.get(start + r);
				String key = GodClientState.ERASED.get(index);
				boolean swept = index < GodClientState.SWEPT.size()
						&& GodClientState.SWEPT.get(index);
				int rowY = listTop + r * BEACON_ROW_H;
				context.method_25294(contentX, rowY, contentX + contentW, rowY + BEACON_ROW_H - 2,
						GodUi.CARD);
				GodUi.border(context, contentX, rowY, contentX + contentW,
						rowY + BEACON_ROW_H - 2, GodUi.PANEL_EDGE);
				boolean player = key.startsWith("player:");
				GodUi.dot(context, contentX + 8, rowY + 8, 3,
						player ? GodUi.RED : (swept ? GodUi.GOLD_HI : GodUi.GOLD_DIM));
				GodUi.text(context, shortEntry(key), contentX + 16, rowY + 4,
						swept ? GodUi.GOLD_HI : GodUi.TEXT2);
				if (isBlockEntry(key)) {
					drawMiniButton(context, typeSweepBox(rowY), swept ? "停追" : "追溯",
							swept, mouseX, mouseY);
				}
				drawMiniButton(context, removeBox(rowY), "解除", false, mouseX, mouseY);
			}
		}

		// 页脚：页码 + 翻页
		GodUi.text(context, "第 " + (erasePage + 1) + "/" + (maxPage + 1) + " 页 · 共 "
						+ view.size() + " 条",
				contentX, contentY + contentH - 13, GodUi.MUTED);
		drawMiniButton(context, pageBox(false), "<", false, mouseX, mouseY);
		drawMiniButton(context, pageBox(true), ">", false, mouseX, mouseY);
	}

	/** 清单里一条的显示名：去掉命名空间，太长截断，别压到右侧按钮上。 */
	private String shortEntry(String key) {
		String text;
		if (key.startsWith("player:")) {
			String id = key.substring("player:".length());
			text = "玩家 " + (id.length() > 8 ? id.substring(0, 8) : id);
		} else {
			int colon = key.indexOf(':');
			text = colon >= 0 ? key.substring(colon + 1) : key;
		}
		return field_22793.method_27523(text, contentW - 92);
	}

	/** 这一条是不是方块类型（只有方块才有「追溯 / 停追」这一项）。 */
	private static boolean isBlockEntry(String key) {
		if (key == null || key.isEmpty() || key.startsWith("player:")) {
			return false;
		}
		try {
			net.minecraft.class_2248 block = net.minecraft.class_7923.field_41175
					.method_10223(new net.minecraft.class_2960(key));
			return block != null && block != net.minecraft.class_2246.field_10124;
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

	/** 手绘小按钮（不参与控件树，所以筛选 / 翻页不会重建控件）。 */
	private void drawMiniButton(class_332 context, Box box, String label, boolean active,
								int mouseX, int mouseY) {
		boolean hover = box.inside(mouseX, mouseY);
		int bg = active ? GodUi.CARD_ON : GodUi.CARD_HI;
		if (hover) {
			bg = active ? 0xFF322A18 : 0xFF262632;
		}
		context.method_25294(box.x(), box.y(), box.x() + box.w(), box.y() + box.h(), bg);
		GodUi.border(context, box.x(), box.y(), box.x() + box.w(), box.y() + box.h(),
				active ? GodUi.GOLD_DIM : GodUi.PANEL_EDGE);
		GodUi.textCentered(context, label, box.x() + box.w() / 2, box.y() + 3,
				active ? GodUi.GOLD_HI : (hover ? GodUi.TEXT : GodUi.TEXT2));
	}

	@Override
	public boolean method_25402(double mouseX, double mouseY, int button) {
		// 先让控件（搜索框 / 页脚按钮）处理，没吃掉的再看手绘热区
		if (super.method_25402(mouseX, mouseY, button)) {
			return true;
		}
		if (tab != 4 || button != 0) {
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
	public boolean method_25401(double mouseX, double mouseY, double amount) {
		if (tab == 4 && mouseY >= eraseListTop() && mouseY < contentY + contentH - 16) {
			int next = clamp(erasePage + (amount < 0 ? 1 : -1), 0, maxErasePage());
			if (next != erasePage) {
				erasePage = next;
				return true;
			}
		}
		return super.method_25401(mouseX, mouseY, amount);
	}

	private void initLegend() {
		declarationField = new class_342(field_22793, contentX, contentY + 40,
				contentW - 60, 18, class_2561.method_43470("回归宣言"));
		declarationField.method_1880(30);
		declarationField.method_1852(GodClientState.declaration);
		method_37063(declarationField);
		method_37063(new GodUi.GodButton(contentX + contentW - 54, contentY + 40, 54, 18,
				class_2561.method_43470("改写"), false, b -> {
					GodClientState.declaration = declarationField.method_1882();
					GodClientState.send("declare", 0, declarationField.method_1882());
				}));
	}

	private void initFooter() {
		int footerY = y0 + ph - 20;
		method_37063(new GodUi.GodButton(x0 + pw - 56, footerY, 48, 16,
				class_2561.method_43470("应用"), true, b -> {
					GodClientState.send("beacons", 0, "");
					method_25419();
				}));
		method_37063(new GodUi.GodButton(x0 + pw - 138, footerY, 78, 16,
				class_2561.method_43470("+ 满级信标"), false, b ->
				GodClientState.send("place_beacon", 0, "")));
		method_37063(new GodUi.GodButton(x0 + pw - 186, footerY, 44, 16,
				class_2561.method_43470("重置"), false, b -> resetDefaults()));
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
	public void method_25393() {
		super.method_25393();
		if (wantErasedList) {
			wantErasedList = false;
			GodClientState.send("erased_list", 0, "");
		}
		if (needsRebuild) {
			needsRebuild = false;
			method_37067();
			method_25426();
			return;
		}
		if (tab == 3) {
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
	public void method_25394(class_332 context, int mouseX, int mouseY, float delta) {
		method_25420(context);
		context.method_25294(x0 - 1, y0 - 1, x0 + pw + 1, y0 + ph + 1, 0x88000000);
		context.method_25294(x0, y0, x0 + pw, y0 + ph, GodUi.PANEL_BG);
		GodUi.border(context, x0, y0, x0 + pw, y0 + ph, GodUi.PANEL_EDGE);
		context.method_25294(x0 + 1, y0 + 1, x0 + 34, y0 + 2, GodUi.GOLD);

		renderHeader(context);
		context.method_25294(x0 + 7, bodyY, x0 + 8, bodyY + bodyH, GodUi.PANEL_EDGE);
		context.method_25294(x0 + 8, y0 + ph - 24, x0 + pw - 8, y0 + ph - 23, GodUi.PANEL_EDGE);

		switch (tab) {
			case 0 -> renderDomain(context);
			case 1 -> renderPassives(context, mouseX, mouseY);
			case 2 -> renderBeacons(context);
			case 3 -> renderLegend(context);
			default -> renderErased(context, mouseX, mouseY);
		}
		renderFooter(context);
		super.method_25394(context, mouseX, mouseY, delta);
	}

	private void renderHeader(class_332 context) {
		context.method_51448().method_22903();
		context.method_51448().method_46416(x0 + 14, y0 + 9, 0);
		context.method_51448().method_22905(1.5f, 1.5f, 1f);
		GodUi.text(context, "神 谕", 0, 0, GodUi.TEXT);
		context.method_51448().method_22909();
	}

	private void renderFooter(class_332 context) {
		GodUi.text(context, "K 开关神域 · R 轮盘 · 即时生效", x0 + 14, y0 + ph - 16, GodUi.MUTED);
	}

	private void renderDomain(class_332 context) {
		GodUi.text(context, "神 域", contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context, "我于何处，何处为我神域。", contentX + 46, contentY + 1, GodUi.MUTED);

		int row = contentY + 22;
		GodUi.text(context, "随身", contentX, row + 5, GodUi.MUTED);
		GodUi.text(context, "信标", contentX, row + 27, GodUi.MUTED);

		boolean on = GodClientState.domainOn;
		GodUi.textRight(context, "随身域开关", contentX + contentW - 30, row + 54, GodUi.MUTED);
		GodUi.dot(context, contentX + 4, contentY + 98, 4, on ? GodUi.GOLD_HI : GodUi.MUTED);
		GodUi.text(context, on ? "随身域：展开" : "随身域：已关闭（信标域仍在）", contentX + 12,
				contentY + 94, on ? GodUi.GOLD_HI : GodUi.MUTED);
		String strength = String.format(java.util.Locale.ROOT, "%.0f%%",
				he.client.domain.DomainClientState.strength() * 100.0f);
		GodUi.textRight(context, strength, contentX + contentW - 32, contentY + 94, GodUi.TEXT2);

		int infoY = contentY + 110;
		GodUi.text(context, "形态", contentX, infoY, GodUi.MUTED);
		GodUi.text(context, (GodClientState.fullDomain ? "失去边界 · 覆盖整个维度" : "球壳 · 半径 "
				+ GodClientState.radius + " 格") + " · 信标域默认 " + GodClientState.beaconRadius + " 格",
				contentX + 28, infoY, GodUi.TEXT2);

		int lineY = infoY + 14;
		GodUi.text(context, "· 域内厉鬼：棺材钉级压制，右键空容器直接关押。", contentX, lineY,
				GodUi.TEXT2);
		GodUi.text(context, "· 非白名单玩家：鬼域被碾碎，技能被封。", contentX, lineY + 12,
				GodUi.TEXT2);
		GodUi.text(context, "· 信标域常驻，每座可在「信标」页单独调半径。", contentX, lineY + 24,
				GodUi.GOLD_DIM);
	}

	private void renderPassives(class_332 context, int mouseX, int mouseY) {
		GodUi.text(context, "五 无", contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context, "五条规则同时生效，想开就开，想关就关。", contentX + 46,
				contentY + 1, GodUi.MUTED);

		boolean allOn = true;
		for (int i = 0; i < 5; i++) {
			if (!GodClientState.toggle(i)) {
				allOn = false;
				break;
			}
		}
		GodUi.textRight(context, "全部开启", contentX + contentW - 36, contentY + 1, GodUi.MUTED);
		GodUi.textRight(context, allOn ? "五条全开" : "部分关闭", contentX + contentW - 36,
				contentY + 11, allOn ? GodUi.GOLD : GodUi.TEXT2);

		int cardsTop = contentY + 26;
		int cardsH = contentH - 26;
		int cardH = Math.max(18, (cardsH - 4 * 4) / 5);
		for (int i = 0; i < 5; i++) {
			int cardY = cardsTop + i * (cardH + 4);
			boolean on = GodClientState.toggle(i);
			boolean red = i == 4;
			context.method_25294(contentX, cardY, contentX + contentW, cardY + cardH,
					on ? GodUi.CARD_ON : GodUi.CARD);
			GodUi.border(context, contentX, cardY, contentX + contentW, cardY + cardH,
					on ? GodUi.GOLD_DIM : GodUi.PANEL_EDGE);
			GodUi.ring(context, contentX + 11, cardY + cardH / 2, 5,
					on ? GodUi.GOLD : GodUi.MUTED);
			GodUi.dot(context, contentX + 11, cardY + cardH / 2, 2,
					on ? GodUi.GOLD_HI : GodUi.MUTED);
			int nameColor = red ? GodUi.RED : GodUi.TEXT;
			GodUi.text(context, PASSIVE_NAMES[i], contentX + 22, cardY + 4, nameColor);
			int nameW = field_22793.method_1727(PASSIVE_NAMES[i]);
			GodUi.text(context, PASSIVE_TAGS[i], contentX + 22 + nameW + 5, cardY + 5,
					GodUi.MUTED);
			if (cardH >= 24) {
				GodUi.text(context, PASSIVE_DESCS[i], contentX + 22, cardY + 15, GodUi.TEXT2);
			}
		}
	}

	private void renderBeacons(class_332 context) {
		GodUi.text(context, "信 标", contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context, "共 " + GodClientState.BEACONS.size() + " 座 · 最多钉 12 处",
				contentX + 46, contentY + 1, GodUi.MUTED);

		int listTop = contentY + 30;
		if (GodClientState.BEACONS.isEmpty()) {
			GodUi.text(context, "还没有绑定的信标。", contentX, listTop + 4, GodUi.MUTED);
			GodUi.text(context, "点右下角「+ 满级信标」，或右键一座信标。", contentX,
					listTop + 18, GodUi.TEXT2);
			return;
		}
		int rows = beaconRows();
		for (int i = 0; i < rows; i++) {
			String key = GodClientState.BEACONS.get(i);
			boolean pinned = i < GodClientState.PINNED.size() && GodClientState.PINNED.get(i);
			int rowY = listTop + i * BEACON_ROW_H;
			context.method_25294(contentX, rowY, contentX + contentW, rowY + BEACON_ROW_H - 2,
					pinned ? GodUi.CARD_ON : GodUi.CARD);
			GodUi.border(context, contentX, rowY, contentX + contentW, rowY + BEACON_ROW_H - 2,
					pinned ? GodUi.GOLD_DIM : GodUi.PANEL_EDGE);
			GodUi.dot(context, contentX + 8, rowY + 8, 3, pinned ? GodUi.GOLD_HI : GodUi.MUTED);
			GodUi.text(context, shortKey(key), contentX + 16, rowY + 4, GodUi.TEXT2);
		}
		if (GodClientState.BEACONS.size() > rows) {
			GodUi.text(context, "还有 " + (GodClientState.BEACONS.size() - rows) + " 座没列出来",
					contentX + 116, contentY + contentH - 15, GodUi.MUTED);
		}
	}

	private void renderLegend(class_332 context) {
		GodUi.text(context, "传 说", contentX, contentY, GodUi.GOLD_HI);
		GodUi.text(context, "这段文字会在神死亡时被广播给所有人。", contentX + 46,
				contentY + 1, GodUi.MUTED);
		GodUi.text(context, "回归宣言", contentX, contentY + 28, GodUi.GOLD);
		GodUi.text(context, "已抹除 " + GodClientState.erasedCount + " 类存在", contentX,
				contentY + 68, GodUi.TEXT2);
		GodUi.text(context, GodClientState.ending ? "神位正在空置..." : "神位：你",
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

	/** 抹除名单里的显示名：去掉命名空间，太长就截断，别压到「解除」按钮上。 */
	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	@Override
	public boolean method_25421() {
		return false;
	}
}
