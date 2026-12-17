package he.entity;

import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.GhostAiProfile;
import com.xie.smfs.manager.GhostAiProfileRegistry;
import com.xie.smfs.registry.ModEffects;
import com.xie.smfs.util.GhostUtils;
import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.entity.ai.GuiXiangDomainGoal;
import he.entity.ai.GuiXiangMimicGoal;
import he.skill.GuiXiangState;
import he.spawn.ZhangHeWorldState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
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
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.List;

/**
 * 野生鬼相实体。
 *
 * <p>它不是玩家驾驭物，也不是新的鬼类型；它就是 {@code guixiang_ghost} 的
 * 野生形态。白板阶段只会爪击和红域，化相时先追溯目标鬼实体：
 * <ul>
 *   <li>有实体：复制它 60% 的最大灵异/伤害/抗性/复苏，并挂它的
 *       {@link GhostAiProfile}（领域、击杀规则、onTick/onAttackHit/onHurt）；</li>
 *   <li>没有实体：退回目标驾驭物的 60% 面板；</li>
 *   <li>无论哪条路，都不复制玩家驾驭物的主动技能。</li>
 * </ul>
 *
 * <p>“优先按化相来的鬼的 AI 做，然后继续判定鬼相的”落在两处：
 * {@link #getCarriedGhostTypes()} 让本体先跑目标鬼的 profile；
 * {@link #shouldAttackPlayer(PlayerEntity)} 先问目标 profile，再回落到鬼相自己的红域判定。
 *
 * @author 长河
 * @license MIT
 */
public class GuiXiangEntity extends GhostEntity {

	private static final TrackedData<Integer> STAGE =
			DataTracker.registerData(GuiXiangEntity.class, TrackedDataHandlerRegistry.INTEGER);

	private static final int MIMIC_DURATION_TICKS = 20 * 20;
	private static final int MIMIC_COOLDOWN_TICKS = 45 * 20;
	private static final int WEAK_LOCK_TICKS = 30 * 20;
	private static final int SPAWN_LOCK_TICKS = 20 * 3;

	private final int baseMaxSpiritualStrength;
	private final int baseSpiritualDamage;
	private final int baseSpiritualResistance;
	private final float baseRecoveryFactor;

	private String mimicType;
	private int mimicTicks;
	private int mimicCooldown;
	private int weakLockTicks;
	private int spawnLockTicks = SPAWN_LOCK_TICKS;
	private int domainBurstCooldown;

	private int mimicBonusMax;
	private int mimicBonusDamage;
	private int mimicBonusResistance;
	private float mimicBonusRecovery;

	private BlockPos schoolPos;

	public GuiXiangEntity(EntityType<? extends GuiXiangEntity> type, World world) {
		super(type, world, true, 5, 96.0D, 'A', 3200, 180, 120, 0.50F);
		this.baseMaxSpiritualStrength = this.getMaxSpiritualStrength();
		this.baseSpiritualDamage = this.getSpiritualDamage();
		this.baseSpiritualResistance = this.getSpiritualResistance();
		this.baseRecoveryFactor = this.getRecoveryFactor();
		this.ghostLevel = 5;
		this.setPersistent();
		this.setCustomName(Text.literal("§4鬼相"));
		this.setCustomNameVisible(true);
	}

	@Override
	protected void initDataTracker() {
		super.initDataTracker();
		this.dataTracker.startTracking(STAGE, 0);
	}

	@Override
	protected void initGoals() {
		super.initGoals();
		// 无控制位：让本体原来的近战/游荡仍然跑，化相管理器只做状态推进。
		this.goalSelector.add(0, new GuiXiangMimicGoal(this));
		this.goalSelector.add(4, new GuiXiangDomainGoal(this));
	}

	@Override
	public void tick() {
		super.tick();
		if (this.getWorld().isClient) {
			return;
		}

		if (this.spawnLockTicks > 0) {
			this.spawnLockTicks--;
			this.setMovementDisabled(true);
			if (this.spawnLockTicks == 0) {
				this.setMovementDisabled(false);
			}
		}

		if (this.weakLockTicks > 0) {
			this.weakLockTicks--;
		}

		this.updateStage();

		if (this.age % 20 == 0) {
			GuiyuDomainCompat.setEntityTier(this.getUuid(), 5.0F);
		}
	}

