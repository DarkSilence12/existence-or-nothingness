package he.entity;

import com.xie.smfs.entity.GhostEntity;
import he.ritual.AnomalyEffects;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.UUID;

/**
 * 无我残影 —— 活人来无我之境捞人时挡路的六只影子。
 *
 * <h2>它是「鬼」，不是六只血包</h2>
 * <p>继承本体的 {@link GhostEntity}：
 * <ul>
 *   <li>有<b>灵异强度</b>（{@link #MAX_SPIRIT_STRENGTH}）和<b>灵异抗性</b>
 *       （{@link #SPIRIT_RESISTANCE}），普通刀剑砍上去不掉强度，只有灵异武器 / 灵异技能
 *       （{@code GhostEntity#handleSkillSpiritDamage}）能削它；</li>
 *   <li>它的攻击走本体的鬼攻击链路（{@code tryAttack → handleSpiritDamage}），
 *       打出的是<b>灵异伤害</b>，按玩家的灵异抗性结算；</li>
 *   <li>强度归零 → 本体把它标成「死机」，这里再让它散掉。</li>
 * </ul>
 *
 * <p>移动仍然是自己的：不用本体 AI（寻路会把影子带进桥的断口），
 * 直接浮空追最近的活人 —— 中距离会扑一下，贴脸挂失明 / 缓慢 III 并往回拽。
 *
 * <p>外观仍是玩家模型（{@link EchoAppearance}），和死档点虚影同一套渲染器。
 *
 * @author 长河
 * @license MIT
 */
public class WuwoEchoEntity extends GhostEntity implements EchoAppearance {

	/** 灵异强度：玩家要打掉这么多强度，它才会死机。 */
	public static final int MAX_SPIRIT_STRENGTH = 1500;

	/** 灵异力量：一次贴脸攻击的灵异伤害基数。 */
	public static final int SPIRIT_DAMAGE = 24;

	/** 灵异抗性：挡玩家灵异攻击用。 */
	public static final int SPIRIT_RESISTANCE = 200;

	/** 索敌半径。 */
	private static final double SEARCH_RADIUS = 32.0;

	/** 贴脸判定距离。 */
	private static final double TOUCH_RANGE = 3.0;

	/** 攻击间隔。 */
	private static final int ATTACK_INTERVAL = 15;

	/** 追击速度：比走路快、比疾跑慢，被缓慢 III 压住之后就甩不掉。 */
	private static final double CHASE_SPEED = 0.26;

	/** 扑击：中距离突然加速一小段。 */
	private static final double LUNGE_SPEED = 0.36;
	private static final double LUNGE_RANGE = 9.0;
	private static final int LUNGE_TICKS = 8;
	private static final int LUNGE_COOLDOWN = 80;

	/** 死机后多久消散（tick）。 */
	private static final int DEADLOCK_LINGER = 60;

