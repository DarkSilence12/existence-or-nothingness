package he.client;

import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Formatting;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * 鬼相 HUD：左上角一条，显示相名、解除倒计时、复苏、红域和流程 / 战斗进度。
 *
 * <p>1.20.56 起套用 {@link GhostMaskTheme} 鬼相专属主题：暗酒红切角小面板、
 * 呼吸脉搏血线、迷你空脸眼缝徽记；文字内容与触发条件保持不变，白板不挂机时不占屏幕。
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
		List<Integer> lineColors = new ArrayList<>();
		if (GuiXiangClientState.active) {
			lines.add(Text.literal("鬼相 · 当前化相：")
					.append(GuiXiangClientState.displayText())
					.append(Text.literal("（Lv." + GuiXiangClientState.level + "）")));
			lineColors.add(GhostMaskTheme.BONE);
			if (GuiXiangClientState.unmasked) {
				lines.add(Text.literal("无面 · 复苏冻结 · 60% 保留"));
				lineColors.add(GhostMaskTheme.RED);
			} else {
				int seconds = (GuiXiangClientState.remaining + 19) / 20;
				lines.add(Text.literal(seconds <= 0
						? "潜行+J 可解除 · 复苏 +2/s（" + GuiXiangClientState.revival + "）"
						: "潜行+J 解除 " + seconds + "s · 复苏 +2/s（"
						+ GuiXiangClientState.revival + "）"));
				lineColors.add(GhostMaskTheme.TEXT2);
			}
			if (GuiXiangClientState.redLevel > 0) {
				lines.add(Text.literal("红域 " + GuiXiangClientState.redLevel + " 层"));
				lineColors.add(GhostMaskTheme.GOLD_HI);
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
							+ need + "（/changhe xiang setlevel 10）"));
					lineColors.add(GhostMaskTheme.TEXT2);
				}
			}
			if (!GuiXiangClientState.main) {
				lines.add(Text.literal("主鬼已切走 · 切回鬼相，潜行+J 解除"));
				lineColors.add(GhostMaskTheme.GOLD_HI);
			}
		} else if (GuiXiangClientState.main) {
			lines.add(Text.literal("鬼相 · 白板"));
			lineColors.add(GhostMaskTheme.BONE);
			lines.add(GuiXiangClientState.existenceAnomaly
					? Text.translatable("msg.existence_or_nothingness.guixiang.hud_anomaly_idle")
					: Text.literal("J 化相 · K 红域"));
			lineColors.add(GhostMaskTheme.TEXT2);
		}
		if (!GuiXiangClientState.hint.isEmpty()) {
			lines.add(Text.literal(GuiXiangClientState.hint));
			lineColors.add(GhostMaskTheme.GOLD);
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
		int bx1 = x - 4;
		int by1 = y - 4;
		int bx2 = x + width + 8;
		int by2 = y + height + 3;
		// 鬼相 HUD：暗酒红切角底板 + 呼吸血线
		context.fill(bx1 + 2, by1, bx2 - 2, by2, 0xC80C0809);
		context.fill(bx1, by1 + 2, bx2, by2 - 2, 0xC80C0809);
		context.fill(bx1 + 1, by1 + 1, bx1 + 2, by2 - 1, 0xC80C0809);
		context.fill(bx2 - 2, by1 + 1, bx2 - 1, by2 - 1, 0xC80C0809);
		float breath = (float) (0.5 + 0.5 * Math.sin(System.nanoTime() / 1_000_000_000.0 * Math.PI * 2.0 / 3.8));
		int pulseAlpha = (int) (0x50 + 0x70 * breath);
		int pulseColor = (pulseAlpha << 24) | (GhostMaskTheme.PULSE & 0xFFFFFF);
		context.fill(bx1 + 2, by1, bx2 - 2, by1 + 1, pulseColor);
		context.fill(bx1, by1 + 2, bx1 + 1, by2 - 2, pulseColor);
		context.fill(bx1 + 2, by2 - 1, bx2 - 2, by2, GhostMaskTheme.PANEL_EDGE);
		// 迷你空脸眼缝徽记
		int ey = y + 4;
		context.fill(bx1 + 4, ey - 1, bx1 + 7, ey, GhostMaskTheme.GOLD_HI);
		context.fill(bx1 + 4, ey, bx1 + 8, ey + 1, GhostMaskTheme.GOLD_HI);
		context.fill(bx1 + 10, ey - 1, bx1 + 13, ey, GhostMaskTheme.GOLD_HI);
		context.fill(bx1 + 9, ey, bx1 + 13, ey + 1, GhostMaskTheme.GOLD_HI);
		context.fill(bx1 + 8, ey + 2, bx1 + 9, ey + 5, GhostMaskTheme.GOLD_DIM);
		int tx = x + 12;
		for (int i = 0; i < lines.size(); i++) {
			context.drawText(font, lines.get(i), tx, y + i * 10, lineColors.get(i), false);
		}
	}
}