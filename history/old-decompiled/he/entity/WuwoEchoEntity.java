package he.entity;

import com.xie.smfs.entity.GhostEntity;
import he.ritual.AnomalyEffects;
import java.util.Comparator;
import java.util.UUID;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1297;
import net.minecraft.class_1299;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_2487;
import net.minecraft.class_2940;
import net.minecraft.class_2943;
import net.minecraft.class_2945;
import net.minecraft.class_3218;
import net.minecraft.class_5132;
import net.minecraft.class_5134;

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

	private static final class_2940<String> TARGET_UUID =
			class_2945.method_12791(WuwoEchoEntity.class, class_2943.field_13326);
	private static final class_2940<String> TARGET_NAME =
			class_2945.method_12791(WuwoEchoEntity.class, class_2943.field_13326);

	private int attackCooldown;
	private int lungeTicks;
	private int lungeCooldown;
	private int deadTicks;

	public WuwoEchoEntity(class_1299<? extends GhostEntity> type, class_1937 world) {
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
		this.method_5971();
		this.method_5875(true);
		this.method_5803(false);
		// 关掉本体的自动索敌 / 追杀规则：追击和出手由 tick 自己判
		this.setGhostBehaviorsEnabled(false);
		this.setKillingRulesEnabled(false);
		this.setEnableChaseAfterRule(false);

		setAttribute(class_5134.field_23716, MAX_SPIRIT_STRENGTH);
		setAttribute(class_5134.field_23719, CHASE_SPEED);
		setAttribute(class_5134.field_23721, SPIRIT_DAMAGE);
		setAttribute(class_5134.field_23717, SEARCH_RADIUS);
		setAttribute(class_5134.field_23718, 1.0);
	}

	public static class_5132.class_5133 createAttributes() {
		return GhostEntity.createGhostAttributes()
				.method_26868(class_5134.field_23716, MAX_SPIRIT_STRENGTH)
				.method_26868(class_5134.field_23719, CHASE_SPEED)
				.method_26868(class_5134.field_23721, SPIRIT_DAMAGE)
				.method_26868(class_5134.field_23717, SEARCH_RADIUS)
				.method_26868(class_5134.field_23718, 1.0);
	}

	private void setAttribute(net.minecraft.class_1320 attribute, double value) {
		var instance = this.method_5996(attribute);
		if (instance != null) {
			instance.method_6192(value);
		}
	}

	/**
	 * 不用本体 AI：本体的 MeleeAttackGoal / 游荡 / 索敌全部不要。
	 *
	 * <p>残影是浮空追人的，寻路会把它往桥的断口里带；这里留空，
	 * 移动和攻击完全由 {@link #method_5773()} 负责。
	 */
	@Override
	protected void method_5959() {
	}

	/** 关掉本体 tick 里的自动出手；真正的攻击在 {@link #method_5773()} 里调 {@code tryAttack}。 */
	@Override
	public boolean shouldAttackPlayer(class_1657 player) {
		return false;
	}

	@Override
	protected void method_5693() {
		super.method_5693();
		this.field_6011.method_12784(TARGET_UUID, "");
		this.field_6011.method_12784(TARGET_NAME, "");
	}

	// ------------------------------------------------------------------
	// 残影外观
	// ------------------------------------------------------------------

	public void setTargetPlayer(UUID uuid, String name) {
		this.field_6011.method_12778(TARGET_UUID, uuid == null ? "" : uuid.toString());
		this.field_6011.method_12778(TARGET_NAME, name == null ? "" : name);
	}

	@Override
	public UUID getTargetUuid() {
		try {
			String value = this.field_6011.method_12789(TARGET_UUID);
			return value == null || value.isEmpty() ? null : UUID.fromString(value);
		} catch (Throwable ignored) {
			return null;
		}
	}

	@Override
	public String getTargetName() {
		String value = this.field_6011.method_12789(TARGET_NAME);
		return value == null ? "" : value;
	}

	@Override
	public void method_5652(class_2487 nbt) {
		super.method_5652(nbt);
		nbt.method_10582("EchoTarget", this.field_6011.method_12789(TARGET_UUID));
		nbt.method_10582("EchoName", this.field_6011.method_12789(TARGET_NAME));
	}

	@Override
	public void method_5749(class_2487 nbt) {
		super.method_5749(nbt);
		if (nbt.method_10545("EchoTarget")) {
			this.field_6011.method_12778(TARGET_UUID, nbt.method_10558("EchoTarget"));
		}
		if (nbt.method_10545("EchoName")) {
			this.field_6011.method_12778(TARGET_NAME, nbt.method_10558("EchoName"));
		}
	}

	// ------------------------------------------------------------------
	// tick：追击 / 扑击 / 灵异攻击 / 死机消散
	// ------------------------------------------------------------------

	@Override
	public void method_5773() {
		super.method_5773();
		if (this.method_37908().field_9236) {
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
			this.method_18799(class_243.field_1353);
			if (this.deadTicks == 0) {
				dieAway();
			}
			this.deadTicks++;
			if (this.deadTicks >= DEADLOCK_LINGER) {
				this.method_5650(class_1297.class_5529.field_26999);
			}
			return;
		}
		this.deadTicks = 0;

		// 被沉寂 / 钉死：不动、不出手，但还占着路
		if (this.isSuppressed()) {
			this.method_18799(class_243.field_1353);
			return;
		}

		if (this.method_37908() instanceof class_3218 world && this.field_6012 % 4 == 0) {
			world.method_14199(class_2398.field_11233,
					this.method_23317(), this.method_23323(0.6), this.method_23321(), 2, 0.2, 0.4, 0.2, 0.01);
		}

		class_1657 target = findTarget();
		if (target == null) {
			this.method_18799(class_243.field_1353);
			return;
		}
		double dx = target.method_23317() - this.method_23317();
		double dz = target.method_23321() - this.method_23321();
		double dist = Math.sqrt(dx * dx + dz * dz);
		if (dist > TOUCH_RANGE) {
			// 中距离扑一下：走路能甩开、疾跑也能，但被缓慢压住之后就会被扑上
			if (this.lungeTicks <= 0 && this.lungeCooldown <= 0 && dist <= LUNGE_RANGE) {
				this.lungeTicks = LUNGE_TICKS;
				this.lungeCooldown = LUNGE_COOLDOWN;
				if (this.method_37908() instanceof class_3218 world) {
					world.method_43128(null, this.method_23317(), this.method_23318(), this.method_23321(),
							net.minecraft.class_3417.field_14898,
							net.minecraft.class_3419.field_15251, 0.8f, 0.6f);
				}
			}
			double speed = this.lungeTicks > 0 ? LUNGE_SPEED : CHASE_SPEED;
			this.method_18800(dx / dist * speed, 0, dz / dist * speed);
			this.field_6037 = true;
			float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
			this.method_36456(yaw);
			this.method_5847(yaw);
			this.method_5636(yaw);
		} else {
			this.method_18799(class_243.field_1353);
			if (this.attackCooldown <= 0) {
				this.attackCooldown = ATTACK_INTERVAL;
				// 本体的鬼攻击：对玩家走 handleSpiritDamage（灵异伤害 + 灵异抗性）
				if (this.method_6121(target)) {
					touchEffects(target);
				}
			}
		}
	}

	/** 贴脸附加：失明 / 缓慢 III / 往回拽 —— 灵异伤害之外的「拖时间」部分。 */
	private void touchEffects(class_1657 target) {
		target.method_6092(new class_1293(
				class_1294.field_5919, 60, 0, false, false, false));
		target.method_6092(new class_1293(
				class_1294.field_5909, 60, 2, false, false, false));
		class_243 pull = new class_243(this.method_23317() - target.method_23317(), 0.0, this.method_23321() - target.method_23321());
		if (pull.method_1027() > 1.0E-4) {
			pull = pull.method_1029().method_1021(0.55);
			class_243 velocity = target.method_18798();
			target.method_18800(velocity.field_1352 + pull.field_1352, velocity.field_1351 + 0.05, velocity.field_1350 + pull.field_1350);
			target.field_6037 = true;
		}
		if (this.method_37908() instanceof class_3218 world) {
			world.method_43128(null, target.method_23317(), target.method_23318(), target.method_23321(),
					net.minecraft.class_3417.field_38069,
					net.minecraft.class_3419.field_15248, 0.7f, 0.5f);
			world.method_14199(class_2398.field_22246,
					target.method_23317(), target.method_23323(0.5), target.method_23321(),
					10, 0.3, 0.5, 0.3, 0.02);
		}
	}

	/** 死机瞬间的表现：黑烟散开。 */
	private void dieAway() {
		if (this.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_11233,
					this.method_23317(), this.method_23323(0.5), this.method_23321(), 40, 0.6, 0.9, 0.6, 0.02);
			world.method_14199(class_2398.field_23114,
					this.method_23317(), this.method_23323(0.5), this.method_23321(), 12, 0.4, 0.8, 0.4, 0.01);
		}
	}

	private class_1657 findTarget() {
		if (!(this.method_37908() instanceof class_3218 world)) {
			return null;
		}
		return world.method_8390(class_1657.class,
						this.method_5829().method_1014(SEARCH_RADIUS),
						p -> p.method_5805() && !p.method_7325() && !p.method_7337()
								&& !AnomalyEffects.isAnomaly(p))
				.stream()
				.min(Comparator.comparingDouble(this::method_5858))
				.orElse(null);
	}

}
