package he.mixin;

import he.bell.BellSnapshot;
import net.minecraft.class_1661;
import net.minecraft.class_1799;
import net.minecraft.class_2561;
import net.minecraft.class_3222;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Q 键丢出：先判定再让 {@code PlayerInventory.dropSelectedItem} 移除物品。
 *
 * <p>如果只拦 {@code PlayerEntity.dropItem}，Q 键会先把物品从背包拿出来再调用丢弃，
 * 结果物品被「拦没了」。这里在更前面直接取消。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_3222.class)
public abstract class ServerPlayerPeakDropMixin {

	@Inject(method = "dropSelectedItem", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakDropSelected(boolean all, CallbackInfoReturnable<Boolean> cir) {
		class_3222 self = (class_3222) (Object) this;
		class_1661 inventory = self.method_31548();
		class_1799 selected = inventory.method_5438(inventory.field_7545);
		if (BellSnapshot.isLocked(selected)) {
			self.method_7353(class_2561.method_43471(selected.method_7909() instanceof he.item.SoulBellItem
					? "msg.existence_or_nothingness.bell.bell_locked"
					: "msg.existence_or_nothingness.bell.body.peak_locked"), true);
			cir.setReturnValue(false);
		}
	}
}
