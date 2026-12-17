package he.skill;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.boss.WitherEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.mob.AbstractSkeletonEntity;
import net.minecraft.entity.mob.PhantomEntity;
import net.minecraft.entity.mob.SkeletonHorseEntity;
import net.minecraft.entity.mob.SlimeEntity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.entity.mob.ZombieHorseEntity;
import net.minecraft.entity.player.PlayerEntity;

/**
 * 无我鬼的「意识」判定 —— 全模组唯一来源。
 *
 * <h2>什么算有意识</h2>
 * 会主动行动、有「我」的东西：玩家、村民、灾厄村民、动物、绝大多数怪物。
 * 以下<b>没有意识</b>，无我鬼抹不掉：
 * <ul>
 *   <li>骷髅系、僵尸系、幻翼、凋灵、史莱姆/岩浆怪；</li>
 *   <li>盔甲架（只是木头架子）。</li>
 * </ul>
 *
 * <p>厉鬼有意识（鬼就是执念本身），所以无我鬼能抹掉厉鬼的意识。
 * 这一点和无形鬼正相反：<b>无形鬼免疫沉寂，但挡不住意识抹除</b>。
 *
 * <p>注意：这份名单和无念鬼的「有念头」是两套独立判定，彼此<b>不做任何联动</b>。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoAttackRules {

	private WuwoAttackRules() {
	}

	/** 该生物是否有「意识」（最核心的判定）。 */
	public static boolean hasConsciousness(LivingEntity entity) {
		if (entity == null || !entity.isAlive()) {
			return false;
		}
		// 执念本身：厉鬼一律算有意识
		if (entity instanceof GhostEntity) {
			return true;
		}
		if (entity instanceof PlayerEntity) {
			return true;
		}
		if (entity instanceof ArmorStandEntity) {
			return false;
		}
		if (entity instanceof SlimeEntity) {
			return false;
		}
		if (entity instanceof AbstractSkeletonEntity || entity instanceof SkeletonHorseEntity) {
			return false;
		}
		if (entity instanceof ZombieEntity || entity instanceof ZombieHorseEntity) {
			return false;
		}
		if (entity instanceof PhantomEntity || entity instanceof WitherEntity) {
			return false;
		}
		return true;
	}

	/** 野外的无我鬼能否主动袭击这个生物。 */
	public static boolean canWildAttack(LivingEntity entity) {
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return false;
		}
		return hasConsciousness(entity);
	}

	/** 野外的无我鬼能否主动袭击这个玩家。 */
	public static boolean canWildAttackPlayer(PlayerEntity player) {
		// 只排除旁观：野生鬼→玩家方向，创造模式也要被抹掉意识（意识空白只是 buff，不删档）。
		if (player == null || player.isSpectator()) {
			return false;
		}
		return hasConsciousness(player);
	}

	/** 玩家按 J 时能否选中这个目标（厉鬼也允许）。 */
	public static boolean canPlayerAttack(LivingEntity entity) {
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return false;
		}
		if (!hasConsciousness(entity)) {
			return false;
		}
		if (entity instanceof PlayerEntity player
				&& (player.isCreative() || player.isSpectator())) {
			return false;
		}
		return true;
	}

	/** 目标是否「没有意识」—— 仅用于没有目标时给玩家一句更准确的提示。 */
	public static boolean isUnconscious(LivingEntity entity) {
		return entity != null && entity.isAlive() && !hasConsciousness(entity);
	}
}
