package he.skill;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.mob.AbstractSkeletonEntity;
import net.minecraft.entity.mob.SkeletonHorseEntity;
import net.minecraft.entity.player.PlayerEntity;

/**
 * 无闻鬼的袭击对象判定 —— 全模组唯一来源。
 *
 * <h2>能打谁</h2>
 * <ul>
 *   <li>目标必须<b>听得见</b>（{@link WuwenHearing#canHear}）；</li>
 *   <li><b>骷髅豁免</b>：原版骷髅 / 流浪者 / 凋灵骷髅 / 骷髅马都不打；</li>
 *   <li>盔甲架没有听觉，不打；</li>
 *   <li>野外的无闻鬼不主动打其它厉鬼；玩家主动按 J 可以打鬼
 *       （和无视鬼的「袭击」规则保持一致）；</li>
 *   <li>玩家目标额外排除创造 / 旁观（避免骚扰）。</li>
 * </ul>
 *
 * <p>「主音量 0」与「失聪药水」的豁免都在 {@link WuwenHearing} 里；
 * <b>虚无异类</b>虽然画面是黑白（还能「看」），但按声袭免疫口径同样算听不见
 * （{@link SenseAttackImmunity#isSoundImmune}），走「野外 / 继承规律」方向时一律不打；
 * 玩家按 J 驾驭无闻鬼主动出手（{@link #canPlayerAttack}）不受这条限制。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwenAttackRules {

	private WuwenAttackRules() {
	}

	/** 骷髅系豁免（含骷髅马）。 */
	public static boolean isSkeleton(LivingEntity entity) {
		return entity instanceof AbstractSkeletonEntity
				|| entity instanceof SkeletonHorseEntity;
	}

	/** 野外的无闻鬼实体能否主动袭击这个目标（玩家另见 {@link #canWildAttackPlayer}）。 */
	public static boolean canWildAttack(LivingEntity entity) {
		if (entity == null || !entity.isAlive() || he.compat.YangJianGuard.isProtected(entity)) {
			return false;
		}
		if (isSkeleton(entity) || entity instanceof ArmorStandEntity) {
			return false;
		}
		// 鬼 AI 之间不互殴
		if (entity instanceof GhostEntity) {
			return false;
		}
		// 虚无异类声袭免疫：和 10 级听损同一口径，野外无闻鬼 & 补丁继承的无闻规律都不打
		if (entity instanceof PlayerEntity player && SenseAttackImmunity.isSoundImmune(player)) {
			return false;
		}
		return WuwenHearing.canHear(entity);
	}

	/** 野外的无闻鬼实体能否主动袭击这个玩家。 */
	public static boolean canWildAttackPlayer(PlayerEntity player) {
		// 只排除旁观：野生鬼→玩家方向，创造模式也要吃断听。
		// 「玩家→创造玩家」的 PvP 保护留在 canPlayerAttack 里，不在这里放开。
		if (player == null || player.isSpectator()) {
			return false;
		}
		return canWildAttack(player);
	}

	/** 玩家按 J 时能否选中这个目标（厉鬼也允许）。 */
	public static boolean canPlayerAttack(LivingEntity entity) {
		if (entity == null || !entity.isAlive() || he.compat.YangJianGuard.isProtected(entity)) {
			return false;
		}
		if (isSkeleton(entity) || entity instanceof ArmorStandEntity) {
			return false;
		}
		if (entity instanceof PlayerEntity player
				&& (player.isCreative() || player.isSpectator())) {
			return false;
		}
		return WuwenHearing.canHear(entity);
	}

	/** 目标是否属于「豁免 / 听不见」—— 仅用于没有目标时给玩家一句提示。 */
	public static boolean isProtected(LivingEntity entity) {
		return entity != null
				&& (he.compat.YangJianGuard.isProtected(entity)
				|| isSkeleton(entity) || !WuwenHearing.canHear(entity));
	}
}
