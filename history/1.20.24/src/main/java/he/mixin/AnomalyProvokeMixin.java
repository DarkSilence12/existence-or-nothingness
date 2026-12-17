package he.mixin;

import he.ritual.AnomalyEffects;
import he.ritual.AnomalyPassives;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 异类「存在稀薄」的另一半：<b>先打它</b>才算激怒。
 *
 * <p>任何生物被异类玩家打中时（近战 / 箭 / 灵异伤害都算，
 * 因为都走 {@code LivingEntity#damage} 且带 attacker），
 * 把这只生物记为「可以反锁异类」60 秒。
 * 判定在 {@link AnomalyPassives#canTarget}。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(LivingEntity.class)
public abstract class AnomalyProvokeMixin {

	@Inject(method = "damage", at = @At("HEAD"))
	private void eon$markProvoked(DamageSource source, float amount,
								  CallbackInfoReturnable<Boolean> cir) {
		if (source == null) {
			return;
		}
		// 记忆回放体不参与「被打→激怒反锁」链路（canTarget 也已对回放体恒 false）
		if (he.entity.EchoEntity.isMemoryReplay((LivingEntity) (Object) this)) {
			return;
		}
		Entity attacker = source.getAttacker();
		if (attacker instanceof ServerPlayerEntity player
				&& AnomalyEffects.isAnomaly(player)) {
			AnomalyPassives.markProvoked((LivingEntity) (Object) this);
		}
	}
}
