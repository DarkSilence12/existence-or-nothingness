package he.mixin;

import com.xie.smfs.manager.GhostSkillSystem;
import he.client.WushiSkillKeys;
import he.network.ModNetworking;
import he.skill.WuwoRoute;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 无我鬼的按键直通（<b>仅客户端</b>）。
 *
 * <h2>为什么要绕开本体</h2>
 * 本体的 {@code handleV/G/NKeySkill} 在派发之前有一道「没鬼域就 return」的闸门：
 * <pre>
 *   if (!(拿碎片 || 白名单鬼类型 || GhostDomainManager.isGhostDomainActive(player))) return;
 * </pre>
 * 白名单里是葬礼鬼 / 愿望鬼 / 鬼湖这些本体自己的鬼，<b>无我鬼不在里面</b>，
 * 所以主鬼是无我鬼、又没张鬼域时，V / G 会被<b>静默吞掉</b>：
 * 我们注册的 handler 一次都不会被调用，连提示都没有。
 *
 * <p>无我鬼的设定就是「没有鬼域」，它自己的两个技能（失我 / 丢失自我）
 * 也从来不看域 —— 所以这里和 {@link WuxingSkillBypassMixin} 一样，
 * 只要当前算无我鬼，就在 HEAD 把意图直接发给服务端，并取消本体流程。
 *
 * <p>不绕开的东西仍然不绕开：等级、冷却、自我值、丢失自我里的崩解判定
 * 全在服务端 {@code WuwoSkillController} 里，改客户端绕不过规则。
 * J（抹除意识）本来就没有鬼域闸门，不在这里碰。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostSkillSystem.class)
public abstract class WuwoSkillBypassMixin {

	@Inject(method = "handleVKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$passV(PlayerEntity player, CallbackInfo ci) {
		if (eon$shouldHandle(player)) {
			WushiSkillKeys.sendAction(ModNetworking.ACTION_WUWO_BORROW);
			ci.cancel();
		}
	}

	@Inject(method = "handleGKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$passG(PlayerEntity player, CallbackInfo ci) {
		if (eon$shouldHandle(player)) {
			WushiSkillKeys.sendAction(ModNetworking.ACTION_WUWO_SELFLESS);
			ci.cancel();
		}
	}

	@Inject(method = "handleNKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$passN(PlayerEntity player, CallbackInfo ci) {
		if (eon$shouldHandle(player)) {
			WushiSkillKeys.sendAction(ModNetworking.ACTION_TENTH);
			ci.cancel();
		}
	}

	/**
	 * 这次按键要不要由本模组直接接管。
	 *
	 * <p>「被封印 / 被放逐 / 意识空白」这三种情况<b>不接管</b>：
	 * {@link GhostSkillSealMixin} 已经在同一个 HEAD 上取消过一次并给了提示，
	 * 那里放行了的话我们这里再发一遍包，服务端还会再拦一次、再刷一条消息。
	 */
	private static boolean eon$shouldHandle(PlayerEntity player) {
		if (!WuwoRoute.isWuwoCurrent(player)) {
			return false;
		}
		if (he.skill.WuxingBanish.isBanished(player)) {
			return false;
		}
		if (player.hasStatusEffect(he.registry.ModEffects.WUWO_BLANK)) {
			return false;
		}
		return !he.skill.WunianSeal.isSealed(player);
	}
}
