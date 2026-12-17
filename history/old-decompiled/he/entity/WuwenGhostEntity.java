package he.entity;

import he.ExistenceOrNothingness;
import he.skill.WuwenAttackRules;
import com.xie.smfs.entity.GhostEntity;
import java.util.function.Predicate;
import net.minecraft.class_1299;
import net.minecraft.class_1309;
import net.minecraft.class_1400;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_5134;

/**
 * 无闻鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li>鬼域：有（<b>不可飞行</b>）—— 父类提供鬼域，这里不设置任何飞行能力。</li>
 *   <li>强度 1000 / 力量 50 / 抗性 15 / 复苏因子 0.1。</li>
 *   <li><b>袭击一切可以听声之物</b>：目标存活、听得见、不是骷髅、不是盔甲架、
 *       不是同类厉鬼，就是攻击对象。</li>
 *   <li>目标主音量为 0、或身上有本体失聪药水效果时，不袭击。</li>
 *   <li>不袭击已经驾驭无闻鬼的玩家（自己人）。</li>
 * </ul>
 *
 * <h2>实现说明</h2>
 * 只覆写判定逻辑，<b>不重复添加 {@code MeleeAttackGoal}</b> —— 父类
 * {@code initGoals()} 已装配近战 AI，重复添加会导致双倍攻击。
 *
 * @author 长河
 * @license MIT
 */
public class WuwenGhostEntity extends GhostEntity {

	/** 鬼域半径，同时也是「透视 / 袭击 / 感受」的作用范围。 */
	public static final double DOMAIN_RADIUS = 32.0;

	public WuwenGhostEntity(class_1299<? extends GhostEntity> entityType, class_1937 world) {
		super(
				entityType,
				world,
				/* hasGhostDomain       */ true,
				/* ghostDomainLevel     */ 1,
				/* ghostDomainRadius    */ DOMAIN_RADIUS,
				/* terrorLevel          */ 'C',
				/* maxSpiritualStrength */ 1000,
				/* spiritualDamage      */ 50,
				/* spiritualResistance  */ 15,
				/* recoveryFactor       */ 0.1f
		);
		this.ghostLevel = 4;
		this.attackCooldown = 20;

		setAttribute(class_5134.field_23716, 1000.0);
		setAttribute(class_5134.field_23719, 0.25);
		setAttribute(class_5134.field_23721, 50.0);
		setAttribute(class_5134.field_23717, DOMAIN_RADIUS);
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
		// 优先级 0：主动袭击「非玩家」的可袭击生物。
		// 玩家交给父类每秒一次的 shouldAttackPlayer 判定；
		// 如果把玩家也抢成 getTarget，父类那条规律会失效。
		this.field_6185.method_6277(0, new class_1400<>(
				this,
				class_1309.class,
				10,
				true,
				false,
				(Predicate<class_1309>) this::isValidCreatureTarget));
	}

	/** 目标选择器：只挑非玩家生物。 */
	private boolean isValidCreatureTarget(class_1309 entity) {
		return !(entity instanceof class_1657) && isValidTarget(entity);
	}

	/** 目标选择器的完整判定。 */
	private boolean isValidTarget(class_1309 entity) {
		if (!WuwenAttackRules.canWildAttack(entity)) {
			return false;
		}
		if (isSuppressed() || isDeadlocked()) {
			return false;
		}
		if (attackCooldown > 0) {
			return false;
		}
		// 只打鬼域内的目标
		if (this.method_5858(entity) > DOMAIN_RADIUS * DOMAIN_RADIUS) {
			return false;
		}
		if (entity instanceof class_1657 player) {
			if (player.method_7337() || player.method_7325()) {
				return false;
			}
			// 不攻击已经驾驭无闻鬼的玩家（自己人）
			if (isTamer(player)) {
				return false;
			}
		}
		return true;
	}

	/** 该玩家是否已经驾驭了无闻鬼，避免打自己人。 */
	private boolean isTamer(class_1657 player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUWEN_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(class_1657 player) {
		return isValidTarget(player);
	}
}
