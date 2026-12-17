package he.skill;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.minecraft.class_1282;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_3218;
import net.minecraft.class_3222;

/**
 * 无我鬼的代打结算（V 失我 / G 丢失自我 / 被动「我不在」共用）。
 *
 * <p>鬼接管身体时的一次普攻：走本体的灵异伤害通道，
 * 打厉鬼扣灵异强度、打玩家走 {@code handleSpiritDamage}、打生物直接扣血。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoCombat {

	private WuwoCombat() {
	}

	/**
	 * 用灵异攻击打一次。
	 *
	 * @param multiplier 倍率（1.0 = 面板 100%）
	 * @return 实际造成的伤害
	 */
	public static float strike(class_3222 player, class_1309 target, float multiplier) {
		if (player == null || target == null || !target.method_5805()) {
			return 0f;
		}
		float damage = SpiritAttack.damage(player, multiplier);
		class_1282 source = ModDamageSources.ghost(player.method_37908());
		float dealt = 0f;
		try {
			if (target instanceof GhostEntity ghost) {
				int before = ghost.getSpiritualStrength();
				ghost.handleSkillSpiritDamage(player, damage);
				dealt = Math.max(0, before - ghost.getSpiritualStrength());
			} else if (target instanceof class_1657 victim) {
				dealt = PlayerEvents.handleSpiritDamage(victim, damage, damage, source);
			} else {
				float before = target.method_6032();
				target.method_5643(source, damage);
				dealt = Math.max(0f, before - target.method_6032());
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无我鬼代打结算异常: {}",
					ExistenceOrNothingness.MOD_ID, target.method_5477().getString(), t);
		}
		if (player.method_37908() instanceof class_3218 world) {
			AttackFX.play(world, target);
		}
		// 代打顺手关押：目标已经被打到可关押、背包里又有空黄金容器时直接收进容器。
		// V 失我 / G 丢失自我 / 60 秒丢失自我三处代打都走这里，所以只接这一处。
		if (target instanceof GhostEntity ghost && ghost.method_5805()) {
			WuwoCapture.tryCapture(player, ghost);
		}
		return dealt;
	}

	/** 在半径内找最近的可打目标。 */
	public static class_1309 nearestTarget(class_3222 player, double radius) {
		if (player == null) {
			return null;
		}
		class_1309 best = null;
		double bestDist = radius * radius;
		for (class_1309 entity : player.method_37908().method_8390(
				class_1309.class, player.method_5829().method_1014(radius),
				e -> e != player && WuwoAttackRules.canPlayerAttack(e))) {
			double dist = player.method_5858(entity);
			if (dist < bestDist) {
				bestDist = dist;
				best = entity;
			}
		}
		return best;
	}

	/**
	 * 代打 / 自动攻击的索敌距离 —— 有鬼域开着就按<b>当前展开的鬼域</b>大小算。
	 *
	 * <p>无我鬼自己没有鬼域，所以只看别人开的域（无视 / 无闻 / 本体鬼域）：
	 * 域开着就用它的半径，没开就用 {@code fallback}（V 8 / G 12 / 60 秒 12）。
	 *
	 * <p><b>J 袭击不走这里</b>，它固定 24 格。
	 */
	public static double searchRange(class_3222 player, double fallback) {
		if (player == null) {
			return fallback;
		}
		try {
			if (!com.xie.smfs.manager.GhostDomainManager.isGhostDomainActive(player)) {
				return fallback;
			}
			int level = Math.max(1,
					com.xie.smfs.manager.GhostDomainManager.getGhostDomainLevel(player));
			int radius = com.xie.smfs.manager.GhostDomainManager.getDomainRadius(player, level);
			return Math.max(1.0, radius);
		} catch (Throwable t) {
			return fallback;
		}
	}

	/**
	 * 目标太远时瞬移到它身边（只在代打 / 自动攻击的索敌范围内使用）。
	 *
	 * @return 是否真的传送成功
	 */
	public static boolean teleportNextTo(class_3222 player, class_1309 target) {
		if (player == null || target == null || !target.method_5805()) {
			return false;
		}
		if (!(player.method_37908() instanceof class_3218 world)
				|| target.method_37908() != world) {
			return false;
		}
		double baseAngle = Math.atan2(player.method_23321() - target.method_23321(),
				player.method_23317() - target.method_23317());
		for (double radius : new double[]{1.8, 2.6}) {
			for (int i = 0; i < 8; i++) {
				double angle = baseAngle + i * (Math.PI / 4.0);
				double x = target.method_23317() + Math.cos(angle) * radius;
				double z = target.method_23321() + Math.sin(angle) * radius;
				double y = target.method_23318();
				net.minecraft.class_238 box = player.method_5829().method_989(
						x - player.method_23317(), y - player.method_23318(), z - player.method_23321());
				if (!world.method_8587(player, box)) {
					continue;
				}
				float yaw = (float) (Math.toDegrees(Math.atan2(target.method_23321() - z,
						target.method_23317() - x)) - 90.0);
				player.method_14251(world, x, y, z, yaw, 0.0f);
				player.method_18800(0, 0, 0);
				player.field_6037 = true;
				world.method_14199(net.minecraft.class_2398.field_11233,
						player.method_23317(), player.method_23323(0.5), player.method_23321(),
						16, 0.3, 0.6, 0.3, 0.03);
				return true;
			}
		}
		return false;
	}
}
