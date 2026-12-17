package he.client;

import he.ExistenceOrNothingness;
import he.mixin.GameRendererAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.Perspective;
import net.minecraft.util.Identifier;

/**
 * 感受的「黑白世界」—— 用原版后处理管线做真正的去色。
 *
 * <h2>链路</h2>
 * <pre>
 *   assets/existence_or_nothingness/shaders/post/eon_desaturate.json   后处理链
 *     └─ assets/minecraft/shaders/program/eon_desaturate.json          着色器程序
 *          ├─ eon_desaturate.vsh
 *          └─ eon_desaturate.fsh   灰度 = dot(rgb, vec3(0.299,0.587,0.114))
 * </pre>
 * 原版 {@code GameRenderer} 在世界渲染完、HUD 之前套这个后处理，
 * 所以只有「看到的世界」变成黑白，HUD 不受影响。
 *
 * <h2>Iris 兼容</h2>
 * <p>Iris 的最终合成（{@code finalizeGameRendering}）挂在 {@code GameRenderer#renderWorld}
 * 的末尾，而原版后处理是在那之后、HUD 之前才执行 —— 两者顺序正好是
 * 「世界 → Iris 最终合成 → 原版后处理 → HUD」。
 *
 * <h2>为什么每 tick 都要对账</h2>
 * <p>切第三人称、Iris 切换渲染路径、资源重载都可能把 {@code GameRenderer} 上挂的
 * 后处理直接清掉（{@code getPostProcessor()} 变 null），但我们这边的
 * {@code loaded} 标记不会跟着变。修之前只要清一次，黑白就永久没了
 * （只有等 want=false 过一次才会重新挂）。
 *
 * <p>现在每 tick 用「当前有没有后处理」对账：want 且没有 → 立刻补挂，
 * 不再相信自己的缓存标记。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiGrayscale {

	private static final Identifier POST =
			new Identifier(ExistenceOrNothingness.MOD_ID, "shaders/post/eon_desaturate.json");

	/** 上一 tick 我们以为的状态（只用于打日志 / 判断要不要 disable）。 */
	private static boolean loaded;
	/** 我们自己挂上去的后处理对象；用来区分别的模组/原版的后处理链。 */
	private static Object ownPostProcessor;
	/** 加载失败过：不再每 tick 重试，等 want=false 清标记。 */
	private static boolean failed;
	/** 上次打「重挂」日志的时间，避免刷屏。 */
	private static long lastReloadLog;
	/** 上一 tick 的视角（第一 / 第三），切视角后强制重建后处理。 */
	private static Perspective lastPerspective;

	private WushiGrayscale() {
	}

	/** 客户端每 tick 调用一次。 */
	public static void tick(MinecraftClient client) {
		if (client.player == null) {
			return;
		}
		boolean want = WushiClientState.isPerceptionActive()
				|| AnomalyClientState.isAnomaly();
		Object current = client.gameRenderer.getPostProcessor();
		boolean has = current != null;
		boolean ours = loaded && ownPostProcessor != null && current == ownPostProcessor;

		if (want) {
			Perspective now = client.options.getPerspective();
			boolean perspectiveChanged = now != lastPerspective;
			lastPerspective = now;
			// 切第一 / 第三人称会把画好的后处理弄失效：强制重建一次
			if (perspectiveChanged) {
				if (ours) {
					disable(client);
					current = null;
					has = false;
					ours = false;
				}
				failed = false;
			}
			if (has && !ours) {
				// 当前管线是别的模组/原版挂的：不要覆盖，也不要误认为 ours
				loaded = false;
				ownPostProcessor = null;
				return;
			}
			// 外部清掉了（切第三人称 / Iris / 资源重载）：直接补挂，不等状态变化
			if (!has) {
				if (failed && !perspectiveChanged) {
					return;
				}
				load(client);
			}
			return;
		}
		if (ours) {
			disable(client);
		} else {
			loaded = false;
			ownPostProcessor = null;
			// 没有在感受时清掉失败标记：下一次感受重新尝试挂载
			failed = false;
		}
	}

	private static void load(MinecraftClient client) {
		try {
			Object before = client.gameRenderer.getPostProcessor();
			if (before != null) {
				// 已有别的后处理链：放弃本次挂载，避免覆盖其他模组的效果
				loaded = false;
				ownPostProcessor = null;
				return;
			}
			((GameRendererAccessor) client.gameRenderer).eon$loadPostProcessor(POST);
			Object after = client.gameRenderer.getPostProcessor();
			boolean ok = after != null;
			loaded = ok;
			ownPostProcessor = ok ? after : null;
			if (!ok) {
				failed = true;
				ExistenceOrNothingness.LOGGER.error(
						"[{}] 去色后处理没有挂载成功，检查 shader 资源",
						ExistenceOrNothingness.MOD_ID);
				return;
			}
			long now = System.currentTimeMillis();
			if (now - lastReloadLog > 5000L) {
				lastReloadLog = now;
				ExistenceOrNothingness.LOGGER.info("[{}] 黑白后处理已挂载",
						ExistenceOrNothingness.MOD_ID);
			}
		} catch (Throwable t) {
			failed = true;
			loaded = false;
			ownPostProcessor = null;
			ExistenceOrNothingness.LOGGER.error("[{}] 去色后处理加载异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 退出世界 / 断线时清理。 */
	public static void reset() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client != null) {
			disable(client);
		}
		loaded = false;
		ownPostProcessor = null;
		failed = false;
		lastPerspective = null;
	}

	private static void disable(MinecraftClient client) {
		try {
			Object current = client.gameRenderer.getPostProcessor();
			// 只关自己挂的那一条；别的模组后处理不能被我们顺手关掉
			if (loaded && ownPostProcessor != null && current == ownPostProcessor) {
				client.gameRenderer.disablePostProcessor();
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 关闭去色后处理失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		loaded = false;
		ownPostProcessor = null;
	}
}
