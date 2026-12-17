package he.effect;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectCategory;

/**
 * 无视系的视力损失效果 —— 被动副作用和鬼域技能共用这一条 buff。
 *
 * <h2>一套等级，两个来源</h2>
 * <ul>
 *   <li><b>驾驭副作用</b>：复苏等级越高，视力越差，10 级全盲；</li>
 *   <li><b>鬼域技能「失明」</b>：域内所有玩家每 3 秒 +1 级，30 秒叠满。</li>
 * </ul>
 * 两边都写同一个 amplifier，取更高的一条，不再拆成两条同名 buff。
 * 效果只做「标记」，画面完全交给客户端
 * {@link he.client.WushiVisionRenderer} 按 amplifier 渲染，服务端零开销。
 *
 * @author 长河
 * @license MIT
 */
public class WushiBlindnessEffect extends StatusEffect {

	/** 这条效果的最高等级（amplifier 0 .. maxLevel-1）。 */
	private final int maxLevel;

	public WushiBlindnessEffect(int maxLevel, int color) {
		super(StatusEffectCategory.HARMFUL, color);
		this.maxLevel = Math.max(1, maxLevel);
	}

	public int getMaxLevel() {
		return maxLevel;
	}

	/** 不需要每 tick 回调，纯靠客户端按 amplifier 渲染。 */
	@Override
	public boolean canApplyUpdateEffect(int duration, int amplifier) {
		return false;
	}

	@Override
	public void applyUpdateEffect(LivingEntity entity, int amplifier) {
		// 故意留空：不改动实体本身，避免和本体效果叠加
	}
}
