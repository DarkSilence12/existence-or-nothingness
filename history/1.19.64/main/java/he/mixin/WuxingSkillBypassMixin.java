package he.mixin;

import com.xie.smfs.manager.GhostSkillSystem;
import he.client.WushiSkillKeys;
import he.client.WuxingClientState;
import he.network.ModNetworking;
import he.skill.WuxingRoute;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 无形鬼的按键直通（<b>仅客户端</b>）。
 *
 * <h2>为什么要绕开本体</h2>
 * 本体的四个按键入口里有四道闸门，对无形鬼全都是错的：
 * <ol>
 *   <li><b>沉寂检查</b>：被 {@code smfs:silence} 压住就直接 return ——
 *       但无形鬼「被沉寂以后能力依旧可用」；</li>
 *   <li><b>鬼域检查</b>：没有鬼域就 return —— 无形鬼根本没有鬼域；</li>
 *   <li><b>NGV 共享冷却</b>：本体一套 60 秒共享 CD —— V / G 用本模组外置独立 CD，
 *       J 完全没有冷却；</li>
 *   <li><b>多人大服的随机丢键</b>（人多了按概率直接 return）。</li>
 * </ol>
 *
 * <p>所以只要「当前算无形鬼」（主鬼是它，或手里拿着它的碎片），
 * 就在 HEAD 直接把按键意图发出去并取消本体流程。
 * 服务端仍然会做等级 / 目标判定（V / G 还有冷却），改这里绕不开规则。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostSkillSystem.class)
public abstract class WuxingSkillBypassMixin {

	@Inject(method = "handleJKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$passJ(PlayerEntity player, CallbackInfo ci) {
		if (WuxingRoute.isWuxingCurrent(player)) {
			WuxingClientState.sendVanish();
			ci.cancel();
		}
	}

	@Inject(method = "handleVKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$passV(PlayerEntity player, CallbackInfo ci) {
		if (WuxingRoute.isWuxingCurrent(player)) {
			WushiSkillKeys.sendAction(ModNetworking.ACTION_WUXING_BANISH);
			ci.cancel();
		}
	}

	@Inject(method = "handleGKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$passG(PlayerEntity player, CallbackInfo ci) {
		if (WuxingRoute.isWuxingCurrent(player)) {
			WushiSkillKeys.sendAction(ModNetworking.ACTION_WUXING_ERASE);
			ci.cancel();
		}
	}

	@Inject(method = "handleNKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$passN(PlayerEntity player, CallbackInfo ci) {
		if (WuxingRoute.isWuxingCurrent(player)) {
			WushiSkillKeys.sendAction(ModNetworking.ACTION_TENTH);
			ci.cancel();
		}
	}
}
