package he.entity;

import he.ExistenceOrNothingness;
import he.skill.WuwoAttackRules;
import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.ActiveTargetGoal;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.world.World;

import java.util.function.Predicate;

/**
 * 无我鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li><b>鬼域：无</b> —— 父类构造传 {@code hasGhostDomain = false}。</li>
 *   <li>强度 3200 / 力量 120 / 抗性 100 / 复苏因子 0.5，恐怖等级 A。</li>
 *   <li><b>袭击一切有意识的东西</b>：判定统一走
 *       {@link WuwoAttackRules#hasConsciousness}。</li>
 *   <li>它不造成伤害，近战命中会抹掉目标的意识（由
 *       {@link he.skill.WuwoBlank} 挂「意识空白」）。</li>
 *   <li>不袭击已经驾驭无我鬼的玩家（自己人）。</li>
 * </ul>
 *
 * <h2>实现说明</h2>
 * 只覆写判定逻辑，<b>不重复添加 {@code MeleeAttackGoal}</b> —— 父类
 * {@code initGoals()} 已装配近战 AI。
 *
 * @author 长河
 * @license MIT
 */
public class WuwoGhostEntity extends GhostEntity {

	/** 无鬼域，所以用索敌半径代替鬼域半径。 */
	public static final double ATTACK_RADIUS = 24.0;

	public WuwoGhostEntity(EntityType<? extends GhostEntity> entityType, World world) {
		super(
				entityType,
				world,
				/* hasGhostDomain       */ false,
				/* ghostDomainLevel     */ 0,
				/* ghostDomainRadius    */ 0.0,
				/* terrorLevel          */ 'A',
				/* maxSpiritualStrength */ 3200,
				/* spiritualDamage      */ 120,
				/* spiritualResistance  */ 100,
				/* recoveryFactor       */ 0.5f
		);
		this.ghostLevel = 5;
		this.attackCooldown = 20;

		setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, 3200.0);
		setAttribute(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.30);
		setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, 120.0);
		setAttribute(EntityAttributes.GENERIC_FOLLOW_RANGE, ATTACK_RADIUS);
	}

	private void setAttribute(net.minecraft.entity.attribute.EntityAttribute attribute, double value) {
		var instance = this.getAttributeInstance(attribute);
		if (instance != null) {
			instance.setBaseValue(value);
		}
	}

	@Override
	protected void initGoals() {
		super.initGoals();
		// 优先级 0：主动袭击「有意识」的非玩家生物（含其它厉鬼）。
		this.targetSelector.add(0, new ActiveTargetGoal<>(
				this,
				LivingEntity.class,
				10,
				true,
				false,
				(Predicate<LivingEntity>) this::isValidCreatureTarget));
	}

	/**
	 * 近战命中：不造成伤害，改为抹掉对方的意识。
	 *
	 * <p>父类的近战结算照旧会走灵异伤害，所以这里只在命中后补一段「意识空白」，
	 * 不取消父类逻辑 —— 野外无我鬼仍然会打掉血，只是附带抹意识。
	 */
	@Override
	public boolean tryAttack(net.minecraft.entity.Entity target) {
		boolean hit = super.tryAttack(target);
		// 创造玩家不吃灵异伤害（super 返回 false），但挥击已经打到人身上：
		// 招牌效果「意识空白」照挂，否则创造里验无我鬼永远看不到效果。
		boolean creativePlayer = target instanceof PlayerEntity player && player.isCreative();
		if (target instanceof LivingEntity living && (hit || creativePlayer)) {
			he.skill.WuwoBlank.apply(living, 80);
		}
		return hit;
	}

	/** 目标选择器：只挑非玩家生物。 */
	private boolean isValidCreatureTarget(LivingEntity entity) {
		return !(entity instanceof PlayerEntity) && isValidTarget(entity);
	}

	/** 目标选择器的完整判定。 */
	private boolean isValidTarget(LivingEntity entity) {
		if (!WuwoAttackRules.canWildAttack(entity)) {
			return false;
		}
		if (isSuppressed() || isDeadlocked()) {
			return false;
		}
		if (attackCooldown > 0) {
			return false;
		}
		if (this.squaredDistanceTo(entity) > ATTACK_RADIUS * ATTACK_RADIUS) {
			return false;
		}
		if (entity instanceof PlayerEntity player) {
			// 只排除旁观：创造模式也要被抹意识（与 WuwoAttackRules#canWildAttackPlayer 口径一致）。
			if (player.isSpectator()) {
				return false;
			}
			if (isTamer(player)) {
				return false;
			}
		}
		return true;
	}

	/** 该玩家是否已经驾驭了无我鬼，避免打自己人。 */
	private boolean isTamer(PlayerEntity player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUWO_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(PlayerEntity player) {
		return isValidTarget(player);
	}
}
