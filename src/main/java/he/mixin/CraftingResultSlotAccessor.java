package he.mixin;

import net.minecraft.inventory.RecipeInputInventory;
import net.minecraft.screen.slot.CraftingResultSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读取 {@link CraftingResultSlot} 真正的合成矩阵。
 *
 * <p>供 {@link CraftingClickOutputMixin} 在结果槽被清空之前判断这是不是 9/4 格合成，
 * 而不是切石机/锻造台等站点结果槽。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(CraftingResultSlot.class)
public interface CraftingResultSlotAccessor {

	@Accessor("input")
	RecipeInputInventory eon$getCraftingInput();
}
