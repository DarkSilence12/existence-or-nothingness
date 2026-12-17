package he.effect;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.class_1291;
import net.minecraft.class_1308;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_4081;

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
public class WuwoBlankEffect extends class_1291 {

	public WuwoBlankEffect(int color) {
		super(class_4081.field_18272, color);
	}

	@Override
	public boolean method_5552(int duration, int amplifier) {
		return true;
	}

	@Override
	public void method_5572(class_1309 entity, int amplifier) {
		// 只在服务端处理；客户端的移动屏蔽走按键层
		if (entity.method_37908().method_8608()) {
			return;
		}
		if (entity instanceof class_1308 mob) {
			mob.method_5980(null);
			mob.method_5942().method_6340();
		}
		if (entity instanceof GhostEntity ghost) {
			ghost.setAttackTarget(null);
		}
		if (!(entity instanceof class_1657)) {
			// 站住：水平速度归零，保留竖直方向（避免悬空卡住）
			entity.method_18800(0.0, entity.method_18798().field_1351, 0.0);
			entity.field_6037 = true;
		}
	}
}
