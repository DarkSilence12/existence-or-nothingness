package he.mixin;

import com.xie.smfs.entity.GhostEntity;
import he.compat.YangJianGuard;
import he.entity.EchoEntity;
import he.skill.WunianSeal;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 「断念 / 沉寂」期间<b>厉鬼无法重新锁定攻击目标</b>。
 *
 * <p>本体的鬼不走原版 {@code MobEntity#target}，而是自己维护
 * {@code GhostEntity#attackTarget}（有独立的 getter / setter）。
 * 所以除了 {@link MobTargetSealMixin} 之外，还要在这条字段的入口再挡一次：
 * 清空（null）放行，重新锁定（非空）拒绝。
 *
 * <p>只对挂着断念 / 沉寂的厉鬼生效；其余厉鬼照常索敌。
 *
 * <p>B 组补充：记忆回放体（本体影子 / 记忆影子）对任何厉鬼都不是合法目标，
 * 铃召鬼 / 野生鬼的三条 smfs 目标字段（attack / chase / faction）统一在此跳过。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostEntity.class)
public abstract class GhostTargetSealMixin {

	@Inject(method = "setAttackTarget", at = @At("HEAD"), cancellable = true)
	private void eon$blockSealedGhostTarget(LivingEntity target, CallbackInfo ci) {
		if (target != null && (YangJianGuard.isProtected(target)
				|| WunianSeal.isSealed((GhostEntity) (Object) this)
				|| EchoEntity.isMemoryReplay(target))) {
			ci.cancel();
		}
	}

	/** 追击目标字段：杨戬 / 回放体不得被锁为追击目标（只加豁免，不改封印语义）。 */
	@Inject(method = "setChaseTarget", at = @At("HEAD"), cancellable = true)
	private void eon$blockReplayChaseTarget(LivingEntity target, CallbackInfo ci) {
		if (target != null && (YangJianGuard.isProtected(target) || EchoEntity.isMemoryReplay(target))) {
			ci.cancel();
		}
	}

	/** 阵营目标字段：杨戬 / 回放体不得被锁为阵营目标（只加豁免，不改封印语义）。 */
	@Inject(method = "setGhostFactionTarget", at = @At("HEAD"), cancellable = true)
	private void eon$blockReplayFactionTarget(LivingEntity target, CallbackInfo ci) {
		if (target != null && (YangJianGuard.isProtected(target) || EchoEntity.isMemoryReplay(target))) {
			ci.cancel();
		}
	}
}
