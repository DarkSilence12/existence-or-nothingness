package he.mixin;

import he.ritual.AnomalyPassives;
import net.minecraft.class_1308;
import net.minecraft.class_1309;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 异类「存在稀薄」：敌对生物不会主动锁你。
 *
 * <p>挂在 {@code MobEntity#setTarget} 的 HEAD：只拦<b>非空</b>目标
 * （清目标照常放行），
 * 具体判定在 {@link AnomalyPassives#canTarget}：不是异类、不是敌对生物、
 * 或者这只怪 60 秒内被你打过，一律放行。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1308.class)
public abstract class MobTargetAnomalyMixin {

	@Inject(method = "setTarget", at = @At("HEAD"), cancellable = true)
	private void eon$blockAnomalyTarget(class_1309 target, CallbackInfo ci) {
		if (target != null
				&& !AnomalyPassives.canTarget((class_1308) (Object) this, target)) {
			ci.cancel();
		}
	}
}
