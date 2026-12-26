package he.entity;

import he.compat.GuiyuDomainCompat;
import he.skill.SenseAttackImmunity;
import he.skill.SenseState;
import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.ActiveTargetGoal;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.world.World;

import java.util.function.Predicate;

/**
 * 无视鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li>鬼域：有（不可飞行）—— 父类已提供鬼域，这里不设置飞行控制器。</li>
 *   <li>强度 1500 / 力量 20 / 抗性 5 / 复苏因子 0.1。</li>
 *   <li><b>袭击一切有视力的生物</b>：只要目标存活、不是同类厉鬼、
 *       视力损失不到 10 级，就是攻击对象。</li>
 *   <li><b>目标视力损失到 10 级后，就无法再被无视鬼袭击</b>。</li>
 * </ul>
 *
 * <h2>实现说明</h2>
 * 「有视力」= 目标存活、不是同类厉鬼、{@link SenseState#hasVision} 为真。
 * 1~9 级的视力损失仍然算有视力，只有 10 级才算失去。
 * 只覆写逻辑，<b>不重复添加 {@code MeleeAttackGoal}</b> —— 父类
 * {@code initGoals()} 已装配近战 AI，重复添加会导致双倍攻击。
 *
 * @author 长河
 * @license MIT
 */
public class WushiGhostEntity extends GhostEntity {

	/** 鬼域半径，同时也是「透视 / 失明 / 感受」的作用范围。 */
	public static final double DOMAIN_RADIUS = 32.0;

	public WushiGhostEntity(EntityType<? extends GhostEntity> entityType, World world) {
		super(
				entityType,
				world,
				/* hasGhostDomain       */ true,
				/* ghostDomainLevel     */ 1,
				/* ghostDomainRadius    */ DOMAIN_RADIUS,
				/* terrorLevel          */ 'C',
				/* maxSpiritualStrength */ 1500,
				/* spiritualDamage      */ 20,
				/* spiritualResistance  */ 5,
				/* recoveryFactor       */ 0.1f
		);
		this.ghostLevel = 4;
		this.attackCooldown = 20;

		setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, 1500.0);
		setAttribute(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.25);
		setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, 20.0);
		setAttribute(EntityAttributes.GENERIC_FOLLOW_RANGE, DOMAIN_RADIUS);
	}

	private void setAttribute(net.minecraft.entity.attribute.EntityAttribute attribute, double value) {
		var instance = this.getAttributeInstance(attribute);
		if (instance != null) {
			instance.setBaseValue(value);
		}
	}

	/**
	 * 「有视力」判定 —— 整个无视鬼攻击逻辑的唯一出口。
	 * 其他地方要判断能不能打，都调用它。
	 *
	 * <p>目标视力损失到 10 级后，就不再「有视力」，也无法再被袭击。
	 */
	public static boolean canBeAttacked(LivingEntity entity) {
		return canBeAttacked(entity, false);
	}

	/**
	 * 玩家「袭击」用的判定：厉鬼同样有视力、同样可以被袭击。
	 *
	 * <p>本体的鬼 AI 仍然用 {@link #canBeAttacked(LivingEntity)}（同类不互殴），
	 * 但玩家的技能不应该被这条规则挡住 —— 否则对着厉鬼按 J 只会提示没有目标。
	 */
	public static boolean canBeAttackedByPlayer(LivingEntity entity) {
		return canBeAttacked(entity, true);
	}

	private static boolean canBeAttacked(LivingEntity entity, boolean allowGhost) {
		if (entity == null || !entity.isAlive()) {
			return false;
		}
		// 10 级视力损失才算失去视力；1~9 级仍然有视力。
		// 虚无异类画面是黑白（还能看），但按口径同样算「不可视」，无视鬼也不袭击它。
		if (SenseAttackImmunity.isUnseen(entity)) {
			return false;
		}
		// 鬼 AI 之间不互相攻击；玩家主动袭击不受此限制
		if (!allowGhost && entity instanceof GhostEntity) {
			return false;
		}
		return true;
	}

	@Override
	protected void initGoals() {
		super.initGoals();
		// 优先级 0：主动袭击「非玩家」的可袭击生物。
		// 玩家交给本体鬼域的袭击规律（GhostEntity 每秒用 shouldAttackPlayer 判定），
		// 我们如果把玩家也抢成 getTarget，本体那条规律里的 `getTarget() != player`
		// 会直接失效 —— 这就是之前「袭击无效」的一半原因。
		this.targetSelector.add(0, new ActiveTargetGoal<>(
				this,
				LivingEntity.class,
				10,
				true,
				false,
				(Predicate<LivingEntity>) this::isValidCreatureTarget));
	}

	/** 目标选择器：只挑非玩家生物。 */
	private boolean isValidCreatureTarget(LivingEntity entity) {
		return !(entity instanceof PlayerEntity) && isValidTarget(entity);
	}

	/** 目标选择器的完整判定。 */
	private boolean isValidTarget(LivingEntity entity) {
		if (!canBeAttacked(entity)) {
			return false;
		}
		if (isSuppressed() || isDeadlocked()) {
			return false;
		}
		if (attackCooldown > 0) {
			return false;
		}
		// 只打鬼域内的目标
		if (this.squaredDistanceTo(entity) > DOMAIN_RADIUS * DOMAIN_RADIUS) {
			return false;
		}
		// 不攻击已经驾驭了无视鬼的玩家（自己人）
		if (entity instanceof PlayerEntity player && this.isTamer(player)) {
			return false;
		}
		return true;
	}

	/** 该玩家是否已经驾驭了无视鬼，避免打自己人。 */
	private boolean isTamer(PlayerEntity player) {
		try {
			var api = he.ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, he.ExistenceOrNothingness.WUSHI_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(PlayerEntity player) {
		return isValidTarget(player);
	}

	/**
	 * 1.20.70：野生无视鬼有自己的黑域（smfs {@code ghostDomainLevel = 1}），
	 * 服务端每 20 tick 把等级写进 guiyu 的实体等级表（guiyu 自己不会读 smfs 字段；
	 * 不写的话 guiyu 按默认 3.0 处理，1 级域反而压过玩家 2 级无视域）。
	 */
	@Override
	public void tick() {
		super.tick();
		if (!this.getWorld().isClient() && this.age % 20 == 0) {
			GuiyuDomainCompat.syncGhostEntityTier(this, this.getGhostDomainLevel());
		}
	}

	@Override
	public void onRemoved() {
		GuiyuDomainCompat.clearGhostEntityTier(this);
		super.onRemoved();
	}
}
