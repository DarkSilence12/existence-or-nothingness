package he.entity;

import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.skill.WuwenAttackRules;
import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.ActiveTargetGoal;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.world.World;

import java.util.function.Predicate;

/**
 * 无闻鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li>鬼域：有（<b>不可飞行</b>）—— 父类提供鬼域，这里不设置任何飞行能力。</li>
 *   <li>强度 1000 / 力量 50 / 抗性 15 / 复苏因子 0.1。</li>
 *   <li><b>袭击一切可以听声之物</b>：目标存活、听得见、不是骷髅、不是盔甲架、
 *       不是同类厉鬼，就是攻击对象。</li>
 *   <li>目标主音量为 0、或身上有本体失聪药水效果时，不袭击。</li>
 *   <li>不袭击已经驾驭无闻鬼的玩家（自己人）。</li>
 * </ul>
 *
 * <h2>实现说明</h2>
 * 只覆写判定逻辑，<b>不重复添加 {@code MeleeAttackGoal}</b> —— 父类
 * {@code initGoals()} 已装配近战 AI，重复添加会导致双倍攻击。
 *
 * @author 长河
 * @license MIT
 */
public class WuwenGhostEntity extends GhostEntity {

	/** 鬼域半径，同时也是「透视 / 袭击 / 感受」的作用范围。 */
	public static final double DOMAIN_RADIUS = 32.0;

	public WuwenGhostEntity(EntityType<? extends GhostEntity> entityType, World world) {
		super(
				entityType,
				world,
				/* hasGhostDomain       */ true,
				/* ghostDomainLevel     */ 1,
				/* ghostDomainRadius    */ DOMAIN_RADIUS,
				/* terrorLevel          */ 'C',
				/* maxSpiritualStrength */ 1000,
				/* spiritualDamage      */ 50,
				/* spiritualResistance  */ 15,
				/* recoveryFactor       */ 0.1f
		);
		this.ghostLevel = 4;
		this.attackCooldown = 20;

		setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, 1000.0);
		setAttribute(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.25);
		setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, 50.0);
		setAttribute(EntityAttributes.GENERIC_FOLLOW_RANGE, DOMAIN_RADIUS);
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
		// 优先级 0：主动袭击「非玩家」的可袭击生物。
		// 玩家交给父类每秒一次的 shouldAttackPlayer 判定；
		// 如果把玩家也抢成 getTarget，父类那条规律会失效。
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
		if (!WuwenAttackRules.canWildAttack(entity)) {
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
		if (entity instanceof PlayerEntity player) {
			// 只排除旁观：创造模式也要吃断听（与 WuwenAttackRules#canWildAttackPlayer 口径一致）。
			if (player.isSpectator()) {
				return false;
			}
			// 不攻击已经驾驭无闻鬼的玩家（自己人）
			if (isTamer(player)) {
				return false;
			}
		}
		return true;
	}

	/** 该玩家是否已经驾驭了无闻鬼，避免打自己人。 */
	private boolean isTamer(PlayerEntity player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUWEN_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(PlayerEntity player) {
		return isValidTarget(player);
	}

	/**
	 * 1.20.70：野生无闻鬼有自己的黑域（smfs {@code ghostDomainLevel = 1}），
	 * 服务端每 20 tick 把等级写进 guiyu 的实体等级表（guiyu 自己不会读 smfs 字段；
	 * 不写的话 guiyu 按默认 3.0 处理，1 级域反而压过玩家 2 级无闻域）。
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
