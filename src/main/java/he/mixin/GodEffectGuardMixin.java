package he.mixin;

import he.god.GodImmunity;
import he.skill.SenseAttackImmunity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 神格免疫 · 负面状态挂不上。
 *
 * <p>拦的是 {@code LivingEntity#addStatusEffect(StatusEffectInstance, Entity)}
 * —— 原版所有上 buff 的路（单参数版本、读档还原、别的模组直接调）最后都落到这里。
 *
 * <p>只拦 {@link net.minecraft.entity.effect.StatusEffectCategory#HARMFUL}：
 * 正面效果（神域给的隐身、别的模组的增益）照常生效。
 *
 * <p><b>鬼域类效果例外</b>：主包把七种鬼域都注册成 HARMFUL，但它们不是「挂在
 * 神身上的负面状态」，而是神域本体。这里放行，否则随身域这座真域根本挂不上，
 * guiyu 那边永远是一张白纸 —— 表现出来的就是「神域看不到」「guiyu 不给我画鬼域」。
 *
 * <p>这样五鬼的被动副作用（无视 · 失明 / 无闻 · 失聪 / 无念 · 断念）
 * 对神一条都挂不上，不必逐个技能去改。
 *
 * <p>1.20.94 起同一个注入点还要挡「感官免疫的外来袭击附带负面」：
 * 死亡凝视鬼的失明 60t、敲门鬼的虚弱 400t 与鬼敲门——判定见 {@link SenseAttackImmunity}。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(LivingEntity.class)
public abstract class GodEffectGuardMixin {

	@Inject(method = "addStatusEffect(Lnet/minecraft/entity/effect/StatusEffectInstance;"
			+ "Lnet/minecraft/entity/Entity;)Z", at = @At("HEAD"), cancellable = true)
	private void eon$blockHarmfulOnGod(StatusEffectInstance effect, Entity source,
									   CallbackInfoReturnable<Boolean> cir) {
		if (!((Object) this instanceof ServerPlayerEntity player)) {
			return;
		}
		if (SenseAttackImmunity.shouldBlockEffect(player, effect)) {
			cir.setReturnValue(false);
			return;
		}
		if (GodImmunity.isHarmful(effect) && !GodImmunity.isDomainEffect(effect)
				&& GodImmunity.active(player)) {
			cir.setReturnValue(false);
		}
	}
}
