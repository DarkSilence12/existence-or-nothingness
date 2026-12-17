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
 * 无念鬼的「念头」判定 —— 全模组唯一来源。
 *
 * <h2>什么算有念头</h2>
 * 会思考、有主观意愿的活物：玩家、村民、灾厄村民、动物、绝大多数怪物。
 * 以下<b>没有念头</b>，无念鬼连看都不看：
 * <ul>
 *   <li>骷髅系（骷髅 / 流浪者 / 凋灵骷髅 / 骷髅马）；</li>
 *   <li>僵尸系（僵尸 / 尸壳 / 溺尸 / 僵尸村民 / 僵尸猪灵 / 僵尸马）；</li>
 *   <li>幻翼、凋灵；</li>
 *   <li>史莱姆 / 岩浆怪；</li>
 *   <li>盔甲架。</li>
 * </ul>
 *
 * <p><b>厉鬼有念头</b>：鬼本身就是执念的聚合，所以无念鬼是唯一会主动
 * 袭击其它厉鬼的鬼；玩家按 J 也能选中厉鬼（走灵异强度结算）。
 *
 * @author 长河
 * @license MIT
 */
public final class WunianAttackRules {

	private WunianAttackRules() {
	}

	/** 该生物是否有「念头」（最核心的判定）。 */
	public static boolean hasThought(LivingEntity entity) {
		if (entity == null || !entity.isAlive()) {
			return false;
		}
		// 执念本身：厉鬼一律算有念头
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

	/** 野外的无念鬼能否主动袭击这个生物（玩家另见 {@link #canWildAttackPlayer}）。 */
	public static boolean canWildAttack(LivingEntity entity) {
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return false;
		}
		return hasThought(entity);
	}

	/** 野外的无念鬼能否主动袭击这个玩家。 */
	public static boolean canWildAttackPlayer(PlayerEntity player) {
		// 只排除旁观：野生鬼→玩家方向，创造模式也要吃断念。
		// 「玩家→创造玩家」的 PvP 保护留在 canPlayerAttack 里。
		if (player == null || player.isSpectator()) {
			return false;
		}
		return hasThought(player);
	}

	/** 玩家按 J 时能否选中这个目标（厉鬼也允许）。 */
	public static boolean canPlayerAttack(LivingEntity entity) {
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return false;
		}
		if (!hasThought(entity)) {
			return false;
		}
		if (entity instanceof PlayerEntity player
				&& (player.isCreative() || player.isSpectator())) {
			return false;
		}
		return true;
	}

	/** 目标是否属于「没有念头」—— 仅用于没有目标时给玩家一句更准确的提示。 */
	public static boolean isThoughtless(LivingEntity entity) {
		return entity != null && entity.isAlive() && !hasThought(entity);
	}
}
