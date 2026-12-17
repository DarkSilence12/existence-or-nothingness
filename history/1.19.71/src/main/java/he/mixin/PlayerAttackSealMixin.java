package he.mixin;

import he.skill.WunianSeal;
import he.skill.WuxingBanish;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 「断念 / 沉寂」期间<b>玩家不能攻击</b>；被放逐进虚无时同样不能攻击。
 *
 * <p>注入点选 {@code PlayerEntity#attack(Entity)} 的 HEAD：这是服务端真正结算
 * 近战伤害的入口（客户端只是发交互包）。在这里取消，伤害、击退、附魔
 * 全部不会发生，也不需要碰客户端的动画。
 *
 * <p>只对<b>被封印 / 被放逐的玩家</b>生效，正常玩家的一次攻击都不受影响。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEntity.class)
public abstract class PlayerAttackSealMixin {

	@Inject(method = "attack", at = @At("HEAD"), cancellable = true)
	private void eon$blockSealedAttack(Entity target, CallbackInfo ci) {
		PlayerEntity self = (PlayerEntity) (Object) this;
		if (WuxingBanish.isBanished(self)) {
			self.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + he.ExistenceOrNothingness.MOD_ID + ".wuxing.banished_self"), true);
			ci.cancel();
			return;
		}
		if (WunianSeal.isSealed(self)) {
			WunianSeal.notifySealed(self);
			ci.cancel();
			return;
		}
		// 无我鬼：意识空白期间不能攻击
		if (self.hasStatusEffect(he.registry.ModEffects.WUWO_BLANK)) {
			self.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + he.ExistenceOrNothingness.MOD_ID + ".wuwo.blank_self"), true);
			ci.cancel();
		}
	}
}
