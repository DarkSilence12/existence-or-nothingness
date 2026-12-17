package he.mixin;

import com.xie.smfs.event.ModEvents;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 阻止本体对「意识残响」套用它的灵异伤害结算。
 *
 * <h2>崩溃原因</h2>
 * 本体的 {@code ModEvents.handlePlayerVsEntityDamage} 会对“玩家攻击的非玩家实体”
 * 再调用一次 {@code entity.damage(source, spiritDamage)} 来结算灵异伤害。
 * 对 {@code GhostEntity} 它走鬼的专用分支；对任意 {@code LivingEntity}（我们的残响就是）
 * 这个再调用会重新触发 {@code ALLOW_DAMAGE}，又进同一个方法 —— 无限递归，
 * 最终 {@code StackOverflowError}，递归期间伤害还叠加了几十上百次。
 *
 * <p>残响的灵异伤害由 {@code BellEcho.onAllowDamage} 自己算、转给本尊，
 * 不需要本体再对残响本体结算一次。这里在 HEAD 直接放行并返回 true
 * （true = 允许原伤害继续，不取消玩家这次攻击）。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(ModEvents.class)
public abstract class ModEventsEchoGuardMixin {

	@Inject(method = "handlePlayerVsEntityDamage", at = @At("HEAD"), cancellable = true)
	private static void eon$skipEchoSpiritDamage(PlayerEntity player, LivingEntity entity,
												 DamageSource source, float amount,
												 CallbackInfoReturnable<Boolean> cir) {
		if (entity instanceof EchoEntity) {
			ExistenceOrNothingness.LOGGER.info("[EON][echo] 本体灵异结算已跳过（残响 {}）",
					entity.getUuidAsString());
			cir.setReturnValue(true);
		}
	}
}
