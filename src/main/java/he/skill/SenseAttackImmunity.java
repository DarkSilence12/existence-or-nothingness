package he.skill;

import com.xie.smfs.entity.ghost.CryingGhostEntity;
import com.xie.smfs.entity.ghost.DeathSightGhostEntity;
import com.xie.smfs.entity.ghost.GongGhostEntity;
import com.xie.smfs.entity.ghost.QiaomenGhostEntity;
import com.xie.smfs.entity.ghost.SuonaGhostEntity;
import he.ritual.AnomalyEffects;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

/**
 * 感官损失的跨模组免疫：听不见 / 看不见的人，本体（smfs）的「听」「看」类鬼也找不到他。
 *
 * <h2>两条口径</h2>
 * <ul>
 *   <li><b>声袭免疫</b>（{@link #isSoundImmune}）：无闻鬼被动听力损失到 10 级，或虚无异类。
 *       对应 smfs 里靠声音袭击的四只鬼：
 *       <ul>
 *         <li>哭丧鬼 {@code CryingGhostEntity}：哭声阶段 36 格范围灵异伤害 / 结尾直杀；</li>
 *         <li>敲锣鬼 {@code GongGhostEntity}、唢呐鬼 {@code SuonaGhostEntity}：演奏阶段 36 格范围
 *             伤害 / 结尾对目标直杀；</li>
 *         <li>敲门鬼 {@code QiaomenGhostEntity}：敲门阶段的鬼敲门、攻击阶段 64 格内选目标
 *             贴身出手（灵异伤害 + 虚弱 400t）。</li>
 *       </ul>
 *       这四只鬼在 smfs 源码里都只检查它自己的二元失聪效果 {@code smfs:deafness}，
 *       不认识我们的 1~10 级听力损失，也不认识虚无异类；这里在
 *       {@code PlayerEvents#handleSpiritDamage} 与 {@code LivingEntity#addStatusEffect}
 *       两个入口替它们把把关。</li>
 *   <li><b>不可视</b>（{@link #isUnseen}）：视力损失到 10 级（无视鬼被动 / 失明叠满），
 *       或虚无异类。虚无异类画面是黑白（还能看），但按口径同样算不可视。
 *       对应 smfs 的死亡凝视鬼 {@code DeathSightGhostEntity}：它只看「玩家视线是否正对着它」
 *       （20 格内、点积 ≥ 0.5、无遮挡、没拿红烛），不看失明；这里在它打出伤害 +
 *       附带失明（60t）时拦掉。</li>
 * </ul>
 *
 * <p>1.20.94 先把关在 {@code SpiritDamageHookMixin}（PlayerEvents 入口）与
 * {@code GodEffectGuardMixin}（LivingEntity 上 buff 入口）；
 * 1.20.95 起再从根源上不选你——5 个针对 smfs 鬼实体的 Mixin
 * （{@code CryingGhostSenseMixin} / {@code GongGhostSenseMixin} / {@code SuonaGhostSenseMixin} /
 * {@code QiaomenGhostSenseMixin} / {@code DeathSightSenseMixin}）在目标筛选 / 范围伤害名单 /
 * 出手入口直接剔掉免疫玩家：鬼不再把你锁为目标、不为你开阶段、不传送、不刷门、不放范围伤害，
 * 原有的两个入口拦截保留作兜底。本模组自己的无视鬼 / 补丁继承规则也统一走 {@link #isUnseen}，
 * 让虚无异类在那边同样算不可视。
 *
 * @author 长河
 * @license MIT
 */
public final class SenseAttackImmunity {

	/** 哭丧 / 敲锣 / 唢呐的范围：smfs 源码里都按自身包围盒 {@code expand(36.0)} 取玩家。 */
	private static final double SOUND_AOE_RANGE = 36.0;

	/** 敲门鬼攻击阶段在 64 格（squaredDistance ≤ 4096）里选目标。 */
	private static final double QIAOMEN_RANGE = 64.0;

	/** 敲门鬼出手前会把自己传送到目标位置，伤害结算时两只鬼的距离按贴身算。 */
	private static final double QIAOMEN_MELEE_RANGE = 8.0;

	/** 死亡凝视鬼：{@code squaredDistanceTo ≤ 400}（20 格）。 */
	private static final double DEATH_SIGHT_RANGE = 20.0;

	/** 包围盒 / 浮点容差。 */
	private static final double SLACK = 2.0;

	private SenseAttackImmunity() {
	}

	// ------------------------------------------------------------------
	// 口径
	// ------------------------------------------------------------------

	/**
	 * 声袭免疫：无闻鬼被动听力损失到 10 级，或虚无异类。
	 *
	 * <p>只看真实的听力损失等级（{@link SenseState#hearingLevel} ≥ 10），
	 * 不看客户端主音量 0 的 {@link WuwenHearing#isSoundOff}——那是玩家设置，不是「听不见」。
	 */
	public static boolean isSoundImmune(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		if (AnomalyEffects.isAnomaly(player)) {
			return true;
		}
		return SenseState.hearingLevel(player) >= SenseState.LOST_LEVEL;
	}

	/**
	 * 「不可视」：视力损失 10 级（无视鬼被动 / 失明叠满），或虚无异类。
	 *
	 * <p>虚无异类虽然画面是黑白（还能「看」），但按口径同样算不可视。
	 */
	public static boolean isUnseen(LivingEntity entity) {
		if (entity == null) {
			return true;
		}
		if (!SenseState.hasVision(entity)) {
			return true;
		}
		return entity instanceof PlayerEntity player && AnomalyEffects.isAnomaly(player);
	}

