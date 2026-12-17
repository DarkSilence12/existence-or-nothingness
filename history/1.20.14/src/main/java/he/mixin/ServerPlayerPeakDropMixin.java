package he.mixin;

import he.bell.BellSnapshot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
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
@Mixin(ServerPlayerEntity.class)
public abstract class ServerPlayerPeakDropMixin {

	@Inject(method = "dropSelectedItem", at = @At("HEAD"), cancellable = true)
	private void eon$blockPeakDropSelected(boolean all, CallbackInfoReturnable<Boolean> cir) {
		ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
		PlayerInventory inventory = self.getInventory();
		ItemStack selected = inventory.getStack(inventory.selectedSlot);
		if (BellSnapshot.isLocked(selected)) {
			self.sendMessage(Text.translatable(selected.getItem() instanceof he.item.SoulBellItem
					? "msg.existence_or_nothingness.bell.bell_locked"
					: "msg.existence_or_nothingness.bell.body.peak_locked"), true);
			cir.setReturnValue(false);
		}
	}
}
