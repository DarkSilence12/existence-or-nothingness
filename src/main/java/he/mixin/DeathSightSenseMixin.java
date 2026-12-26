package he.mixin;

import com.xie.smfs.entity.ghost.DeathSightGhostEntity;
import he.skill.SenseAttackImmunity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 死亡凝视鬼【从根源上不凝视不可视的玩家】（1.20.95）。
 *
 * <p>smfs 的 {@code DeathSightGhostEntity#tick} 用 {@code shouldAttackPlayer} 作为
 * {@code world.getPlayers().stream().filter(...)} 的唯一筛选条件（它不看失明 / 视力）。
 * 我们在这个谓词 HEAD 直接对 {@link SenseAttackImmunity#isUnseen}（视力 10 级 / 虚无异类，
 * 黑白屏同样算不可视）返回 false：鬼不再把该玩家当目标 → 不再进 {@code executeAttack}，
 * 不掉血、不挂 60t 失明、也不触发它 20t 冷却的出手；
 * {@code executeAttack} 再补一层保险（被外部调用时也跳过）。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(DeathSightGhostEntity.class)
public abstract class DeathSightSenseMixin {

	@Inject(method = "shouldAttackPlayer", at = @At("HEAD"), cancellable = true)
	private void eon$skipUnseenTarget(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isUnseen(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "executeAttack", at = @At("HEAD"), cancellable = true)
	private void eon$cancelUnseenAttack(PlayerEntity target, CallbackInfo ci) {
		if (SenseAttackImmunity.isUnseen(target)) {
			ci.cancel();
		}
	}
}