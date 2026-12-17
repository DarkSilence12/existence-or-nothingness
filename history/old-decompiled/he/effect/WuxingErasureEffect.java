package he.effect;

import net.minecraft.class_1291;
import net.minecraft.class_1309;
import net.minecraft.class_4081;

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
public class WuxingErasureEffect extends class_1291 {

	public WuxingErasureEffect(int color) {
		super(class_4081.field_18272, color);
	}

	@Override
	public boolean method_5552(int duration, int amplifier) {
		return false;
	}

	@Override
	public void method_5572(class_1309 entity, int amplifier) {
		// 纯标记：进度由技能自己在施放时读写
	}
}
