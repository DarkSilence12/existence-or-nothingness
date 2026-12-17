package he.mixin;

import he.skill.SenseState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 无视鬼的驾驭者<b>免疫夜视</b>。
 *
 * <p>驾驭副作用是「视力不断下降，最终完全失明」。夜视会把亮度强行拉满，
 * 等于把这条副作用和黑域一起废掉（本体黑域在没有 TARGET 时就会补夜视）。
 * 所以在 {@code addStatusEffect} 入口直接拒绝夜视，药水、命令、信标、本体补的夜视都一样。
 *
 * <p>玩家身上已经有夜视（登录读档、别的模组直接塞）时，由
 * {@code WushiSkillController#tickPlayer} 每秒兜底移除。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(LivingEntity.class)
public abstract class NightVisionImmunityMixin {

	@Inject(
			method = "addStatusEffect(Lnet/minecraft/entity/effect/StatusEffectInstance;Lnet/minecraft/entity/Entity;)Z",
			at = @At("HEAD"),
			cancellable = true
	)
	private void eon$blockNightVision(StatusEffectInstance effect, Entity source,
									  CallbackInfoReturnable<Boolean> cir) {
		if (effect.getEffectType() != StatusEffects.NIGHT_VISION) {
			return;
		}
		LivingEntity self = (LivingEntity) (Object) this;
		if (!(self instanceof PlayerEntity player)) {
			return;
		}
		if (SenseState.visionLevel(player) <= 0) {
			return;
		}
		cir.setReturnValue(false);
	}
}
