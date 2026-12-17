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
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 血量被直接写成 0 的兜底（铃的死亡触发）。
 *
 * <p>本体 26.10.24 的灵异伤害穿透（{@code PlayerEvents.applySpiritDamageWithPenetration}）
 * 最后一步是 {@code player.setHealth(max(0, 血 - 穿透))}，<b>不经过
 * {@code LivingEntity#damage}</b>，所以既不会触发 {@code ALLOW_DEATH}，
 * 也不会调 {@code onDeath}——玩家就停在 0 血，等鬼域附属的「幻觉复活」
 * 把他救回来（代价是灵异属性全部清空）。
 *
 * <p>这里在所有 {@code setHealth} 返回后看一眼：玩家血量 ≤ 0 就让铃按死亡触发
 * 的规则接手（有巅峰 + 冷却好了 + 铃魂 ≥ 3），救回来就不再是 0 血，
 * 后面谁想判死都会被 {@code BellBody} 的余波窗口拦住。
 */
@Mixin(LivingEntity.class)
public abstract class ZeroHealthBellMixin {

	@Inject(method = "setHealth", at = @At("RETURN"))
	private void eon$watchZeroHealth(float health, CallbackInfo ci) {
		if (health > 0.0F) {
			return;
		}
		if (!((Object) this instanceof ServerPlayerEntity player)) {
			return;
		}
		BellBody.onHealthZero(player);
	}
}
