package he.entity;

import he.ExistenceOrNothingness;
import he.skill.WuxingAttackRules;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.registry.ModEffects;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.ActiveTargetGoal;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.function.Predicate;

/**
 * 无形鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li><b>鬼域：无</b> —— 父类构造传 {@code hasGhostDomain = false}，
 *       不开任何鬼域、不参与鬼域 / 双鬼飞行。</li>
 *   <li>强度 3800 / 抗性 200 / 力量 150 / 复苏因子 0.4，恐怖等级 A。</li>
 *   <li><b>袭击一切有形之物</b>：判定统一走 {@link WuxingAttackRules#hasForm}。</li>
 *   <li><b>被沉寂以后能力依旧可用</b>：{@link #canHaveStatusEffect} 直接拒绝
 *       本体 {@code smfs:silence}，所以无念鬼的沉寂、沉寂药水、鬼差都压不住它。</li>
 *   <li>每次命中都会「抹去自我身形、放逐自身」：隐形 1 秒并向后位移 3 格。</li>
 *   <li>不袭击已经驾驭无形鬼的玩家（自己人）。</li>
 * </ul>
 *
 * <h2>实现说明</h2>
 * 只覆写判定逻辑，<b>不重复添加 {@code MeleeAttackGoal}</b> —— 父类
 * {@code initGoals()} 已装配近战 AI，重复添加会导致双倍攻击。
 *
 * @author 长河
 * @license MIT
 */
public class WuxingGhostEntity extends GhostEntity {

	/** 无鬼域，所以用索敌半径代替鬼域半径。 */
	public static final double ATTACK_RADIUS = 24.0;

	/** 命中后隐形多少 tick。 */
	private static final int VANISH_TICKS = 20;

	/** 命中后自身被放逐多少格。 */
	private static final double VANISH_DISTANCE = 3.0;

	private int vanishTicks;

	public WuxingGhostEntity(EntityType<? extends GhostEntity> entityType, World world) {
		super(
				entityType,
				world,
				/* hasGhostDomain       */ false,
				/* ghostDomainLevel     */ 0,
				/* ghostDomainRadius    */ 0.0,
				/* terrorLevel          */ 'A',
				/* maxSpiritualStrength */ 3800,
				/* spiritualDamage      */ 150,
				/* spiritualResistance  */ 200,
				/* recoveryFactor       */ 0.4f
		);
		this.ghostLevel = 7;
		this.attackCooldown = 20;

		setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, 3800.0);
		setAttribute(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.30);
		setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, 150.0);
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
		// 优先级 0：主动袭击「有形」的非玩家生物（含其它厉鬼）。
		// 玩家交给父类每秒一次的 shouldAttackPlayer 判定。
		this.targetSelector.add(0, new ActiveTargetGoal<>(
				this,
				LivingEntity.class,
				10,
				true,
				false,
				(Predicate<LivingEntity>) this::isValidCreatureTarget));
	}

	/**
	 * 「被沉寂以后，该鬼能力依旧可用」—— 无形鬼没有形体可以被沉寂压住。
	 *
	 * <p>本体沉寂效果对厉鬼是「压制 + 关鬼域 + 停击杀规则」；这里直接拒绝
	 * {@code smfs:silence}，任何来源（无念鬼的沉寂、沉寂药水、鬼差、鬼湖）都挂不上。
	 */
	@Override
	public boolean canHaveStatusEffect(StatusEffectInstance effect) {
		if (effect != null && effect.getEffectType() == ModEffects.SILENCE) {
			return false;
		}
		return super.canHaveStatusEffect(effect);
	}

	/** 目标选择器：只挑非玩家生物。 */
	private boolean isValidCreatureTarget(LivingEntity entity) {
		return !(entity instanceof PlayerEntity) && isValidTarget(entity);
	}

	/** 目标选择器的完整判定。 */
	private boolean isValidTarget(LivingEntity entity) {
		if (!WuxingAttackRules.canWildAttack(entity)) {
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
			if (!WuxingAttackRules.canWildAttackPlayer(player)) {
				return false;
			}
			// 不攻击已经驾驭无形鬼的玩家（自己人）
			if (isTamer(player)) {
				return false;
			}
		}
		return true;
	}

	/** 该玩家是否已经驾驭了无形鬼，避免打自己人。 */
	private boolean isTamer(PlayerEntity player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUXING_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(PlayerEntity player) {
		return isValidTarget(player);
	}

	/**
	 * 命中：抹去自我身形，放逐自身。
	 *
	 * <p>隐形 {@link #VANISH_TICKS} tick，并沿「目标 → 自己」方向位移
	 * {@link #VANISH_DISTANCE} 格，落点被挡住就逐格回退。
	 */
	@Override
	protected void onGhostAttackHit(LivingEntity target) {
		super.onGhostAttackHit(target);
		if (this.getWorld().isClient() || target == null) {
			return;
		}
		Vec3d away = new Vec3d(
				this.getX() - target.getX(), 0.0, this.getZ() - target.getZ());
		if (away.lengthSquared() < 1.0e-4) {
			away = this.getRotationVec(1.0f).multiply(-1.0);
		}
		away = away.normalize().multiply(VANISH_DISTANCE);
		banishSelf(away.x, away.z);

		this.setInvisible(true);
		this.vanishTicks = VANISH_TICKS;

		if (this.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(ParticleTypes.SQUID_INK,
					this.getX(), this.getBodyY(0.5), this.getZ(),
					32, 0.4, 0.8, 0.4, 0.03);
		}
	}

	private void banishSelf(double dx, double dz) {
		for (double scale = 1.0; scale >= 0.34; scale -= 0.33) {
			double x = this.getX() + dx * scale;
			double z = this.getZ() + dz * scale;
			Box box = this.getBoundingBox().offset(x - this.getX(), 0.0, z - this.getZ());
			if (this.getWorld().isSpaceEmpty(this, box)) {
				this.requestTeleport(x, this.getY(), z);
				return;
			}
		}
	}

	@Override
	public void tick() {
		super.tick();
		if (this.getWorld().isClient() || this.vanishTicks <= 0) {
			return;
		}
		this.vanishTicks--;
		if (this.vanishTicks == 0) {
			this.setInvisible(false);
			if (this.getWorld() instanceof ServerWorld world) {
				world.spawnParticles(ParticleTypes.SQUID_INK,
						this.getX(), this.getBodyY(0.5), this.getZ(),
						16, 0.3, 0.6, 0.3, 0.02);
			}
		}
	}
}
