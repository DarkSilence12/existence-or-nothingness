package he.mixin;

import he.compat.YangJianGuard;
import he.skill.WunianSeal;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 「断念 / 沉寂」期间<b>怪物无法重新锁定目标</b>。
 *
 * <p>只清空一次目标是不够的：实体 tick 的顺序是「状态效果 → AI 目标选择」，
 * 效果这一 tick 清掉目标，AI 下一步又会在同一 tick 里重新锁定并出手。
 * 所以在 {@code MobEntity#setTarget} 的 HEAD 上把<b>非空</b>的写入挡掉：
 * 清空（null）照常放行，重新索敌一律拒绝。
 *
 * <p>只对挂着断念 / 沉寂的生物生效，普通怪物完全不受影响。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(MobEntity.class)
public abstract class MobTargetSealMixin {

	@Inject(method = "setTarget", at = @At("HEAD"), cancellable = true)
	private void eon$blockSealedTarget(LivingEntity target, CallbackInfo ci) {
		// 杨戬豁免：任何怪物（含本模组与主模组的鬼）都不许把他锁成目标。
		if (target != null && YangJianGuard.isProtected(target)) {
			ci.cancel();
			return;
		}
		if (target != null && WunianSeal.isSealed((MobEntity) (Object) this)) {
			ci.cancel();
		}
	}
}
