package he.effect;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectCategory;

/**
 * 无形鬼的「被抹除」进度标记（七级 · 抹除）。
 *
 * <p>每次抹除给目标叠一层，amplifier = 层数 - 1；层数达到所需次数时
 * 由 {@code he.skill.WuxingErasure} 彻底抹除目标。
 *
 * <p>只当标记用，不显示图标、不产生粒子，也不在任何 tick 里做事。
 *
 * @author 长河
 * @license MIT
 */
public class WuxingErasureEffect extends StatusEffect {

	public WuxingErasureEffect(int color) {
		super(StatusEffectCategory.HARMFUL, color);
	}

	@Override
	public boolean canApplyUpdateEffect(int duration, int amplifier) {
		return false;
	}

	@Override
	public void applyUpdateEffect(LivingEntity entity, int amplifier) {
		// 纯标记：进度由技能自己在施放时读写
	}
}
