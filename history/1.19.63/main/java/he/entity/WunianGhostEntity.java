package he.entity;

import he.ExistenceOrNothingness;
import he.skill.WunianAttackRules;
import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.ActiveTargetGoal;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.world.World;

import java.util.function.Predicate;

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

	public WunianGhostEntity(EntityType<? extends GhostEntity> entityType, World world) {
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

		setAttribute(EntityAttributes.GENERIC_MAX_HEALTH, 2800.0);
		setAttribute(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.30);
		setAttribute(EntityAttributes.GENERIC_ATTACK_DAMAGE, 100.0);
		setAttribute(EntityAttributes.GENERIC_FOLLOW_RANGE, ATTACK_RADIUS);
	}

	private void setAttribute(net.minecraft.entity.attribute.EntityAttribute attribute, double value) {
		var instance = this.getAttributeInstance(attribute);
		if (instance != null) {
			instance.setBaseValue(value);
		}
	}

	/**
	 * 近战命中：父类照旧结算灵异伤害，这里补一段「断念」。
	 *
	 * <p>以前野生无念鬼命中只掉血、不挂断念 —— 断念只有驾驭后的技能
	 * （{@link he.skill.WunianSkillController}）才会写，作者在创造里 summon
	 * 一只站旁边根本看不到这只鬼的招牌效果。现在野外命中就压念头，
	 * 与无我鬼「命中补意识空白」的口径一致；时长短（5 秒），不会把人长期定住。
	 */
	@Override
	public boolean tryAttack(net.minecraft.entity.Entity target) {
		boolean hit = super.tryAttack(target);
		// 创造玩家免疫伤害，super.tryAttack 会返回 false —— 但鬼的挥击动作已经打到人身上，
		// 招牌效果必须照挂，否则「创造里站野生无念旁边」永远看不到断念。
		boolean creativePlayer = target instanceof PlayerEntity player && player.isCreative();
		if (target instanceof LivingEntity living && (hit || creativePlayer)) {
			he.skill.WunianSeal.apply(living, 100, true);
		}
		return hit;
	}

	@Override
	protected void initGoals() {
		super.initGoals();
		// 优先级 0：主动袭击「有念头」的非玩家生物（含其它厉鬼）。
		// 玩家交给父类每秒一次的 shouldAttackPlayer 判定；
		// 如果把玩家也抢成 getTarget，父类那条规律会失效。
		this.targetSelector.add(0, new ActiveTargetGoal<>(
				this,
				LivingEntity.class,
				10,
				true,
				false,
				(Predicate<LivingEntity>) this::isValidCreatureTarget));
	}

	/** 目标选择器：只挑非玩家生物。 */
	private boolean isValidCreatureTarget(LivingEntity entity) {
		return !(entity instanceof PlayerEntity) && isValidTarget(entity);
	}

	/** 目标选择器的完整判定。 */
	private boolean isValidTarget(LivingEntity entity) {
		if (!WunianAttackRules.canWildAttack(entity)) {
			return false;
		}
		if (isSuppressed() || isDeadlocked()) {
			return false;
		}
		if (attackCooldown > 0) {
			return false;
		}
		if (this.squaredDistanceTo(entity) > ATTACK_RADIUS * ATTACK_RADIUS) {
			return false;
		}
		if (entity instanceof PlayerEntity player) {
			// 只排除旁观：创造模式也要吃断念，否则在创造里 summon 出来验鬼永远看不到效果。
			// 「玩家 → 创造玩家」那一侧的 PvP 保护不在本类里，见 WunianAttackRules#canPlayerAttack。
			if (player.isSpectator()) {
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
	private boolean isTamer(PlayerEntity player) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ExistenceOrNothingness.WUNIAN_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public boolean shouldAttackPlayer(PlayerEntity player) {
		return isValidTarget(player);
	}
}
