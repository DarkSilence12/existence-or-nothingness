package he.mixin;

import he.skill.WuwoSelfless;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 无我鬼 12 秒爆发期间<b>不能回血</b>。
 *
 * <p>挂在 {@code LivingEntity#heal} 上：药水、金苹果、饱和、再生
 * 最终都走这里，一次全挡。爆发结束（进入丢失自我）立刻恢复正常治疗。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(LivingEntity.class)
public abstract class WuwoNoHealMixin {

	@Inject(method = "heal", at = @At("HEAD"), cancellable = true)
	private void eon$wuwoNoHeal(float amount, CallbackInfo ci) {
		if ((Object) this instanceof ServerPlayerEntity player
				&& WuwoSelfless.isBursting(player)) {
			ci.cancel();
		}
	}
}
