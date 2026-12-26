package he.entity;

import com.xie.smfs.entity.GhostMasterEntity;
import com.xie.smfs.faction.PlayerFaction;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.ActiveTargetGoal;
import net.minecraft.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 张和：学校里的单鬼驭鬼者，鬼相的上一任持有者。
 *
 * <p>他不是新鬼，也不是鬼相本体。他只做四件事：
 * <ol>
 *   <li>固定刷在学校里，每个学校独立 50% 判定一次；</li>
 *   <li>只驾驭 {@code guixiang_ghost} 这一只鬼；</li>
 *   <li>按血量分四段，半鬼相 / 红相时提高伤害、抗性和移速；</li>
 *   <li>死亡后由 {@code ZhangHeDeathHandler} 按主模组规则爆出鬼相。</li>
 * </ol>
 *
 * <p>面板按李军对标：1000 生命 / 5000 灵异 / 80 伤害 / 155 抗性 / 0.08 复苏 /
 * 2 级 32 格。区别是李军友方绿域，张和是敌对红域。
 *
 * @author 长河
 * @license MIT
 */
public class ZhangHeEntity extends GhostMasterEntity {

	private static final TrackedData<Integer> STAGE =
			DataTracker.registerData(ZhangHeEntity.class, TrackedDataHandlerRegistry.INTEGER);

	private BlockPos schoolPos;
	private boolean deathHandled;

	public ZhangHeEntity(EntityType<? extends ZhangHeEntity> type, World world) {
		super(type, world);

		this.faction = PlayerFaction.FOLK_GHOST_MASTER;
		this.shouldFleeFromGhosts = false;
		this.shouldAttackPlayers = true;
		this.shouldProtectPlayers = false;
		this.shouldAttackGhostsNearPlayers = false;
		this.useShootOnLowHp = false;

		this.ghostDomainLevel = 2;
		this.ghostDomainRadius = 32.0D;
		this.spiritualStrength = 5000;
		this.spiritualDamage = 80;
		this.spiritualResistance = 155;
		this.recoveryFactor = 0.08F;

		this.setPersistent();
		this.setCustomName(Text.literal("§6驭鬼者·张和"));
		this.setCustomNameVisible(true);
	}

	@Override
	protected String getGhostMasterDisplayName() {
		return "驭鬼者·张和";
	}

	@Override
	protected void initDataTracker() {
		super.initDataTracker();
		this.dataTracker.startTracking(STAGE, 0);
	}

	@Override
	protected void initGoals() {
		super.initGoals();

		// 张和不玩金枪/末影珍珠，只保留近战、看向玩家和本体原有的弱玩家攻击。
		this.goalSelector.getGoals().removeIf(goal -> {
			String name = goal.getClass().getSimpleName();
			return "GhostMasterShootGoal".equals(name)
					|| "GhostMasterEnderPearlGoal".equals(name);
		});

		this.targetSelector.add(0, new ActiveTargetGoal<>(
				this, PlayerEntity.class, 10, true, false, this::isValidTarget));
		this.goalSelector.add(5, new MeleeAttackGoal(this, 1.15D, false));
	}

	private boolean isValidTarget(LivingEntity entity) {
		if (!(entity instanceof PlayerEntity player)) {
			return false;
		}
		return !player.isCreative()
				&& !player.isSpectator()
				&& player.isAlive()
				&& !player.isInvulnerable();
	}

	@Override
	public void kill() {
		// GhostMasterEntity 的 damage() 只放行金剑 / 金弹 / 灵异伤害，
		// /kill 和 P3 低血自尽的 outOfWorld 伤害会被直接取消，导致永远打不死。
		if (this.getWorld().isClient() || this.isDead()) {
			return;
		}
		this.setHealth(0.0F);
		this.onDeath(this.getDamageSources().outOfWorld());
	}

	@Override
	public void onDeath(DamageSource source) {
		// GhostMasterEntity 的死亡分支只认主模组实体；addon 张和必须在这里直调，
		// AFTER_DEATH 只做兜底，handleZhangHeDeath 内部用 deathHandled 去重。
		if (!this.getWorld().isClient()) {
			he.ExistenceOrNothingness.LOGGER.info(
					"[EON] 张和 onDeath 进入：hp={}/{} pos={} source={}",
					this.getHealth(), this.getMaxHealth(), this.getBlockPos(), source.getName());
			he.spawn.ZhangHeDeathHandler.handleZhangHeDeath(this);
		}
		super.onDeath(source);
	}

