package he.mixin;

import com.xie.smfs.manager.GhostDomainManager;
import he.api.GuiXiangApi;
import he.skill.GuiXiangState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 主包 / 附属鬼的技能包在鬼相化相期间放行。
 *
 * <p>本体每个技能包都会走 {@code canUseGhostSkill(player, 鬼类型, 驾驭物, 等级)}，
 * 它默认只认主鬼槽里真的是那只鬼的驾驭物。化相时主鬼槽是鬼相，
 * 所以这里按「当前相的类型 + 相等级」放行，不按任何具体鬼名写死。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostDomainManager.class)
public abstract class GhostDomainXiangCompatMixin {

	@Inject(method = "canUseGhostSkill", at = @At("HEAD"), cancellable = true)
	private static void eon$xiangCanUse(PlayerEntity player, String ghostType, Item ghostItem,
			int requiredLevel, CallbackInfoReturnable<GhostDomainManager.SkillCheckResult> cir) {
		if (player == null || ghostType == null || !GuiXiangState.isActive(player)) {
			return;
		}
		String current = GuiXiangState.activeType(player);
		if (!ghostType.equals(current)) {
			return;
		}
		int level = GuiXiangState.activeLevel(player);
		if (requiredLevel > 0 && level < requiredLevel) {
			cir.setReturnValue(GhostDomainManager.SkillCheckResult.LEVEL_TOO_LOW);
		} else {
			cir.setReturnValue(GhostDomainManager.SkillCheckResult.SUCCESS);
		}
	}

	@Inject(method = "disableGhostDomain", at = @At("HEAD"))
	private static void eon$closeApiDomain(PlayerEntity player, CallbackInfo ci) {
		if (player instanceof ServerPlayerEntity serverPlayer && GuiXiangState.isActive(serverPlayer)) {
			GuiXiangApi.closeDomain(serverPlayer, GuiXiangState.activeType(serverPlayer));
		}
	}
}
