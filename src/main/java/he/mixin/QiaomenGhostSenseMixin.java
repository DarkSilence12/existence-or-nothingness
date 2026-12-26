package he.mixin;

import com.xie.smfs.entity.ghost.QiaomenGhostEntity;
import he.skill.SenseAttackImmunity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 敲门鬼【从根源上不选声袭免疫的玩家】（1.20.95）。
 *
 * <p>smfs 的 {@code QiaomenGhostEntity} 在 5 处只按 {@code smfs:deafness} 过滤玩家，
 * 这里一一补上 {@link SenseAttackImmunity#isSoundImmune}（无闻 10 级听损 / 虚无异类）：
 * <ul>
 *   <li>{@code lambda$tick$2}：每 60t 找最近玩家看/追的过滤 → 免疫玩家不再被它盯上；</li>
 *   <li>{@code lambda$hasPlayersInDomain$4}：域内是否还有可袭击玩家（没有就走 smfs 自己的空域消失）；</li>
 *   <li>{@code lambda$handleGhostSlaveSpawning$6}：域内玩家计数（决定要不要补鬼奴）；</li>
 *   <li>{@code lambda$executeKillPhase$12}：ATTACKING 阶段 64 格选目标 → 免疫玩家不在候选；</li>
 *   <li>{@code lambda$searchDoorsAndSpreadBuff$17}：敲门阶段散布「鬼敲门」的玩家过滤；</li>
 *   <li>{@code executeAttack}：保险——被选中的目标若是声袭免疫，整段跳过（不传送、不出手、
 *       不挂虚弱、不刷门方块、不走冷却/倍率）。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
@Mixin(QiaomenGhostEntity.class)
public abstract class QiaomenGhostSenseMixin {

	@Inject(method = "lambda$tick$2", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneTrackTarget(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "lambda$hasPlayersInDomain$4", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneDomainPresence(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "lambda$handleGhostSlaveSpawning$6", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneSlaveCount(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "lambda$executeKillPhase$12", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneKillTarget(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "lambda$searchDoorsAndSpreadBuff$17", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneGhostKnock(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "executeAttack", at = @At("HEAD"), cancellable = true)
	private void eon$cancelImmuneAttack(PlayerEntity target, CallbackInfo ci) {
		if (SenseAttackImmunity.isSoundImmune(target)) {
			ci.cancel();
		}
	}
}