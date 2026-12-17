package he.mixin;

import he.ritual.AnomalyEffects;
import he.skill.WuxingBanish;
import he.skill.WuxingVanish;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 无形鬼的两段「不受伤害」：吞掉玩家受到的伤害。
 *
 * <ul>
 *   <li><b>J · 抹去身形</b>：出手后 1 秒内免疫一切伤害；</li>
 *   <li><b>四级 · 放逐</b>：被关进虚无的目标 8 秒内无法被攻击。</li>
 * </ul>
 *
 * <p>另外接上异类的被动：挨打时自动触发一次「抹去自身」并免掉这一下。
 * 物理伤害无冷却、灵异伤害 3 秒冷却，判定在 {@link AnomalyEffects}。
 *
 * <p>挂在 {@code PlayerEntity#damage} 上而不是 Fabric 的 {@code ALLOW_DAMAGE}：
 * 后者只要有别的监听器先返回 false 就会短路，挡不住的情况会漏。
 * 玩家这边必须单独挂 —— {@code PlayerEntity} 覆写了 {@code damage}，
 * 挂在 {@code LivingEntity} 上走不到。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEntity.class)
public abstract class WuxingPlayerDamageGuardMixin {

	@Inject(method = "damage", at = @At("HEAD"), cancellable = true)
	private void eon$guardDamage(DamageSource source, float amount,
								 CallbackInfoReturnable<Boolean> cir) {
		PlayerEntity self = (PlayerEntity) (Object) this;
		if (WuxingVanish.isImmune(self) || WuxingBanish.isBanished(self)) {
			cir.setReturnValue(false);
			return;
		}
		if (self instanceof ServerPlayerEntity serverPlayer
				&& AnomalyEffects.tryAutoVanish(serverPlayer, source)) {
			cir.setReturnValue(false);
		}
	}
}
