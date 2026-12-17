package he.compat.guiyubuding.mixin;

import he.compat.GuiyuBudingCompat;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 鬼公交的六成被动。
 *
 * <p>补丁的 {@code executePassive} 是空手攻击 / 推挤共用的入口，
 * 进来后才用槽位查等级；化相期间查到的是鬼相等级，所以每一拳都会触发。
 * 这里在化相成鬼公交时用六成数值重跑一遍，并拦掉补丁原版。
 *
 * <p>复苏值走 {@code addBusRevivalDegree}：补丁 tick 每秒 +10、
 * 被动命中 +40/-15，全部在这里按 0.6 收口。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = com.xing.handler.GhostBusPassiveHandler.class, remap = false)
public abstract class GuiyuBusXiangMixin {

	@Inject(method = "executePassive", at = @At("HEAD"), cancellable = true)
	private static void eon$busPassiveSixty(ServerPlayerEntity player, LivingEntity target, CallbackInfo ci) {
		if (GuiyuBudingCompat.isXiang(player, "ghost_bus")) {
			GuiyuBudingCompat.busPassive60(player, target);
			ci.cancel();
		}
	}

	@Inject(method = "addBusRevivalDegree", at = @At("HEAD"), cancellable = true)
	private static void eon$busRevivalSixty(ServerPlayerEntity player, int increase, int decrease, CallbackInfo ci) {
		if (GuiyuBudingCompat.isXiang(player, "ghost_bus")) {
			GuiyuBudingCompat.addBusRevival60(player, increase, decrease);
			ci.cancel();
		}
	}
}
