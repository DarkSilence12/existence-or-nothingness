package he.entity;

import he.ExistenceOrNothingness;
import he.skill.WuwoAttackRules;
import com.xie.smfs.entity.GhostEntity;
import java.util.function.Predicate;
import net.minecraft.class_1299;
import net.minecraft.class_1309;
import net.minecraft.class_1400;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_5134;

/**
 * 无我鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li><b>鬼域：无</b> —— 父类构造传 {@code hasGhostDomain = false}。</li>
 *   <li>强度 3200 / 力量 120 / 抗性 100 / 复苏因子 0.5，恐怖等级 A。</li>
 *   <li><b>袭击一切有意识的东西</b>：判定统一走
 *       {@link WuwoAttackRules#hasConsciousness}。</li>
 *   <li>它不造成伤害，近战命中会抹掉目标的意识（由
 *       {@link he.skill.WuwoBlank} 挂「意识空白」）。</li>
 *   <li>不袭击已经驾驭无我鬼的玩家（自己人）。</li>
 * </ul>
 *
 * <h2>实现说明</h2>
 * 只覆写判定逻辑，<b>不重复添加 {@code MeleeAttackGoal}</b> —— 父类
 * {@code initGoals()} 已装配近战 AI。
 *
 * @author 长河
 * @license MIT
 */
public class WuwoGhostEntity extends GhostEntity {

	/** 无鬼域，所以用索敌半径代替鬼域半径。 */
	public static final double ATTACK_RADIUS = 24.0;

	public WuwoGhostEntity(class_1299<? extends GhostEntity> entityType, class_1937 world) {
		super(
				entityType,
				world,
				/* hasGhostDomain       */ false,
				/* ghostDomainLevel     */ 0,
				/* ghostDomainRadius    */ 0.0,
				/* terrorLevel          */ 'A',
				/* maxSpiritualStrength */ 3200,
				/* spiritualDamage      */ 120,
				/* spiritualResistance  */ 100,
				/* recoveryFactor       */ 0.5f
		);
		this.ghostLevel = 5;
		this.attackCooldown = 20;

		setAttribute(class_5134.field_23716, 3200.0);
		setAttribute(class_5134.field_23719, 0.30);
		setAttribute(class_5134.field_23721, 120.0);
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
		// 优先级 0：主动袭击「有意识」的非玩家生物（含其它厉鬼）。
		this.field_6185.method_6277(0, new class_1400<>(
				this,
				class_1309.class,
				10,
				true,
				false,
				(Predicate<class_1309>) this::isValidCreatureTarget));
	}

	/**
	 * 近战命中：不造成伤害，改为抹掉对方的意识。
	 *
	 * <p>父类的近战结算照旧会走灵异伤害，所以这里只在命中后补一段「意识空白」，
	 * 不取消父类逻辑 —— 野外无我鬼仍然会打掉血，只是附带抹意识。
	 */
	@Override
	public boolean method_6121(net.minecraft.class_1297 target) {
		boolean hit = super.method_6121(target);
		if (hit && target instanceof class_1309 living) {
			he.skill.WuwoBlank.apply(living, 80);
		}
		return hit;
	}

	/** 目标选择器：只挑非玩家生物。 */
	private boolean isValidCreatureTarget(class_1309 entity) {
		return !(entity instanceof class_1657) && isValidTarget(entity);
	}

	/** 目标选择器的完整判定。 */
	private boolean isValidTarget(class_1309 entity) {
		if (!WuwoAttackRules.canWildAttack(entity)) {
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
			if (player.method_7337() || player.method_7325()) {
				return false;
			}
			if (isTamer(player)) {
				return false;
			}
		}
		return true;
	}

	/** 该玩家是否已经驾驭了无我鬼，避免打自己人。 */
	private boolean isTamer(class_1657 player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUWO_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(class_1657 player) {
		return isValidTarget(player);
	}
}
