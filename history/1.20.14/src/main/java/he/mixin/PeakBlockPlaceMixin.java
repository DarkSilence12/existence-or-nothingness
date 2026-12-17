package he.mixin;

import he.bell.BellSnapshot;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.util.ActionResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 巅峰虚影方块物品不能放置。
 *
 * <p>如果能把虚影方块摆到世界里，5 分钟后原背包一恢复，世界里的方块就是白送的。
 * 这里在 {@link BlockItem#useOnBlock} 直接拒绝；食物、药水等消耗品不受影响。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(BlockItem.class)
public abstract class PeakBlockPlaceMixin {

	@Inject(method = "useOnBlock", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakPlace(ItemUsageContext context,
									CallbackInfoReturnable<ActionResult> cir) {
		if (context != null && BellSnapshot.isPeak(context.getStack())) {
			cir.setReturnValue(ActionResult.FAIL);
		}
	}
}
