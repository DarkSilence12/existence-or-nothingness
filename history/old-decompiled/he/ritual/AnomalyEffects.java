package he.ritual;

import he.network.ModNetworking;
import he.registry.ModEffects;
import he.skill.WuxingVanish;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.class_1282;
import net.minecraft.class_1657;
import net.minecraft.class_3222;

/**
 * 四无异类的专属被动。
 *
 * <h2>抹去自身</h2>
 * 受<b>物理</b>伤害时自动触发无形鬼的「抹去自我身形」并免疫该伤害，<b>无冷却</b>；
 * 受<b>灵异</b>伤害时同样触发，但 3 秒冷却。
 *
 * <p>直接复用 {@link WuxingVanish#trigger}：它已经做了「原地黑雾粒子 +
 * 1 秒隐形 + 1 秒免伤」，所以这里不需要再写一套免伤窗口，
 * 只需在 {@code PlayerEntity#damage} 的 HEAD 里触发并取消这次伤害。
 *
 * <p>仪式进行中不触发——否则仪式里玩家等于无敌，归零就没有意义了。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyEffects {

	/** 灵异伤害触发后的冷却。 */
	private static final long SPIRIT_COOLDOWN_MS = 3000L;

	/** 灵异伤害冷却结束时间；key = 玩家 uuid。 */
	private static final Map<UUID, Long> SPIRIT_READY_AT = new HashMap<>();

	private AnomalyEffects() {
	}

	/** 是不是异类：仪式记录（服务端口径）或玩家身上的 NBT 标签。 */
	public static boolean isAnomaly(class_1657 player) {
		if (player == null) {
			return false;
		}
		return RitualStore.isAnomaly(player.method_5667()) || AnomalyFlag.has(player);
	}

	/**
	 * 挨打时自动抹去自身。
	 *
	 * @return {@code true} 表示这次伤害已经被抹去，调用方要取消这次伤害
	 */
	public static boolean tryAutoVanish(class_3222 player, class_1282 source) {
		if (player == null || source == null) {
			return false;
		}
		if (!isAnomaly(player) || AnomalyRitual.isBusy(player) || !player.method_5805()) {
			return false;
		}
		if (isSpiritDamage(source)) {
			long now = System.currentTimeMillis();
			Long readyAt = SPIRIT_READY_AT.get(player.method_5667());
			if (readyAt != null && readyAt > now) {
				return false;
			}
			SPIRIT_READY_AT.put(player.method_5667(), now + SPIRIT_COOLDOWN_MS);
		}
		// 自动触发不位移：只在原地抹掉身形，免疫这一下
		if (!WuxingVanish.trigger(player, 0.0F, 0.0F)) {
			return false;
		}
		// 这也是一次「无形鬼出手」：和主动按 J 一样涨复苏值（同样吃三鬼压制）
		he.skill.WuxingRevival.addVanish(player);
		return true;
	}

	/** 本体的灵异伤害全部走 {@code ModDamageSources.GHOST}。 */
	private static boolean isSpiritDamage(class_1282 source) {
		try {
			return source.method_48793()
					.method_40225(com.xie.smfs.damage.ModDamageSources.GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	/** 下线时清掉冷却记录。 */
	public static void forget(UUID player) {
		if (player != null) {
			SPIRIT_READY_AT.remove(player);
		}
	}

	/**
	 * 每秒一次的异类维护。
	 *
	 * <p><b>黑白视觉已经不看 buff 了</b>：只认玩家 NBT 标签 {@code eon_anomaly}
	 * （{@link AnomalyFlag}）。这里负责三件事：
	 * <ol>
	 *   <li>老存档迁移：仪式记录里是异类、或者身上还挂着旧版常驻 buff 的，补上标签；</li>
	 *   <li>把旧版 {@code anomaly_vision} buff 清掉，不再走效果系统；</li>
	 *   <li>每秒把标签状态同步给客户端（客户端读不到服务端 NBT）。</li>
	 * </ol>
	 * 顺带维持异类的 8 级失聪（这条仍然用 buff）。
	 */
	public static void tick(net.minecraft.server.MinecraftServer server) {
		if (server.method_3780() % 20 != 0) {
			return;
		}
		// 存在稀薄 / 世界迟钝：每秒一次
		AnomalyPassives.tick(server);
		for (class_3222 player : server.method_3760().method_14571()) {
			boolean legacyBuff = player.method_6059(ModEffects.ANOMALY_VISION);
			if (!AnomalyFlag.has(player)
					&& (legacyBuff || RitualStore.isAnomaly(player.method_5667()))) {
				// 迁移：老存档 / 旧版 buff 也算异类，补一次标签
				AnomalyFlag.set(player, true);
			}
			if (legacyBuff) {
				player.method_6016(ModEffects.ANOMALY_VISION);
			}
			boolean anomaly = AnomalyFlag.has(player);
			ModNetworking.sendAnomaly(player, anomaly);
			if (!anomaly) {
				continue;
			}
			if (he.skill.SenseState.hearingLevel(player) < 8) {
				he.skill.SenseState.applyHearing(player, 8, true);
			}
		}
	}
}
