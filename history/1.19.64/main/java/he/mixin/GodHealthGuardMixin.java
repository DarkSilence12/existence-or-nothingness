package he.mixin;

import he.god.GodImmunity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 神格免疫 · 血量写不低。
 *
 * <p>本体的秒杀 / 灵异穿透 / 复苏值处决里有一半是<b>绕开 {@code damage()} 直接写
 * {@code setHealth}</b>（见 {@code applySpiritDamageWithPenetration}、
 * {@code BellBody} 的注释），{@code ALLOW_DAMAGE} 根本看不到它们。
 *
 * <p>这里在所有 {@code setHealth} 之前看一眼：神要把血<b>调低</b>就直接取消。
 * 加血（回满 / 重生 / 信标）照常。终局阶段放行，让终局演出能正常走。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(LivingEntity.class)
public abstract class GodHealthGuardMixin {

	@Inject(method = "setHealth", at = @At("HEAD"), cancellable = true)
	private void eon$lockGodHealth(float health, CallbackInfo ci) {
		if (!((Object) this instanceof ServerPlayerEntity player)) {
			return;
		}
		if (health >= player.getHealth()) {
			return;
		}
		if (GodImmunity.active(player)) {
			ci.cancel();
		}
	}
}
