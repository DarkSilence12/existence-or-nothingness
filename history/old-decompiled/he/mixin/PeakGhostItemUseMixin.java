package he.mixin;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.bell.BellSnapshot;
import net.minecraft.class_1268;
import net.minecraft.class_1271;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1937;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 巅峰虚影驾驭物不能直接使用（否则会白驾驭一只鬼，5 分钟后原驾驭物又回来）。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(BaseGhostEyeItem.class)
public abstract class PeakGhostItemUseMixin {

	@Inject(method = "use", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakGhostUse(class_1937 world, class_1657 user, class_1268 hand,
									   CallbackInfoReturnable<class_1271<class_1799>> cir) {
		if (user == null) {
			return;
		}
		class_1799 stack = user.method_5998(hand);
		if (BellSnapshot.isPeak(stack)) {
			cir.setReturnValue(class_1271.method_22431(stack));
		}
	}
}
