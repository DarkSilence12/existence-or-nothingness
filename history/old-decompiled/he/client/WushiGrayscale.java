package he.client;

import he.ExistenceOrNothingness;
import he.mixin.GameRendererAccessor;
import net.minecraft.class_2960;
import net.minecraft.class_310;
import net.minecraft.class_5498;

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

	private static final class_2960 POST =
			new class_2960(ExistenceOrNothingness.MOD_ID, "shaders/post/eon_desaturate.json");

	/** 上一 tick 我们以为的状态（只用于打日志 / 判断要不要 disable）。 */
	private static boolean loaded;
	/** 加载失败过：不再每 tick 重试，等 want=false 清标记。 */
	private static boolean failed;
	/** 上次打「重挂」日志的时间，避免刷屏。 */
	private static long lastReloadLog;
	/** 上一 tick 的视角（第一 / 第三），切视角后强制重建后处理。 */
	private static class_5498 lastPerspective;

	private WushiGrayscale() {
	}

	/** 客户端每 tick 调用一次。 */
	public static void tick(class_310 client) {
		if (client.field_1724 == null) {
			return;
		}
		boolean want = WushiClientState.isPerceptionActive()
				|| AnomalyClientState.isAnomaly();
		boolean has = client.field_1773.method_3183() != null;

		if (want) {
			class_5498 now = client.field_1690.method_31044();
			boolean perspectiveChanged = now != lastPerspective;
			lastPerspective = now;
			// 切第一 / 第三人称会把画好的后处理弄失效：强制重建一次
			if (perspectiveChanged && has) {
				disable(client);
				has = false;
			}
			// 外部清掉了（切第三人称 / Iris / 资源重载）：直接补挂，不等状态变化
			if (!has) {
				if (failed && !perspectiveChanged) {
					return;
				}
				if (perspectiveChanged) {
					failed = false;
				}
				load(client);
			} else if (!loaded) {
				// 外部已经帮我们挂了一个（比如别的模组），不重复加载
				loaded = true;
				failed = false;
			}
			return;
		}
		if (has) {
			disable(client);
		} else {
			loaded = false;
			// 没有在感受时清掉失败标记：下一次感受重新尝试挂载
			failed = false;
		}
	}

	private static void load(class_310 client) {
		try {
			((GameRendererAccessor) client.field_1773).eon$loadPostProcessor(POST);
			boolean ok = client.field_1773.method_3183() != null;
			loaded = ok;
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
			ExistenceOrNothingness.LOGGER.error("[{}] 去色后处理加载异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 退出世界 / 断线时清理。 */
	public static void reset() {
		class_310 client = class_310.method_1551();
		if (client != null) {
			disable(client);
		}
		loaded = false;
		failed = false;
	}

	private static void disable(class_310 client) {
		try {
			if (client.field_1773.method_3183() != null) {
				client.field_1773.method_3207();
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 关闭去色后处理失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		loaded = false;
	}
}
