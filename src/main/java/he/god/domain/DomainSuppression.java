package he.god.domain;

import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.entity.GhostMasterEntity;
import com.xie.smfs.manager.GhostDomainManager;
import he.ExistenceOrNothingness;
import he.god.GodStore;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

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
	public static void suppress(ServerPlayerEntity god, Entity entity) {
		if (entity == null || entity == god) {
			return;
		}
		if (entity instanceof GhostEntity ghost) {
			suppressGhost(god, ghost);
		} else if (entity instanceof GhostMasterEntity master) {
			suppressMaster(god, master);
		}
	}

	private static void suppressGhost(ServerPlayerEntity god, GhostEntity ghost) {
		if (!ghost.isAlive() || isGodsGhost(god, ghost)) {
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

	private static void suppressMaster(ServerPlayerEntity god, GhostMasterEntity master) {
		if (!master.isAlive() || isGodsGhost(god, master)) {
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

	/**
	 * 这只鬼是不是神自己驾驭的类型（按类型跳过）。
	 *
	 * <p>包级可见：{@link DomainServer#applyOne} 挂五无三效果前复用同一判定，
	 * 与棺材钉压制的豁免口径保持一致（同包，不改动任何 public/protected 签名）。
	 */
	static boolean isGodsGhost(ServerPlayerEntity god, Entity entity) {
		try {
			net.minecraft.util.Identifier entityId = Registries.ENTITY_TYPE.getId(entity.getType());
			String type = entityId.getPath();
			// 白名单鬼类型（面板存完整实体 ID，命令 / 旧存档可能存裸 path，两种都认）。
			// 注释 / 面板文案一直承诺“白名单内鬼类型跳过压制与五无”，此前这里漏查，导致鬼白名单从未生效。
			if (GodStore.ghostWhitelist().contains(type)
					|| GodStore.ghostWhitelist().contains(entityId.toString())) {
				return true;
			}
			TameableItemAPI api = ExistenceOrNothingness.tameable();
			if (api == null) {
				return false;
			}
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
	public static void enforce(MinecraftServer server, ServerPlayerEntity god) {
		if (server == null) {
			return;
		}

		// 域内非白名单玩家的鬼域：碾碎
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			if (player == god || GodStore.playerAllowed(player.getUuid())) {
				continue;
			}
			if (!DomainServer.inDomain(player.getWorld(), player.getPos())) {
				continue;
			}
			if (isDomainActive(player)) {
				close(player, "msg.existence_or_nothingness.god.domain_crushed");
			}
		}
	}

	private static boolean isDomainActive(PlayerEntity player) {
		try {
			return GhostDomainManager.isGhostDomainActive(player);
		} catch (Throwable t) {
			return false;
		}
	}

	private static void close(ServerPlayerEntity player, String noticeKey) {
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
			player.removeStatusEffect(com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET);
		} catch (Throwable ignored) {
			// 旧版本体没有这个效果
		}
		if (noticeKey != null) {
			long now = System.currentTimeMillis();
			Long last = LAST_NOTICE.get(player.getUuid());
			if (last == null || now - last > NOTICE_COOLDOWN_MS) {
				LAST_NOTICE.put(player.getUuid(), now);
				player.sendMessage(Text.translatable(noticeKey), true);
			}
		}
	}

}
