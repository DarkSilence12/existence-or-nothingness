package he.compat;

import com.bai.guiyu.api.GuiyuDomainClientAPI;
import com.bai.guiyu.patch.network.GhostDomainSync;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * guiyu 客户端快照查询的直接 API 桥。
 *
 * <p>服务端不应该触碰本类：它引用客户端域查询 API。{@link GuiyuDomainCompat}
 * 只在客户端的 {@code hasPlayerDomainSnapshot} 里调用它。
 *
 * @author 长河
 * @license MIT
 */
final class GuiyuDomainClientBridge {

	private GuiyuDomainClientBridge() {
	}

	static boolean hasPlayerDomainSnapshot(UUID owner) {
		return playerSnapshot(owner) != null;
	}

	/**
	 * 这座玩家域的快照颜色档位（guiyu 按颜色档选不同的域渲染器，开域计时也按它取）。
	 *
	 * @return 没有快照时返回 -1
	 */
	static int playerDomainColor(UUID owner) {
		GhostDomainSync.Snapshot snapshot = playerSnapshot(owner);
		return snapshot == null ? -1 : snapshot.color();
	}

	/**
	 * 这座玩家域在 guiyu 客户端有没有可解析的形状（{@code shape(owner) == null} 就是圆形，
	 * guiyu 的网格渲染器对圆形一帧都不画）。
	 *
	 * <p>走 guiyu 公开 API {@code GuiyuDomainClientAPI.shape}，不再反射内部实现。
	 */
	static boolean playerDomainHasShape(UUID owner) {
		if (owner == null) {
			return false;
		}
		try {
			return GuiyuDomainClientAPI.shape(owner) != null;
		} catch (Throwable t) {
			return false;
		}
	}

	private static GhostDomainSync.Snapshot playerSnapshot(UUID owner) {
		if (owner == null) {
			return null;
		}
		for (GhostDomainSync.Snapshot snapshot : GuiyuDomainClientAPI.domains()) {
			if (snapshot != null && owner.equals(snapshot.owner()) && snapshot.player()) {
				return snapshot;
			}
		}
		return null;
	}

	// ------------------------------------------------------------------
	// 防双画：把神域（shenyu 色号）的 guiyu 客户端快照从渲染缓存里摘掉
	// ------------------------------------------------------------------

	private static Field fCache;
	private static Field fLastSeen;
	private static Field fGoneAt;
	private static boolean fieldsResolved;
	private static boolean fieldsOk;

	/**
	 * 把 shenyu 色号的 guiyu 客户端快照从渲染缓存里摘掉，只留 guiyu 的服务端逻辑。
	 *
	 * <p>神域在 guiyu 那边注册成真鬼域（黑域第 8 层 + shenyu 调色板）之后，guiyu 服务端会把
	 * 神 / 锚定域的快照广播下来；客户端 {@code RedGhostDomainRenderHandler} 看到
	 * {@code color == shenyu} 的快照就会用它的渲染器把同一座域再画一遍（全屏膜 + 雾 + 轮廓框），
	 * 和本模组自绘的神域画面叠成双画。
	 *
	 * <p>快照只服务于客户端绘制（冲突 / 压制 / 层数这些逻辑全在服务端），所以每 tick 把
	 * {@code GhostDomainSyncClient} 的 {@code cache} 里 shenyu 色的快照摘掉：颜色号 16 超过
	 * 渲染器槽数（10），guiyu 那边 {@code COLOR_RENDERERS[i]} 取到 {@code null}，
	 * {@code isRendererActive(null)} 为 false、{@code hasSnapshotColor(16)} 也为 false →
	 * 该颜色号整块跳过、一帧不画；其它玩家的鬼域（其它颜色号）完全不受影响。
	 *
	 * <p>{@code lastSeen} 里同色快照也一起摘（guiyu 的关域动画用的是 {@code closing = goneAt + lastSeen}，
	 * 不摘的话关域瞬间它会再画 1.2 秒关闭膜）。只反射 guiyu 自己的类
	 * （{@code com.bai.guiyu.*} 不经过 Minecraft 混淆映射，字段名稳定）；失败就当没这回事（最多回到双画，不崩）。
	 *
	 * @param colorIndex shenyu 调色板色号（&lt;0 表示没拿到）
	 * @return 本次摘掉的条数（0 = 没有需要摘的）
	 */
	static int suppressRenderedSnapshots(int colorIndex) {
		if (colorIndex < 0 || !resolveSyncFields()) {
			return 0;
		}
		int removed = 0;
		try {
			Object cache = fCache.get(null);
			if (cache instanceof List<?> list && !list.isEmpty()) {
				boolean hit = false;
				for (Object o : list) {
					if (o instanceof GhostDomainSync.Snapshot s && s.color() == colorIndex) {
						hit = true;
						break;
					}
				}
				if (hit) {
					List<GhostDomainSync.Snapshot> keep = new ArrayList<>(list.size());
					for (Object o : list) {
						if (o instanceof GhostDomainSync.Snapshot s && s.color() != colorIndex) {
							keep.add(s);
						}
					}
					fCache.set(null, List.copyOf(keep));
					removed += list.size() - keep.size();
				}
			}
			Object seen = fLastSeen.get(null);
			if (seen instanceof Map<?, ?> map && !map.isEmpty()) {
				List<Object> keys = null;
				for (Map.Entry<?, ?> e : map.entrySet()) {
					if (e.getValue() instanceof GhostDomainSync.Snapshot s && s.color() == colorIndex) {
						if (keys == null) {
							keys = new ArrayList<>();
						}
						keys.add(e.getKey());
					}
				}
				if (keys != null) {
					for (Object k : keys) {
						map.remove(k);
					}
					removed += keys.size();
					try {
						Object gone = fGoneAt.get(null);
						if (gone instanceof Map<?, ?> gm) {
							for (Object k : keys) {
								gm.remove(k);
							}
						}
					} catch (Throwable ignored) {
						// goneAt 残留不影响（lastSeen 已摘，getClosing 拿不到快照就不画）
					}
				}
			}
		} catch (Throwable ignored) {
			// 反射失败：本 tick 放弃，下 tick 再试
		}
		return removed;
	}

