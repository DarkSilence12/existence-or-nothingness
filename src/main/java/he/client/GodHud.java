package he.client;

import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;

/**
 * 神谕 HUD：不显示倒计时，只用画面告诉你有东西在脱落。
 *
 * <p>重做后只留三种画面语言：
 * <ul>
 *   <li>金色提示（一句话，会淡出）；</li>
 *   <li>全维度 / 终局时，画面边缘一层层往里吃掉；</li>
 *   <li>神域开关切换时，左下角亮一下「神域 · 展开 / 收敛」。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class GodHud {

	private static Boolean lastDomainOn;
	private static long domainToastUntil;

	private GodHud() {
	}

	public static void register() {
		HudRenderCallback.EVENT.register(GodHud::render);
	}

	private static void render(DrawContext context, float tickDelta) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.options.hudHidden) {
			return;
		}
		int width = context.getScaledWindowWidth();
		int height = context.getScaledWindowHeight();

		// 金色提示是「全服公告」（虚无之中多了一个传说 / 寿命警告 / 终局宣言）：
		// 所有人都该看到，所以放在 isGod 判断之前。
		renderToast(context, client, width, height);

		// 下面这些是神自己的状态灯：神域开关、全维度压黑、最后一天、终局。
		// 别的玩家不该看到，否则存档里有个神，所有人都被挂上一层黑边。
		if (!GodClientState.isGod()) {
			return;
		}

		watchDomainSwitch();

		// 神域开关：左下角亮一下，随后淡出（不常驻，不挡视线）
		long now = System.currentTimeMillis();
		if (now < domainToastUntil) {
			int alpha = (int) (255 * Math.min(1.0, (domainToastUntil - now) / 900.0));
			// 神谕主题短提示：暗金铭牌 + 菱形神纹 + 渐隐微光
			String text = GodClientState.domainOn
					? Text.translatable("gui.existence_or_nothingness.god.hud.domain_on").getString()
					: Text.translatable("gui.existence_or_nothingness.god.hud.domain_off").getString();
			int textW = client.textRenderer.getWidth(text);
			int px = 10;
			int py = height - 32;
			int pw = textW + 30;
			int pAlpha = alpha;
			int bg = (Math.min(220, (int) (0xC8 * alpha / 255f)) << 24) | 0x14100A;
			context.fill(px, py, px + pw, py + 15, bg);
			int border = (pAlpha << 24) | (GodUi.GOLD_DIM & 0xFFFFFF);
			GodUi.border(context, px, py, px + pw, py + 15, border);
			GodUi.diamond(context, px + 7, py + 7, 2, ((int) (pAlpha * 0.9f) << 24) | (GodUi.GOLD & 0xFFFFFF));
			GodUi.diamond(context, px + pw - 8, py + 7, 2, ((int) (pAlpha * 0.7f) << 24) | (GodUi.GOLD & 0xFFFFFF));
			int color = (alpha << 24) | 0xEECD8D;
			context.drawText(client.textRenderer, text, px + 14, py + 4, color, false);
			// 底部鎏金刻线
			context.fill(px + 4, py + 14, px + pw - 4, py + 15, color);
		}

		// 全维度：边缘一圈圈压黑
		if (GodClientState.fullDomain) {
			edgeVignette(context, width, height, 8, 4, 0.22f);
		}

		// 失控预兆：最后一天开始，画面边缘一点点吃掉
		if (GodClientState.remaining < 24_000L) {
			double progress = 1.0 - GodClientState.remaining / 24_000.0;
			edgeVignette(context, width, height, 16, 4, (float) (0.20 + 0.45 * progress));
		}

		if (GodClientState.ending) {
			edgeVignette(context, width, height, 20, 6, 0.65f);
			context.fill(0, 0, width, height, 0x33000000);
		}
	}

	private static void watchDomainSwitch() {
		if (lastDomainOn != null && GodClientState.domainOn != lastDomainOn) {
			domainToastUntil = System.currentTimeMillis() + 1600L;
		}
		lastDomainOn = GodClientState.domainOn;
	}

	/**
	 * 金色提示：全服公告，所有人可见。
	 *
	 * <p>{@code GodNet.toastAll} 是发给全服的，但以前 HUD 整块被 {@code isGod()}
	 * 卡住，等于只有神自己能看到 —— 现在和神的状态灯拆开。
	 */
	private static void renderToast(DrawContext context, MinecraftClient client,
									int width, int height) {
		if (GodClientState.toast.isEmpty()) {
			return;
		}
		long age = System.currentTimeMillis() - GodClientState.toastAt;
		if (age >= 6000) {
			return;
		}
		int alpha = age > 4500 ? (int) (255 * (6000 - age) / 1500) : 255;
		int color = (alpha << 24) | 0xEECD8D;
		int textW = client.textRenderer.getWidth(GodClientState.toast);
		int cx = width / 2;
		int ty = height - 88;
		int pw = Math.min(width - 12, textW + 34);
		int px = cx - pw / 2;
		// 神谕公告铭牌：暗底 + 古金双线框 + 左右菱形，随提示一起淡出
		int bgA = Math.min(200, alpha * 2 / 3);
		context.fill(px, ty - 4, px + pw, ty + 12, (bgA << 24) | 0x15100A);
		context.fill(px + 2, ty - 3, px + pw - 2, ty - 2, (Math.min(255, alpha * 2 / 3) << 24) | 0x3A2A18);
		int lineColor = (Math.min(255, alpha * 3 / 4) << 24) | (GodUi.GOLD & 0xFFFFFF);
		context.fill(px, ty - 4, px + pw, ty - 3, lineColor);
		context.fill(px, ty + 11, px + pw, ty + 12, lineColor);
		GodUi.diamond(context, px + 8, ty + 4, 2, (alpha << 24) | (GodUi.GOLD & 0xFFFFFF));
		GodUi.diamond(context, px + pw - 9, ty + 4, 2, (alpha << 24) | (GodUi.GOLD & 0xFFFFFF));
		context.drawCenteredTextWithShadow(client.textRenderer, GodClientState.toast,
				cx, ty, color);
	}

	/** 从四边往里叠的一圈圈半透明黑，越靠外越浓。 */
	private static void edgeVignette(DrawContext context, int width, int height,
									 int layers, int thickness, float maxAlpha) {
		for (int i = 0; i < layers; i++) {
			float t = 1.0f - (float) i / layers;
			int alpha = (int) (maxAlpha * t * t * 255.0f);
			if (alpha <= 0) {
				continue;
			}
			int color = alpha << 24;
			int offset = i * thickness;
			context.fill(0, offset, width, offset + thickness, color);
			context.fill(0, height - offset - thickness, width, height - offset, color);
			context.fill(offset, 0, offset + thickness, height, color);
			context.fill(width - offset - thickness, 0, width - offset, height, color);
		}
	}
}
