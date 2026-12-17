package he.entity;

import he.bell.BellEcho;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.UUID;

/**
 * 「意识残响」——我们自己实现的全新实体，一比一复刻原主本尊的外观。
 *
 * <p>为什么不用本体的 {@code PlayerGhostEntity}：
 * <ul>
 *   <li>它带本体的鬼逻辑（灵异强度、鬼域、鬼槽、AI），不是纯粹的“人形影子”；</li>
 *   <li>它的 {@code damage} 完全覆写，Fabric 的 {@code ALLOW_DAMAGE} 不会触发，
 *       隔着残响传伤害只能再写 mixin；</li>
 *   <li>它的渲染器固定 0.5 倍缩放、不画盔甲和手持物。</li>
 * </ul>
 *
 * <p>本实体只做三件事：站着、被看见、被打。它的外观（皮肤 UUID、名字、装备、
 * 姿势）在召唤时从本尊快照复制；AI 关闭、无重力、不移动、不会攻击。
 *
 * @author 长河
 * @license MIT
 */
public class EchoEntity extends PathAwareEntity implements EchoAppearance {

	private static final TrackedData<String> TARGET_UUID =
			DataTracker.registerData(EchoEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<String> TARGET_NAME =
			DataTracker.registerData(EchoEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<Boolean> FORWARD_DAMAGE =
			DataTracker.registerData(EchoEntity.class, TrackedDataHandlerRegistry.BOOLEAN);

	public EchoEntity(EntityType<? extends EchoEntity> type, World world) {
		super(type, world);
		this.setNoGravity(true);
		this.setPersistent();
		this.setSilent(true);
	}

	public static DefaultAttributeContainer.Builder createEchoAttributes() {
		return PathAwareEntity.createMobAttributes()
				.add(EntityAttributes.GENERIC_MAX_HEALTH, 100.0D)
				.add(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.0D)
				.add(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE, 1.0D);
	}

	@Override
	protected void initDataTracker() {
		super.initDataTracker();
		this.dataTracker.startTracking(TARGET_UUID, "");
		this.dataTracker.startTracking(TARGET_NAME, "");
		this.dataTracker.startTracking(FORWARD_DAMAGE, true);
	}

	@Override
	protected void initGoals() {
		// 静止影子：没有任何 AI 目标
	}

	@Override
	public void tick() {
		super.tick();
		if (!this.getWorld().isClient && this.isStaticEcho()) {
			this.setVelocity(Vec3d.ZERO);
			this.setAiDisabled(true);
		}
	}

	/** 是不是「站着不动的影子」。 */
	protected boolean isStaticEcho() {
		return true;
	}

	/**
	 * 挨打时要不要把伤害传导给本尊。
	 *
	 * <p>无我之境里的拦路残影是真正的 {@code GhostEntity}（灵异强度），
	 * 不再走这套回声伤害流程，所以这里只在死档点虚影 / 意识残响上生效。
	 */
	protected boolean forwardsEchoDamage() {
		return true;
	}

	/**
	 * 残响挨打：先把伤害传给本尊，再走正常受伤流程。
	 *
	 * <p>必须放在 {@code damage} 里，不能只挂 {@code ALLOW_DAMAGE}——
	 * 那个事件有人先返回 false 就会短路，后面的监听器直接不执行。
	 */
	@Override
	public boolean damage(DamageSource source, float amount) {
		if (!this.getWorld().isClient && this.forwardsEchoDamage()
				&& this.dataTracker.get(FORWARD_DAMAGE)) {
			BellEcho.forwardEchoDamage(this, source, amount);
		}
		return super.damage(source, amount);
	}

	/** 记忆本体只要像玩家一样站着挨打，伤害不要传给现实里的施术者。 */
	public void setForwardDamage(boolean forward) {
		this.dataTracker.set(FORWARD_DAMAGE, forward);
	}

	@Override
	public boolean isPushable() {
		return false;
	}

	/** 召唤时复制本尊的装备；之后固定不变。 */
	public void copyEquipmentFrom(PlayerEntity player) {
		if (player == null) {
			return;
		}
		for (EquipmentSlot slot : new EquipmentSlot[]{
				EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
				EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
			ItemStack stack = player.getEquippedStack(slot);
			this.equipStack(slot, stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
		}
	}

	public void setTargetPlayer(UUID uuid, String name) {
		this.dataTracker.set(TARGET_UUID, uuid == null ? "" : uuid.toString());
		this.dataTracker.set(TARGET_NAME, name == null ? "" : name);
	}

	public UUID getTargetUuid() {
		try {
			String value = this.dataTracker.get(TARGET_UUID);
			return value == null || value.isEmpty() ? null : UUID.fromString(value);
		} catch (Throwable ignored) {
			return null;
		}
	}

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
}
