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

import he.compat.YangJianGuard;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 杨戬不吃任何状态效果。
 *
 * <p>附加模组的鬼域、沉寂、断念、失明/失聪、意识空白等最终都走
 * {@code LivingEntity#addStatusEffect}。在 HEAD 直接拒绝，比逐个技能打补丁可靠；
 * 主模组自己的正面/负面效果也不会落在他身上，符合“不能对他造成任何影响”。
 */
@Mixin(LivingEntity.class)
public abstract class YangJianStatusEffectMixin {

	@Inject(method = "addStatusEffect(Lnet/minecraft/entity/effect/StatusEffectInstance;)Z",
			at = @At("HEAD"), cancellable = true)
	private void eon$blockYangJianEffect(StatusEffectInstance effect,
			CallbackInfoReturnable<Boolean> cir) {
		if (YangJianGuard.isProtected((LivingEntity) (Object) this)) {
			cir.setReturnValue(false);
		}
	}

	/**
	 * 1.20.1 的 {@code /effect} 与 {@code setStatusEffect} 走的是两参重载；
	 * 只拦一参的 final 入口会漏掉命令和直接 set，故两参也要拦。
	 */
	@Inject(method = "addStatusEffect(Lnet/minecraft/entity/effect/StatusEffectInstance;Lnet/minecraft/entity/Entity;)Z",
			at = @At("HEAD"), cancellable = true)
	private void eon$blockYangJianEffectSourced(StatusEffectInstance effect, Entity source,
			CallbackInfoReturnable<Boolean> cir) {
		if (YangJianGuard.isProtected((LivingEntity) (Object) this)) {
			cir.setReturnValue(false);
		}
	}

	/** 直接写 activeStatusEffects 的入口也挡掉，避免绕过 addStatusEffect。 */
	@Inject(method = "setStatusEffect(Lnet/minecraft/entity/effect/StatusEffectInstance;Lnet/minecraft/entity/Entity;)V",
			at = @At("HEAD"), cancellable = true)
	private void eon$blockYangJianSetEffect(StatusEffectInstance effect, Entity source,
			org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
		if (YangJianGuard.isProtected((LivingEntity) (Object) this)) {
			ci.cancel();
		}
	}
}
