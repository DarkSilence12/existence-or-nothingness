package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.manager.MainGhostManager;
import he.client.GuimuPanelDisplay;
import he.client.GuiXiangPanelDisplay;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼相 · 本体驾驭面板显示。
 *
 * <p>{@link PlayerEvents} 的槽位查询是本体面板、tooltip、点击详情的共同入口。
 * 这里只在 {@link GuiXiangPanelDisplay#shouldShow()} 为 true（本体面板打开、
 * 化相中、主鬼仍是鬼相）时，把主鬼槽的显示物 / 类型换掉：
 * <ul>
 *   <li>道具 -> 鬼相自己的驾驭物，名字带「（化相：目标鬼）」；</li>
 *   <li>类型 -> 目标鬼类型，点击后 {@code GhostAbilityPopupScreen} 显示目标鬼技能；</li>
 *   <li>等级 / 属性 -> <b>不注入、不替换</b>，保留鬼相自己的等级和属性（设计 §九）。</li>
 * </ul>
 *
 * <p>鬼母觉醒时只替换类型为 {@code guimu_ghost_awakened}（设计 §十），
 * 道具 / 等级同样保持真实鬼母槽。真实 NBT 不动；本体其它逻辑（技能、鬼域、
 * 化相判定）也不会看到这个替身。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEvents.class)
public abstract class GhostSlotPanelDisplayMixin {

	@Inject(method = "getGhostSlotItem", at = @At("RETURN"), cancellable = true)
	private static void eon$panelItem(PlayerEntity player, int slotIndex,
			CallbackInfoReturnable<ItemStack> cir) {
		if (!eon$isPanelMainSlot(player, slotIndex) || !GuiXiangPanelDisplay.shouldShow()) {
			return;
		}
		ItemStack display = GuiXiangPanelDisplay.displayItem();
		if (!display.isEmpty()) {
			cir.setReturnValue(display);
		}
	}

	@Inject(method = "getGhostTypeInSlot", at = @At("RETURN"), cancellable = true)
	private static void eon$panelType(PlayerEntity player, int slotIndex,
			CallbackInfoReturnable<String> cir) {
		if (!eon$isPanelMainSlot(player, slotIndex)) {
			return;
		}
		if (GuiXiangPanelDisplay.shouldShow()) {
			String display = GuiXiangPanelDisplay.displayType();
			if (display != null && !display.isEmpty()) {
				cir.setReturnValue(display);
			}
			return;
		}
		if (GuimuPanelDisplay.shouldShow()) {
			cir.setReturnValue(GuimuPanelDisplay.displayType());
		}
	}

	private static boolean eon$isPanelMainSlot(PlayerEntity player, int slotIndex) {
		if (player == null
				|| (!GuiXiangPanelDisplay.shouldShow() && !GuimuPanelDisplay.shouldShow())) {
			return false;
		}
		if (!player.getWorld().isClient()) {
			return false;
		}
		return slotIndex == MainGhostManager.getMainGhostSlot(player);
	}
}