	/**
	 * 鬼相自己的虚弱锁：出生 100 强度锁 30 秒；之后按本体 0.50 复苏回 640 才解除 deadlock。
	 */
	@Override
	public void setSpiritualStrength(int strength) {
		if (this.weakLockTicks > 0 && strength > 100) {
			strength = 100;
		}
		super.setSpiritualStrength(strength);
		if (strength <= 100 && this.weakLockTicks <= 0 && !this.isDeadlocked()) {
			this.weakLockTicks = WEAK_LOCK_TICKS;
			this.setDeadlocked(true);
		}
	}

	private void updateStage() {
		int strength = this.getSpiritualStrength();
		int stage = strength >= 2000 ? 2 : strength >= 800 ? 1 : 0;
		if (stage != this.getStage()) {
			this.dataTracker.set(STAGE, stage);
			this.applyStats();
		}
	}

	private void applyStats() {
		int stage = this.getStage();
		double stageDamage = switch (stage) {
			case 2 -> 280.0D;
			case 1 -> 220.0D;
			default -> 180.0D;
		};
		double stageResistance = switch (stage) {
			case 2 -> 100.0D;
			case 1 -> 140.0D;
			default -> 120.0D;
		};

		this.setMaxSpiritualStrength(this.baseMaxSpiritualStrength + this.mimicBonusMax);
		this.setSpiritualDamage((int) Math.round(stageDamage + this.mimicBonusDamage));
		this.setSpiritualResistance((int) Math.round(stageResistance + this.mimicBonusResistance));
		this.setRecoveryFactor(this.baseRecoveryFactor + this.mimicBonusRecovery);
		this.setGhostDomainRadius(stage >= 2 ? 128.0F : 96.0F);

		if (this.getSpiritualStrength() > this.getMaxSpiritualStrength()) {
			this.setSpiritualStrength(this.getMaxSpiritualStrength());
		}
	}

	public void tickMimic() {
		if (this.mimicTicks > 0) {
			this.mimicTicks--;
			if (this.mimicTicks <= 0) {
				this.endMimic();
			}
			return;
		}
		if (this.mimicCooldown > 0) {
			this.mimicCooldown--;
			return;
		}
		if (this.spawnLockTicks > 0
				|| this.isSuppressed()
				|| this.isDeadlocked()
				|| this.getSpiritualStrength() < 400
				|| !(this.getWorld() instanceof ServerWorld serverWorld)) {
			return;
		}

		ServerPlayerEntity target = this.findMimicTarget(serverWorld);
		if (target == null) {
			return;
		}
		String type = GuiXiangState.rawMainGhostType(target);
		if (type == null || GuiXiangState.isForbiddenMimic(type)) {
			return;
		}
		this.startMimic(type);
	}

	private ServerPlayerEntity findMimicTarget(ServerWorld world) {
		ServerPlayerEntity best = null;
		double bestDistance = 32.0D * 32.0D;
		for (ServerPlayerEntity player : world.getPlayers()) {
			if (player.isCreative() || player.isSpectator() || !player.isAlive()) {
				continue;
			}
			double distance = player.squaredDistanceTo(this);
			if (distance > bestDistance) {
				continue;
			}
			String type = GuiXiangState.rawMainGhostType(player);
			if (type == null
					|| ExistenceOrNothingness.GUIXIANG_GHOST.equals(type)
					|| ExistenceOrNothingness.GODHEAD_GHOST.equals(type)
					|| GuiXiangState.isForbiddenMimic(type)) {
				continue;
			}
			best = player;
			bestDistance = distance;
		}
		return best;
	}

