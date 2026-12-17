package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import he.skill.GuiXiangVirtualMain;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼相开目标鬼域时，把主鬼槽临时虚拟成目标驾驭物 / 类型 / 等级。
 *
 * <p>只在 {@link GuiXiangVirtualMain#isActive()} 为 true 的极短调用栈里生效，
 * 平时所有驾驭查询仍是真实鬼相，不会让 HUD / 驾驭界面 / 化相判定误判。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEvents.class)
public abstract class PlayerEventsGhostSlotMixin {

	@Inject(method = "getGhostSlotItem", at = @At("HEAD"), cancellable = true)
	private static void eon$virtualItem(PlayerEntity player, int slotIndex,
			CallbackInfoReturnable<ItemStack> cir) {
		ItemStack virtual = GuiXiangVirtualMain.virtualItem(player, slotIndex);
		if (virtual == null) {
			virtual = GuiXiangVirtualMain.clientItem(player, slotIndex);
		}
		if (virtual != null) {
			cir.setReturnValue(virtual);
		}
	}

	@Inject(method = "getGhostTypeInSlot", at = @At("HEAD"), cancellable = true)
	private static void eon$virtualType(PlayerEntity player, int slotIndex,
			CallbackInfoReturnable<String> cir) {
		String virtual = GuiXiangVirtualMain.virtualType(player, slotIndex);
		if (virtual == null) {
			virtual = GuiXiangVirtualMain.clientType(player, slotIndex);
		}
		if (virtual != null) {
			cir.setReturnValue(virtual);
		}
	}

	@Inject(method = "getGhostSlotLevel", at = @At("HEAD"), cancellable = true)
	private static void eon$virtualLevel(PlayerEntity player, int slotIndex,
			CallbackInfoReturnable<Integer> cir) {
		Integer virtual = GuiXiangVirtualMain.virtualLevel(player, slotIndex);
		if (virtual == null) {
			virtual = GuiXiangVirtualMain.clientLevel(player, slotIndex);
		}
		if (virtual != null) {
			cir.setReturnValue(virtual);
		}
	}
}
