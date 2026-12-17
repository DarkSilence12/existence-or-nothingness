package he.entity;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.god.GodRitual;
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
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.UUID;

/**
 * 神胎 —— 虚无神破境里那具「被记得的你」。
 *
 * <p>它不是一个新规则，而是把仪式里现成的几样东西拼起来：
 * 理论神格（名）+ 喂进去的五鬼（实）+ 三座碑的确认。它没有意识，
 * 所以按规则行动：追着仪式主、抢「此刻的你」、抹记录。
 *
 * <p>三幕数值按设计表 ×10（抗性 ×3）：
 * <pre>
 *   stage 0  40,000 / 600  / 300
 *   stage 1  60,000 / 750  / 400
 *   stage 2  90,000 / 900  / 550
 *   stage 3 120,000 / 1050 / 700   （无我之境，喂最后两只前）
 *   stage 4 150,000 / 1200 / 850   （五鬼归一完成）
 * </pre>
 *
 * @author 长河
 * @license MIT
 */
public class LegendEntity extends GhostEntity implements EchoAppearance {

	private static final int ATTACK_INTERVAL = 20;
	private static final int SPECIAL_INTERVAL = 120;
	private static final double TOUCH_RANGE = 3.6;
	private static final double CHASE_SPEED = 0.30;
	private static final double SEARCH_RADIUS = 48.0;

	private static final int[] STRENGTH = {40_000, 60_000, 90_000, 120_000, 150_000};
	private static final int[] RESISTANCE = {600, 750, 900, 1_050, 1_200};
	private static final int[] DAMAGE = {300, 400, 550, 700, 850};

