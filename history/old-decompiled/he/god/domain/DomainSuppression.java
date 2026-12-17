package he.god.domain;

import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.entity.GhostMasterEntity;
import com.xie.smfs.manager.GhostDomainManager;
import he.ExistenceOrNothingness;
import he.god.GodStore;
import net.minecraft.class_1297;
import net.minecraft.class_1657;
import net.minecraft.class_2561;
import net.minecraft.class_3222;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 神域对「鬼」和「鬼域」的处置：压制成棺材钉级，碾碎别人的鬼域。
 *
 * <h2>压制</h2>
 * 进域的厉鬼（{@link GhostEntity} 与 {@link GhostMasterEntity}）直接推到
 * <b>棺材钉级</b>的状态：死机 + 压制 + 关掉它的鬼域 + 关掉杀戮规则 + 清目标。
 * 这不是「域内减速」那种软压制，而是和真棺材钉按下去之后完全一样的状态，
 * 只是不塞一根假钉子的物品 —— 免得杀鬼掉钉子刷物品。
 *
 * <p>神自己驾驭的鬼按类型跳过，不会被自己的域钉住。
 *
 * <h2>碾碎鬼域</h2>
 * 域内非白名单玩家如果正开着鬼域，直接调本体 {@code disableGhostDomain} 收掉，
 * 并把本体没清干净的 TARGET 标记一起抹掉。
 *
 * <p><b>神自己不动</b>：神身上那座黑域是 {@link DomainServer} 注册的<b>真正神域</b>
 * （guiyu 第 8 层），不是「残留的别人的鬼域」。旧版「神身上不许有鬼域」的清理
 * 已经删掉，否则每 20 tick 会把神域自己收掉。
 *
 * <p>这里<b>只做「收」和「压」</b>：不摆放域、不改鬼域等级、不 forceOpen、
 * 不碰 guiyu 的域列表。别人的域只有一种处理：关掉。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainSuppression {

	/** 同一玩家「域被碾碎」提示的最小间隔（毫秒）。 */
	private static final long NOTICE_COOLDOWN_MS = 5000L;

	private static final Map<UUID, Long> LAST_NOTICE = new HashMap<>();

	private DomainSuppression() {
	}

	public static void init() {
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 神域压制已挂载：棺材钉级压制 / 强制收域",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 压制
	// ------------------------------------------------------------------

	/** 域内任何一只鬼都要过这里；不是鬼就直接返回。 */
	public static void suppress(class_3222 god, class_1297 entity) {
		if (entity == null || entity == god) {
			return;
		}
		if (entity instanceof GhostEntity ghost) {
			suppressGhost(god, ghost);
		} else if (entity instanceof GhostMasterEntity master) {
			suppressMaster(god, master);
		}
	}

	private static void suppressGhost(class_3222 god, GhostEntity ghost) {
		if (!ghost.method_5805() || isGodsGhost(god, ghost)) {
			return;
		}
		if (ghost.isSuppressed() && ghost.isDeadlocked() && !ghost.isGhostDomainEnabled()) {
			return;
		}
		// 先走本体 API（版本不同也能对齐），再补上棺材钉真正做的另外几步
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api != null) {
			try {
				api.suppressGhost(ghost);
			} catch (Throwable ignored) {
				// 版本差异：直接走实体方法
			}
		}
		try {
			ghost.setDeadlocked(true);
			ghost.setSuppressed(true);
			ghost.disableGhostDomain();
			ghost.disableKillingRules();
			ghost.setAttackTarget(null);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域压制厉鬼失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void suppressMaster(class_3222 god, GhostMasterEntity master) {
		if (!master.method_5805() || isGodsGhost(god, master)) {
			return;
		}
		if (master.isSuppressed() && master.isDeadlocked()) {
			return;
		}
		try {
			master.setDeadlocked(true);
			master.setSuppressed(true);
			master.disableGhostDomain();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域压制鬼主失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 这只鬼是不是神自己驾驭的类型（按类型跳过）。 */
	private static boolean isGodsGhost(class_3222 god, class_1297 entity) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			String type = class_7923.field_41177.method_10221(entity.method_5864()).method_12832();
			return api.hasTamedGhost(god, type);
		} catch (Throwable t) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 碾碎鬼域
	// ------------------------------------------------------------------

	/**
	 * 每 20 tick 由 {@link DomainServer} 调一次。
	 *
	 * <p>神自己身上那座黑域是<b>真正的神域</b>（{@link DomainServer} 注册的），
	 * 不再在这里收掉 —— 以前「神身上不许有鬼域」的规则只适用于旧版自绘神域。
	 *
	 * @param god 神域的域主（可以为 null：神不在线时只处理「域内玩家」）
	 */
	public static void enforce(MinecraftServer server, class_3222 god) {
		if (server == null) {
			return;
		}

		// 域内非白名单玩家的鬼域：碾碎
		for (class_3222 player : server.method_3760().method_14571()) {
			if (player == god || GodStore.playerAllowed(player.method_5667())) {
				continue;
			}
			if (!DomainServer.inDomain(player.method_37908(), player.method_19538())) {
				continue;
			}
			if (isDomainActive(player)) {
				close(player, "msg.existence_or_nothingness.god.domain_crushed");
			}
		}
	}

	private static boolean isDomainActive(class_1657 player) {
		try {
			return GhostDomainManager.isGhostDomainActive(player);
		} catch (Throwable t) {
			return false;
		}
	}

	private static void close(class_3222 player, String noticeKey) {
		try {
			GhostDomainManager.disableGhostDomain(player);
		} catch (Throwable ignored) {
			// 老版本本体没有这个方法：下面清效果兜底
		}
		try {
			GhostDomainManager.removeTargetGhostDomainFromOtherPlayers(player);
		} catch (Throwable ignored) {
			// 同上
		}
		try {
			// 本体收域时不一定清自己身上的 TARGET 标记，这里补一刀
			player.method_6016(com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET);
		} catch (Throwable ignored) {
			// 旧版本体没有这个效果
		}
		if (noticeKey != null) {
			long now = System.currentTimeMillis();
			Long last = LAST_NOTICE.get(player.method_5667());
			if (last == null || now - last > NOTICE_COOLDOWN_MS) {
				LAST_NOTICE.put(player.method_5667(), now);
				player.method_7353(class_2561.method_43471(noticeKey), true);
			}
		}
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			LAST_NOTICE.remove(uuid);
		}
	}

	public static void clear() {
		LAST_NOTICE.clear();
	}
}
