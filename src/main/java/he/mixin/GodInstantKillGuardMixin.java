package he.mixin;

import com.xie.smfs.util.InstantKillUtil;
import he.god.GodImmunity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 神格免疫 · 本体的秒杀链对神失效。
 *
 * <p>{@code InstantKillUtil#executePlayerInstantKill} 不走 {@code damage}：
 * 它先 {@code setHealth(0)}，再<b>直接调 {@code player.onDeath()}</b>。
 * 血量那一半已经被 {@code GodHealthGuardMixin} 拦住了，但 {@code onDeath}
 * 会照常触发死亡界面、掉落、鬼魂召回 —— 所以从入口一刀切掉。
 *
 * <p>这条路径上的常客：复苏值到 1000 的「自我处决」、十层鬼域秒杀、
 * 斩杀链里绕过 {@code ALLOW_DAMAGE} 的那些分支。
 *
 * <p>单参数重载会委派到这里的双参数版本，所以拦一处就够。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(InstantKillUtil.class)
public abstract class GodInstantKillGuardMixin {

	@Inject(method = "executePlayerInstantKill(Lnet/minecraft/server/network/ServerPlayerEntity;"
			+ "Lnet/minecraft/entity/damage/DamageSource;)Z", at = @At("HEAD"), cancellable = true)
	private static void eon$noInstantKill(ServerPlayerEntity player, DamageSource source,
										  CallbackInfoReturnable<Boolean> cir) {
		if (GodImmunity.active(player)) {
			cir.setReturnValue(false);
		}
	}
}
