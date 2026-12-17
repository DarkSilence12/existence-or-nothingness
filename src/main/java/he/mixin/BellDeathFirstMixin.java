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
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 死亡入口的最高优先级闸门（铃）。
 *
 * <p>{@code ServerPlayerEntity#onDeath} 上有多个模组抢：鬼域附属（Fabric 的
 * {@code ServerPlayerEvents.ALLOW_DEATH}，priority 1000）会在 HEAD 直接
 * {@code cancel()} 并发「幻觉复活」，一旦它先取消，后面 priority 低的注入
 * （包括 {@code ServerPlayerDeathCompatMixin}）整个不会执行——铃的死亡触发
 * 连被问到的机会都没有。
 *
 * <p>所以这里用 priority 2000 抢在它前面：铃已经救回来（余波窗口内）或本次
 * 能救回，就直接取消死亡，轮不到鬼域附属清空灵异属性。
 */
@Mixin(value = ServerPlayerEntity.class, priority = 2000)
public abstract class BellDeathFirstMixin {

	@Inject(method = "onDeath", at = @At("HEAD"), cancellable = true)
	private void eon$bellFirst(DamageSource source, CallbackInfo ci) {
		ServerPlayerEntity player = (ServerPlayerEntity) (Object) this;
		if (BellBody.wasJustRescued(player)) {
			// 血量已经被铃拉回来了，这发 onDeath 是同一发伤害的余波
			ci.cancel();
			return;
		}
		if (BellBody.guardDeath(player)) {
			ci.cancel();
		}
	}
}
