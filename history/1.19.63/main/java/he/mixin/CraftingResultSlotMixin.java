package he.mixin;

import he.skill.memory.CausalLedger;
import he.skill.memory.MemoryRecorder;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.CraftingResultSlot;
import net.minecraft.screen.slot.Slot;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 合成时记因果链：A 被合成成 B，B 继承 A 的线。
 *
 * <p>只在取出成品的那一刻读一次输入格，成本固定，不挂 tick。
 * 槽位自带的 {@link Slot#inventory} 就是合成输入格，覆盖工作台和背包 2×2。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(CraftingResultSlot.class)
public abstract class CraftingResultSlotMixin {

	@Inject(method = "onTakeItem", at = @At("HEAD"))
	private void eon$recordCraft(PlayerEntity player, ItemStack stack, CallbackInfo ci) {
		if (player instanceof ServerPlayerEntity serverPlayer) {
			net.minecraft.inventory.Inventory input = ((Slot) (Object) this).inventory;
			CausalLedger.recordCraft(serverPlayer, input, stack);
			MemoryRecorder.recordCraft(serverPlayer, input, stack);
		}
	}
}
