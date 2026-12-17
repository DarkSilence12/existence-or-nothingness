package he.mixin;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.bell.BellSnapshot;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.world.World;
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
	private void eon$blockPeakGhostUse(World world, PlayerEntity user, Hand hand,
									   CallbackInfoReturnable<TypedActionResult<ItemStack>> cir) {
		if (user == null) {
			return;
		}
		ItemStack stack = user.getStackInHand(hand);
		if (BellSnapshot.isPeak(stack)) {
			cir.setReturnValue(TypedActionResult.fail(stack));
		}
	}
}