	@Override
	public void onRemoved() {
		if (!this.getWorld().isClient()) {
			he.ExistenceOrNothingness.LOGGER.info(
					"[EON] 张和被移除：reason={} pos={} dead={} hp={}",
					this.getRemovalReason(), this.getBlockPos(), this.isDead(), this.getHealth());
			he.compat.GuiyuDomainCompat.clearGhostEntityTier(this);
		}
		super.onRemoved();
	}

	@Override
	public void tick() {
		if (!this.getWorld().isClient() && this.age % 20 == 0
				&& he.ExistenceOrNothingness.LOGGER.isDebugEnabled()) {
			he.ExistenceOrNothingness.LOGGER.debug(
					"[EON] 张和 tick 起点 age={} hp={}/{} dead={} removed={}",
					this.age, this.getHealth(), this.getMaxHealth(), this.isDead(), this.isRemoved());
		}
		super.tick();
		if (this.getWorld().isClient) {
			return;
		}

		int newStage = stageForHealth();
		if (newStage != this.getStage()) {
			this.dataTracker.set(STAGE, newStage);
			applyStageStats(newStage);
		}

		// P3 末尾：血量 <15% 停止攻击，下一 tick 死亡。
		if (this.age % 20 == 0) {
			// 1.20.70：张和存活期的鬼域等级（2 级）写进 guiyu 实体等级表；
			// guiyu 不会读 smfs 的 ghostDomainLevel，不写就按默认 3.0 算。
			he.compat.GuiyuDomainCompat.syncGhostEntityTier(this, this.getGhostDomainLevel());
			if (he.ExistenceOrNothingness.LOGGER.isDebugEnabled()) {
				he.ExistenceOrNothingness.LOGGER.debug(
						"[EON] 张和 tick age={} hp={}/{} dead={} removed={}",
						this.age, this.getHealth(), this.getMaxHealth(), this.isDead(), this.isRemoved());
			}
		}
		if (this.getHealth() < this.getMaxHealth() * 0.15F && !this.isDead()) {
			this.setTarget(null);
			this.kill();
		}
	}

	private int stageForHealth() {
		float ratio = this.getMaxHealth() <= 0.0F ? 0.0F : this.getHealth() / this.getMaxHealth();
		if (ratio > 0.90F) {
			return 0;
		}
		if (ratio > 0.60F) {
			return 1;
		}
		if (ratio > 0.25F) {
			return 2;
		}
		return 3;
	}

	private void applyStageStats(int stage) {
		double damage;
		double resistance;
		double speed;
		switch (stage) {
			case 2 -> {
				damage = 96.0D;
				resistance = 186.0D;
				speed = 0.33D;
			}
			case 3 -> {
				damage = 112.0D;
				resistance = 124.0D;
				speed = 0.36D;
			}
			default -> {
				damage = 80.0D;
				resistance = 155.0D;
				speed = 0.30D;
			}
		}

		this.spiritualDamage = (int) damage;
		this.spiritualResistance = (int) resistance;
		this.setSpiritualDamage((int) damage);
		this.setSpiritualResistance((int) resistance);
		if (this.getAttributeInstance(EntityAttributes.GENERIC_ATTACK_DAMAGE) != null) {
			this.getAttributeInstance(EntityAttributes.GENERIC_ATTACK_DAMAGE).setBaseValue(damage);
		}
		if (this.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED) != null) {
			this.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED).setBaseValue(speed);
		}
	}

	/** 0 人相 / 1 人相临界 / 2 半鬼相 / 3 红相。 */
	public int getStage() {
		return this.dataTracker.get(STAGE);
	}

	public BlockPos getSchoolPos() {
		return this.schoolPos;
	}

	public void setSchoolPos(BlockPos schoolPos) {
		this.schoolPos = schoolPos;
	}

	/** @return true 表示这是第一次处理死亡，false 表示已经处理过。 */
	public boolean markDeathHandled() {
		if (this.deathHandled) {
			return false;
		}
		this.deathHandled = true;
		return true;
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
