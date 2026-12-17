package he.entity;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.bell.BellEcho;
import net.minecraft.entity.Entity;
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
import net.minecraft.util.math.MathHelper;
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

	/**
	 * 记忆回放体的通用命令标签：打在任何「只为演出、不该参与战斗结算」的实体上
	 * （含记忆世界的生物影子）。B 组的伤害/效果入口统一用 {@link #isMemoryReplay(Entity)} 跳过。
	 */
	public static final String REPLAY_TAG = "eon_memory_replay";

	private static final TrackedData<String> TARGET_UUID =
			DataTracker.registerData(EchoEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<String> TARGET_NAME =
			DataTracker.registerData(EchoEntity.class, TrackedDataHandlerRegistry.STRING);
	private static final TrackedData<Boolean> FORWARD_DAMAGE =
			DataTracker.registerData(EchoEntity.class, TrackedDataHandlerRegistry.BOOLEAN);
	/** 现实里的「本体壳」标记：DataTracker 同步 + NBT 持久化，读写档不丢。 */
	private static final TrackedData<Boolean> MEMORY_BODY =
			DataTracker.registerData(EchoEntity.class, TrackedDataHandlerRegistry.BOOLEAN);

	/** 服务端记录最近一次伤害的施害者（不持久化），用于区分玩家击杀与鬼/技能误伤。 */
	private transient Entity lastDamageAttacker;
	/** 最近一次 damage 调用是否把血量打到 <=0；setHealth(0)/kill 绕过 damage 时不会置位。 */
	private transient boolean lastDamageLethal;
	/**
	 * 本次 damage 栈内是否允许把血量写死（仅「真实玩家造成的伤害」为 true）。
	 * 只在 {@link #damage} 内部临时置位，try/finally 复位；不在栈内时本体壳的血量下限为 1。
	 */
	private transient boolean allowLethalHealth;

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
		this.dataTracker.startTracking(MEMORY_BODY, false);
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
		boolean result;
		boolean prevAllowLethal = this.allowLethalHealth;
		// 现实本体壳：只有真实玩家（含玩家弹射物）造成的伤害允许把它打到 0 血，
		// 其余来源（鬼技能 / 鬼域 AOE / 环境 / 无常鬼火等）由 setHealth 兜底夹在 [1, max]，
		// 结构上不可能出现「本体壳被打死」；玩家击杀仍可致死，走 20% 反噬分流。
		this.allowLethalHealth = prevAllowLethal
				|| (source != null && source.getAttacker() instanceof PlayerEntity);
		try {
			result = super.damage(source, amount);
		} finally {
			this.allowLethalHealth = prevAllowLethal;
		}
		// 仅服务端、且本次伤害真正生效（super 返回 true）才记录击杀归属：
		// 致死一击 super 仍返回 true（其内部同步走 onDeath）；实体已死后的同 tick 补刀会在
		// LivingEntity.damage 入口因 isDead() 直接返回 false，不会覆盖真正的击杀者。
		// setHealth(0) 绕过 damage（vanilla setHealth 只写 DataTracker，不调 onDeath），
		// lastDamageLethal 不置位，按非玩家来源处理，避免误判反噬。
		if (!this.getWorld().isClient && result) {
			this.lastDamageAttacker = source == null ? null : source.getAttacker();
			this.lastDamageLethal = this.getHealth() <= 0.0F;
		}
		return result;
	}

	/**
	 * 现实本体壳的血量硬保护：非玩家伤害栈内，任何来源（含直接 {@code setHealth(0)}、
	 * 状态效果、环境伤害、mod 内部置血）都只能写到 1，写不到 0 → 壳永远活着。
	 *
	 * <p>玩家造成的伤害在 {@link #damage} 内把 {@code allowLethalHealth} 置位，走原生写血，
	 * 致死时 {@link #wasKilledByPlayer()} 为 true，由 MemoryInvasion 做 20% 反噬分流。
	 *
	 * <p>只对 {@link #isMemoryBody()} 生效；普通残响 / 死档点虚影行为完全不变
	 * （它们本来就该能被正常打死）。{@code max<=0}/NaN 时不写，避免初始化期夹出 0。
	 */
	@Override
	public void setHealth(float health) {
		if (!this.getWorld().isClient && !this.allowLethalHealth && this.isMemoryBody()) {
			float max = this.getMaxHealth();
			if (max > 0.0F) {
				float value = Float.isNaN(health) ? 1.0F : health;
				health = MathHelper.clamp(value, 1.0F, max);
			}
		}
		super.setHealth(health);
	}

	/**
	 * 本体壳禁止被 {@code kill()} 移除：vanilla {@code kill()} 会先 {@code damage(genericKill)}
	 * （本类已夹血）再 {@code remove(KILLED)}，后半段直接让壳凭空消失，这里改成「只压到 1 血」。
	 *
	 * <p>呼叫 {@code discard()}（收尾清理）不走本方法，不受影响。
	 */
	@Override
	public void kill() {
		if (!this.getWorld().isClient && !this.allowLethalHealth && this.isMemoryBody()) {
			this.setHealth(1.0F);
			return;
		}
		super.kill();
	}

	/** 记忆本体只要像玩家一样站着挨打，伤害不要传给现实里的施术者。 */
	public void setForwardDamage(boolean forward) {
		this.dataTracker.set(FORWARD_DAMAGE, forward);
	}

	/** 现实里的「本体壳」标记：true 时所有鬼副作用 / 范围伤害 / 秒杀入口都应跳过。 */
	public void setMemoryBody(boolean memoryBody) {
		this.dataTracker.set(MEMORY_BODY, memoryBody);
	}

	public boolean isMemoryBody() {
		return this.dataTracker.get(MEMORY_BODY);
	}

	/**
	 * 是否「记忆回放体」——所有鬼副作用 / 范围伤害 / 秒杀 / 招鬼 / 化相 / 复苏的入口都用它跳过。
	 * true 当且仅当：entity instanceof MemoryEchoEntity
	 *              || (entity instanceof EchoEntity echo && echo.isMemoryBody())
	 *              || entity.getCommandTags().contains(REPLAY_TAG)
	 */
	public static boolean isMemoryReplay(Entity entity) {
		if (entity == null) {
			return false;
		}
		if (entity instanceof MemoryEchoEntity) {
			return true;
		}
		if (entity instanceof EchoEntity echo && echo.isMemoryBody()) {
			return true;
		}
		return entity.getCommandTags().contains(REPLAY_TAG);
	}

	/** 最近一次伤害的施害者（服务端临时字段，不持久化）；没有伤害来源时为 null。 */
	public Entity getLastDamageAttacker() {
		return this.lastDamageAttacker;
	}

	/**
	 * 是否被真实玩家攻击致死。
	 *
	 * <p>判定依据是 {@link #damage} 里记录的击杀施害者：玩家近战 / 弹射物的伤害源
	 * {@code getAttacker()} 是 {@link PlayerEntity}；而本模组鬼技能走
	 * {@code ModDamageSources.ghost(world)}（不带施害者），鬼实体攻击的 attacker 是
	 * {@code GhostEntity}，环境伤害为 null——这些都返回 false，走「不弹人不反噬」分流。
	 * 直接 {@code setHealth(0)} 抹除（神格抹除等）绕过 damage，{@code lastDamageLethal}
	 * 不会置位，同样返回 false。
	 */
	public boolean wasKilledByPlayer() {
		return this.lastDamageLethal && this.lastDamageAttacker instanceof PlayerEntity;
	}

	@Override
	public boolean isPushable() {
		return false;
	}

	/** 召唤时复制本尊的装备；之后固定不变。旧调用方行为不变（不跳过驾驭物）。 */
	public void copyEquipmentFrom(PlayerEntity player) {
		copyEquipmentFrom(player, false);
	}

	/**
	 * 召唤时复制本尊的装备；之后固定不变。
	 *
	 * @param skipGhostEyeItems true 时跳过主手 / 副手的 {@link BaseGhostEyeItem}（驾驭物鬼眼），
	 *                          避免现实本体壳手持驾驭物外观、或被驾驭物相关逻辑当成目标；
	 *                          其余四槽（头 / 胸 / 腿 / 脚）盔甲外观照旧复制，不受影响。
	 */
	public void copyEquipmentFrom(PlayerEntity player, boolean skipGhostEyeItems) {
		if (player == null) {
			return;
		}
		for (EquipmentSlot slot : new EquipmentSlot[]{
				EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
				EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
			ItemStack stack = player.getEquippedStack(slot);
			if (skipGhostEyeItems && (slot == EquipmentSlot.MAINHAND || slot == EquipmentSlot.OFFHAND)
					&& stack.getItem() instanceof BaseGhostEyeItem) {
				// 显式放空，避免在复用实体上残留旧手持物；其余槽位照常复制。
				this.equipStack(slot, ItemStack.EMPTY);
				continue;
			}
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
		nbt.putBoolean("MemoryBody", this.dataTracker.get(MEMORY_BODY));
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
		if (nbt.contains("MemoryBody")) {
			this.dataTracker.set(MEMORY_BODY, nbt.getBoolean("MemoryBody"));
		}
	}
}
