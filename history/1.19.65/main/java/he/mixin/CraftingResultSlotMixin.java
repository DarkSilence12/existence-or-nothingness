package he.mixin;

import he.skill.memory.MemoryRecorder;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.CraftingResultSlot;
import net.minecraft.screen.slot.Slot;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 合成时记因果链（T11/N10 实测消耗版）。
 *
 * <p>在 {@link CraftingResultSlot#onTakeItem(PlayerEntity, ItemStack)} 的 HEAD 快照每个输入格的
 * 数量与物品栈，TAIL 再取一次数量，{@code consumed[i] = before[i] - after[i]}（仅正差值算真实消耗），
 * 经 {@link MemoryRecorder#recordCraft(ServerPlayerEntity, Inventory, ItemStack, int[])} 这一个入口
 * 落单据与段内链。禁止再直接调账本三参方法，避免一份合成落两条孤儿单据。
 *
 * <p>槽位自带的 {@link Slot#inventory} 就是合成输入格（Yarn 1.20.1 中 CraftingResultSlot 的
 * {@code input} 字段与 super 传入的是同一个 RecipeInputInventory）；工作台 3×3 为 9 格、
 * 背包 2×2 为 4 格，一律由 {@code inventory.size()} 决定，不假设 9。
 *
 * <p><b>为什么还要在 HEAD 复制一份 ItemStack：</b>vanilla {@code onTakeItem} 内部会对每个非空格
 * 执行 {@code input.removeStack(i,1)}（javap 字节码偏移 71-83），TAIL 时只放 1 件的材料格已被清空，
 * 直接读活的 input 会丢失材料种类（T11 的 1 个原木合成后该格即为空）。因此 HEAD 同时复制栈，
 * TAIL 用它构造一份“合成前快照” {@link SimpleInventory} 传给录制侧，数量差值仍来自前后两次读数。
 *
 * <p>HEAD 与 TAIL 是同一 slot 实例上的两次注入，用 {@link Unique} 实例字段传递，不用全局静态变量，
 * 避免多玩家/多槽位串数据。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(CraftingResultSlot.class)
public abstract class CraftingResultSlotMixin {

	/** HEAD 时各输入格数量快照（长度=input.size()）；TAIL 算完差值后清空。同一 slot 实例字段，非全局。 */
	@Unique
	private int[] eon$beforeCounts;

	/** HEAD 时各输入格物品栈的独立副本（合成前），供 TAIL 构造快照 Inventory，避免 TAIL 读到已清空的格。 */
	@Unique
	private ItemStack[] eon$beforeStacks;

	@Inject(method = "onTakeItem", at = @At("HEAD"))
	private void eon$onTakeHead(PlayerEntity player, ItemStack stack, CallbackInfo ci) {
		if (!(player instanceof ServerPlayerEntity)) {
			return;
		}
		Inventory input = ((Slot) (Object) this).inventory;
		int size = input.size();
		int[] before = new int[size];
		ItemStack[] stacks = new ItemStack[size];
		for (int i = 0; i < size; i++) {
			ItemStack current = input.getStack(i);
			before[i] = current.getCount();
			// 复制一份，避免后续 removeStack 改写原栈时影响快照。
			stacks[i] = current.isEmpty() ? ItemStack.EMPTY : current.copy();
		}
		this.eon$beforeCounts = before;
		this.eon$beforeStacks = stacks;
	}

	@Inject(method = "onTakeItem", at = @At("TAIL"))
	private void eon$onTakeTail(PlayerEntity player, ItemStack stack, CallbackInfo ci) {
		int[] before = this.eon$beforeCounts;
		ItemStack[] beforeStacks = this.eon$beforeStacks;
		this.eon$beforeCounts = null;
		this.eon$beforeStacks = null;
		if (!(player instanceof ServerPlayerEntity serverPlayer) || before == null || beforeStacks == null) {
			return;
		}
		Inventory input = ((Slot) (Object) this).inventory;
		int size = input.size();
		int[] consumed = new int[size];
		for (int i = 0; i < size; i++) {
			int after = input.getStack(i).getCount();
			// 差值为负（配方返还/剩余物回写，如桶）时按 0 处理；只有正差值才是本次真实消耗。
			consumed[i] = Math.max(0, before[i] - after);
		}
		// 用 HEAD 复制的合成前栈构造快照 Inventory：材料种类/NBT 以合成前为准，数量差值由 consumed 携带。
		SimpleInventory beforeSnapshot = new SimpleInventory(size);
		for (int i = 0; i < size; i++) {
			beforeSnapshot.setStack(i, beforeStacks[i]);
		}
		// 唯一单据入口：MemoryRecorder 内部只落一条 Craft 单据并挂段内 craftLinks。
		MemoryRecorder.recordCraft(serverPlayer, beforeSnapshot, stack, consumed);
	}
}
