package he.skill.memory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.AbstractFurnaceBlock;
import net.minecraft.block.BrewingStandBlock;
import net.minecraft.block.StonecutterBlock;
import net.minecraft.block.SmithingTableBlock;
import net.minecraft.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.block.entity.BrewingStandBlockEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ForgingScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.StonecutterScreenHandler;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 1.19.71 站点合成录制：熔炉/烟熏炉/高炉、酿造台、切石机、锻造台。
 *
 * <p>和工作台共用 {@link MemoryRecorder#recordCraftParts}，因此父链、批次、craftLinks 的规则
 * 完全一致；站点只负责把「这次消耗了哪些材料、产出了什么」算准：
 * <ul>
 *   <li>熔炉族：tick 前后对比输入/输出槽数量，输出增加时按输入减少量落单据；</li>
 *   <li>酿造台：tick 前后对比原料槽数量，原料减少视为一次酿造完成，产物取药水槽；</li>
 *   <li>切石机/锻造台：结果槽被拿走的瞬间对比输入槽，按差量落单据。</li>
 * </ul>
 *
 * <p>归属：切石机/锻造台直接用点击的玩家；熔炉/酿造台用最近右键打开该方块的玩家。
 * 没有玩家（纯漏斗自动化）就不录——记忆是玩家视角的，没有观察者就没有必要造一条链。
 * 归属只认“确实右键过这个方块的人”，不做邻近玩家或按种类猜测。
 */
public final class GameStationRecorder {

	/** 最近右键过某个方块坐标的玩家；key = 维度 + 坐标。 */
	private static final Map<String, Touch> LAST_USER = new HashMap<>();
	/** 熔炉族的上一 tick 快照；WeakHashMap 防止方块实体卸载后泄漏。 */
	private static final Map<AbstractFurnaceBlockEntity, FurnaceSnapshot> FURNACES =
			new java.util.WeakHashMap<>();
	/** 酿造台的上一 tick 快照。 */
	private static final Map<BrewingStandBlockEntity, BrewSnapshot> BREWING =
			new java.util.WeakHashMap<>();
	/** onSlotClick 进/出之间的临时快照。 */
	private static final Map<ScreenHandler, SlotSnapshot> SLOT_CLICKS = new HashMap<>();

	private static final long TOUCH_TTL_MS = 10L * 60L * 1000L;
	/** onSlotClick 临时快照的存活上限：RETURN 没执行（被取消/抛异常）时靠它兜底清理。 */
	private static final long SLOT_TTL_MS = 10L * 1000L;
	private static final int SLOT_MAX = 128;

	private GameStationRecorder() {
	}

	public static void init() {
		UseBlockCallback.EVENT.register(GameStationRecorder::onUseBlock);
	}

	private static ActionResult onUseBlock(PlayerEntity player, World world, Hand hand,
			BlockHitResult hit) {
		if (!(player instanceof ServerPlayerEntity serverPlayer) || !(world instanceof ServerWorld)) {
			return ActionResult.PASS;
		}
		BlockPos pos = hit.getBlockPos();
		var block = world.getBlockState(pos).getBlock();
		if (block instanceof AbstractFurnaceBlock
				|| block instanceof BrewingStandBlock
				|| block instanceof StonecutterBlock
				|| block instanceof SmithingTableBlock) {
			touch(serverPlayer, pos);
		}
		return ActionResult.PASS;
	}

	private static void touch(ServerPlayerEntity player, BlockPos pos) {
		long now = System.currentTimeMillis();
		int removed = 0;
		if (LAST_USER.size() > 1024) {
			Iterator<Map.Entry<String, Touch>> iterator = LAST_USER.entrySet().iterator();
			while (iterator.hasNext()) {
				Map.Entry<String, Touch> entry = iterator.next();
				if (now - entry.getValue().time > TOUCH_TTL_MS) {
					iterator.remove();
					removed++;
				}
			}
			TraceLog.log("lastUser purge removedExpired=%d remaining=%d", removed, LAST_USER.size());
		}
		String key = key(player.getServerWorld(), pos);
		Touch touch = new Touch();
		touch.uuid = player.getUuid();
		touch.time = now;
		LAST_USER.put(key, touch);
	}

	private static ServerPlayerEntity lastUser(ServerWorld world, BlockPos pos) {
		String key = key(world, pos);
		Touch touch = LAST_USER.get(key);
		if (touch == null || System.currentTimeMillis() - touch.time > TOUCH_TTL_MS) {
			return null;
		}
		return world.getServer().getPlayerManager().getPlayer(touch.uuid);
	}

	private static String key(ServerWorld world, BlockPos pos) {
		return world.getRegistryKey().getValue() + "@" + pos.asLong();
	}

	/**
	 * 熔炉族每 tick 结束时调用：输出槽增加 = 刚烧出一个成品，输入槽减少量就是这单的材料。
	 *
	 * <p>燃料不记材料：一块煤能烧多个，按比例切没有意义，硬记会把煤算成 1/N 个。
	 */
	public static void furnaceTick(World world, BlockPos pos, AbstractFurnaceBlockEntity furnace) {
		if (!(world instanceof ServerWorld serverWorld) || furnace == null) {
			return;
		}
		// 方块被破坏/区块卸载：立即清快照，不等 GC；WeakHashMap 只是第二重保险。
		if (furnace.isRemoved()) {
			FURNACES.remove(furnace);
			TraceLog.log("furnace snapshot cleared pos=%s reason=block-removed", pos);
			return;
		}
		ItemStack input = furnace.getStack(0);
		ItemStack output = furnace.getStack(2);
		String inputKind = CausalLedger.kindOf(input);
		String outputKind = CausalLedger.kindOf(output);
		TraceLog.log("furnace tick pos=%s input=%s/%d output=%s/%d", pos, inputKind, input.getCount(),
				outputKind, output.getCount());
		FurnaceSnapshot snapshot = FURNACES.get(furnace);
		if (snapshot == null) {
			snapshot = new FurnaceSnapshot();
			snapshot.inputCount = input.getCount();
			snapshot.inputKind = inputKind;
			snapshot.inputStack = input.copy();
			snapshot.outputCount = output.getCount();
			snapshot.outputKind = outputKind;
			FURNACES.put(furnace, snapshot);
			TraceLog.log("furnace baseline pos=%s inputKind=%s outputKind=%s", pos, inputKind, outputKind);
			return;
		}
		// 输入槽换物（种类变化且前后都非空）时整份基线重置，本 tick 不记录：
		// 差量已经跨了两种材料。若只是最后一件被烧完变空，属于正常消耗，不按换物处理。
		boolean inputSwapped = !inputKind.equals(snapshot.inputKind)
				&& !input.isEmpty() && !snapshot.inputStack.isEmpty();
		if (inputSwapped) {
			TraceLog.log("furnace reset pos=%s reason=input-kind-swap old=%s new=%s", pos,
					snapshot.inputKind, inputKind);
			snapshot.inputCount = input.getCount();
			snapshot.inputKind = inputKind;
			snapshot.inputStack = input.copy();
			snapshot.outputCount = output.getCount();
			snapshot.outputKind = outputKind;
			return;
		}
		int produced = output.getCount() - snapshot.outputCount;
		int consumed = snapshot.inputCount - input.getCount();
		boolean recorded = false;
		String skipReason = "";
		// 只有“上一快照非空且 kind 变化”才算输出槽换物；上一快照为空（输出被拿空/刚烧完）
		// 时，kind 从 "0" 变成物品是正常首件，必须允许记录，否则漏斗持续抽空会永远丢首件。
		boolean prevOutputEmpty = snapshot.outputCount <= 0;
		if (!prevOutputEmpty && !outputKind.equals(snapshot.outputKind)) {
			skipReason = "output-kind-changed";
		} else if (produced <= 0) {
			skipReason = "no-output-increase";
		} else if (snapshot.inputStack.isEmpty()) {
			skipReason = "snapshot-input-empty";
		} else {
			// 炉子每烧出 1 件固定消耗 1 件输入：用 produced 作为材料量，不能再用
			// snapshot.inputCount - input.getCount()。玩家在完成 tick 前把输入补满时净差量
			// 可能为 0 或负，会把已经烧出的成品整单丢掉；consumed 只留给日志。
			CausalLedger.Part part = CausalLedger.partOf(snapshot.inputStack, produced);
			ServerPlayerEntity user = lastUser(serverWorld, pos);
			if (part == null || user == null) {
				skipReason = part == null ? "part-null" : "no-user";
			} else {
				ItemStack product = output.copy();
				product.setCount(produced);
				// 炉子输入在方块实体槽 0；先补一条 container 批次，保证 craftLinks 有原料证据，
				// 退出追溯时 container 分支也能回到这个槽位扣减。
				MemoryRecorder.seedStationMaterial(user, serverWorld, part, pos, 0, snapshot.inputStack);
				MemoryRecorder.recordCraftParts(user, serverWorld, List.of(part), product,
						pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
				recorded = true;
			}
		}
		TraceLog.log("furnace decision pos=%s produced=%d consumed=%d prevOutKind=%s recorded=%s reason=%s",
				pos, produced, consumed, snapshot.outputKind, recorded, skipReason);
		snapshot.inputCount = input.getCount();
		snapshot.inputKind = inputKind;
		snapshot.inputStack = input.copy();
		snapshot.outputCount = output.getCount();
		snapshot.outputKind = outputKind;
	}

	/**
	 * 酿造台每 tick 结束时调用：原料槽减少 = 一次酿造完成。
	 *
	 * <p>一次原料最多出 3 瓶；产物按第一个非空药水槽记，数量取非空槽数，
	 * 这样「1 原料 → 3 瓶」的比例和后续按瓶回扣能对上。三瓶不同药水时只能记第一瓶的种类，
	 * 是这套按种类记账体系的固有精度边界，不在这里硬拆。
	 */
	public static void brewingTick(World world, BlockPos pos, BrewingStandBlockEntity stand) {
		if (!(world instanceof ServerWorld serverWorld) || stand == null) {
			return;
		}
		// 方块被破坏/区块卸载：立即清快照，不等 GC；WeakHashMap 只是第二重保险。
		if (stand.isRemoved()) {
			BREWING.remove(stand);
			TraceLog.log("brewing snapshot cleared pos=%s reason=block-removed", pos);
			return;
		}
		ItemStack ingredient = stand.getStack(3);
		BrewSnapshot snapshot = BREWING.get(stand);
		if (snapshot == null) {
			BrewSnapshot created = snapshotOf(stand, ingredient);
			BREWING.put(stand, created);
			TraceLog.log("brewing baseline pos=%s ingredient=%s/%d potions=%s,%s,%s", pos,
					CausalLedger.kindOf(ingredient), ingredient.getCount(),
					created.potionKinds[0], created.potionKinds[1], created.potionKinds[2]);
			return;
		}
		int consumed = snapshot.ingredientCount - ingredient.getCount();
		String ingredientKind = CausalLedger.kindOf(ingredient);
		TraceLog.log("brewing tick pos=%s ingredient=%s/%d prev=%s/%d", pos, ingredientKind,
				ingredient.getCount(), snapshot.ingredientKind, snapshot.ingredientCount);
		// 原料槽换物（种类变化且前后都非空）：整份基线重置，本 tick 不记录（差量已跨材料种类）。
		// 若只是最后一件被用完变空，属于正常消耗，继续走本次酿造判定。
		boolean ingredientSwapped = !ingredientKind.equals(snapshot.ingredientKind)
				&& !ingredient.isEmpty() && !snapshot.ingredientStack.isEmpty();
		if (ingredientSwapped) {
			TraceLog.log("brewing reset pos=%s reason=ingredient-kind-swap old=%s new=%s", pos,
					snapshot.ingredientKind, ingredientKind);
			refreshBrewSnapshot(snapshot, stand, ingredient);
			return;
		}
		// 只统计“本次 kind 真正变化且当前非空”的药水槽；没参与酿造的水瓶 kind 不变，不计入。
		List<Integer> changedSlots = new ArrayList<>();
		for (int slot = 0; slot < 3; slot++) {
			ItemStack potion = stand.getStack(slot);
			if (!potion.isEmpty()
					&& !CausalLedger.kindOf(potion).equals(snapshot.potionKinds[slot])) {
				changedSlots.add(slot);
			}
		}
		boolean recorded = false;
		String skipReason = "";
		// 一次酿造完成固定消耗 1 件原料：条件只认“药水种类变了 + 上一快照原料非空”。
		// 玩家在完成 tick 前把原料补满时净差量可能为 0 或负，不能因此丢单；consumed 只留给日志。
		if (changedSlots.isEmpty()) {
			skipReason = "no-potion-kind-change";
		} else if (snapshot.ingredientStack.isEmpty()) {
			skipReason = "snapshot-ingredient-empty";
		} else if (consumed == 0) {
			// 玩家把药水放进槽位/手动换瓶时，药水 kind 会变但原料槽没动；
			// 这不是一次酿造，不能记成“水→水”的孤儿单据。真正的完成 tick 至少消耗 1 件原料；
			// 若同一 tick 补料，net 差量可能为负，仍按一次完成处理。
			skipReason = "no-ingredient-delta";
		} else {
			ItemStack product = stand.getStack(changedSlots.get(0)).copy();
			product.setCount(changedSlots.size());
			CausalLedger.Part part = CausalLedger.partOf(snapshot.ingredientStack, 1);
			ServerPlayerEntity user = lastUser(serverWorld, pos);
			if (part == null || user == null) {
				skipReason = part == null ? "part-null" : "no-user";
			} else {
				// 原料槽 3；补 container 批次，保证 craftLinks 与退出追溯都有落点。
				MemoryRecorder.seedStationMaterial(user, serverWorld, part, pos, 3, snapshot.ingredientStack);
				MemoryRecorder.recordCraftParts(user, serverWorld, List.of(part), product,
						pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
				recorded = true;
			}
		}
		TraceLog.log("brewing decision pos=%s consumed=%d changedSlots=%s recorded=%s reason=%s",
				pos, consumed, changedSlots, recorded, skipReason);
		refreshBrewSnapshot(snapshot, stand, ingredient);
	}

	/** 把当前酿造台状态写回快照，包含原料种类与三格药水种类。 */
	private static void refreshBrewSnapshot(BrewSnapshot snapshot, BrewingStandBlockEntity stand,
			ItemStack ingredient) {
		snapshot.ingredientCount = ingredient.getCount();
		snapshot.ingredientKind = CausalLedger.kindOf(ingredient);
		snapshot.ingredientStack = ingredient.copy();
		for (int slot = 0; slot < 3; slot++) {
			snapshot.potionKinds[slot] = CausalLedger.kindOf(stand.getStack(slot));
		}
	}

	private static BrewSnapshot snapshotOf(BrewingStandBlockEntity stand, ItemStack ingredient) {
		BrewSnapshot snapshot = new BrewSnapshot();
		snapshot.ingredientCount = ingredient.getCount();
		snapshot.ingredientKind = CausalLedger.kindOf(ingredient);
		snapshot.ingredientStack = ingredient.copy();
		for (int slot = 0; slot < 3; slot++) {
			snapshot.potionKinds[slot] = CausalLedger.kindOf(stand.getStack(slot));
		}
		return snapshot;
	}

	/**
	 * 清理 onSlotClick 的过期/超量快照。
	 *
	 * <p>正常路径由 {@link #afterSlotClick} 在 RETURN 移除；若其它模组在 HEAD 取消或点击处理抛异常，
	 * 快照会残留并强引用 handler/物品栈，这里按 TTL 10 秒 + 总量上限 128 兜底。
	 */
	private static void purgeSlotClicks() {
		long now = System.currentTimeMillis();
		int removed = 0;
		Iterator<Map.Entry<ScreenHandler, SlotSnapshot>> iterator = SLOT_CLICKS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<ScreenHandler, SlotSnapshot> entry = iterator.next();
			if (now - entry.getValue().time > SLOT_TTL_MS) {
				iterator.remove();
				removed++;
			}
		}
		boolean overflow = SLOT_CLICKS.size() > SLOT_MAX;
		if (overflow) {
			SLOT_CLICKS.clear();
		}
		TraceLog.log("slotClicks purge now=%d removedExpired=%d remaining=%d overflowClear=%s",
				now, removed, SLOT_CLICKS.size(), overflow);
	}

	/**
	 * 切石机/锻造台：结果槽点击前快照，点击后按输入差量落单据。
	 *
	 * <p>只处理 {@link StonecutterScreenHandler} 与 {@link SmithingScreenHandler} 的结果槽；
	 * 客户端、非玩家、非结果槽一律忽略。
	 */
	public static void beforeSlotClick(ScreenHandler handler, int slotIndex, PlayerEntity player) {
		if (!(player instanceof ServerPlayerEntity) || handler == null) {
			return;
		}
		purgeSlotClicks();
		int resultSlot = resultSlotIndex(handler);
		if (resultSlot < 0 || slotIndex != resultSlot) {
			return;
		}
		SlotSnapshot snapshot = new SlotSnapshot();
		snapshot.handler = handler;
		snapshot.resultSlot = resultSlot;
		snapshot.time = System.currentTimeMillis();
		snapshot.output = handler.getSlot(resultSlot).getStack().copy();
		snapshot.inputs = new LinkedHashMap<>();
		for (int i = 0; i < resultSlot; i++) {
			ItemStack stack = handler.getSlot(i).getStack();
			snapshot.inputs.put(i, stack.getCount());
			snapshot.inputStacks.put(i, stack.copy());
		}
		SLOT_CLICKS.put(handler, snapshot);
		TraceLog.log("slotClick before handler=%s slot=%d resultSlot=%d output=%s/%d inputs=%s",
				handler.getClass().getSimpleName(), slotIndex, resultSlot,
				CausalLedger.kindOf(snapshot.output), snapshot.output.getCount(), snapshot.inputs);
	}

	/** 结果槽点击后：产物按结果槽减少量记，材料按输入槽减少量记；没有实际拿走就不落单据。 */
	public static void afterSlotClick(ScreenHandler handler, int slotIndex, PlayerEntity player) {
		if (!(player instanceof ServerPlayerEntity serverPlayer) || handler == null) {
			return;
		}
		purgeSlotClicks();
		SlotSnapshot snapshot = SLOT_CLICKS.remove(handler);
		if (snapshot == null || snapshot.resultSlot != slotIndex || snapshot.output.isEmpty()) {
			String reason = snapshot == null ? "no-snapshot"
					: snapshot.resultSlot != slotIndex ? "wrong-slot" : "empty-output";
			TraceLog.log("slotClick after skip handler=%s slot=%d reason=%s",
					handler.getClass().getSimpleName(), slotIndex, reason);
			return;
		}
		int resultDelta = snapshot.output.getCount()
				- handler.getSlot(snapshot.resultSlot).getStack().getCount();
		List<CausalLedger.Part> parts = new ArrayList<>();
		int consumedTotal = 0;
		for (Map.Entry<Integer, Integer> entry : snapshot.inputs.entrySet()) {
			int before = entry.getValue();
			int after = handler.getSlot(entry.getKey()).getStack().getCount();
			int consumed = before - after;
			if (consumed <= 0) {
				continue;
			}
			consumedTotal += consumed;
			ItemStack stack = snapshot.inputStacks.get(entry.getKey());
			CausalLedger.Part part = CausalLedger.partOf(stack, consumed);
			if (part != null) {
				parts.add(part);
			}
		}
		// 切石机：StonecutterScreenHandler$2.onTakeItem 扣完输入会 populateResult() 把结果槽
		// 重新填回 1，结果槽差量恒为 0（Shift 连切也一样），必须按输入实际消耗算拿走了多少件。
		// 锻造台没有这个回填，仍只认结果槽差量。
		int taken = resultDelta;
		if (handler instanceof StonecutterScreenHandler && consumedTotal > 0) {
			taken = Math.max(resultDelta, consumedTotal * snapshot.output.getCount());
		}
		if (taken <= 0) {
			TraceLog.log("slotClick after skip handler=%s slot=%d reason=no-take output=%d resultDelta=%d consumed=%d",
					handler.getClass().getSimpleName(), slotIndex, snapshot.output.getCount(),
					resultDelta, consumedTotal);
			return;
		}
		if (parts.isEmpty()) {
			TraceLog.log("slotClick after skip handler=%s slot=%d reason=no-input-diff taken=%d",
					handler.getClass().getSimpleName(), slotIndex, taken);
			return;
		}
		ItemStack product = snapshot.output.copy();
		product.setCount(taken);
		TraceLog.log("slotClick after handler=%s slot=%d taken=%d product=%s parts=[%s]",
				handler.getClass().getSimpleName(), slotIndex, taken,
				CausalLedger.kindOf(product), CausalLedger.traceParts(parts));
		MemoryRecorder.recordCraftParts(serverPlayer, serverPlayer.getServerWorld(), parts, product,
				serverPlayer.getX(), serverPlayer.getY(), serverPlayer.getZ());
	}

	/** 界面关闭：移除该 handler 的临时点击快照（正常路径已在 afterSlotClick 移除）。 */
	public static void clearSlotClick(ScreenHandler handler) {
		if (handler == null) {
			return;
		}
		SlotSnapshot removed = SLOT_CLICKS.remove(handler);
		if (removed != null) {
			TraceLog.log("slotClick clear handler=%s reason=closed", handler.getClass().getSimpleName());
		}
	}

	private static int resultSlotIndex(ScreenHandler handler) {
		if (handler instanceof StonecutterScreenHandler) {
			return StonecutterScreenHandler.OUTPUT_ID;
		}
		if (handler instanceof ForgingScreenHandler forging) {
			return forging.getResultSlotIndex();
		}
		return -1;
	}

	private static final class Touch {
		UUID uuid;
		long time;
	}

	private static final class FurnaceSnapshot {
		int inputCount;
		String inputKind = "";
		ItemStack inputStack = ItemStack.EMPTY;
		int outputCount;
		String outputKind = "";
	}

	private static final class BrewSnapshot {
		int ingredientCount;
		String ingredientKind = "";
		ItemStack ingredientStack = ItemStack.EMPTY;
		final String[] potionKinds = {"", "", ""};
	}

	private static final class SlotSnapshot {
		ScreenHandler handler;
		int resultSlot = -1;
		long time;
		ItemStack output = ItemStack.EMPTY;
		Map<Integer, Integer> inputs = new LinkedHashMap<>();
		Map<Integer, ItemStack> inputStacks = new LinkedHashMap<>();
	}
}
