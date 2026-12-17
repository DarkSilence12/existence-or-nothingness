package he.compat.gs;

import com.dls.smfsgs.network.GhostUmbrellaSkillPackets;
import com.xie.smfs.manager.MainGhostManager;
import he.skill.GuiXiangState;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼伞附属（smfs-gs）适配：化相成鬼伞后，让它的技能包认得出「体内有鬼伞」。
 *
 * <p>鬼伞的技能包开头都会查 {@code getGhostUmbrellaSlot(player)}：
 * 它不走 {@code PlayerEvents.getGhostTypeInSlot}，而是直接翻玩家的鬼槽 NBT，
 * 找 {@code SmfsGs.GHOST_UMBRELLA_TAMEABLE} 且没有 {@code ghs_umbrella_fake} 的槽。
 * 化相时真实主鬼槽仍是鬼相，所以它永远返回 -1，技能全部静默拒绝。
 *
 * <p>这里只在「正在化相成 {@code ghost_umbrella}」时把这个查询指到主鬼槽，
 * 等级同样用相等级顶上；化相一结束立刻恢复原样。
 *
 * <p>鬼伞是附属类，不在映射表里，所以整只 mixin {@code remap = false}；
 * 独立 {@code required: false} 的配置保证没装鬼伞时整份跳过。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = GhostUmbrellaSkillPackets.class, remap = false)
public abstract class GhostUmbrellaSkillCompatMixin {

	private static final String GHOST_UMBRELLA = "ghost_umbrella";

	@Inject(method = "getGhostUmbrellaSlot", at = @At("HEAD"), cancellable = true,
			require = 0, remap = false)
	private static void eon$umbrellaSlot(PlayerEntity player, CallbackInfoReturnable<Integer> cir) {
		if (player == null || !GuiXiangState.isActive(player)) {
			return;
		}
		if (!GHOST_UMBRELLA.equals(GuiXiangState.activeType(player))) {
			return;
		}
		int main = MainGhostManager.getMainGhostSlot(player);
		if (main >= 0) {
			cir.setReturnValue(main);
		}
	}

	@Inject(method = "getGhostUmbrellaSlotLevel", at = @At("HEAD"), cancellable = true,
			require = 0, remap = false)
	private static void eon$umbrellaLevel(PlayerEntity player, CallbackInfoReturnable<Integer> cir) {
		if (player == null || !GuiXiangState.isActive(player)) {
			return;
		}
		if (!GHOST_UMBRELLA.equals(GuiXiangState.activeType(player))) {
			return;
		}
		cir.setReturnValue(GuiXiangState.activeLevel(player));
	}
}
