package he.client;

import he.network.ModNetworking;
import he.skill.memory.MemoryUi;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.text.Text;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 鬼母记忆面板：左边选「谁的记忆」，右边选「哪一段」。
 *
 * <p>面板只发两个意图：打开索引、进入某人的某一段；
 * 目标是否在线、这一段有没有这个玩家、现实里能不能结算，全部由服务端判定。
 *
 * @author 长河
 * @license MIT
 */
public class MemoryPanelScreen extends Screen {

	private static final int ROW_H = 18;
	private static final int MAX_ROWS = 8;
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

	private final List<MemoryUi.TargetView> targets;
	private int targetIndex;
	private int targetPage;
	private int segmentPage;
	private int selectedSegment = -1;
	private int x0;
	private int y0;
	private int pw;
	private int ph;
	private int leftX;
	private int leftW;
	private int rightX;
	private int rightW;
	private int listY;
	private int listH;

	public MemoryPanelScreen(List<MemoryUi.TargetView> targets) {
		super(Text.literal("鬼母记忆"));
		this.targets = targets == null ? new ArrayList<>() : targets;
		if (!this.targets.isEmpty()) {
			selectTarget(0);
		}
	}

	@Override
	protected void init() {
		pw = clamp((int) (width * 0.78f), 360, 520);
		ph = clamp((int) (height * 0.72f), 240, 320);
		pw = Math.min(pw, width - 12);
		ph = Math.min(ph, height - 12);
		x0 = (width - pw) / 2;
		y0 = (height - ph) / 2;
		leftX = x0 + 12;
		leftW = 132;
		rightX = leftX + leftW + 10;
		rightW = x0 + pw - 12 - rightX;
		listY = y0 + 42;
		listH = ph - 42 - 34;

		addDrawableChild(new MemoryMistTheme.MemoryButton(x0 + pw - 24, y0 + 8, 16, 16,
				Text.literal("×"), false, b -> close()));

		buildTargetButtons();
		buildSegmentButtons();
		buildFooter();
	}

	private void buildTargetButtons() {
		if (targets.isEmpty()) {
			return;
		}
		int max = Math.min(MAX_ROWS, targets.size() - targetPage * MAX_ROWS);
		for (int row = 0; row < max; row++) {
			int index = targetPage * MAX_ROWS + row;
			MemoryUi.TargetView target = targets.get(index);
			String name = target.name == null || target.name.isEmpty() ? "未知玩家" : target.name;
			if (!target.online) {
				name += " §7[离线]";
			}
			addDrawableChild(new MemoryMistTheme.MemoryButton(leftX, listY + row * ROW_H, leftW, ROW_H - 2,
					Text.literal(name), index == targetIndex, b -> {
						selectTarget(index);
						rebuild();
					}));
		}
		int pages = (targets.size() + MAX_ROWS - 1) / MAX_ROWS;
		if (pages > 1) {
			addDrawableChild(new MemoryMistTheme.MemoryButton(leftX, listY + listH - 16, 28, 14,
					Text.literal("‹"), false, b -> {
						targetPage = Math.max(0, targetPage - 1);
						rebuild();
					}));
			addDrawableChild(new MemoryMistTheme.MemoryButton(leftX + leftW - 28, listY + listH - 16, 28, 14,
					Text.literal("›"), false, b -> {
						targetPage = Math.min(pages - 1, targetPage + 1);
						rebuild();
					}));
		}
	}

	private void buildSegmentButtons() {
		MemoryUi.TargetView target = selected();
		if (target == null || target.segments.isEmpty()) {
			return;
		}
		if (selectedSegment < 0 || findSegment(target, selectedSegment) == null) {
			selectedSegment = target.segments.get(0).index;
		}
		int max = Math.min(MAX_ROWS, target.segments.size() - segmentPage * MAX_ROWS);
		for (int row = 0; row < max; row++) {
			MemoryUi.SegmentView segment = target.segments.get(segmentPage * MAX_ROWS + row);
			String time = TIME.format(Instant.ofEpochMilli(segment.epoch)
					.atZone(ZoneId.systemDefault()));
			String label = "第 " + segment.index + " 段  " + time
					+ "  §7可拿 " + segment.objects
					+ (segment.tracks > 0 ? " §8轨迹 " + segment.tracks : "");
			addDrawableChild(new MemoryMistTheme.MemoryButton(rightX, listY + row * ROW_H, rightW, ROW_H - 2,
					Text.literal(label), segment.index == selectedSegment, b -> {
						selectedSegment = segment.index;
						rebuild();
					}));
		}
		int pages = (target.segments.size() + MAX_ROWS - 1) / MAX_ROWS;
		if (pages > 1) {
			addDrawableChild(new MemoryMistTheme.MemoryButton(rightX, listY + listH - 16, 28, 14,
					Text.literal("‹"), false, b -> {
						segmentPage = Math.max(0, segmentPage - 1);
						rebuild();
					}));
			addDrawableChild(new MemoryMistTheme.MemoryButton(rightX + rightW - 28, listY + listH - 16, 28, 14,
					Text.literal("›"), false, b -> {
						segmentPage = Math.min(pages - 1, segmentPage + 1);
						rebuild();
					}));
		}
	}

