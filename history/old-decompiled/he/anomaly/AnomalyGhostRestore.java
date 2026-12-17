package he.anomaly;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import he.player.SelfCarrier;
import he.ritual.AnomalyEffects;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1934;
import net.minecraft.class_2487;
import net.minecraft.class_3222;
import net.minecraft.server.MinecraftServer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 异类「死亡 / 转世」之后的鬼槽恢复。
 *
 * <h2>为什么不能只在 {@code AFTER_RESPAWN} 里补</h2>
 * <p>本体死亡界面有两条转世路径，只有一条会触发重生事件：
 * <ul>
 *   <li>点「立即转世」→ 原版 respawn → {@code AFTER_RESPAWN}；</li>
 *   <li>点「成为亡魂」→ 旁观，再按 K「立即转世」→ 本体
 *       {@code smfs:switch_to_survival} 包，<b>不触发</b> {@code AFTER_RESPAWN}，
 *       但会 {@code clearAllGhostSlotsAndAttributes} 把鬼槽全部清空。</li>
 * </ul>
 *
 * <h2>为什么要有「欠一次重嵌」标记</h2>
 * <p>不能只要「异类 + 缺鬼」就补：异类主动把鬼取出来（命令 / 仪式）时也会缺，
 * 那样上线一次就白送一只鬼。所以死亡时在玩家 NBT 里记
 * {@code eon_ghost_restore}，只有这个标记在的时候才补，补齐后清掉。
 * 标记随 NBT 存盘，重启服务器后上线仍然有效。
 *
 * <h2>顺带修的一个老问题</h2>
 * <p>原版重生不会复制 {@code eon_*} 自定义 NBT，导致每次重生
 * 「自我值初始化」标记都丢、异类标签也可能丢。这里在
 * {@link ServerPlayerEvents#COPY_FROM} 里把 {@code eon_} 前缀的键补过去。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyGhostRestore {

	/** 延迟多久补全：等主包把鬼槽清完、缓存稳定。 */
	private static final int DELAY_TICKS = 20;

	/**
	 * 主包存在玩家自定义 NBT 里的灵异数据键。
	 *
	 * <p>主包的 {@code writeCustomDataToNbt} 会写 {@code smfs_spirit_data}
	 * （鬼槽 + 灵异面板）和 {@code customProperty}；而重生/跨维度的
	 * {@code copyFrom} <b>不复制自定义 NBT</b>，于是新实体的 NBT 里没有这两个键，
	 * 主包的 {@code readCustomDataFromNbt} 就会走
	 * 「已为玩家初始化新的灵异数据」，把鬼槽洗成空的
	 * （日志里那条 INFO 就是它，末地 → 主世界必现）。
	 *
	 * <p>所以这里和 {@code eon_*} 一起搬过去，让主包读到原来的数据而不是新建。
	 */
	private static final java.util.Set<String> BASE_KEYS = java.util.Set.of(
			"smfs_spirit_data", "customProperty");

	/** 待补全：uuid -> 剩余 tick。 */
	private static final Map<UUID, Integer> PENDING = new HashMap<>();

	/** 上一 tick 看到的游戏模式，用来识别「旁观 → 生存」。 */
	private static final Map<UUID, class_1934> LAST_MODE = new HashMap<>();

	private AnomalyGhostRestore() {
	}

	public static void init() {
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			if (!alive && newPlayer != null && isPending(newPlayer)) {
				schedule(newPlayer);
			}
		});
		ServerPlayerEvents.COPY_FROM.register(AnomalyGhostRestore::copyCustomNbt);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			class_3222 player = handler.field_14140;
			if (player != null && isPending(player)) {
				schedule(player);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.field_14140 != null) {
				forget(handler.field_14140.method_5667());
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(AnomalyGhostRestore::tick);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 异类转世补全已挂载（重生 / 旁观转世 / 上线，均延迟 {} tick）",
				ExistenceOrNothingness.MOD_ID, DELAY_TICKS);
	}

	/**
	 * 死亡时调用：给异类记下「欠一次五鬼重嵌」。
	 *
	 * <p>挂在 {@code PlayerDeathHandler#handlePlayerDeath} 的 HEAD，
	 * 所以正常死亡和绕过 {@code ALLOW_DEATH} 的秒杀都会走到。
	 */
	public static void markDeath(class_3222 player) {
		if (player == null || !AnomalyEffects.isAnomaly(player)) {
			return;
		}
		// 神格免疫：破境时五鬼已经「自毁成环」，死了也不再往身上嵌
		if (he.god.GodStore.isGod(player.method_5667())) {
			return;
		}
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setGhostRestorePending(true);
			ExistenceOrNothingness.LOGGER.info(
					"[{}] {} 的异类死亡：已记下五鬼重嵌（转世后补回）",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
		}
	}

	/** 这个人是不是欠着一次五鬼重嵌。 */
	public static boolean isPending(class_3222 player) {
		return player instanceof SelfCarrier carrier && carrier.eon$isGhostRestorePending();
	}

	/** 补齐后清掉标记。 */
	public static void clearPending(class_3222 player) {
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setGhostRestorePending(false);
		}
	}

	/** 安排一次延迟补全。 */
	public static void schedule(class_3222 player) {
		if (player != null) {
			PENDING.put(player.method_5667(), DELAY_TICKS);
		}
	}

	private static void tick(MinecraftServer server) {
		if (server == null) {
			return;
		}
		// 旁观 → 生存：主包「成为亡魂后按 K 立即转世」走这里
		if (server.method_3780() % 10 == 0) {
			for (class_3222 player : server.method_3760().method_14571()) {
				class_1934 now = player.field_13974.method_14257();
				class_1934 before = LAST_MODE.put(player.method_5667(), now);
				if (before == class_1934.field_9219 && now == class_1934.field_9215
						&& isPending(player)) {
					ExistenceOrNothingness.LOGGER.info(
							"[{}] {} 从旁观切回生存，安排一次五鬼补全",
							ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
					schedule(player);
				}
			}
		}
		if (PENDING.isEmpty()) {
			return;
		}
		var iterator = PENDING.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Integer> entry = iterator.next();
			int left = entry.getValue() - 1;
			if (left > 0) {
				entry.setValue(left);
				continue;
			}
			iterator.remove();
			class_3222 player = server.method_3760().method_14602(entry.getKey());
			if (player == null || !player.method_5805()) {
				continue;
			}
			if (!AnomalyEffects.isAnomaly(player) || !isPending(player)) {
				continue;
			}
			// 已经是神：不补五鬼，直接把这个欠账勾掉
			if (he.god.GodImmunity.active(player)) {
				clearPending(player);
				continue;
			}
			WuwoAnomaly.ensureFiveGhosts(player, true);
			if (missingCount(player) == 0) {
				clearPending(player);
			}
			// 补全会动鬼槽，顺势把本体面板重算一遍
			try {
				com.xie.smfs.common.events.PlayerEvents.recalculateAllSpiritAttributesFromSlots(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 重算 {} 的灵异面板失败",
						ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
			}
		}
	}

	/** 重生时把 {@code eon_*} 自定义 NBT 从旧玩家搬到新玩家。 */
	private static void copyCustomNbt(class_3222 oldPlayer, class_3222 newPlayer,
									  boolean alive) {
		if (oldPlayer == null || newPlayer == null) {
			return;
		}
		try {
			class_2487 all = new class_2487();
			oldPlayer.method_5652(all);
			class_2487 custom = new class_2487();
			for (String key : all.method_10541()) {
				if (key.startsWith("eon_") || BASE_KEYS.contains(key)) {
					custom.method_10566(key, all.method_10580(key).method_10707());
				}
			}
			if (!custom.method_33133()) {
				newPlayer.method_5749(custom);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 复制 eon_* NBT 失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			PENDING.remove(uuid);
			LAST_MODE.remove(uuid);
		}
	}

	public static void clear() {
		PENDING.clear();
		LAST_MODE.clear();
	}

	/** 异类现在缺几只鬼（调试 / 命令用；读不到 API 返回 -1）。 */
	public static int missingCount(class_3222 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return -1;
		}
		// 口径必须和 WuwoAnomaly#ensureFiveGhosts 一致：没驾驭过的无我鬼不算缺，
		// 否则 pending 永远清不掉，每次上线都会白跑一遍补全。
		boolean checkWuwo = WuwoAnomaly.isLocked(ExistenceOrNothingness.WUWO_GHOST);
		int missing = 0;
		for (String type : WuwoAnomaly.fiveTypes()) {
			if (ExistenceOrNothingness.WUWO_GHOST.equals(type) && !checkWuwo) {
				continue;
			}
			try {
				if (!api.hasTamedGhost(player, type)) {
					missing++;
				}
			} catch (Throwable t) {
				missing++;
			}
		}
		return missing;
	}
}
