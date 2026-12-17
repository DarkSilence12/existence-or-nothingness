package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import he.god.GodImmunity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 神格免疫 · 灵异伤害一进来就被抹成 0。
 *
 * <h2>为什么 ALLOW_DAMAGE 不够</h2>
 * <p>本体 {@code handleSpiritDamage} 的结算是「先 {@code player.damage()}，再比对
 * {@code 血少了多少}，不够就 {@code setHealth(血 - 差值)}」。神把 {@code damage()} 取消了，
 * 于是 <b>{@code actualDamage = 0}</b>，本体认为「一点都没打进去」，
 * 转头用 {@code setHealth} 把<b>整下灵异伤害</b>直接写进血量 —— 免疫反而变成全额穿透。
 *
 * <p>所以要在源头拦：神的 {@code handleSpiritDamage} 直接返回 0，
 * 灵异值不掉、血不掉、也不会有穿透补刀。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEvents.class)
public abstract class GodSpiritDamageMixin {

	@Inject(method = "handleSpiritDamage", at = @At("HEAD"), cancellable = true)
	private static void eon$noSpiritDamage(PlayerEntity player, float spiritDamageAmount,
										   float baseAmount, DamageSource source,
										   CallbackInfoReturnable<Float> cir) {
		if (GodImmunity.active(player)) {
			cir.setReturnValue(0.0F);
		}
	}
}
