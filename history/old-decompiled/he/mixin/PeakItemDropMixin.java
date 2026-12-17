package he.mixin;

import he.bell.BellSnapshot;
import he.player.DeathKeep;
import net.minecraft.class_1542;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 巅峰虚影物品和铃本身不能丢出。
 *
 * <p>5 分钟里如果能把巅峰背包里的东西丢出去，结束一还原原背包就复制了。
 * 铃本身丢出去再 reclaim 也会复制。这里拦掉所有 {@code dropItem} 入口；
 * Q 键走 {@link ServerPlayerPeakDropMixin} 单独拦，避免物品先被移出背包再丢。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1657.class)
public abstract class PeakItemDropMixin {

	@Inject(method = "dropItem(Lnet/minecraft/item/ItemStack;ZZ)Lnet/minecraft/entity/ItemEntity;",
			at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakDrop(class_1799 stack, boolean throwRandomly,
								   boolean retainOwnership,
								   CallbackInfoReturnable<class_1542> cir) {
		// 死亡掉落：驾驭物 / 灵魂铃收进暂存区，重生后归还
		if (DeathKeep.shouldKeep((class_1657) (Object) this, stack)) {
			cir.setReturnValue(null);
			return;
		}
		if (BellSnapshot.isLocked(stack)) {
			cir.setReturnValue(null);
		}
	}
}
