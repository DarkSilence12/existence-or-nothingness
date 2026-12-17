package he.entity;

import he.ExistenceOrNothingness;
import he.skill.WuxingAttackRules;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.registry.ModEffects;
import java.util.function.Predicate;
import net.minecraft.class_1293;
import net.minecraft.class_1299;
import net.minecraft.class_1309;
import net.minecraft.class_1400;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_238;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_3218;
import net.minecraft.class_5134;

/**
 * 无形鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li><b>鬼域：无</b> —— 父类构造传 {@code hasGhostDomain = false}，
 *       不开任何鬼域、不参与鬼域 / 双鬼飞行。</li>
 *   <li>强度 3800 / 抗性 200 / 力量 150 / 复苏因子 0.4，恐怖等级 A。</li>
 *   <li><b>袭击一切有形之物</b>：判定统一走 {@link WuxingAttackRules#hasForm}。</li>
 *   <li><b>被沉寂以后能力依旧可用</b>：{@link #method_6049} 直接拒绝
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

	public WuxingGhostEntity(class_1299<? extends GhostEntity> entityType, class_1937 world) {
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

		setAttribute(class_5134.field_23716, 3800.0);
		setAttribute(class_5134.field_23719, 0.30);
		setAttribute(class_5134.field_23721, 150.0);
		setAttribute(class_5134.field_23717, ATTACK_RADIUS);
	}

	private void setAttribute(net.minecraft.class_1320 attribute, double value) {
		var instance = this.method_5996(attribute);
		if (instance != null) {
			instance.method_6192(value);
		}
	}

	@Override
	protected void method_5959() {
		super.method_5959();
		// 优先级 0：主动袭击「有形」的非玩家生物（含其它厉鬼）。
		// 玩家交给父类每秒一次的 shouldAttackPlayer 判定。
		this.field_6185.method_6277(0, new class_1400<>(
				this,
				class_1309.class,
				10,
				true,
				false,
				(Predicate<class_1309>) this::isValidCreatureTarget));
	}

	/**
	 * 「被沉寂以后，该鬼能力依旧可用」—— 无形鬼没有形体可以被沉寂压住。
	 *
	 * <p>本体沉寂效果对厉鬼是「压制 + 关鬼域 + 停击杀规则」；这里直接拒绝
	 * {@code smfs:silence}，任何来源（无念鬼的沉寂、沉寂药水、鬼差、鬼湖）都挂不上。
	 */
	@Override
	public boolean method_6049(class_1293 effect) {
		if (effect != null && effect.method_5579() == ModEffects.SILENCE) {
			return false;
		}
		return super.method_6049(effect);
	}

	/** 目标选择器：只挑非玩家生物。 */
	private boolean isValidCreatureTarget(class_1309 entity) {
		return !(entity instanceof class_1657) && isValidTarget(entity);
	}

	/** 目标选择器的完整判定。 */
	private boolean isValidTarget(class_1309 entity) {
		if (!WuxingAttackRules.canWildAttack(entity)) {
			return false;
		}
		if (isSuppressed() || isDeadlocked()) {
			return false;
		}
		if (attackCooldown > 0) {
			return false;
		}
		if (this.method_5858(entity) > ATTACK_RADIUS * ATTACK_RADIUS) {
			return false;
		}
		if (entity instanceof class_1657 player) {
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
	private boolean isTamer(class_1657 player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUXING_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(class_1657 player) {
		return isValidTarget(player);
	}

	/**
	 * 命中：抹去自我身形，放逐自身。
	 *
	 * <p>隐形 {@link #VANISH_TICKS} tick，并沿「目标 → 自己」方向位移
	 * {@link #VANISH_DISTANCE} 格，落点被挡住就逐格回退。
	 */
	@Override
	protected void onGhostAttackHit(class_1309 target) {
		super.onGhostAttackHit(target);
		if (this.method_37908().method_8608() || target == null) {
			return;
		}
		class_243 away = new class_243(
				this.method_23317() - target.method_23317(), 0.0, this.method_23321() - target.method_23321());
		if (away.method_1027() < 1.0e-4) {
			away = this.method_5828(1.0f).method_1021(-1.0);
		}
		away = away.method_1029().method_1021(VANISH_DISTANCE);
		banishSelf(away.field_1352, away.field_1350);

		this.method_5648(true);
		this.vanishTicks = VANISH_TICKS;

		if (this.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_11233,
					this.method_23317(), this.method_23323(0.5), this.method_23321(),
					32, 0.4, 0.8, 0.4, 0.03);
		}
	}

	private void banishSelf(double dx, double dz) {
		for (double scale = 1.0; scale >= 0.34; scale -= 0.33) {
			double x = this.method_23317() + dx * scale;
			double z = this.method_23321() + dz * scale;
			class_238 box = this.method_5829().method_989(x - this.method_23317(), 0.0, z - this.method_23321());
			if (this.method_37908().method_8587(this, box)) {
				this.method_5859(x, this.method_23318(), z);
				return;
			}
		}
	}

	@Override
	public void method_5773() {
		super.method_5773();
		if (this.method_37908().method_8608() || this.vanishTicks <= 0) {
			return;
		}
		this.vanishTicks--;
		if (this.vanishTicks == 0) {
			this.method_5648(false);
			if (this.method_37908() instanceof class_3218 world) {
				world.method_14199(class_2398.field_11233,
						this.method_23317(), this.method_23323(0.5), this.method_23321(),
						16, 0.3, 0.6, 0.3, 0.02);
			}
		}
	}
}
