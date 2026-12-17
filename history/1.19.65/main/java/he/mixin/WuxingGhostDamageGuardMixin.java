package he.mixin;

import com.xie.smfs.entity.GhostEntity;
import he.skill.WuxingBanish;
import net.minecraft.entity.damage.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 放逐期间<b>厉鬼也打不动</b>。
 *
 * <p>本体的 {@code GhostEntity#damage} 完全覆写了自己的灵异伤害结算，
 * 原版的「无敌」标记对灵异伤害不一定生效，所以在 HEAD 再挡一次，
 * 保证被关进虚无的鬼在 8 秒里既不能动也打不掉。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostEntity.class)
public abstract class WuxingGhostDamageGuardMixin {

	@Inject(method = "damage", at = @At("HEAD"), cancellable = true)
	private void eon$guardDamage(DamageSource source, float amount,
								 CallbackInfoReturnable<Boolean> cir) {
		GhostEntity self = (GhostEntity) (Object) this;
		if (WuxingBanish.isBanished(self)) {
			cir.setReturnValue(false);
		}
	}
}