	private static boolean resolveSyncFields() {
		if (fieldsResolved) {
			return fieldsOk;
		}
		fieldsResolved = true;
		try {
			Class<?> sc = Class.forName("com.bai.guiyu.patch.network.GhostDomainSyncClient");
			Field c = sc.getDeclaredField("cache");
			c.setAccessible(true);
			Field l = sc.getDeclaredField("lastSeen");
			l.setAccessible(true);
			Field g = sc.getDeclaredField("goneAt");
			g.setAccessible(true);
			fCache = c;
			fLastSeen = l;
			fGoneAt = g;
			fieldsOk = true;
		} catch (Throwable t) {
			fieldsOk = false;
		}
		return fieldsOk;
	}

	// ------------------------------------------------------------------
	// 防双画（第二处）：神域挂在黑域第 8 层 → 神身上有 BLACK_GHOST_DOMAIN 效果
	// → guiyu 的客户端每帧 BlackGhostDomainRenderer.INSTANCE.start(player)，
	// 并在「没有黑域快照」时走 legacy 分支（player.hasStatusEffect(mainEffect)）给神自己
	// 画一张黑域遗产膜（整屏压灰/压暗）。
	// 神域画面已由本模组自绘，所以每帧 AFTER_SETUP（严序晚于 guiyu 的 START 监听）把
	// 这个渲染器的 active 清掉：同帧 renderBlockDomain 对黑槽既无活动渲染器、也没有黑域快照
	// （shenyu 快照已被摘掉，其它颜色号不是黑槽），整块跳过、一帧不画。
	// 其它玩家里真有黑域的人不受影响：他们有黑域快照（color == 6），走快照分支照常绘制。
	// ------------------------------------------------------------------

	private static Object blackRendererInstance;
	private static java.lang.reflect.Method blackRendererReset;
	private static boolean blackRendererResolved;
	private static boolean blackRendererOk;

	/**
	 * 把 guiyu 黑域渲染器（{@code BlackGhostDomainRenderer.INSTANCE}）的 active 清空，
	 * 阻止它对神自己走 legacy 黑域膜。
	 *
	 * @return true = 已清（或本来就未激活）
	 */
	static boolean suppressBlackDomainRenderer() {
		if (!blackRendererResolved) {
			blackRendererResolved = true;
			try {
				Class<?> c = Class.forName("com.bai.guiyu.patch.client.render.BlackGhostDomainRenderer");
				Field inst = c.getField("INSTANCE");
				blackRendererInstance = inst.get(null);
				blackRendererReset = c.getMethod("reset");
				blackRendererOk = blackRendererInstance != null && blackRendererReset != null;
			} catch (Throwable t) {
				blackRendererOk = false;
			}
		}
		if (!blackRendererOk) {
			return false;
		}
		try {
			blackRendererReset.invoke(blackRendererInstance);
			return true;
		} catch (Throwable t) {
			return false;
		}
	}
}
