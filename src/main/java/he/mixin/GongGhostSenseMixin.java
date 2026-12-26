package he.mixin;

import com.xie.smfs.entity.ghost.GongGhostEntity;
import he.skill.SenseAttackImmunity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 敲锣鬼【从根源上不选声袭免疫的玩家】（1.20.95）。
 *
 * <p>与哭丧鬼同一套 smfs 目标筛选（只认 {@code smfs:deafness}）：
 * <ul>
 *   <li>{@code lambda$findTargetPlayer$0}：36 格找目标时剔掉声袭免疫玩家 → 不为他开演奏阶段；</li>
 *   <li>{@code lambda$applyPerformanceDamageToAllPlayers$1}：演奏阶段 36 格范围伤害的玩家过滤。</li>
 * </ul>
 * 演奏收尾的直杀（{@code executeDirectKill} 读私有字段 currentTarget）不在这里改：
 * 目标筛选已排除免疫玩家；若玩家中途才变成免疫（如转虚无异类），还有 1.20.94 的
 * {@code SpiritDamageHookMixin} / {@code GodEffectGuardMixin} 入口兜底。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GongGhostEntity.class)
public abstract class GongGhostSenseMixin {

	@Inject(method = "lambda$findTargetPlayer$0", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneTarget(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "lambda$applyPerformanceDamageToAllPlayers$1", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneAreaDamage(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}
}