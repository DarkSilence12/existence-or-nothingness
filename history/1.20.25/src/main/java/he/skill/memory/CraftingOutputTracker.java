package he.skill.memory;

import net.minecraft.item.ItemStack;

/**
 * 结果槽“清空之前”的产物快照。
 *
 * <p>原版 {@code ScreenHandler} 在调用 {@link net.minecraft.screen.slot.CraftingResultSlot#onTakeItem}
 * 之前，已经先把结果槽 {@code setStack(EMPTY)}；部分模组结果槽又会把空 stack 传给 super。
 * 因此只在 onTakeItem 里读结果槽/参数会双双为空，合成单据被静默丢弃。
 *
 * <p>本类只做同一服务端线程内的短途传递：{@code ScreenHandler.onSlotClick} 的 HEAD 先把
 * 结果槽真实产物压进来，{@code CraftingResultSlotMixin} 的 HEAD/TAIL 取用，下一次点击 HEAD 清掉。
 * 不用静态全局栈，避免多人/多线程串单。
 *
 * @author 长河
 * @license MIT
 */
public final class CraftingOutputTracker {

	private static final ThreadLocal<ItemStack> OUTPUT = new ThreadLocal<>();

	private CraftingOutputTracker() {
	}

	public static void remember(ItemStack stack) {
		OUTPUT.set(stack == null || stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
	}

	public static ItemStack peek() {
		ItemStack stack = OUTPUT.get();
		return stack == null ? ItemStack.EMPTY : stack;
	}

	public static void clear() {
		OUTPUT.remove();
	}
}
