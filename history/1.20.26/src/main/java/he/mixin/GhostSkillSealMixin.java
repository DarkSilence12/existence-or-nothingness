package he.mixin;

import com.xie.smfs.manager.GhostSkillSystem;
import he.skill.WunianSeal;
import he.skill.WuxingBanish;
import he.skill.WuxingRoute;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 「断念 / 沉寂」期间<b>不能动用厉鬼技能</b>。
 *
 * <p>本体的 J / V / G / N 最终都会走
 * {@code GhostSkillSystem.handleXKeySkill(PlayerEntity)} 这四个静态入口，
 * 本模组自己注册的技能也是从这里面派发出去的。
 * 在这四个 HEAD 上拦一次，等于把「本体鬼 + 附属鬼」的主动技能一次性封住，
 * 不用逐个鬼去改。
 *
 * <p>只对<b>被封印的玩家</b>生效；正常玩家按 J/V/G/N 完全不受影响。
 * 只取消技能派发，不动按键绑定、不发冷却，所以封印结束后技能立刻可用。
 *
 * <p><b>两个例外</b>：
 * <ul>
 *   <li>无形鬼：「被沉寂以后，该鬼能力依旧可用」，主鬼是无形鬼时放行；</li>
 *   <li>被放逐进虚无的玩家：什么技能都不能放（包括无形鬼）。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostSkillSystem.class)
public abstract class GhostSkillSealMixin {

	@Inject(method = "handleVKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealV(PlayerEntity player, CallbackInfo ci) {
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	@Inject(method = "handleGKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealG(PlayerEntity player, CallbackInfo ci) {
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	@Inject(method = "handleNKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealN(PlayerEntity player, CallbackInfo ci) {
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	@Inject(method = "handleJKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealJ(PlayerEntity player, CallbackInfo ci) {
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	/** 该玩家这次按键要不要拦。 */
	private static boolean eon$shouldBlock(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		// 虚无里：任何厉鬼技能都不能放
		if (WuxingBanish.isBanished(player)) {
			return true;
		}
		// 意识空白：什么技能都想不起来（无形鬼也一样）
		if (player.hasStatusEffect(he.registry.ModEffects.WUWO_BLANK)) {
			return true;
		}
		// 无形鬼不受沉寂影响
		if (WuxingRoute.isWuxingCurrent(player)) {
			return false;
		}
		return WunianSeal.isSealed(player);
	}
}