	private void startMimic(String type) {
		BaseGhostEyeItem item = GuiXiangState.itemFor(type);
		GhostEntity template = null;
		try {
			template = GhostUtils.createGhostEntityByType(type, this.getWorld());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 鬼相化相追溯实体失败: {}", ExistenceOrNothingness.MOD_ID, type, t);
		}

		int bonusMax;
		int bonusDamage;
		int bonusResistance;
		float bonusRecovery;

		if (template != null) {
			// 有实体：只取 60% 数值 + 它的 AI profile，不复制玩家驾驭物技能。
			bonusMax = Math.round(template.getMaxSpiritualStrength() * 0.6F);
			bonusDamage = Math.round(template.getSpiritualDamage() * 0.6F);
			bonusResistance = Math.round(template.getSpiritualResistance() * 0.6F);
			bonusRecovery = template.getRecoveryFactor() * 0.6F;
		} else if (item != null) {
			// 没有实体：退回玩家驾驭物 60% 面板。
			bonusMax = Math.round(item.getMaxSpiritBonus() * 0.6F);
			bonusDamage = Math.round(item.getSpiritDamageBonus() * 0.6F);
			bonusResistance = Math.round(item.getSpiritResistanceBonus() * 0.6F);
			bonusRecovery = (float) (item.getRevivalFactor() * 0.6D);
		} else {
			return;
		}

		this.mimicType = type;
		this.mimicTicks = MIMIC_DURATION_TICKS;
		this.mimicCooldown = 0;
		this.mimicBonusMax = bonusMax;
		this.mimicBonusDamage = bonusDamage;
		this.mimicBonusResistance = bonusResistance;
		this.mimicBonusRecovery = bonusRecovery;
		this.applyStats();
		this.setCustomName(Text.literal("§4鬼相·" + GuiXiangState.displayName(type)));

		if (this.getWorld() instanceof ServerWorld serverWorld) {
			serverWorld.spawnParticles(ParticleTypes.SOUL,
					this.getX(), this.getY() + 1.0D, this.getZ(),
					24, 0.8D, 1.2D, 0.8D, 0.02D);
		}
	}

	private void endMimic() {
		this.mimicType = null;
		this.mimicTicks = 0;
		this.mimicCooldown = MIMIC_COOLDOWN_TICKS;
		this.mimicBonusMax = 0;
		this.mimicBonusDamage = 0;
		this.mimicBonusResistance = 0;
		this.mimicBonusRecovery = 0.0F;
		this.applyStats();
		this.setCustomName(Text.literal("§4鬼相"));
	}

	/**
	 * 出生前 3 秒只做“复苏硬直”：不攻击、不移动，也不让黄金容器把它当成可封印的死机状态。
	 * 3 秒后恢复本体 deadlock 语义，强度 100 时可以被黄金容器收走。
	 */
	@Override
	public boolean isDeadlocked() {
		if (this.spawnLockTicks > 0) {
			return false;
		}
		return super.isDeadlocked();
	}

	/**
	 * 本体 profile 的第一个入口：目标鬼的 onTick / onAttackHit / onHurt 会先跑。
	 */
	@Override
	protected List<String> getCarriedGhostTypes() {
		return this.mimicType == null ? List.of() : List.of(this.mimicType);
	}

	/**
	 * 本体 profile 的第二个入口：先问目标鬼 AI，再判定鬼相自己的红域。
	 */
	@Override
	public boolean shouldAttackPlayer(PlayerEntity player) {
		if (this.spawnLockTicks > 0 || this.isSuppressed() || this.isDeadlocked()) {
			return false;
		}
		if (this.mimicType != null) {
			GhostAiProfile profile = GhostAiProfileRegistry.get(this.mimicType);
			if (profile != null && profile.shouldAttackPlayer(this, player)) {
				return true;
			}
		}
		if (player.isCreative() || player.isSpectator() || !player.isAlive() || player.isInvulnerable()) {
			return false;
		}
		double radius = this.getGhostDomainRadius();
		return this.squaredDistanceTo(player) <= radius * radius;
	}

	/**
	 * 红域本体效果。优先保留目标 profile 的红/黑域效果，再叠鬼相自己的红域压制。
	 */
	@Override
	protected void applyDefaultEffects(PlayerEntity player) {
		player.addStatusEffect(new StatusEffectInstance(
				ModEffects.RED_GHOST_DOMAIN_TARGET, 200,
				Math.max(0, this.getGhostDomainActualLevel() - 1), false, false));

		int stage = this.getStage();
		if (stage >= 1) {
			player.addStatusEffect(new StatusEffectInstance(
					StatusEffects.WEAKNESS, 120, stage >= 2 ? 1 : 0, false, false));
			player.addStatusEffect(new StatusEffectInstance(
					StatusEffects.SLOWNESS, 120, stage >= 2 ? 1 : 0, false, false));
		}
		if (stage >= 2) {
			player.addStatusEffect(new StatusEffectInstance(
					StatusEffects.DARKNESS, 160, 1, false, false));
		}
	}

