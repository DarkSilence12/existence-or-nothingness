package he.mixin;

import com.xie.smfs.event.PlayerDeathHandler;
import he.player.DeathCompat;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 本体的死亡处理只允许在一次死亡里执行一次。
 *
 * <p>正常死亡：本体在 {@code ALLOW_DEATH} 里调用，HEAD 记录已处理；
 * 随后的 {@code onDeath} 看到记录就不再补挂。
 *
 * <p>绕过 {@code ALLOW_DEATH} 的秒杀：{@code onDeath} 先补挂一次，记录已处理；
 * 如果外层伤害链随后又走到本体监听器，这里直接取消第二次调用，
 * 避免重复生成玩家鬼魂 / 重复发死亡界面。
 */
@Mixin(PlayerDeathHandler.class)
public abstract class PlayerDeathHandlerMixin {

	@Inject(method = "handlePlayerDeath", at = @At("HEAD"), cancellable = true)
	private static void eon$dedupeDeathHandling(ServerPlayerEntity player, DamageSource source,
												 CallbackInfo ci) {
		if (DeathCompat.wasHandled(player)) {
			ci.cancel();
			return;
		}
		DeathCompat.markHandled(player);
		// 异类死亡：记下「欠一次五鬼重嵌」，转世 / 旁观转世 / 重启后上线都会补
		he.anomaly.AnomalyGhostRestore.markDeath(player);
	}
}