	private void buildFooter() {
		MemoryUi.TargetView target = selected();
		ButtonWidget enter = addDrawableChild(new MemoryMistTheme.MemoryButton(
				x0 + pw - 116, y0 + ph - 24, 100, 18,
				Text.literal("进入记忆"), true, b -> enter()));
		enter.active = target != null && target.online && selectedSegment >= 0;
	}

	private void enter() {
		MemoryUi.TargetView target = selected();
		if (target == null || selectedSegment < 0) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeUuid(target.uuid);
		buf.writeVarInt(selectedSegment);
		ClientPlayNetworking.send(ModNetworking.C2S_MEMORY_ENTER, buf);
		close();
	}

	private void selectTarget(int index) {
		if (index < 0 || index >= targets.size()) {
			return;
		}
		targetIndex = index;
		segmentPage = 0;
		MemoryUi.TargetView target = targets.get(index);
		selectedSegment = target.segments.isEmpty() ? -1 : target.segments.get(0).index;
	}

	private MemoryUi.TargetView selected() {
		return targetIndex < 0 || targetIndex >= targets.size() ? null : targets.get(targetIndex);
	}

	private static MemoryUi.SegmentView findSegment(MemoryUi.TargetView target, int index) {
		for (MemoryUi.SegmentView segment : target.segments) {
			if (segment.index == index) {
				return segment;
			}
		}
		return null;
	}

	private void rebuild() {
		clearChildren();
		init();
	}

	@Override
	public void render(DrawContext context, int mouseX, int mouseY, float delta) {
		renderBackground(context);
		// 鬼母记忆主题底纹：幽紫黑雾 + 胶片齿孔 + 紫青微光边
		MemoryMistTheme.drawBackdrop(context, x0, y0, pw, ph);
		MemoryMistTheme.text(context, "鬼母记忆", x0 + 14, y0 + 12, MemoryMistTheme.GOLD_HI);
		// 胶片盘徽记（在标题右侧，避开文字与右上关闭按钮）
		int emblemX = x0 + 14 + textRenderer.getWidth("鬼母记忆") + 12;
		if (emblemX < x0 + pw - 40) {
			MemoryMistTheme.drawFilmEmblem(context, emblemX, y0 + 17);
		}
		MemoryMistTheme.textRight(context, "选玩家 → 选时间段", x0 + pw - 34, y0 + 12, MemoryMistTheme.TEXT2);

		if (targets.isEmpty()) {
			MemoryMistTheme.textCentered(context, "还没有任何记忆段。先让鬼母记一会儿。",
					x0 + pw / 2, y0 + ph / 2, MemoryMistTheme.MUTED);
		} else {
			MemoryMistTheme.text(context, "记忆的主人", leftX, y0 + 30, MemoryMistTheme.TEXT2);
			MemoryMistTheme.text(context, "时间段", rightX, y0 + 30, MemoryMistTheme.TEXT2);
			MemoryUi.TargetView target = selected();
			if (target != null) {
				MemoryMistTheme.text(context, target.online ? "§a在线" : "§7离线 · 不能结算",
						rightX + rightW - 78, y0 + 30, target.online ? MemoryMistTheme.TEXT2 : MemoryMistTheme.RED);
			}
		}
		super.render(context, mouseX, mouseY, delta);
	}

	@Override
	public boolean shouldPause() {
		// 面板只是选目标，不要让单人游戏停下来；否则后台记录也跟着停。
		return false;
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}
}