	// ------------------------------------------------------------------
	// PlayerEvents#handleSpiritDamage 入口
	// ------------------------------------------------------------------

	/** 这次灵异伤害是不是被感官免疫的鬼打出来的（是 → 伤害归零）。 */
	public static boolean shouldNullifySpiritDamage(ServerPlayerEntity player) {
		if (player == null || player.getWorld().isClient()) {
			return false;
		}
		if (isSoundImmune(player) && soundGhostAttacking(player)) {
			return true;
		}
		return isUnseen(player) && deathSightAttacking(player);
	}

	// ------------------------------------------------------------------
	// LivingEntity#addStatusEffect 入口：袭击附带的负面
	// ------------------------------------------------------------------

	/**
	 * 该效果是不是被免疫的袭击附带的：
	 * <ul>
	 *   <li>死亡凝视鬼：出手后挂原版失明 60t、amp 0；</li>
	 *   <li>敲门鬼：攻击阶段出手后挂原版虚弱 400t、amp 1；敲门阶段散布「鬼敲门」{@code smfs:ghost_knock}。</li>
	 * </ul>
	 */
	public static boolean shouldBlockEffect(ServerPlayerEntity player, StatusEffectInstance effect) {
		if (player == null || effect == null || player.getWorld().isClient()) {
			return false;
		}
		StatusEffect type = effect.getEffectType();
		if (type == com.xie.smfs.registry.ModEffects.GHOST_KNOCK) {
			return isSoundImmune(player) && nearQiaomen(player, QIAOMEN_RANGE);
		}
		if (type == StatusEffects.WEAKNESS) {
			// 敲门鬼 executeAttack：new StatusEffectInstance(WEAKNESS, 400, 1)
			return effect.getDuration() == 400 && effect.getAmplifier() == 1
					&& isSoundImmune(player) && qiaomenAttacking(player);
		}
		if (type == StatusEffects.BLINDNESS) {
			// 死亡凝视鬼 executeAttack：new StatusEffectInstance(BLINDNESS, 60, 0, ...)
			return effect.getDuration() == 60 && effect.getAmplifier() == 0
					&& isUnseen(player) && deathSightAttacking(player);
		}
		return false;
	}

	// ------------------------------------------------------------------
	// 认鬼：smfs 的伤害源不带施害者，只能按「哪只鬼正在出手」认
	// ------------------------------------------------------------------

	private static boolean soundGhostAttacking(ServerPlayerEntity player) {
		World world = player.getWorld();
		Box wide = player.getBoundingBox().expand(SOUND_AOE_RANGE + SLACK);

		for (CryingGhostEntity ghost : world.getEntitiesByClass(CryingGhostEntity.class, wide,
				g -> g.isAlive() && g.isInCryingPhase())) {
			if (ghost.getBoundingBox().expand(SOUND_AOE_RANGE).intersects(player.getBoundingBox())) {
				return true;
			}
		}
		for (GongGhostEntity ghost : world.getEntitiesByClass(GongGhostEntity.class, wide,
				g -> g.isAlive() && g.isInPerformancePhase())) {
			if (ghost.getBoundingBox().expand(SOUND_AOE_RANGE).intersects(player.getBoundingBox())) {
				return true;
			}
		}
		for (SuonaGhostEntity ghost : world.getEntitiesByClass(SuonaGhostEntity.class, wide,
				g -> g.isAlive() && g.isInPerformancePhase())) {
			if (ghost.getBoundingBox().expand(SOUND_AOE_RANGE).intersects(player.getBoundingBox())) {
				return true;
			}
		}
		return qiaomenAttacking(player);
	}

	/** 敲门鬼：攻击阶段（ATTACKING）贴身出手。 */
	private static boolean qiaomenAttacking(ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(QIAOMEN_MELEE_RANGE + SLACK);
		for (QiaomenGhostEntity ghost : player.getWorld().getEntitiesByClass(QiaomenGhostEntity.class, box,
				g -> g.isAlive())) {
			if (ghost.getCurrentPhase() == QiaomenGhostEntity.Phase.ATTACKING
					&& ghost.squaredDistanceTo(player) <= QIAOMEN_MELEE_RANGE * QIAOMEN_MELEE_RANGE) {
				return true;
			}
		}
		return false;
	}

	/** 64 格内有没有活着的敲门鬼（敲门阶段散布鬼敲门的范围）。 */
	private static boolean nearQiaomen(ServerPlayerEntity player, double range) {
		Box box = player.getBoundingBox().expand(range);
		for (QiaomenGhostEntity ghost : player.getWorld().getEntitiesByClass(QiaomenGhostEntity.class, box,
				g -> g.isAlive())) {
			if (ghost.squaredDistanceTo(player) <= range * range) {
				return true;
			}
		}
		return false;
	}

	/** 死亡凝视鬼：20 格内 and 它此刻真的把玩家当目标（shouldAttackPlayer 含视线 / 遮挡 / 红烛判定）。 */
	private static boolean deathSightAttacking(ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(DEATH_SIGHT_RANGE + SLACK);
		for (DeathSightGhostEntity ghost : player.getWorld().getEntitiesByClass(DeathSightGhostEntity.class, box,
				g -> g.isAlive())) {
			if (ghost.squaredDistanceTo(player) <= DEATH_SIGHT_RANGE * DEATH_SIGHT_RANGE
					&& ghost.shouldAttackPlayer(player)) {
				return true;
			}
		}
		return false;
	}
}