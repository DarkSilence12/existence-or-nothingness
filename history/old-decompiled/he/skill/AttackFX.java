package he.skill;

import net.minecraft.class_1309;
import net.minecraft.class_2398;
import net.minecraft.class_3218;
import net.minecraft.class_3417;
import net.minecraft.class_3419;

/**
 * 鬼袭击的统一次级特效。
 *
 * <p>三只鬼的 J 命中都用同一套：
 * <ul>
 *   <li><b>黑色粒子</b>：{@link class_2398#field_11233}，数量 / 扩散和原无视鬼一致；</li>
 *   <li><b>音效</b>：本体 {@code GhostEntity#handleSkillSpiritDamage} 用的
 *       {@link class_3417#field_14858}（HOSTILE，1.0 / 1.0），
 *       和主包同步。</li>
 * </ul>
 *
 * <p>只做表现，不改伤害 / 目标 / 冷却；服务端调用。
 *
 * @author 长河
 * @license MIT
 */
public final class AttackFX {

	/** 黑色粒子数量，和本体技能命中的 25 颗对齐。 */
	private static final int PARTICLE_COUNT = 25;

	private AttackFX() {
	}

	/** 在目标身上播放统一的黑色粒子 + 主包施法音效。 */
	public static void play(class_3218 world, class_1309 target) {
		if (world == null || target == null) {
			return;
		}
		world.method_14199(class_2398.field_11233,
				target.method_23317(), target.method_23323(0.5), target.method_23321(),
				PARTICLE_COUNT, 0.4, 0.6, 0.4, 0.02);
		world.method_43128(null,
				target.method_23317(), target.method_23318(), target.method_23321(),
				class_3417.field_14858, class_3419.field_15251,
				1.0f, 1.0f);
	}
}
