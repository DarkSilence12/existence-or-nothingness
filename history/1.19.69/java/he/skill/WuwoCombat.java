package he.skill;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;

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
	public static float strike(ServerPlayerEntity player, LivingEntity target, float multiplier) {
		if (player == null || target == null || !target.isAlive()) {
			return 0f;
		}
		// 记忆回放体不参与代打伤害（nearestTarget 谓词已过滤，这里在 target.damage 前兜底）
		if (he.entity.EchoEntity.isMemoryReplay(target)) {
			return 0f;
		}
		float damage = SpiritAttack.damage(player, multiplier);
		DamageSource source = ModDamageSources.ghost(player.getWorld());
		float dealt = 0f;
		try {
			if (target instanceof GhostEntity ghost) {
				int before = ghost.getSpiritualStrength();
				ghost.handleSkillSpiritDamage(player, damage);
				dealt = Math.max(0, before - ghost.getSpiritualStrength());
			} else if (target instanceof PlayerEntity victim) {
				dealt = PlayerEvents.handleSpiritDamage(victim, damage, damage, source);
			} else {
				float before = target.getHealth();
				target.damage(source, damage);
				dealt = Math.max(0f, before - target.getHealth());
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无我鬼代打结算异常: {}",
					ExistenceOrNothingness.MOD_ID, target.getName().getString(), t);
		}
		if (player.getWorld() instanceof ServerWorld world) {
			AttackFX.play(world, target);
		}
		// 代打顺手关押：目标已经被打到可关押、背包里又有空黄金容器时直接收进容器。
		// V 失我 / G 丢失自我 / 60 秒丢失自我三处代打都走这里，所以只接这一处。
		if (target instanceof GhostEntity ghost && ghost.isAlive()) {
			WuwoCapture.tryCapture(player, ghost);
		}
		return dealt;
	}

	/** 在半径内找最近的可打目标。 */
	public static LivingEntity nearestTarget(ServerPlayerEntity player, double radius) {
		if (player == null) {
			return null;
		}
		LivingEntity best = null;
		double bestDist = radius * radius;
		for (LivingEntity entity : player.getWorld().getEntitiesByClass(
				LivingEntity.class, player.getBoundingBox().expand(radius),
				e -> e != player && !he.entity.EchoEntity.isMemoryReplay(e)
						&& WuwoAttackRules.canPlayerAttack(e))) {
			double dist = player.squaredDistanceTo(entity);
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
	public static double searchRange(ServerPlayerEntity player, double fallback) {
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
	public static boolean teleportNextTo(ServerPlayerEntity player, LivingEntity target) {
		if (player == null || target == null || !target.isAlive()) {
			return false;
		}
		if (!(player.getWorld() instanceof ServerWorld world)
				|| target.getWorld() != world) {
			return false;
		}
		double baseAngle = Math.atan2(player.getZ() - target.getZ(),
				player.getX() - target.getX());
		for (double radius : new double[]{1.8, 2.6}) {
			for (int i = 0; i < 8; i++) {
				double angle = baseAngle + i * (Math.PI / 4.0);
				double x = target.getX() + Math.cos(angle) * radius;
				double z = target.getZ() + Math.sin(angle) * radius;
				double y = target.getY();
				net.minecraft.util.math.Box box = player.getBoundingBox().offset(
						x - player.getX(), y - player.getY(), z - player.getZ());
				if (!world.isSpaceEmpty(player, box)) {
					continue;
				}
				float yaw = (float) (Math.toDegrees(Math.atan2(target.getZ() - z,
						target.getX() - x)) - 90.0);
				player.teleport(world, x, y, z, yaw, 0.0f);
				player.setVelocity(0, 0, 0);
				player.velocityModified = true;
				world.spawnParticles(net.minecraft.particle.ParticleTypes.SQUID_INK,
						player.getX(), player.getBodyY(0.5), player.getZ(),
						16, 0.3, 0.6, 0.3, 0.03);
				return true;
			}
		}
		return false;
	}
}
