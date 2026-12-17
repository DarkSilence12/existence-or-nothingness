package he.effect;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectCategory;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;

/**
 * 无我鬼的「意识空白」—— 被抹掉意识的那几秒。
 *
 * <p>效果本身只做服务端的三件事：
 * <ol>
 *   <li>清空 {@code MobEntity} 的当前目标（想不起来要打谁）；</li>
 *   <li>清空 {@code GhostEntity#setAttackTarget}（本体鬼另有一套目标字段）；</li>
 *   <li>把水平速度压成 0 并停住寻路（身体还站着，但不动了）。</li>
 * </ol>
 *
 * <p>玩家侧的「不能操作 / 不能攻击 / 不能用技能」由
 * {@code he.mixin.WuwoBlankMixin}（伤害与攻击）与
 * {@code he.client.WuwoBlankClient} + {@code KeyBindingInputMixin}（吞键）负责。
 *
 * <p>它和「念头被压住」是两条独立效果，<b>互不覆盖</b>。
 *
 * @author 长河
 * @license MIT
 */
public class WuwoBlankEffect extends StatusEffect {

	public WuwoBlankEffect(int color) {
		super(StatusEffectCategory.HARMFUL, color);
	}

	@Override
	public boolean canApplyUpdateEffect(int duration, int amplifier) {
		return true;
	}

	@Override
	public void applyUpdateEffect(LivingEntity entity, int amplifier) {
		// 只在服务端处理；客户端的移动屏蔽走按键层
		if (entity.getWorld().isClient()) {
			return;
		}
		if (entity instanceof MobEntity mob) {
			mob.setTarget(null);
			mob.getNavigation().stop();
		}
		if (entity instanceof GhostEntity ghost) {
			ghost.setAttackTarget(null);
		}
		if (!(entity instanceof PlayerEntity)) {
			// 站住：水平速度归零，保留竖直方向（避免悬空卡住）
			entity.setVelocity(0.0, entity.getVelocity().y, 0.0);
			entity.velocityModified = true;
		}
	}
}