	private static final TrackedData<String> TARGET_UUID =
			DataTracker.registerData(WuwoEchoEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<String> TARGET_NAME =
			DataTracker.registerData(WuwoEchoEntity.class, TrackedDataHandlerRegistry.STRING);

	private int attackCooldown;
	private int lungeTicks;
	private int lungeCooldown;
	private int deadTicks;

	public WuwoEchoEntity(EntityType<? extends GhostEntity> type, World world) {
		super(type, world,
				/* hasGhostDomain       */ false,
				/* ghostDomainLevel     */ 0,
				/* ghostDomainRadius    */ 0.0,
				/* terrorLevel          */ 'C',
				/* maxSpiritualStrength */ MAX_SPIRIT_STRENGTH,
				/* spiritualDamage      */ SPIRIT_DAMAGE,
				/* spiritualResistance  */ SPIRIT_RESISTANCE,
				/* recoveryFactor       */ 0.0f);
		this.ghostLevel = 6;
		this.attackCooldown = 20;
		this.setPersistent();
		this.setNoGravity(true);
		this.setSilent(false);
		// 关掉本体的自动索敌 / 追杀规则：追击和出手由 tick 自己判
		this.setGhostBehaviorsEnabled(false);
		this.setKillingRulesEnabled(false);
		this.setEnableChaseAfterRule(false);

		setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, MAX_SPIRIT_STRENGTH);
		setAttribute(EntityAttributes.GENERIC_MOVEMENT_SPEED, CHASE_SPEED);
		setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, SPIRIT_DAMAGE);
		setAttribute(EntityAttributes.GENERIC_FOLLOW_RANGE, SEARCH_RADIUS);
		setAttribute(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE, 1.0);
	}

	public static DefaultAttributeContainer.Builder createAttributes() {
		return GhostEntity.createGhostAttributes()
				.add(EntityAttributes.GENERIC_MAX_HEALTH, MAX_SPIRIT_STRENGTH)
				.add(EntityAttributes.GENERIC_MOVEMENT_SPEED, CHASE_SPEED)
				.add(EntityAttributes.GENERIC_ATTACK_DAMAGE, SPIRIT_DAMAGE)
				.add(EntityAttributes.GENERIC_FOLLOW_RANGE, SEARCH_RADIUS)
				.add(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE, 1.0);
	}

	private void setAttribute(net.minecraft.entity.attribute.EntityAttribute attribute, double value) {
		var instance = this.getAttributeInstance(attribute);
		if (instance != null) {
			instance.setBaseValue(value);
		}
	}

	/**
	 * 不用本体 AI：本体的 MeleeAttackGoal / 游荡 / 索敌全部不要。
	 *
	 * <p>残影是浮空追人的，寻路会把它往桥的断口里带；这里留空，
	 * 移动和攻击完全由 {@link #tick()} 负责。
	 */
	@Override
	protected void initGoals() {
	}

	/** 关掉本体 tick 里的自动出手；真正的攻击在 {@link #tick()} 里调 {@code tryAttack}。 */
	@Override
	public boolean shouldAttackPlayer(PlayerEntity player) {
		return false;
	}

	@Override
	protected void initDataTracker() {
		super.initDataTracker();
		this.dataTracker.startTracking(TARGET_UUID, "");
		this.dataTracker.startTracking(TARGET_NAME, "");
	}

	// ------------------------------------------------------------------
	// 残影外观
	// ------------------------------------------------------------------

	public void setTargetPlayer(UUID uuid, String name) {
		this.dataTracker.set(TARGET_UUID, uuid == null ? "" : uuid.toString());
		this.dataTracker.set(TARGET_NAME, name == null ? "" : name);
	}

	@Override
	public UUID getTargetUuid() {
		try {
			String value = this.dataTracker.get(TARGET_UUID);
			return value == null || value.isEmpty() ? null : UUID.fromString(value);
		} catch (Throwable ignored) {
			return null;
		}
	}

	@Override
	public String getTargetName() {
		String value = this.dataTracker.get(TARGET_NAME);
		return value == null ? "" : value;
	}

	@Override
	public void writeCustomDataToNbt(NbtCompound nbt) {
		super.writeCustomDataToNbt(nbt);
		nbt.putString("EchoTarget", this.dataTracker.get(TARGET_UUID));
		nbt.putString("EchoName", this.dataTracker.get(TARGET_NAME));
	}

	@Override
	public void readCustomDataFromNbt(NbtCompound nbt) {
		super.readCustomDataFromNbt(nbt);
		if (nbt.contains("EchoTarget")) {
			this.dataTracker.set(TARGET_UUID, nbt.getString("EchoTarget"));
		}
		if (nbt.contains("EchoName")) {
			this.dataTracker.set(TARGET_NAME, nbt.getString("EchoName"));
		}
	}

	// ------------------------------------------------------------------
	// tick：追击 / 扑击 / 灵异攻击 / 死机消散
	// ------------------------------------------------------------------

	@Override
	public void tick() {
		super.tick();
		if (this.getWorld().isClient) {
			return;
		}
		if (this.attackCooldown > 0) {
			this.attackCooldown--;
		}
		if (this.lungeCooldown > 0) {
			this.lungeCooldown--;
		}
		if (this.lungeTicks > 0) {
			this.lungeTicks--;
		}

		// 灵异强度被打空：本体已经标了死机，这里停住并散掉
		if (this.isDeadlocked()) {
			this.setVelocity(Vec3d.ZERO);
			if (this.deadTicks == 0) {
				dieAway();
			}
			this.deadTicks++;
			if (this.deadTicks >= DEADLOCK_LINGER) {
				this.remove(Entity.RemovalReason.DISCARDED);
			}
			return;
		}
		this.deadTicks = 0;

		// 被沉寂 / 钉死：不动、不出手，但还占着路
		if (this.isSuppressed()) {
			this.setVelocity(Vec3d.ZERO);
			return;
		}

		if (this.getWorld() instanceof ServerWorld world && this.age % 4 == 0) {
			world.spawnParticles(ParticleTypes.SQUID_INK,
					this.getX(), this.getBodyY(0.6), this.getZ(), 2, 0.2, 0.4, 0.2, 0.01);
		}

		PlayerEntity target = findTarget();
		if (target == null) {
			this.setVelocity(Vec3d.ZERO);
			return;
		}
		double dx = target.getX() - this.getX();
		double dz = target.getZ() - this.getZ();
		double dist = Math.sqrt(dx * dx + dz * dz);
		if (dist > TOUCH_RANGE) {
			// 中距离扑一下：走路能甩开、疾跑也能，但被缓慢压住之后就会被扑上
			if (this.lungeTicks <= 0 && this.lungeCooldown <= 0 && dist <= LUNGE_RANGE) {
				this.lungeTicks = LUNGE_TICKS;
				this.lungeCooldown = LUNGE_COOLDOWN;
				if (this.getWorld() instanceof ServerWorld world) {
					world.playSound(null, this.getX(), this.getY(), this.getZ(),
							net.minecraft.sound.SoundEvents.ENTITY_VEX_CHARGE,
							net.minecraft.sound.SoundCategory.HOSTILE, 0.8f, 0.6f);
				}
			}
			double speed = this.lungeTicks > 0 ? LUNGE_SPEED : CHASE_SPEED;
			this.setVelocity(dx / dist * speed, 0, dz / dist * speed);
			this.velocityModified = true;
			float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
			this.setYaw(yaw);
			this.setHeadYaw(yaw);
			this.setBodyYaw(yaw);
		} else {
			this.setVelocity(Vec3d.ZERO);
			if (this.attackCooldown <= 0) {
				this.attackCooldown = ATTACK_INTERVAL;
				// 本体的鬼攻击：对玩家走 handleSpiritDamage（灵异伤害 + 灵异抗性）
				if (this.tryAttack(target)) {
					touchEffects(target);
				}
			}
		}
	}

	/** 贴脸附加：失明 / 缓慢 III / 往回拽 —— 灵异伤害之外的「拖时间」部分。 */
	private void touchEffects(PlayerEntity target) {
		target.addStatusEffect(new StatusEffectInstance(
				StatusEffects.BLINDNESS, 60, 0, false, false, false));
		target.addStatusEffect(new StatusEffectInstance(
				StatusEffects.SLOWNESS, 60, 2, false, false, false));
		Vec3d pull = new Vec3d(this.getX() - target.getX(), 0.0, this.getZ() - target.getZ());
		if (pull.lengthSquared() > 1.0E-4) {
			pull = pull.normalize().multiply(0.55);
			Vec3d velocity = target.getVelocity();
			target.setVelocity(velocity.x + pull.x, velocity.y + 0.05, velocity.z + pull.z);
			target.velocityModified = true;
		}
		if (this.getWorld() instanceof ServerWorld world) {
			world.playSound(null, target.getX(), target.getY(), target.getZ(),
					net.minecraft.sound.SoundEvents.ENTITY_WARDEN_HURT,
					net.minecraft.sound.SoundCategory.PLAYERS, 0.7f, 0.5f);
			world.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME,
					target.getX(), target.getBodyY(0.5), target.getZ(),
					10, 0.3, 0.5, 0.3, 0.02);
		}
	}

	/** 死机瞬间的表现：黑烟散开。 */
	private void dieAway() {
		if (this.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(ParticleTypes.SQUID_INK,
					this.getX(), this.getBodyY(0.5), this.getZ(), 40, 0.6, 0.9, 0.6, 0.02);
			world.spawnParticles(ParticleTypes.SOUL,
					this.getX(), this.getBodyY(0.5), this.getZ(), 12, 0.4, 0.8, 0.4, 0.01);
		}
	}

	private PlayerEntity findTarget() {
		if (!(this.getWorld() instanceof ServerWorld world)) {
			return null;
		}
		PlayerEntity nearest = null;
		double nearestSq = Double.MAX_VALUE;
		// 与原 getEntitiesByClass(…, expand(SEARCH_RADIUS)) 同一候选口径：玩家碰撞箱与扩展盒相交
		Box searchBox = this.getBoundingBox().expand(SEARCH_RADIUS);
		for (PlayerEntity player : world.getPlayers()) {
			// 只排除旁观：创造模式进无我之境也要被影子追，
			// 否则「进境测试」永远看不到残影扑人。残影只挂失明 / 缓慢 / 拽人，
			// 不会删档、不会清背包；出境的恢复路径是 /changhe wuwo restore。
			if (!player.isAlive() || player.isSpectator() || AnomalyEffects.isAnomaly(player)) {
				continue;
			}
			if (!searchBox.intersects(player.getBoundingBox())) {
				continue;
			}
			double sq = this.squaredDistanceTo(player);
			if (sq < nearestSq) {
				nearestSq = sq;
				nearest = player;
			}
		}
		return nearest;
	}

}
