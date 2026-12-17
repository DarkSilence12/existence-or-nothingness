/*
 * Existence or Nothingness（存在与虚无）
 * Copyright (c) 2026 长河 (ChangHe)
 *
 * 源代码：MIT License（仅限代码，详见工程根目录 LICENSE）。
 * 美术与内容资产：All Rights Reserved（详见 LICENSE-ASSETS）。
 *
 * @author 长河
 * @license MIT
 */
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
		// 记忆线会接住的死亡（鬼母 + 存在异类 + 还有线）：本体这一整套副作用
		// （死亡界面 / 玩家鬼魂 / 「欠一次五鬼重嵌」）必须整段跳过，
		// 否则玩家被救回来后还留着一次死亡的尾巴。放弃复活的真死不在其中。
		if (he.skill.memory.MemoryLineEvents.intercepting(player)) {
			ci.cancel();
			return;
		}
		if (DeathCompat.wasHandled(player)) {
			ci.cancel();
			return;
		}
		DeathCompat.markHandled(player);
		// 异类死亡：记下「欠一次五鬼重嵌」，转世 / 旁观转世 / 重启后上线都会补
		he.anomaly.AnomalyGhostRestore.markDeath(player);
	}
}
