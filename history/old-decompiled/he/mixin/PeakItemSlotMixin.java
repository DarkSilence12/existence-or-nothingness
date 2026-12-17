package he.mixin;

import he.bell.BellSnapshot;
import net.minecraft.class_1263;
import net.minecraft.class_1661;
import net.minecraft.class_1735;
import net.minecraft.class_1799;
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
 * <p>箱子、漏斗、潜影盒、工作台、末影箱、村民交易等只要不是 {@link class_1661}，
 * 一律拒绝。玩家自己背包/护甲/副手之间的挪动不受影响。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1735.class)
public abstract class PeakItemSlotMixin {

	@Shadow
	@Final
	public class_1263 inventory;

	@Inject(method = "setStack", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakSet(class_1799 stack, CallbackInfo ci) {
		if (!stack.method_7960() && BellSnapshot.isLocked(stack)
				&& !(this.inventory instanceof class_1661)) {
			ci.cancel();
		}
	}

	@Inject(method = "insertStack(Lnet/minecraft/item/ItemStack;I)Lnet/minecraft/item/ItemStack;",
			at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakInsert(class_1799 stack, int count,
									 CallbackInfoReturnable<class_1799> cir) {
		if (BellSnapshot.isLocked(stack) && !(this.inventory instanceof class_1661)) {
			// 返回原堆叠 = 一个都没插进去
			cir.setReturnValue(stack);
		}
	}

	@Inject(method = "canInsert", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakCanInsert(class_1799 stack,
										CallbackInfoReturnable<Boolean> cir) {
		if (BellSnapshot.isLocked(stack) && !(this.inventory instanceof class_1661)) {
			cir.setReturnValue(false);
		}
	}
}
