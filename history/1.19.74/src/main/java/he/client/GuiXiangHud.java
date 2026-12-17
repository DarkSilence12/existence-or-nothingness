package he.client;

import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.List;

/**
 * 鬼相 HUD：左上角一条，显示相名、解除倒计时、复苏、红域和流程 / 战斗进度。
 *
 * <p>只在「化了相 / 主鬼是鬼相 / 有流程进度」时出现，白板不挂机时不占屏幕。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangHud {

	private GuiXiangHud() {
	}

	public static void register() {
		HudRenderCallback.EVENT.register((context, tickDelta) -> render(context));
	}

	private static void render(DrawContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.options.hudHidden) {
			return;
		}
		// 静态状态类，直接用
		if (!GuiXiangClientState.active && !GuiXiangClientState.main
				&& GuiXiangClientState.hint.isEmpty()) {
			return;
		}
		List<Text> lines = new ArrayList<>();
		if (GuiXiangClientState.active) {
			lines.add(Text.literal("鬼相 · 当前化相：").formatted(Formatting.DARK_RED)
					.append(GuiXiangClientState.displayText())
					.append(Text.literal("（Lv." + GuiXiangClientState.level + "）")
							.formatted(Formatting.GRAY)));
			if (GuiXiangClientState.unmasked) {
				lines.add(Text.literal("无面 · 复苏冻结 · 60% 保留")
						.formatted(Formatting.RED));
			} else {
				int seconds = (GuiXiangClientState.remaining + 19) / 20;
				lines.add(Text.literal(seconds <= 0
								? "潜行+J 可解除 · 复苏 +2/s（" + GuiXiangClientState.revival + "）"
								: "潜行+J 解除 " + seconds + "s · 复苏 +2/s（"
								+ GuiXiangClientState.revival + "）")
						.formatted(Formatting.GRAY));
			}
			if (GuiXiangClientState.redLevel > 0) {
				lines.add(Text.literal("红域 " + GuiXiangClientState.redLevel + " 层")
						.formatted(Formatting.DARK_RED));
			}
			if (GuiXiangClientState.level < 10) {
				boolean wuwen = "wuwen_ghost".equals(GuiXiangClientState.type);
				int needV = wuwen ? 7 : 4;
				int needG = wuwen ? 8 : 7;
				StringBuilder need = new StringBuilder();
				if (GuiXiangClientState.level < needV) {
					need.append("V 需 Lv").append(needV);
				}
				if (GuiXiangClientState.level < needG) {
					if (!need.isEmpty()) {
						need.append(" · ");
					}
					need.append("G 需 Lv").append(needG);
				}
				if (!need.isEmpty()) {
					lines.add(Text.literal("相等级 Lv." + GuiXiangClientState.level + " · "
									+ need + "（/changhe xiang setlevel 10）")
							.formatted(Formatting.YELLOW));
				}
			}
			if (!GuiXiangClientState.main) {
				lines.add(Text.literal("主鬼已切走 · 切回鬼相，潜行+J 解除")
						.formatted(Formatting.GOLD));
			}
		} else if (GuiXiangClientState.main) {
			lines.add(Text.literal("鬼相 · 白板").formatted(Formatting.DARK_RED));
			lines.add(Text.literal("J 化相 · K 红域").formatted(Formatting.GRAY));
		}
		if (!GuiXiangClientState.hint.isEmpty()) {
			lines.add(Text.literal(GuiXiangClientState.hint).formatted(Formatting.GOLD));
		}
		if (lines.isEmpty()) {
			return;
		}

		TextRenderer font = client.textRenderer;
		int width = 0;
		for (Text line : lines) {
			width = Math.max(width, font.getWidth(line));
		}
		int x = 6;
		int y = 6;
		int height = lines.size() * 10;
		context.fill(x - 4, y - 4, x + width + 4, y + height + 2, 0x88000000);
		for (int i = 0; i < lines.size(); i++) {
			context.drawTextWithShadow(font, lines.get(i), x, y + i * 10, 0xFFFFFF);
		}
	}
}
