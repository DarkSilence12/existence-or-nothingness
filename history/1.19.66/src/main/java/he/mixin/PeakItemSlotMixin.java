package he.mixin;

import he.bell.BellSnapshot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 巅峰虚影物品和铃本身不能放进非玩家容器。
 *
 * <p>箱子、漏斗、潜影盒、工作台、末影箱、村民交易等只要不是 {@link PlayerInventory}，
 * 一律拒绝。玩家自己背包/护甲/副手之间的挪动不受影响。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(Slot.class)
public abstract class PeakItemSlotMixin {

	@Shadow
	@Final
	public Inventory inventory;

	@Inject(method = "setStack", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakSet(ItemStack stack, CallbackInfo ci) {
		if (!stack.isEmpty() && BellSnapshot.isLocked(stack)
				&& !(this.inventory instanceof PlayerInventory)) {
			ci.cancel();
		}
	}

	@Inject(method = "insertStack(Lnet/minecraft/item/ItemStack;I)Lnet/minecraft/item/ItemStack;",
			at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakInsert(ItemStack stack, int count,
									 CallbackInfoReturnable<ItemStack> cir) {
		if (BellSnapshot.isLocked(stack) && !(this.inventory instanceof PlayerInventory)) {
			// 返回原堆叠 = 一个都没插进去
			cir.setReturnValue(stack);
		}
	}

	@Inject(method = "canInsert", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakCanInsert(ItemStack stack,
										CallbackInfoReturnable<Boolean> cir) {
		if (BellSnapshot.isLocked(stack) && !(this.inventory instanceof PlayerInventory)) {
			cir.setReturnValue(false);
		}
	}
}
