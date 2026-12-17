package he.mixin;

import he.skill.memory.CraftingOutputTracker;
import he.skill.memory.TraceLog;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.RecipeInputInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.CraftingResultSlot;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在结果槽被清空之前抓住真实产物。
 *
 * <p>原版 {@code ScreenHandler.onSlotClick} 对结果槽的执行顺序是：
 * 先 {@code slot.setStack(EMPTY)}，再 {@code slot.onTakeItem(player, stack)}。
 * 因此 {@link CraftingResultSlotMixin} 在 onTakeItem HEAD 看到的 {@code slot.getStack()} 必为空；
 * 部分模组还会把空 {@code stack} 传给 super，导致 HEAD 直接 return，整次合成没有任何日志。
 *
 * <p>本 Mixin 在点击 HEAD 时按 slotIndex 取结果槽，只认 input.size() >= 4 的合成矩阵，
 * 把 slot.getStack() 的真实产物放进 {@link CraftingOutputTracker}；点击 HEAD 先清空，
 * 避免上一次点击的残留产物串到下一次。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(ScreenHandler.class)
public abstract class CraftingClickOutputMixin {

	@Inject(method = "onSlotClick", at = @At("HEAD"))
	private void eon$captureCraftOutput(int slotIndex, int button, SlotActionType actionType,
			PlayerEntity player, CallbackInfo ci) {
		// 每次点击先清掉上一次的短途快照；不是结果槽就保持空。
		CraftingOutputTracker.clear();
		if (!(player instanceof ServerPlayerEntity serverPlayer)) {
			return;
		}
		ScreenHandler handler = (ScreenHandler) (Object) this;
		if (slotIndex < 0 || slotIndex >= handler.slots.size()) {
			return;
		}
		Slot slot = handler.slots.get(slotIndex);
		if (!(slot instanceof CraftingResultSlot resultSlot)) {
			return;
		}
		RecipeInputInventory input = ((CraftingResultSlotAccessor) resultSlot).eon$getCraftingInput();
		if (input == null || input.size() < 4) {
			return;
		}
		ItemStack output = slot.getStack();
		if (output.isEmpty()) {
			return;
		}
		CraftingOutputTracker.remember(output);
		TraceLog.log("workbench click capture player=%s handler=%s slot=%d grid=%d output=%s action=%s",
				serverPlayer.getName().getString(),
				handler.getClass().getSimpleName(),
				slotIndex, input.size(),
				he.skill.memory.CausalLedger.kindOf(output), actionType);
	}

	/**
	 * 点击收尾时清空短途快照（P2-6）。
	 *
	 * <p>HEAD 清是为了不把上一次点击的产物串进来；但有些自动化模组直接调
	 * {@code onTakeItem} 而不再触发下一次点击，tracker 里的产物就会一直留到下一单，
	 * 串成一条假的合成链。TAIL 补一次清空，这一单的产物已在 onTakeItem 里被读走，不会丢。
	 */
	@Inject(method = "onSlotClick", at = @At("TAIL"))
	private void eon$clearCraftOutput(int slotIndex, int button, SlotActionType actionType,
			PlayerEntity player, CallbackInfo ci) {
		CraftingOutputTracker.clear();
	}
}
