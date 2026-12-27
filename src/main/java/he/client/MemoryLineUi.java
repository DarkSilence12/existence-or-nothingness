package he.client;

import he.ExistenceOrNothingness;
import he.skill.memory.MemoryLineActionC2SPacket;
import he.skill.memory.MemoryLineState;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 鬼母记忆线选线界面：死亡被取消后由 S2C 列表包打开。
 *
 * <p>交互：
 * <ul>
 *   <li>每条记忆线一个可点行，点击后弹出二次确认，确认才发 {@code sendSelect(index)}；</li>
 *   <li>确认弹窗里可选「查看当时物品」：请求并展示该线记录时刻的背包（41 格，只读预览）；</li>
 *   <li>底部「放弃复活」仅在 {@code pending=true} 时出现，二次确认后发 {@code sendAbandon()}；</li>
 *   <li>条目过多时按窗口高度自适应分页，也支持鼠标滚轮翻页；</li>
 *   <li>列表在界面打开期间发生变化（宿主死亡 / 消失断线）时，服务端会再推一份最新列表，
 *       本界面由 {@link #updateEntries(List, boolean)} <b>原位刷新</b>；线全断光则自动关屏；</li>
 *   <li>不设倒计时、不自动关闭；Esc 走原版默认行为只关界面，不发任何包，
 *       服务端 pending 仍在，由 {@code MemoryLineEvents} 负责重开入口。</li>
 * </ul>
 *
 * <p>每条线的记录时刻 {@code day/timeOfDay} 随 S2C 包下发（契约 1.2 每条第 11、12 字段），
 * 行内「第 N 天 HH:MM」由 {@link #formatMinecraftClock(long, long)} 按 Minecraft 时钟换算，
 * 显示的是该线被记录时的世界时刻，而不是打开界面时的当前时刻。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineUi extends Screen {

	/**
	 * 一条记忆线的客户端只读视图。
	 *
	 * <p>组件顺序严格照契约 1.2 表，主控的客户端接收器按此顺序反序列化，<b>不要调整顺序</b>。
	 *
	 * @param host      被记住的宿主 UUID（仅用于服务端校验，界面不展示）
	 * @param hostType  宿主类型：{@link MemoryLineState#HOST_PLAYER} / {@link MemoryLineState#HOST_GHOST_MASTER} / {@link MemoryLineState#HOST_VILLAGER}
	 * @param hostName  记录当天的宿主名
	 * @param dim       维度 id 原始字符串（如 {@code minecraft:overworld}），展示时取冒号后短名
	 * @param x         记录坐标 X
	 * @param y         记录坐标 Y
	 * @param z         记录坐标 Z
	 * @param health    记录时生命
	 * @param food      记录时饥饿值
	 * @param xpLevel   记录时经验等级
	 * @param day       记录时世界天数（0 基，显示时 +1）
	 * @param timeOfDay 记录时当天时刻（0–23999）
	 * @param itemCount 记录时背包非空物品堆数（概览用）
	 * @param mainHand  记录时主手物品 id（空手为空串；界面按 id 用本地语言显示物品名）
	 */
	public record Entry(UUID host, String hostType, String hostName, String dim,
						double x, double y, double z, float health, int food, int xpLevel,
						long day, long timeOfDay, int itemCount, String mainHand) {
	}

	// ---------------- 布局常量（面板按 this.width/this.height 自适应，不写死分辨率） ----------------
	private static final float PANEL_WIDTH_RATIO = 0.88F;
	private static final float PANEL_HEIGHT_RATIO = 0.86F;
	private static final int PANEL_MIN_W = 380;
	private static final int PANEL_MAX_W = 720;
	private static final int PANEL_MIN_H = 240;
	private static final int PANEL_MAX_H = 560;
	private static final int PANEL_SCREEN_MARGIN = 12;
	private static final int PANEL_PADDING = 12;
	private static final int HEADER_HEIGHT = 38;
	private static final int FOOTER_BOTTOM = 26;
	private static final int PAGER_HEIGHT = 16;
	private static final int PAGER_GAP = 4;
	private static final int PAGER_BUTTON_W = 28;
	private static final int ROW_HEIGHT = 30;
	private static final int ROW_GAP = 2;
	private static final int ROW_TEXT_PADDING = 8;
	private static final int ROW_LINE1_Y = 5;
	private static final int ROW_LINE2_Y = 17;
	private static final int FOOTER_BUTTON_H = 20;
	private static final int ABANDON_BUTTON_W = 110;
	private static final int CLOSE_BUTTON_W = 80;

	// ---------------- 二次确认弹窗 ----------------
	private static final int MODAL_WIDTH = 360;
	private static final int MODAL_HEIGHT = 132;
	private static final int MODAL_PADDING = 16;
	private static final int MODAL_BUTTON_GAP = 10;
	private static final int MODAL_BUTTON_W = 100;
	private static final int MODAL_BUTTON_BOTTOM = 28;

	// ---------------- 背包快照（当时拥有什么）弹窗 ----------------
	private static final int INV_SLOT_SIZE = 18;
	private static final int INV_GRID_COLS = 9;
	private static final int INV_GRID_ROWS = 3;
	private static final int INV_ARMOR_GAP = 8;
	private static final int INV_MODAL_W = 232;
	private static final int INV_MODAL_H = 172;
	private static final int INV_MODAL_PADDING = 16;
	/** 弹窗顶边到主背包第一行的距离（标题 + 概览行 + 间距）。 */
	private static final int INV_GRID_TOP = 44;
	private static final int INV_TOTAL_SLOTS = 41;

	// ---------------- 背包槽位布局（与 PlayerInventory 索引一致） ----------------
	/** 护甲槽：头盔 / 胸甲 / 护腿 / 靴子。 */
	private static final int SLOT_HELMET = 39;
	private static final int SLOT_CHEST = 38;
	private static final int SLOT_LEGS = 37;
	private static final int SLOT_BOOTS = 36;
	/** 副手槽。 */
	private static final int SLOT_OFFHAND = 40;

	// ---------------- Minecraft 时钟换算常量 ----------------
	/** 一个 Minecraft 昼夜的 tick 数。 */
	private static final long TICKS_PER_DAY = 24000L;
	/** 1000 tick = 1 游戏小时。 */
	private static final long TICKS_PER_HOUR = 1000L;
	/** timeOfDay=6000 对应现实 06:00（清晨），加 6000 后取模即把零点对齐到午夜。 */
	private static final long DAY_START_OFFSET = 6000L;

	// ---------------- 配色（1.20.56 起改用 MemoryMistTheme 幽紫黑雾·记忆胶片主题） ----------------
	private static final int COLOR_PANEL_BG = MemoryMistTheme.PANEL_BG;
	private static final int COLOR_PANEL_EDGE = MemoryMistTheme.PANEL_EDGE;
	private static final int COLOR_LIST_BG = 0xFF0D0C17;
	private static final int COLOR_ROW_BG = MemoryMistTheme.CARD;
	private static final int COLOR_ROW_HOVER = MemoryMistTheme.CARD_HI;
	private static final int COLOR_GOLD = MemoryMistTheme.GOLD_HI;
	private static final int COLOR_TEXT = MemoryMistTheme.TEXT;
	private static final int COLOR_TEXT2 = MemoryMistTheme.TEXT2;
	private static final int COLOR_MUTED = MemoryMistTheme.MUTED;
	private static final int COLOR_RED = MemoryMistTheme.RED;
	private static final int COLOR_DIM = 0x99000000;

	private final List<Entry> entries;
	private boolean pending;

	private int panelX;
	private int panelY;
	private int panelW;
	private int panelH;
	private int listX;
	private int listW;
	private int listY;
	private int listH;
	private int footerY;
	private int pagerY;
	private int page;
	private int rowsPerPage;

	/** 正在确认选第几条（全局下标，跨页连续）；-1 表示没有选线确认。 */
	private int confirmIndex = -1;
	/** 是否正在确认放弃复活。 */
	private boolean confirmAbandon;

	/** 正在查看第几条线的「当时拥有什么」；-1 表示不在背包预览。 */
	private int viewIndex = -1;
	/** 背包预览数据（41 格，索引同 PlayerInventory）；null 表示还在等服务端回包。 */
	private List<ItemStack> viewStacks;
	/** 背包预览弹窗布局（init 时算好，render 复用）。 */
	private int invModalX;
	private int invModalY;
	private int invModalW;
	private int invModalH;
	private int invGridX;
	private int invGridY;

	public MemoryLineUi(List<Entry> entries, boolean pending) {
		super(Text.literal("记忆线"));
		this.entries = entries == null ? new ArrayList<>() : new ArrayList<>(entries);
		this.pending = pending;
		ExistenceOrNothingness.LOGGER.debug("[{}] 打开记忆线界面：{} 条，pending={}",
				ExistenceOrNothingness.MOD_ID, this.entries.size(), pending);
	}

	// ------------------------------------------------------------------
	// 布局与控件
	// ------------------------------------------------------------------

	@Override
	protected void init() {
		panelW = clamp((int) (this.width * PANEL_WIDTH_RATIO), PANEL_MIN_W, PANEL_MAX_W);
		panelW = Math.min(panelW, this.width - PANEL_SCREEN_MARGIN * 2);
		panelH = clamp((int) (this.height * PANEL_HEIGHT_RATIO), PANEL_MIN_H, PANEL_MAX_H);
		panelH = Math.min(panelH, this.height - PANEL_SCREEN_MARGIN * 2);
		panelX = (this.width - panelW) / 2;
		panelY = (this.height - panelH) / 2;

		listX = panelX + PANEL_PADDING;
		listW = panelW - PANEL_PADDING * 2;
		listY = panelY + HEADER_HEIGHT;
		footerY = panelY + panelH - FOOTER_BOTTOM;
		pagerY = footerY - PAGER_HEIGHT - PAGER_GAP;
		listH = pagerY - listY - PAGER_GAP;
		rowsPerPage = Math.max(1, listH / (ROW_HEIGHT + ROW_GAP));

		int pages = pageCount();
		if (page >= pages) {
			page = Math.max(0, pages - 1);
		}

		// 弹窗打开时只保留弹窗按钮，避免底层行按钮被穿透点击
		if (viewIndex >= 0) {
			buildInventoryModal();
			return;
		}
		if (confirmIndex >= 0 || confirmAbandon) {
			buildConfirmModal();
			return;
		}
		buildList();
		buildPager();
		buildFooter();
	}

	private void buildList() {
		int from = page * rowsPerPage;
		int to = Math.min(entries.size(), from + rowsPerPage);
		for (int i = from; i < to; i++) {
			Entry entry = entries.get(i);
			int rowY = listY + (i - from) * (ROW_HEIGHT + ROW_GAP);
			final int globalIndex = i;
			addDrawableChild(new EntryButton(listX, rowY, listW, ROW_HEIGHT, entry,
					b -> {
						confirmIndex = globalIndex;
						confirmAbandon = false;
						rebuild();
					}));
		}
	}

	private void buildPager() {
		if (pageCount() <= 1) {
			return;
		}
		addDrawableChild(ButtonWidget.builder(Text.literal("‹"), b -> {
					page = Math.max(0, page - 1);
					rebuild();
				}).dimensions(listX, pagerY, PAGER_BUTTON_W, PAGER_HEIGHT).build());
		addDrawableChild(ButtonWidget.builder(Text.literal("›"), b -> {
					page = Math.min(pageCount() - 1, page + 1);
					rebuild();
				}).dimensions(listX + listW - PAGER_BUTTON_W, pagerY, PAGER_BUTTON_W, PAGER_HEIGHT).build());
	}

	private void buildFooter() {
		// 放弃复活只在 pending=true 时出现：非待复活状态（如缓存重开）不提供放弃入口
		if (pending) {
			addDrawableChild(ButtonWidget.builder(Text.literal("放弃复活"), b -> {
						confirmAbandon = true;
						confirmIndex = -1;
						rebuild();
					}).dimensions(listX, footerY, ABANDON_BUTTON_W, FOOTER_BUTTON_H).build());
		}
		addDrawableChild(ButtonWidget.builder(Text.literal("关闭"), b -> close())
				.dimensions(listX + listW - CLOSE_BUTTON_W, footerY, CLOSE_BUTTON_W, FOOTER_BUTTON_H).build());
	}

	private void buildConfirmModal() {
		int modalW = Math.min(MODAL_WIDTH, panelW - PANEL_PADDING * 2);
		int modalX = panelX + (panelW - modalW) / 2;
		int modalY = panelY + (panelH - MODAL_HEIGHT) / 2;
		int btnY = modalY + MODAL_HEIGHT - MODAL_BUTTON_BOTTOM;

		if (confirmAbandon) {
			int btnW = Math.min(MODAL_BUTTON_W, (modalW - MODAL_PADDING * 2 - MODAL_BUTTON_GAP) / 2);
			int totalW = btnW * 2 + MODAL_BUTTON_GAP;
			int btnX = modalX + (modalW - totalW) / 2;
			addDrawableChild(ButtonWidget.builder(Text.literal("确认放弃"), b -> {
						MemoryLineActionC2SPacket.sendAbandon();
						close();
					}).dimensions(btnX, btnY, btnW, FOOTER_BUTTON_H).build());
			addDrawableChild(ButtonWidget.builder(Text.literal("取消"), b -> {
						confirmAbandon = false;
						rebuild();
					}).dimensions(btnX + btnW + MODAL_BUTTON_GAP, btnY, btnW, FOOTER_BUTTON_H).build());
			return;
		}

		final int index = confirmIndex;
		// 三个按钮一行：查看当时物品 / 确认借用 / 取消
		int btnW = Math.min(MODAL_BUTTON_W,
				(modalW - MODAL_PADDING * 2 - MODAL_BUTTON_GAP * 2) / 3);
		int totalW = btnW * 3 + MODAL_BUTTON_GAP * 2;
		int btnX = modalX + (modalW - totalW) / 2;
		addDrawableChild(ButtonWidget.builder(Text.literal("查看当时物品"), b -> openInventoryView(index))
				.dimensions(btnX, btnY, btnW, FOOTER_BUTTON_H).build());
		addDrawableChild(ButtonWidget.builder(Text.literal("确认借用"), b -> {
					MemoryLineActionC2SPacket.sendSelect(index);
					close();
				}).dimensions(btnX + btnW + MODAL_BUTTON_GAP, btnY, btnW, FOOTER_BUTTON_H).build());
		addDrawableChild(ButtonWidget.builder(Text.literal("取消"), b -> {
					confirmIndex = -1;
					confirmAbandon = false;
					rebuild();
				}).dimensions(btnX + (btnW + MODAL_BUTTON_GAP) * 2, btnY, btnW, FOOTER_BUTTON_H).build());
	}

	private void buildInventoryModal() {
		invModalW = Math.min(INV_MODAL_W, panelW - PANEL_PADDING * 2);
		invModalH = INV_MODAL_H;
		invModalX = panelX + (panelW - invModalW) / 2;
		invModalY = panelY + (panelH - invModalH) / 2;
		int gridW = INV_GRID_COLS * INV_SLOT_SIZE + INV_ARMOR_GAP + INV_SLOT_SIZE;
		invGridX = invModalX + (invModalW - gridW) / 2;
		invGridY = invModalY + INV_GRID_TOP;

		addDrawableChild(ButtonWidget.builder(Text.literal("返回"), b -> backFromInventory())
				.dimensions(invModalX + (invModalW - 80) / 2, invModalY + invModalH - 26, 80, FOOTER_BUTTON_H).build());
	}

	// ------------------------------------------------------------------
	// 列表原位刷新 / 背包快照
	// ------------------------------------------------------------------

	/**
	 * 列表原位刷新（宿主死亡 / 消失断线后服务端重推一份最新列表时调用）。
	 *
	 * <p>不重建 Screen：已打开的确认弹窗 / 背包预览若指向的那条线还在，就跟着挪到新下标；
	 * 线没了则退回列表；一条线都不剩且不再待复活时直接关屏（不再让玩家点出「判定失败」）。
	 */
	public void updateEntries(List<Entry> newEntries, boolean newPending) {
		Entry confirmed = confirmIndex >= 0 && confirmIndex < entries.size() ? entries.get(confirmIndex) : null;
		Entry viewed = viewIndex >= 0 && viewIndex < entries.size() ? entries.get(viewIndex) : null;
		entries.clear();
		if (newEntries != null) {
			entries.addAll(newEntries);
		}
		pending = newPending;

		if (entries.isEmpty() && !pending) {
			// 线全断了：服务端已清 pending，界面没有可选项，直接关掉
			viewIndex = -1;
			viewStacks = null;
			close();
			return;
		}
		if (confirmAbandon) {
			// 放弃确认弹窗与具体条目无关：pending 还在就保留
			if (!pending) {
				confirmAbandon = false;
			}
			confirmIndex = -1;
		} else if (confirmed != null) {
			confirmIndex = entries.indexOf(confirmed); // 找不到返回 -1 → 自动退回列表
		} else {
			confirmIndex = -1;
		}
		if (viewed != null && confirmIndex >= 0) {
			viewIndex = entries.indexOf(viewed);
		} else {
			viewIndex = -1;
		}
		if (viewIndex < 0) {
			viewStacks = null;
		}
		rebuild();
	}

	/** 确认弹窗里点「查看当时物品」：记下正在看哪条，按需向服务端请求背包快照。 */
	private void openInventoryView(int index) {
		if (index < 0 || index >= entries.size()) {
			return;
		}
		viewIndex = index;
		viewStacks = null; // 等服务端回包
		MemoryLineActionC2SPacket.sendInventoryRequest(index);
		rebuild();
	}

	/** 背包预览里点「返回」/ Esc：回到该条的二次确认弹窗。 */
	private void backFromInventory() {
		viewIndex = -1;
		viewStacks = null;
		rebuild();
	}

	/**
	 * 服务端回包：下标与当前正在看的线一致才收，解析成 41 格物品并刷新。
	 * 过期回包（已退出预览 / 列表已刷新）直接丢弃。
	 */
	public void applyInventory(int index, String snbt) {
		if (viewIndex < 0 || viewIndex != index) {
			return;
		}
		viewStacks = parseInventorySnbt(snbt);
		rebuild();
	}

	private void rebuild() {
		clearChildren();
		init();
	}

	// ------------------------------------------------------------------
	// 渲染
	// ------------------------------------------------------------------

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		drawPanel(context);
		if (entries.isEmpty() && confirmIndex < 0 && !confirmAbandon && viewIndex < 0) {
			context.drawCenteredTextWithShadow(textRenderer, "没有可借用的记忆线。",
					panelX + panelW / 2, listY + listH / 2, COLOR_MUTED);
		}
		drawPagerIndicator(context);
		// 遮罩与弹窗底板在控件之前画，弹窗按钮由 super.render 画在最上层
		if (viewIndex >= 0) {
			drawInventoryOverlay(context, mouseX, mouseY);
		} else if (confirmIndex >= 0 || confirmAbandon) {
			drawConfirmOverlay(context);
		}
		super.render(context, mouseX, mouseY, delta);
		if (viewIndex >= 0) {
			// 物品悬浮提示必须画在按钮 / 图标之后，否则会被格子上层盖住
			drawInventoryTooltip(context, mouseX, mouseY);
		}
	}

	private void drawPanel(DrawContext context) {
		// 鬼母记忆主题：幽紫黑雾 + 胶片齿孔 + 紫青微光边
		MemoryMistTheme.drawBackdrop(context, panelX, panelY, panelW, panelH);
		context.drawTextWithShadow(textRenderer, "记忆线", panelX + PANEL_PADDING, panelY + 10, COLOR_GOLD);
		MemoryMistTheme.drawFilmEmblem(context,
				panelX + PANEL_PADDING + textRenderer.getWidth("记忆线") + 14, panelY + 14);
		String subtitle = pending ? "死亡已被取消：选择一条记忆线复活，或放弃复活" : "选择一条记忆线复活";
		context.drawTextWithShadow(textRenderer, subtitle, panelX + PANEL_PADDING, panelY + 25, COLOR_TEXT2);
		context.fill(listX, listY, listX + listW, listY + listH, COLOR_LIST_BG);
	}

	private void drawPagerIndicator(DrawContext context) {
		if (pageCount() <= 1) {
			return;
		}
		String text = "第 " + (page + 1) + " / " + pageCount() + " 页 · 共 " + entries.size() + " 条";
		context.drawCenteredTextWithShadow(textRenderer, text,
				listX + listW / 2, pagerY + 4, COLOR_TEXT2);
	}

	private void drawConfirmOverlay(DrawContext context) {
		context.fill(0, 0, this.width, this.height, COLOR_DIM);
		int modalW = Math.min(MODAL_WIDTH, panelW - PANEL_PADDING * 2);
		int modalX = panelX + (panelW - modalW) / 2;
		int modalY = panelY + (panelH - MODAL_HEIGHT) / 2;
		MemoryMistTheme.drawBackdrop(context, modalX, modalY, modalW, MODAL_HEIGHT);
		drawBorder(context, modalX, modalY, modalX + modalW, modalY + MODAL_HEIGHT,
				confirmAbandon ? COLOR_RED : COLOR_GOLD);

		if (confirmAbandon) {
			context.drawTextWithShadow(textRenderer, "确认放弃复活？",
					modalX + MODAL_PADDING, modalY + 14, COLOR_RED);
			context.drawTextWithShadow(textRenderer, "放弃后将立即正常死亡并掉落物品。",
					modalX + MODAL_PADDING, modalY + 38, COLOR_TEXT);
			context.drawTextWithShadow(textRenderer, "此操作不可撤销。",
					modalX + MODAL_PADDING, modalY + 52, COLOR_TEXT2);
			return;
		}

		if (confirmIndex < 0 || confirmIndex >= entries.size()) {
			return;
		}
		Entry entry = entries.get(confirmIndex);
		context.drawTextWithShadow(textRenderer, "确认借用这条记忆？",
				modalX + MODAL_PADDING, modalY + 14, COLOR_GOLD);
		String line1 = rowClock(entry) + " · " + hostName(entry) + " · " + shortDim(entry.dim());
		String line2 = "坐标 X:" + Math.round(entry.x()) + " Y:" + Math.round(entry.y())
				+ " Z:" + Math.round(entry.z());
		String line3 = "生命 " + formatHealth(entry.health()) + " · 饥饿 " + entry.food()
				+ " · 等级 " + entry.xpLevel();
		String mainHand = mainHandName(entry.mainHand());
		String line4 = entry.itemCount() <= 0 && mainHand.isEmpty()
				? "当时身上没有携带物品"
				: "当时携带 " + Math.max(0, entry.itemCount()) + " 堆物品"
				+ (mainHand.isEmpty() ? "" : " · 主手 " + mainHand);
		int textW = modalW - MODAL_PADDING * 2;
		context.drawTextWithShadow(textRenderer, fit(textRenderer, line1, textW),
				modalX + MODAL_PADDING, modalY + 36, COLOR_TEXT);
		context.drawTextWithShadow(textRenderer, fit(textRenderer, line2, textW),
				modalX + MODAL_PADDING, modalY + 49, COLOR_TEXT2);
		context.drawTextWithShadow(textRenderer, fit(textRenderer, line3, textW),
				modalX + MODAL_PADDING, modalY + 62, COLOR_TEXT2);
		context.drawTextWithShadow(textRenderer, fit(textRenderer, line4, textW),
				modalX + MODAL_PADDING, modalY + 75, COLOR_TEXT2);
	}

	// ------------------------------------------------------------------
	// 背包快照（当时拥有什么）弹窗渲染
	// ------------------------------------------------------------------

	private void drawInventoryOverlay(DrawContext context, int mouseX, int mouseY) {
		context.fill(0, 0, this.width, this.height, COLOR_DIM);
		MemoryMistTheme.drawBackdrop(context, invModalX, invModalY, invModalW, invModalH);
		drawBorder(context, invModalX, invModalY, invModalX + invModalW, invModalY + invModalH, COLOR_GOLD);

		Entry entry = viewIndex >= 0 && viewIndex < entries.size() ? entries.get(viewIndex) : null;
		String title = "当时拥有什么";
		if (entry != null) {
			title = title + " · " + rowClock(entry) + " · " + hostName(entry);
		}
		context.drawTextWithShadow(textRenderer,
				fit(textRenderer, title, invModalW - INV_MODAL_PADDING * 2),
				invModalX + INV_MODAL_PADDING, invModalY + 10, COLOR_GOLD);

		if (viewStacks == null) {
			context.drawCenteredTextWithShadow(textRenderer, "正在读取记忆…",
					invModalX + invModalW / 2, invGridY + 27, COLOR_TEXT2);
			return;
		}
		drawInventoryGrid(context, mouseX, mouseY);
		String summary = entry == null ? "" : "共 " + Math.max(0, entry.itemCount()) + " 堆物品 · 只读预览，不改变当前背包";
		if (!summary.isEmpty()) {
			context.drawCenteredTextWithShadow(textRenderer,
					fit(textRenderer, summary, invModalW - INV_MODAL_PADDING * 2),
					invModalX + invModalW / 2, invGridY + INV_GRID_ROWS * INV_SLOT_SIZE + 32, COLOR_MUTED);
		}
	}

	/**
	 * 画 41 格背包：主背包 3 行（槽位 9–35）+ 快捷栏（0–8）+ 右侧护甲列（头盔 / 胸甲 / 护腿 / 靴子）
	 * 与副手格（与快捷栏同行）。槽位索引与 {@code PlayerInventory} 完全一致。
	 */
	private void drawInventoryGrid(DrawContext context, int mouseX, int mouseY) {
		int mainX = invGridX;
		int mainY = invGridY;
		int hotbarY = mainY + INV_GRID_ROWS * INV_SLOT_SIZE + 6;
		int sideX = mainX + INV_GRID_COLS * INV_SLOT_SIZE + INV_ARMOR_GAP;

		for (int row = 0; row < INV_GRID_ROWS; row++) {
			for (int col = 0; col < INV_GRID_COLS; col++) {
				drawInvSlot(context, 9 + row * INV_GRID_COLS + col,
						mainX + col * INV_SLOT_SIZE, mainY + row * INV_SLOT_SIZE, mouseX, mouseY);
			}
		}
		for (int col = 0; col < INV_GRID_COLS; col++) {
			drawInvSlot(context, col, mainX + col * INV_SLOT_SIZE, hotbarY, mouseX, mouseY);
		}
		drawInvSlot(context, SLOT_HELMET, sideX, mainY, mouseX, mouseY);
		drawInvSlot(context, SLOT_CHEST, sideX, mainY + INV_SLOT_SIZE, mouseX, mouseY);
		drawInvSlot(context, SLOT_LEGS, sideX, mainY + INV_SLOT_SIZE * 2, mouseX, mouseY);
		drawInvSlot(context, SLOT_BOOTS, sideX, mainY + INV_SLOT_SIZE * 3, mouseX, mouseY);
		drawInvSlot(context, SLOT_OFFHAND, sideX, hotbarY, mouseX, mouseY);
	}

	private void drawInvSlot(DrawContext context, int slot, int x, int y, int mouseX, int mouseY) {
		ItemStack stack = stackAt(slot);
		boolean hovered = !stack.isEmpty() && hit(mouseX, mouseY, x, y);
		context.fill(x, y, x + INV_SLOT_SIZE, y + INV_SLOT_SIZE, hovered ? COLOR_ROW_HOVER : COLOR_ROW_BG);
		drawBorder(context, x, y, x + INV_SLOT_SIZE, y + INV_SLOT_SIZE,
				hovered ? MemoryMistTheme.CYAN : MemoryMistTheme.PANEL_EDGE);
		if (!stack.isEmpty()) {
			context.drawItem(stack, x + 1, y + 1);
			context.drawItemInSlot(textRenderer, stack, x + 1, y + 1);
		}
	}

	/** 鼠标悬停在有物品的格子上时，画原版物品提示（名称 / 附魔 / 耐久等）。 */
	private void drawInventoryTooltip(DrawContext context, int mouseX, int mouseY) {
		if (viewStacks == null) {
			return;
		}
		ItemStack hovered = slotAt(mouseX, mouseY);
		if (!hovered.isEmpty()) {
			context.drawItemTooltip(textRenderer, hovered, mouseX, mouseY);
		}
	}

	/** 鼠标坐标命中的格子里的物品；没命中或空格返回 {@link ItemStack#EMPTY}。 */
	private ItemStack slotAt(int mouseX, int mouseY) {
		if (viewStacks == null) {
			return ItemStack.EMPTY;
		}
		int mainX = invGridX;
		int mainY = invGridY;
		int hotbarY = mainY + INV_GRID_ROWS * INV_SLOT_SIZE + 6;
		int sideX = mainX + INV_GRID_COLS * INV_SLOT_SIZE + INV_ARMOR_GAP;

		for (int row = 0; row < INV_GRID_ROWS; row++) {
			for (int col = 0; col < INV_GRID_COLS; col++) {
				if (hit(mouseX, mouseY, mainX + col * INV_SLOT_SIZE, mainY + row * INV_SLOT_SIZE)) {
					return stackAt(9 + row * INV_GRID_COLS + col);
				}
			}
		}
		for (int col = 0; col < INV_GRID_COLS; col++) {
			if (hit(mouseX, mouseY, mainX + col * INV_SLOT_SIZE, hotbarY)) {
				return stackAt(col);
			}
		}
		if (hit(mouseX, mouseY, sideX, mainY)) {
			return stackAt(SLOT_HELMET);
		}
		if (hit(mouseX, mouseY, sideX, mainY + INV_SLOT_SIZE)) {
			return stackAt(SLOT_CHEST);
		}
		if (hit(mouseX, mouseY, sideX, mainY + INV_SLOT_SIZE * 2)) {
			return stackAt(SLOT_LEGS);
		}
		if (hit(mouseX, mouseY, sideX, mainY + INV_SLOT_SIZE * 3)) {
			return stackAt(SLOT_BOOTS);
		}
		if (hit(mouseX, mouseY, sideX, hotbarY)) {
			return stackAt(SLOT_OFFHAND);
		}
		return ItemStack.EMPTY;
	}

	private ItemStack stackAt(int slot) {
		if (viewStacks == null || slot < 0 || slot >= viewStacks.size()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = viewStacks.get(slot);
		return stack == null ? ItemStack.EMPTY : stack;
	}

	private static boolean hit(int mouseX, int mouseY, int x, int y) {
		return mouseX >= x && mouseX < x + INV_SLOT_SIZE && mouseY >= y && mouseY < y + INV_SLOT_SIZE;
	}

	/** 画一条记忆线行：第一行时间/宿主/维度，第二行坐标/生命/饥饿/等级。 */
	private void drawRow(DrawContext context, Entry entry, int x, int y, int w, boolean hover) {
		// 记忆胶片条目卡：左侧紫青胶片条 + 齿孔
		context.fill(x + 1, y + 1, x + w - 1, y + ROW_HEIGHT - 1, hover ? COLOR_ROW_HOVER : COLOR_ROW_BG);
		context.fill(x, y, x + 2, y + ROW_HEIGHT, hover ? MemoryMistTheme.CYAN : MemoryMistTheme.GOLD_DIM);
		for (int py = y + 3; py < y + ROW_HEIGHT - 3; py += 6) {
			context.fill(x + 3, py, x + 5, py + 2, 0xAA06060C);
		}
		int edge = hover ? MemoryMistTheme.CYAN : COLOR_PANEL_EDGE;
		context.fill(x, y, x + w, y + 1, edge);
		context.fill(x, y + ROW_HEIGHT - 1, x + w, y + ROW_HEIGHT, edge);
		context.fill(x + w - 1, y, x + w, y + ROW_HEIGHT, edge);

		String line1 = rowClock(entry) + " · " + hostName(entry) + " [" + typeTag(entry.hostType())
				+ "] · " + shortDim(entry.dim());
		String line2 = "坐标 X:" + Math.round(entry.x()) + " Y:" + Math.round(entry.y())
				+ " Z:" + Math.round(entry.z())
				+ " · 生命 " + formatHealth(entry.health())
				+ " · 饥饿 " + entry.food()
				+ " · 等级 " + entry.xpLevel();
		int textW = w - ROW_TEXT_PADDING * 2;
		context.drawTextWithShadow(textRenderer, fit(textRenderer, line1, textW),
				x + ROW_TEXT_PADDING, y + ROW_LINE1_Y, COLOR_TEXT);
		context.drawTextWithShadow(textRenderer, fit(textRenderer, line2, textW),
				x + ROW_TEXT_PADDING, y + ROW_LINE2_Y, COLOR_TEXT2);
	}

	// ------------------------------------------------------------------
	// 交互
	// ------------------------------------------------------------------

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		if (confirmIndex >= 0 || confirmAbandon || pageCount() <= 1) {
			return false;
		}
		if (amount > 0.0D) {
			page = Math.max(0, page - 1);
		} else if (amount < 0.0D) {
			page = Math.min(pageCount() - 1, page + 1);
		} else {
			return false;
		}
		rebuild();
		return true;
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		// 背包预览里 Esc 只退回二次确认弹窗，不直接关掉整个选线界面
		if (viewIndex >= 0 && keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
			backFromInventory();
			return true;
		}
		return super.keyPressed(keyCode, scanCode, modifiers);
	}

	@Override
	public boolean shouldPause() {
		// 与本模组其它自定义面板一致：不暂停单人世界；选线期间服务端仍可处理死亡取消与列表重发。
		return false;
	}

	// ------------------------------------------------------------------
	// 文本与时钟换算
	// ------------------------------------------------------------------

	/** 某条线显示的时间文本：直接用该线记录的 day/timeOfDay 换算。 */
	private String rowClock(Entry entry) {
		return formatMinecraftClock(entry.day(), entry.timeOfDay());
	}

	/**
	 * 把 Minecraft 时钟换算成「第 N 天 HH:MM」。
	 *
	 * <p>严格按契约：{@code hours = ((timeOfDay + 6000) % 24000) / 1000}，
	 * 分钟由取整后的余数换算（1000 tick = 60 分钟）。
	 *
	 * @param dayZeroBased 世界天数（{@code totalTime / 24000}，第 1 天为 0）；显示时 +1
	 * @param timeOfDay    当天时刻，范围 0–23999
	 */
	public static String formatMinecraftClock(long dayZeroBased, long timeOfDay) {
		long shifted = (timeOfDay + DAY_START_OFFSET) % TICKS_PER_DAY;
		int hour = (int) (shifted / TICKS_PER_HOUR);
		int minute = (int) ((shifted % TICKS_PER_HOUR) * 60L / TICKS_PER_HOUR);
		return "第 " + (dayZeroBased + 1L) + " 天 "
				+ String.format(Locale.ROOT, "%02d:%02d", hour, minute);
	}

	/** 维度 id 取冒号后的短名，与 {@code MemoryLineState.Line.shortDimension()} 保持一致。 */
	private static String shortDim(String dim) {
		if (dim == null || dim.isEmpty()) {
			return "?";
		}
		int colon = dim.indexOf(':');
		return colon >= 0 ? dim.substring(colon + 1) : dim;
	}

	/** 宿主类型常量转中文标签。 */
	private static String typeTag(String hostType) {
		if (hostType == null) {
			return "未知";
		}
		return switch (hostType) {
			case MemoryLineState.HOST_PLAYER -> "玩家";
			case MemoryLineState.HOST_GHOST_MASTER -> "鬼主";
			case MemoryLineState.HOST_VILLAGER -> "村民";
			case MemoryLineState.HOST_ANIMAL -> "动物";
			case MemoryLineState.HOST_MONSTER -> "怪物";
			case MemoryLineState.HOST_OTHER -> "生灵";
			default -> hostType;
		};
	}

	/**
	 * 主手物品 id（如 {@code minecraft:diamond_sword}）→ 当前客户端语言下的物品名；空手 / 解析失败返回空串。
	 * 服务端只发 id，名字在客户端按本地语言查，避免专用服务器语言固定为英文。
	 */
	private static String mainHandName(String itemId) {
		if (itemId == null || itemId.isEmpty()) {
			return "";
		}
		try {
			Identifier id = Identifier.tryParse(itemId);
			if (id == null) {
				return "";
			}
			Item item = Registries.ITEM.get(id);
			if (item == null || item == Items.AIR) {
				return "";
			}
			return new ItemStack(item).getName().getString();
		} catch (Throwable t) {
			return "";
		}
	}

	/**
	 * 把背包快照 SNBT（{@code PlayerInventory.writeNbt} 输出）解析成 41 格物品列表。
	 *
	 * <p>每个元素是带 {@code Slot} 字节的复合标签，槽位索引 0–35 主背包（0–8 快捷栏）、
	 * 36–39 护甲、40 副手；解析失败 / 空串返回 41 格空背包，不影响界面继续使用。
	 */
	public static List<ItemStack> parseInventorySnbt(String snbt) {
		List<ItemStack> stacks = new ArrayList<>(INV_TOTAL_SLOTS);
		for (int i = 0; i < INV_TOTAL_SLOTS; i++) {
			stacks.add(ItemStack.EMPTY);
		}
		if (snbt == null || snbt.isEmpty()) {
			return stacks;
		}
		try {
			NbtElement root = StringNbtReader.parse(snbt);
			if (!(root instanceof NbtList list)) {
				return stacks;
			}
			for (int i = 0; i < list.size(); i++) {
				if (!(list.get(i) instanceof NbtCompound compound)) {
					continue;
				}
				int slot = compound.getByte("Slot") & 0xFF;
				if (slot >= 0 && slot < INV_TOTAL_SLOTS) {
					stacks.set(slot, ItemStack.fromNbt(compound));
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线背包快照解析失败，按空背包显示",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return stacks;
	}

	private static String hostName(Entry entry) {
		String name = entry.hostName();
		return name == null || name.isEmpty() ? "未知宿主" : name;
	}

	/** 生命是浮点，整数时不显示多余的 .0。 */
	private static String formatHealth(float health) {
		if (health <= 0.0F) {
			return "0";
		}
		if (health == Math.floor(health) && !Float.isInfinite(health)) {
			return Integer.toString((int) health);
		}
		return String.format(Locale.ROOT, "%.1f", health);
	}

	/** 超宽文本按像素截断并补省略号，避免小窗口下溢出面板。 */
	private static String fit(TextRenderer renderer, String text, int maxWidth) {
		if (maxWidth <= 0 || renderer.getWidth(text) <= maxWidth) {
			return text;
		}
		String ellipsis = "…";
		int available = maxWidth - renderer.getWidth(ellipsis);
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < text.length(); i++) {
			String candidate = out.toString() + text.charAt(i);
			if (renderer.getWidth(candidate) > available) {
				break;
			}
			out.append(text.charAt(i));
		}
		return out.append(ellipsis).toString();
	}

	private int pageCount() {
		if (entries.isEmpty()) {
			return 1;
		}
		return (entries.size() + rowsPerPage - 1) / rowsPerPage;
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static void drawBorder(DrawContext context, int x1, int y1, int x2, int y2, int color) {
		context.fill(x1, y1, x2, y1 + 1, color);
		context.fill(x1, y2 - 1, x2, y2, color);
		context.fill(x1, y1, x1 + 1, y2, color);
		context.fill(x2 - 1, y1, x2, y2, color);
	}

	/** 可点行：只负责把整行画出来，点击与悬停仍走原版 ButtonWidget 分发。 */
	private final class EntryButton extends ButtonWidget {

		private final Entry entry;

		private EntryButton(int x, int y, int width, int height, Entry entry, PressAction action) {
			// 消息只用于无障碍旁白；可见的两行内容由 renderButton 自绘
			super(x, y, width, height, Text.literal(narration(entry)), action, DEFAULT_NARRATION_SUPPLIER);
			this.entry = entry;
		}

		@Override
		protected void renderButton(DrawContext context, int mouseX, int mouseY, float delta) {
			drawRow(context, entry, getX(), getY(), getWidth(), isHovered());
		}
	}

	/** 行的无障碍旁白文本（不参与画面绘制）。 */
	private static String narration(Entry entry) {
		return hostName(entry) + "，" + typeTag(entry.hostType()) + "，" + shortDim(entry.dim())
				+ "，坐标 " + Math.round(entry.x()) + " " + Math.round(entry.y()) + " " + Math.round(entry.z());
	}
}
