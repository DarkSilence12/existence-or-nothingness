package he.mixin;

import he.ritual.AnomalyEffects;
import he.ritual.AnomalyPassives;
import net.minecraft.class_1282;
import net.minecraft.class_1297;
import net.minecraft.class_1309;
import net.minecraft.class_3222;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 异类「存在稀薄」的另一半：<b>先打它</b>才算激怒。
 *
 * <p>任何生物被异类玩家打中时（近战 / 箭 / 灵异伤害都算，
 * 因为都走 {@code LivingEntity#damage} 且带 attacker），
 * 把这只生物记为「可以反锁异类」60 秒。
 * 判定在 {@link AnomalyPassives#canTarget}。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1309.class)
public abstract class AnomalyProvokeMixin {

	@Inject(method = "damage", at = @At("HEAD"))
	private void eon$markProvoked(class_1282 source, float amount,
								  CallbackInfoReturnable<Boolean> cir) {
		if (source == null) {
			return;
		}
		class_1297 attacker = source.method_5529();
		if (attacker instanceof class_3222 player
				&& AnomalyEffects.isAnomaly(player)) {
			AnomalyPassives.markProvoked((class_1309) (Object) this);
		}
	}
}
