package he.mixin;

import he.skill.memory.CausalLedger;
import he.skill.memory.CraftingOutputTracker;
import he.skill.memory.MemoryRecorder;
import he.skill.memory.TraceLog;
import java.util.Arrays;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.inventory.RecipeInputInventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.RecipeType;
import net.minecraft.screen.slot.CraftingResultSlot;
import net.minecraft.screen.slot.Slot;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 合成时记因果链（T11/N10 实测消耗版）。
 *
 * <p>在 {@link CraftingResultSlot#onTakeItem(PlayerEntity, ItemStack)} 的 HEAD 快照合成输入格的
 * 数量与物品栈，TAIL 再取一次数量，{@code consumed[i] = before[i] - after[i]}（仅正差值算真实消耗），
 * 经 {@link MemoryRecorder#recordCraft(ServerPlayerEntity, Inventory, ItemStack, int[])} 这一个入口
 * 落单据与段内链。禁止再直接调账本三参方法，避免一份合成落两条孤儿单据。
 *
 * <p><b>1.19.84 关键修复：</b>{@link Slot#inventory} 是<b>结果槽自己的输出 inventory</b>
 * （CraftingResultInventory，通常只有 1 格），不是合成输入格。之前读它导致
 * {@code input=1}、材料永远为空、合成链全部 no-materials。真正的 3×3/2×2 输入格是
 * {@link CraftingResultSlot} 的私有 {@code input} 字段（RecipeInputInventory），
 * 这里用 {@link Shadow} 直接读它。
 *
 * <p>只认 9 格工作台、4 格背包 2×2，以及精妙背包合成升级这类 9 格合成矩阵；
 * {@code input.size() < 4} 的切石机/锻造台/铁砧/砂轮等站点结果槽直接跳过，
 * 不再产生站点合成追溯。
 *
 * <p><b>为什么还要在 HEAD 复制一份 ItemStack：</b>vanilla {@code onTakeItem} 内部会对每个非空格
 * 执行 {@code input.removeStack(i,1)}，TAIL 时只放 1 件的材料格已被清空，直接读活的 input
 * 会丢失材料种类。因此 HEAD 同时复制栈，TAIL 用它构造一份“合成前快照”
 * {@link SimpleInventory} 传给录制侧，数量差值仍来自前后两次读数。
 *
 * <p>输出参数 {@code stack} 在部分模组结果槽里可能是空栈（实际输出仍在结果槽里），
 * 所以 HEAD 额外抓一份结果槽当前物品作为兜底。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(CraftingResultSlot.class)
public abstract class CraftingResultSlotMixin {

	/** CraftingResultSlot 真正的合成输入格；不是 Slot#inventory（后者是输出 inventory）。 */
	@Shadow
	@Final
	private RecipeInputInventory input;

	/** HEAD 时各输入格数量快照（长度=input.size()）；TAIL 算完差值后清空。 */
	@Unique
	private int[] eon$beforeCounts;

	/** HEAD 时各输入格物品栈的独立副本（合成前），供 TAIL 构造快照 Inventory。 */
	@Unique
	private ItemStack[] eon$beforeStacks;

	/** HEAD 时结果槽当前物品的副本；部分模组调用 onTakeItem 时传入的 stack 为空，用它兜底。 */
	@Unique
	private ItemStack eon$outputSnapshot = ItemStack.EMPTY;

	/** HEAD 时按输入格匹配到的配方 id；TAIL 落账用。 */
	@Unique
	private String eon$recipeId = "";

	@Inject(method = "onTakeItem", at = @At("HEAD"))
	private void eon$onTakeHead(PlayerEntity player, ItemStack stack, CallbackInfo ci) {
		if (!(player instanceof ServerPlayerEntity)) {
			return;
		}
		// 只处理合成矩阵：工作台 3×3=9、背包 2×2=4、精妙背包合成升级=9。
		// 切石机/锻造台/铁砧/砂轮等 1~3 格站点结果槽直接跳过，避免站点追溯复活。
		if (this.input.size() < 4) {
			return;
		}
		ItemStack slotOutput = ((Slot) (Object) this).getStack().copy();
		// 原版在 onTakeItem 之前已经清空结果槽；部分模组还会传空 stack。
		// ScreenHandler.onSlotClick HEAD 抓到的真实产物放在短途 tracker 里，优先用它兜底。
		ItemStack trackedOutput = CraftingOutputTracker.peek();
		if (slotOutput.isEmpty() && !trackedOutput.isEmpty()) {
			slotOutput = trackedOutput.copy();
		}
		// 空结果槽点击不记；部分模组会传入空 stack 但结果槽里仍有产物，所以两者都空才跳过。
		if (slotOutput.isEmpty() && stack.isEmpty()) {
			return;
		}
		int size = this.input.size();
		int[] before = new int[size];
		ItemStack[] stacks = new ItemStack[size];
		for (int i = 0; i < size; i++) {
			ItemStack current = this.input.getStack(i);
			before[i] = current.getCount();
			// 复制一份，避免后续 removeStack 改写原栈时影响快照。
			stacks[i] = current.isEmpty() ? ItemStack.EMPTY : current.copy();
		}
		// 1.19.87：在材料被吃掉前按格子匹配配方，给合成链留“合成表”证据。
		// 匹配失败（模组自定义配方/输入被改过）只留空串，不影响材料扣减。
		String recipeId = "";
		try {
			ServerWorld world = ((ServerPlayerEntity) player).getServerWorld();
			if (world != null) {
				var match = world.getRecipeManager().getFirstMatch(RecipeType.CRAFTING, this.input,
						((ServerPlayerEntity) player).getWorld());
				if (match.isPresent()) {
					recipeId = match.get().getId().toString();
				}
			}
		} catch (Throwable ignored) {
			// 配方引擎异常不能阻断合成链；日志里用 recipe=- 表示未匹配。
		}
		this.eon$beforeCounts = before;
		this.eon$beforeStacks = stacks;
		this.eon$outputSnapshot = slotOutput;
		this.eon$recipeId = recipeId;
		TraceLog.log("workbench take head player=%s handler=%s grid=%d output=%s param=%s tracked=%s recipe=%s",
				((ServerPlayerEntity) player).getName().getString(),
				player.currentScreenHandler == null ? "null"
						: player.currentScreenHandler.getClass().getSimpleName(),
				size, CausalLedger.kindOf(slotOutput), CausalLedger.kindOf(stack),
				CausalLedger.kindOf(trackedOutput), recipeId.isEmpty() ? "-" : recipeId);
	}

	@Inject(method = "onTakeItem", at = @At("TAIL"))
	private void eon$onTakeTail(PlayerEntity player, ItemStack stack, CallbackInfo ci) {
		int[] before = this.eon$beforeCounts;
		ItemStack[] beforeStacks = this.eon$beforeStacks;
		ItemStack outputSnapshot = this.eon$outputSnapshot;
		String recipeId = this.eon$recipeId;
		this.eon$beforeCounts = null;
		this.eon$beforeStacks = null;
		this.eon$outputSnapshot = ItemStack.EMPTY;
		this.eon$recipeId = "";
		if (!(player instanceof ServerPlayerEntity serverPlayer) || before == null || beforeStacks == null) {
			return;
		}
		int size = this.input.size();
		if (size != before.length) {
			TraceLog.log("workbench recordCraft skip player=%s reason=input-size-changed before=%d after=%d",
					serverPlayer.getName().getString(), before.length, size);
			return;
		}
		int[] consumed = new int[size];
		int[] afterCounts = new int[size];
		int totalConsumed = 0;
		for (int i = 0; i < size; i++) {
			int after = this.input.getStack(i).getCount();
			afterCounts[i] = after;
			// 差值为负（配方返还/剩余物回写，如桶）时按 0 处理；只有正差值才是本次真实消耗。
			consumed[i] = Math.max(0, before[i] - after);
			totalConsumed += consumed[i];
		}
		// 部分模组结果槽调用 onTakeItem 时传入空 stack，且结果槽已被原版清空；
		// HEAD 抓到的结果槽/点击前快照才是真实产物。
		ItemStack output = !stack.isEmpty() ? stack
				: !outputSnapshot.isEmpty() ? outputSnapshot
				: CraftingOutputTracker.peek();
		if (output.isEmpty()) {
			return;
		}
		TraceLog.log("workbench recordCraft consumed player=%s output=%s recipe=%s total=%d input=%d before=%s after=%s",
				serverPlayer.getName().getString(), CausalLedger.kindOf(output),
				recipeId.isEmpty() ? "-" : recipeId, totalConsumed, size,
				Arrays.toString(before), Arrays.toString(afterCounts));
		// 用 HEAD 复制的合成前栈构造快照 Inventory：材料种类/NBT 以合成前为准，数量差值由 consumed 携带。
		SimpleInventory beforeSnapshot = new SimpleInventory(size);
		for (int i = 0; i < size; i++) {
			beforeSnapshot.setStack(i, beforeStacks[i]);
		}
		// 唯一单据入口：MemoryRecorder 内部只落一条 Craft 单据并挂段内 craftLinks。
		MemoryRecorder.recordCraft(serverPlayer, beforeSnapshot, output, consumed, recipeId);
	}
}
