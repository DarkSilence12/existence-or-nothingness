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

import he.bell.BellBody;
import he.player.DeathCompat;
import he.player.DeathKeep;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 玩家死亡入口兜底。
 *
 * <p>priority 900 低于鬼域附属的 1000：如果它因为「神模式 / 无限重启保护」
 * 在 HEAD 取消这次死亡，我们的回调不会被插入执行，不会误发死亡界面。
 *
 * <p>否则在真正进入 {@code onDeath} 时：
 * <ol>
 *   <li>铃的死亡触发兜底：{@code ALLOW_DEATH} 只由 {@code LivingEntity#damage}
 *       里的重定向触发，本体的灵异伤害穿透 / 秒杀 / 强制击杀直接写血量再调
 *       {@code onDeath}，事件根本不会来。这里补上，救回来就整段取消死亡；</li>
 *   <li>标记「正在死亡」，让 {@code dropItem} 截留驾驭物；</li>
 *   <li>如果本体没有处理过这次死亡（例如秒杀直接调用 {@code onDeath}），
 *       补挂 {@code PlayerDeathHandler.handlePlayerDeath}，恢复本体的特殊死亡界面。</li>
 * </ol>
 */
@Mixin(value = ServerPlayerEntity.class, priority = 900)
public abstract class ServerPlayerDeathCompatMixin {

	@Inject(method = "onDeath", at = @At("HEAD"), cancellable = true)
	private void eon$compatPlayerDeath(DamageSource source, CallbackInfo ci) {
		ServerPlayerEntity player = (ServerPlayerEntity) (Object) this;
		if (BellBody.wasJustRescued(player)) {
			// 铃刚救回来，这发 onDeath 是同一发伤害的余波，整段死亡不执行
			ci.cancel();
			return;
		}
		if (BellBody.guardDeath(player)) {
			// 铃已经把人拉回来了：不走死亡流程（不掉落、不发死亡界面、不清属性）
			ci.cancel();
			return;
		}
		DeathKeep.beginDeath(player);
		DeathCompat.onPlayerDeath(player, source);
	}
}
