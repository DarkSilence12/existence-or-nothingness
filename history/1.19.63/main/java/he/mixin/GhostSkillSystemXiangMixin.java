package he.mixin;

import com.xie.smfs.manager.GhostSkillSystem;
import he.client.GhostSkillTypeOverride;
import he.client.GuiXiangBaseSkillBridge;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼相自动技能桥：非五鬼的 V/G/N/J 直接复用本体技能分发。
 *
 * <p>只在客户端生效。进入本体方法前把「当前鬼类型」临时换成目标鬼，
 * 让本体按目标鬼走技能表、等级、冷却、鬼域门槛和沉默判定。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = GhostSkillSystem.class, priority = 900)
public abstract class GhostSkillSystemXiangMixin {

	@Inject(method = "getCurrentSkillType", at = @At("HEAD"), cancellable = true)
	private static void eon$xiangType(PlayerEntity player, CallbackInfoReturnable<String> cir) {
		String override = GhostSkillTypeOverride.get();
		if (override != null) {
			cir.setReturnValue(override);
		}
	}

	@Inject(method = "handleVKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$xiangV(PlayerEntity player, CallbackInfo ci) {
		if (GuiXiangBaseSkillBridge.handleV(player)) {
			ci.cancel();
		}
	}

	@Inject(method = "handleGKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$xiangG(PlayerEntity player, CallbackInfo ci) {
		if (GuiXiangBaseSkillBridge.handleG(player)) {
			ci.cancel();
		}
	}

	@Inject(method = "handleNKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$xiangN(PlayerEntity player, CallbackInfo ci) {
		if (GuiXiangBaseSkillBridge.handleN(player)) {
			ci.cancel();
		}
	}

	@Inject(method = "handleJKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$xiangJ(PlayerEntity player, CallbackInfo ci) {
		if (GuiXiangBaseSkillBridge.handleJ(player)) {
			ci.cancel();
		}
	}
}
