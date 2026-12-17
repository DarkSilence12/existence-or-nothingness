package he.entity;

import he.ExistenceOrNothingness;
import he.skill.WunianAttackRules;
import com.xie.smfs.entity.GhostEntity;
import java.util.function.Predicate;
import net.minecraft.class_1299;
import net.minecraft.class_1309;
import net.minecraft.class_1400;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_5134;

/**
 * 无念鬼 —— 长河 · Existence or Nothingness。
 *
 * <h2>设定</h2>
 * <ul>
 *   <li><b>鬼域：无</b> —— 父类构造传 {@code hasGhostDomain = false}，
 *       不张开任何鬼域，也不参与本模组的鬼域 / 双鬼飞行逻辑。</li>
 *   <li>强度 2800 / 力量 100 / 抗性 50 / 复苏因子 0.3。</li>
 *   <li><b>袭击一切有念头的生物</b>：判定统一走
 *       {@link WunianAttackRules#hasThought}。</li>
 *   <li>唯一会主动袭击其它厉鬼的鬼（鬼本身就是执念）。</li>
 *   <li>不袭击已经驾驭无念鬼的玩家（自己人）。</li>
 * </ul>
 *
 * <h2>实现说明</h2>
 * 只覆写判定逻辑，<b>不重复添加 {@code MeleeAttackGoal}</b> —— 父类
 * {@code initGoals()} 已装配近战 AI，重复添加会导致双倍攻击。
 *
 * @author 长河
 * @license MIT
 */
public class WunianGhostEntity extends GhostEntity {

	/** 无鬼域，所以用索敌半径代替鬼域半径：袭击 / 断念 / 沉寂的作用范围。 */
	public static final double ATTACK_RADIUS = 24.0;

	public WunianGhostEntity(class_1299<? extends GhostEntity> entityType, class_1937 world) {
		super(
				entityType,
				world,
				/* hasGhostDomain       */ false,
				/* ghostDomainLevel     */ 0,
				/* ghostDomainRadius    */ 0.0,
				/* terrorLevel          */ 'B',
				/* maxSpiritualStrength */ 2800,
				/* spiritualDamage      */ 100,
				/* spiritualResistance  */ 50,
				/* recoveryFactor       */ 0.3f
		);
		this.ghostLevel = 5;
		this.attackCooldown = 20;

		setAttribute(class_5134.field_23716, 2800.0);
		setAttribute(class_5134.field_23719, 0.30);
		setAttribute(class_5134.field_23721, 100.0);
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
		// 优先级 0：主动袭击「有念头」的非玩家生物（含其它厉鬼）。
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
		if (!WunianAttackRules.canWildAttack(entity)) {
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
			// 不攻击已经驾驭无念鬼的玩家（自己人）
			if (isTamer(player)) {
				return false;
			}
		}
		return true;
	}

	/** 该玩家是否已经驾驭了无念鬼，避免打自己人。 */
	private boolean isTamer(class_1657 player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUNIAN_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(class_1657 player) {
		return isValidTarget(player);
	}
}
