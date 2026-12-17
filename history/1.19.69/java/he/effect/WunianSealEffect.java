package he.effect;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectCategory;
import net.minecraft.entity.mob.MobEntity;

/**
 * 无念鬼的「念头被压住」—— 断念与沉寂<b>共用同一条</b>状态标记。
 *
 * <p>断念（四级，V，单点，8 秒）和沉寂（七级，G，范围，20 秒）
 * 只是时长与范围不同，对外的效果是同一件事：不能起念头。
 * 所以只注册 {@code wunian_thought_severed} 一条，不再另做「沉寂」buff。
 *
 * <p>效果本身只做两件事（都在服务端）：
 * <ol>
 *   <li>每秒（其实每 tick）把 {@code MobEntity} 的当前目标清空 ——
 *       没有目标，近战 AI 就不会出手，等于「想不起来要打谁」；</li>
 *   <li>对厉鬼再清一次 {@code GhostEntity#setAttackTarget}，因为本体的鬼
 *       另有一套攻击目标字段。</li>
 * </ol>
 *
 * <p>玩家侧的「不能攻击 / 不能用技能」没法靠效果字段实现，分别由
 * {@code he.mixin.PlayerAttackSealMixin}（近战）和
 * {@code he.mixin.GhostSkillSealMixin}（本体 J/V/G/N 技能派发）读
 * {@link he.skill.WunianSeal} 来取消。
 *
 * <p>不显示 HUD 图标：它是一条「被夺念」的体验型效果，不需要图标占位。
 *
 * @author 长河
 * @license MIT
 */
public class WunianSealEffect extends StatusEffect {

	public WunianSealEffect(int color) {
		super(StatusEffectCategory.HARMFUL, color);
	}

	@Override
	public boolean canApplyUpdateEffect(int duration, int amplifier) {
		return true;
	}

	@Override
	public void applyUpdateEffect(LivingEntity entity, int amplifier) {
		// 只在服务端清目标；客户端没有权威目标状态，清了也会被同步回来
		if (entity.getWorld().isClient()) {
			return;
		}
		if (entity instanceof MobEntity mob) {
			mob.setTarget(null);
		}
		if (entity instanceof GhostEntity ghost) {
			ghost.setAttackTarget(null);
		}
	}
}
