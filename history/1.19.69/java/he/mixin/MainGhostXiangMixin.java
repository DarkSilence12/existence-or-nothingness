package he.mixin;

import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.MainGhostManager;
import he.skill.GuiXiangState;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 化相期间把「主鬼是不是某类驾驭物」虚拟成目标鬼的驾驭物。
 *
 * <p>主包一些技能/鬼域入口会直接问
 * {@code MainGhostManager.isMainGhostType(player, XxxGhostEyeItem.class)}，
 * 不看 {@code GhostSkillSystem.getCurrentSkillType}。这里按当前相查到的
 * {@link BaseGhostEyeItem} 动态判断，不写任何具体鬼名。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(MainGhostManager.class)
public abstract class MainGhostXiangMixin {

	@Inject(method = "isMainGhostType", at = @At("HEAD"), cancellable = true)
	private static void eon$xiangMainType(PlayerEntity player, Class<?> ghostType,
			CallbackInfoReturnable<Boolean> cir) {
		if (player == null || ghostType == null || !GuiXiangState.isActive(player)) {
			return;
		}
		BaseGhostEyeItem item = GuiXiangState.itemFor(GuiXiangState.activeType(player));
		if (item != null && ghostType.isInstance(item)) {
			cir.setReturnValue(true);
		}
	}
}
