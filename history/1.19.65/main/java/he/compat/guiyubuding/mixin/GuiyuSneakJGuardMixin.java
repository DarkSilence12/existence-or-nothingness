package he.compat.guiyubuding.mixin;

import he.skill.GuiXiangState;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼相潜行 + J 解除化相时，拦掉补丁的 J 键技能。
 *
 * <p>补丁在客户端给 {@code ghost_bus} / {@code ghost_blood_lake} 注册了
 * 独立的 J fallback，会在潜行时也无条件发 {@code guiyubuding:j_skill}。
 * 鬼相的解除走的是 {@code ACTION_ATTACK}，但补丁这个包也会在同一 tick
 * 到达服务端；只要主鬼槽还虚拟着目标鬼，就会把鬼公交 / 鬼血湖的 J
 * 放出来。这里在补丁的 J 分发入口直接拒绝：潜行中的鬼相不接任何
 * 补丁 J 技能，解除仍然由 {@code GuiXiangSkillController} 处理。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = com.xing.handler.GhostSkillPacketInterceptor.class, remap = false)
public abstract class GuiyuSneakJGuardMixin {

	@Inject(method = "isGuiyubudingMainGhost", at = @At("HEAD"), cancellable = true)
	private static void eon$blockPatchJWhileSneaking(ServerPlayerEntity player,
			CallbackInfoReturnable<Boolean> cir) {
		if (player != null && player.isSneaking() && GuiXiangState.isActive(player)) {
			cir.setReturnValue(false);
		}
	}
}