	public void tickDomainBurst() {
		if (this.domainBurstCooldown > 0) {
			this.domainBurstCooldown--;
			return;
		}
		if (this.spawnLockTicks > 0 || this.isSuppressed() || this.isDeadlocked()) {
			return;
		}
		if (!(this.getWorld() instanceof ServerWorld serverWorld)) {
			return;
		}

		int stage = this.getStage();
		double radius = stage >= 2 ? 16.0D : stage == 1 ? 12.0D : 8.0D;
		int cooldown = stage >= 2 ? 30 * 20 : stage == 1 ? 25 * 20 : 20 * 20;

		boolean hit = false;
		for (PlayerEntity player : serverWorld.getPlayers()) {
			if (player.isCreative() || player.isSpectator() || !player.isAlive()) {
				continue;
			}
			if (player.squaredDistanceTo(this) > radius * radius) {
				continue;
			}
			if (this.shouldAttackPlayer(player)) {
				this.applyDefaultEffects(player);
				hit = true;
			}
		}

		if (hit) {
			serverWorld.spawnParticles(ParticleTypes.SOUL,
					this.getX(), this.getY() + 1.0D, this.getZ(),
					40, radius * 0.5D, 1.5D, radius * 0.5D, 0.04D);
			this.domainBurstCooldown = cooldown;
		}
	}

	public boolean isMimicking() {
		return this.mimicType != null;
	}

	public String getMimicType() {
		return this.mimicType;
	}

	public void setMimicTicks(int ticks) {
		this.mimicTicks = ticks;
	}

	public void setMimicCooldown(int ticks) {
		this.mimicCooldown = ticks;
	}

	/** 0 人相 / 1 鬼相 / 2 红相。 */
	public int getStage() {
		return this.dataTracker.get(STAGE);
	}

	public BlockPos getSchoolPos() {
		return this.schoolPos;
	}

	public void setSchoolPos(BlockPos schoolPos) {
		this.schoolPos = schoolPos;
	}

	@Override
	public void onRemoved() {
		Entity.RemovalReason reason = this.getRemovalReason();
		he.ExistenceOrNothingness.LOGGER.info(
				"[EON] GuiXiang.onRemoved reason={} schoolPos={} client={} removed={}",
				reason, this.schoolPos, this.getWorld().isClient, this.isRemoved());
		if (!this.getWorld().isClient
				&& this.schoolPos != null
				&& this.getWorld() instanceof ServerWorld serverWorld) {
			if (reason == Entity.RemovalReason.DISCARDED) {
				// 黄金容器封印走 discard：这是“被收走”，不是“被打死”。
				ZhangHeWorldState.markGhostGone(serverWorld, this.schoolPos, true);
				he.ExistenceOrNothingness.LOGGER.info(
						"[{}] 鬼相已被收走（黄金容器封印），位置 {}",
						he.ExistenceOrNothingness.MOD_ID, this.getBlockPos());
			} else if (reason == Entity.RemovalReason.KILLED) {
				ZhangHeWorldState.markGhostGone(serverWorld, this.schoolPos, false);
				he.ExistenceOrNothingness.LOGGER.info(
						"[{}] 鬼相已死亡，位置 {}",
						he.ExistenceOrNothingness.MOD_ID, this.getBlockPos());
			}
		}
		GuiyuDomainCompat.clearEntityTier(this.getUuid());
		super.onRemoved();
	}

	@Override
	public void writeCustomDataToNbt(NbtCompound nbt) {
		super.writeCustomDataToNbt(nbt);
		if (this.schoolPos != null) {
			nbt.putInt("SchoolX", this.schoolPos.getX());
			nbt.putInt("SchoolY", this.schoolPos.getY());
			nbt.putInt("SchoolZ", this.schoolPos.getZ());
		}
	}

	@Override
	public void readCustomDataFromNbt(NbtCompound nbt) {
		super.readCustomDataFromNbt(nbt);
		if (nbt.contains("SchoolX") && nbt.contains("SchoolY") && nbt.contains("SchoolZ")) {
			this.schoolPos = new BlockPos(
					nbt.getInt("SchoolX"), nbt.getInt("SchoolY"), nbt.getInt("SchoolZ"));
		}
	}
}