	private static final TrackedData<String> TARGET_UUID =
			DataTracker.registerData(LegendEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<String> TARGET_NAME =
			DataTracker.registerData(LegendEntity.class, TrackedDataHandlerRegistry.STRING);

	private int attackCooldown;
	private int specialCooldown;
	private int deadTicks;
	private int stage;
	private boolean deadNotified;

	public LegendEntity(EntityType<? extends GhostEntity> type, World world) {
		super(type, world,
				/* hasGhostDomain       */ false,
				/* ghostDomainLevel     */ 0,
				/* ghostDomainRadius    */ 0.0,
				/* terrorLevel          */ 'S',
				/* maxSpiritualStrength */ STRENGTH[0],
				/* spiritualDamage      */ DAMAGE[0],
				/* spiritualResistance  */ RESISTANCE[0],
				/* recoveryFactor       */ 0.0f);
		this.ghostLevel = 10;
		this.attackCooldown = 20;
		this.specialCooldown = SPECIAL_INTERVAL;
		this.setPersistent();
		this.setSilent(false);
		this.setGhostBehaviorsEnabled(false);
		this.setKillingRulesEnabled(false);
		this.setEnableChaseAfterRule(false);

		setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, STRENGTH[0]);
		setAttribute(EntityAttributes.GENERIC_MOVEMENT_SPEED, CHASE_SPEED);
		setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, DAMAGE[0]);
		setAttribute(EntityAttributes.GENERIC_FOLLOW_RANGE, SEARCH_RADIUS);
		setAttribute(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE, 1.0);
	}

	public static DefaultAttributeContainer.Builder createAttributes() {
		return GhostEntity.createGhostAttributes()
				.add(EntityAttributes.GENERIC_MAX_HEALTH, STRENGTH[0])
				.add(EntityAttributes.GENERIC_MOVEMENT_SPEED, CHASE_SPEED)
				.add(EntityAttributes.GENERIC_ATTACK_DAMAGE, DAMAGE[0])
				.add(EntityAttributes.GENERIC_FOLLOW_RANGE, SEARCH_RADIUS)
				.add(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE, 1.0);
	}

	private void setAttribute(net.minecraft.entity.attribute.EntityAttribute attribute, double value) {
		var instance = this.getAttributeInstance(attribute);
		if (instance != null) {
			instance.setBaseValue(value);
		}
	}

	@Override
	protected void initGoals() {
		// 不用本体 AI：追击与出手由 tick 自己判，免得寻路把它带沟里
	}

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
	// 目标 / 阶段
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

	/** 0..4，对应设计表的五档。 */
	public void setStage(int value) {
		this.stage = MathHelper.clamp(value, 0, STRENGTH.length - 1);
		this.deadNotified = false;
		try {
			setDeadlocked(false);
			// 先抬上限，再写当前值：否则会被上一档的血量上限夹住
			setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, STRENGTH[this.stage]);
			setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, DAMAGE[this.stage]);
			setSpiritualResistance(RESISTANCE[this.stage]);
			setSpiritualDamage(DAMAGE[this.stage]);
			setSpiritualStrength(STRENGTH[this.stage]);
			setHealth(STRENGTH[this.stage]);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神胎阶段设置失败 stage={}",
					ExistenceOrNothingness.MOD_ID, this.stage, t);
		}
	}

	/** 刚完整 / 刚复活时给玩家一点叠层时间。 */
	public void grace() {
		this.attackCooldown = 100;
		this.specialCooldown = 200;
	}

	public int stage() {
		return stage;
	}

	// ------------------------------------------------------------------
	// tick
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
		if (this.specialCooldown > 0) {
			this.specialCooldown--;
		}

		// 强度归零：本体已经标了死机，这里停住并通知仪式
		if (this.isDeadlocked() || this.getSpiritualStrength() <= 0) {
			this.setVelocity(Vec3d.ZERO);
			if (!this.deadNotified) {
				this.deadNotified = true;
				GodRitual.onLegendDeadlocked(this);
			}
			this.deadTicks++;
			return;
		}
		this.deadTicks = 0;

		if (this.getWorld() instanceof ServerWorld world && this.age % 4 == 0) {
			world.spawnParticles(ParticleTypes.SOUL_FIRE_FLAME,
					this.getX(), this.getBodyY(0.6), this.getZ(), 2, 0.25, 0.5, 0.25, 0.01);
		}

		ServerPlayerEntity target = findTarget();
		if (target == null) {
			this.setVelocity(Vec3d.ZERO);
			return;
		}
		double dx = target.getX() - this.getX();
		double dz = target.getZ() - this.getZ();
		double dist = Math.sqrt(dx * dx + dz * dz);
		// 被墙卡住 / 拉太远：直接挪到目标旁边，免得被地形赖掉
		if (dist > 24.0 && this.age % 40 == 0) {
			this.teleport(target.getX() + 1.0, target.getY(), target.getZ() + 1.0);
			this.setVelocity(Vec3d.ZERO);
			return;
		}
		if (dist > TOUCH_RANGE) {
			this.setVelocity(dx / dist * CHASE_SPEED, this.getVelocity().y, dz / dist * CHASE_SPEED);
			this.velocityModified = true;
			float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
			this.setYaw(yaw);
			this.setHeadYaw(yaw);
			this.setBodyYaw(yaw);
		} else {
			this.setVelocity(Vec3d.ZERO);
			if (this.attackCooldown <= 0) {
				this.attackCooldown = ATTACK_INTERVAL;
				boolean hit = this.tryAttack(target);
				// 无我之境里伤害被维度取消，但「抹记录」照样要结算
				if (hit || GodRitual.inFinale()) {
					GodRitual.onLegendAttack(target, this);
				}
			}
		}

		if (this.specialCooldown <= 0) {
			this.specialCooldown = SPECIAL_INTERVAL;
			special(target);
		}
	}

	/** 每 6 秒：一次规则层面的事（失明 / 抹记录）。 */
	private void special(ServerPlayerEntity target) {
		try {
			if (GodRitual.inFinale()) {
				// 无我之境：不靠血量，靠抹记录
				GodRitual.onLegendErase(target);
			} else {
				target.addStatusEffect(new StatusEffectInstance(
						StatusEffects.BLINDNESS, 60, 0, false, false, false));
				target.addStatusEffect(new StatusEffectInstance(
						StatusEffects.SLOWNESS, 60, 1, false, false, false));
			}
			if (this.getWorld() instanceof ServerWorld world) {
				world.playSound(null, this.getX(), this.getY(), this.getZ(),
						net.minecraft.sound.SoundEvents.ENTITY_WARDEN_ROAR,
						net.minecraft.sound.SoundCategory.HOSTILE, 0.6f, 0.4f);
			}
		} catch (Throwable ignored) {
			// 目标刚好下线
		}
	}

	private ServerPlayerEntity findTarget() {
		UUID id = getTargetUuid();
		if (id == null || !(this.getWorld() instanceof ServerWorld world)) {
			return null;
		}
		try {
			PlayerEntity player = world.getPlayerByUuid(id);
			return player instanceof ServerPlayerEntity serverPlayer && serverPlayer.isAlive()
					? serverPlayer : null;
		} catch (Throwable ignored) {
			return null;
		}
	}

	// ------------------------------------------------------------------
	// NBT
	// ------------------------------------------------------------------

	@Override
	public void writeCustomDataToNbt(NbtCompound nbt) {
		super.writeCustomDataToNbt(nbt);
		nbt.putString("LegendTarget", this.dataTracker.get(TARGET_UUID));
		nbt.putString("LegendName", this.dataTracker.get(TARGET_NAME));
		nbt.putInt("LegendStage", stage);
	}

	@Override
	public void readCustomDataFromNbt(NbtCompound nbt) {
		super.readCustomDataFromNbt(nbt);
		if (nbt.contains("LegendTarget")) {
			this.dataTracker.set(TARGET_UUID, nbt.getString("LegendTarget"));
		}
		if (nbt.contains("LegendName")) {
			this.dataTracker.set(TARGET_NAME, nbt.getString("LegendName"));
		}
		if (nbt.contains("LegendStage")) {
			setStage(nbt.getInt("LegendStage"));
		}
	}

	/** 被仪式丢弃时不掉任何东西。 */
	@Override
	public boolean isPersistent() {
		return true;
	}

	@Override
	public boolean canImmediatelyDespawn(double distanceSquared) {
		return false;
	}

	/** 不让别的模组把它当成普通生物清掉。 */
	@Override
	public boolean isInvulnerableTo(net.minecraft.entity.damage.DamageSource source) {
		if (source.getAttacker() instanceof ServerPlayerEntity player
				&& GodRitual.isRitualOwner(player)) {
			return false;
		}
		return true;
	}
}
