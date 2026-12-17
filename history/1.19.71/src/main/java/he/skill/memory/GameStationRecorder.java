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
		if (LAST_USER.size() > 1024) {
			Iterator<Map.Entry<String, Touch>> iterator = LAST_USER.entrySet().iterator();
			while (iterator.hasNext()) {
				Map.Entry<String, Touch> entry = iterator.next();
				if (now - entry.getValue().time > TOUCH_TTL_MS) {
					iterator.remove();
				}
			}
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
		ItemStack input = furnace.getStack(0);
		ItemStack output = furnace.getStack(2);
		String inputKind = CausalLedger.kindOf(input);
		String outputKind = CausalLedger.kindOf(output);
		FurnaceSnapshot snapshot = FURNACES.get(furnace);
		if (snapshot == null) {
			snapshot = new FurnaceSnapshot();
			snapshot.inputCount = input.getCount();
			snapshot.inputKind = inputKind;
			snapshot.inputStack = input.copy();
			snapshot.outputCount = output.getCount();
			snapshot.outputKind = outputKind;
			FURNACES.put(furnace, snapshot);
			return;
		}
		// 输入槽换物（种类变化且前后都非空）时整份基线重置，本 tick 不记录：
		// 差量已经跨了两种材料。若只是最后一件被烧完变空，属于正常消耗，不按换物处理。
		boolean inputSwapped = !inputKind.equals(snapshot.inputKind)
				&& !input.isEmpty() && !snapshot.inputStack.isEmpty();
		if (inputSwapped) {
			snapshot.inputCount = input.getCount();
			snapshot.inputKind = inputKind;
			snapshot.inputStack = input.copy();
			snapshot.outputCount = output.getCount();
			snapshot.outputKind = outputKind;
			return;
		}
		int produced = output.getCount() - snapshot.outputCount;
		int consumed = snapshot.inputCount - input.getCount();
		// 只有“输出 kind 与上一 tick 一致、数量增加、输入减少”才是一炉新成品；
		// 输出槽被换物/拿走重放不同物品时 kind 必变，直接跳过，避免把换物当产出。
		if (outputKind.equals(snapshot.outputKind) && produced > 0 && consumed > 0
				&& !snapshot.inputStack.isEmpty()) {
			CausalLedger.Part part = CausalLedger.partOf(snapshot.inputStack, consumed);
			ServerPlayerEntity user = lastUser(serverWorld, pos);
			if (part != null && user != null) {
				ItemStack product = output.copy();
				product.setCount(produced);
				MemoryRecorder.recordCraftParts(user, serverWorld, List.of(part), product,
						pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
			}
		}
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
		ItemStack ingredient = stand.getStack(3);
		BrewSnapshot snapshot = BREWING.get(stand);
		if (snapshot == null) {
			BREWING.put(stand, snapshotOf(stand, ingredient));
			return;
		}
		int consumed = snapshot.ingredientCount - ingredient.getCount();
		String ingredientKind = CausalLedger.kindOf(ingredient);
		// 原料槽换物（种类变化且前后都非空）：整份基线重置，本 tick 不记录（差量已跨材料种类）。
		// 若只是最后一件被用完变空，属于正常消耗，继续走本次酿造判定。
		boolean ingredientSwapped = !ingredientKind.equals(snapshot.ingredientKind)
				&& !ingredient.isEmpty() && !snapshot.ingredientStack.isEmpty();
		if (ingredientSwapped) {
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
		// 只有“原料减少 + 药水种类确实变了”才算一次酿造完成；
		// 玩家手动把原料拿走时原料也会减少，但药水没变，不能误记一单。
		if (consumed > 0 && !changedSlots.isEmpty() && !snapshot.ingredientStack.isEmpty()) {
			ItemStack product = stand.getStack(changedSlots.get(0)).copy();
			product.setCount(changedSlots.size());
			CausalLedger.Part part = CausalLedger.partOf(snapshot.ingredientStack, consumed);
			ServerPlayerEntity user = lastUser(serverWorld, pos);
			if (part != null && user != null) {
				MemoryRecorder.recordCraftParts(user, serverWorld, List.of(part), product,
						pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
			}
		}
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
		Iterator<Map.Entry<ScreenHandler, SlotSnapshot>> iterator = SLOT_CLICKS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<ScreenHandler, SlotSnapshot> entry = iterator.next();
			if (now - entry.getValue().time > SLOT_TTL_MS) {
				iterator.remove();
			}
		}
		if (SLOT_CLICKS.size() > SLOT_MAX) {
			SLOT_CLICKS.clear();
		}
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
	}

	/** 结果槽点击后：产物按结果槽减少量记，材料按输入槽减少量记；没有实际拿走就不落单据。 */
	public static void afterSlotClick(ScreenHandler handler, int slotIndex, PlayerEntity player) {
		if (!(player instanceof ServerPlayerEntity serverPlayer) || handler == null) {
			return;
		}
		purgeSlotClicks();
		SlotSnapshot snapshot = SLOT_CLICKS.remove(handler);
		if (snapshot == null || snapshot.resultSlot != slotIndex || snapshot.output.isEmpty()) {
			return;
		}
		int taken = snapshot.output.getCount() - handler.getSlot(snapshot.resultSlot).getStack().getCount();
		if (taken <= 0) {
			return;
		}
		List<CausalLedger.Part> parts = new ArrayList<>();
		for (Map.Entry<Integer, Integer> entry : snapshot.inputs.entrySet()) {
			int before = entry.getValue();
			int after = handler.getSlot(entry.getKey()).getStack().getCount();
			int consumed = before - after;
			if (consumed <= 0) {
				continue;
			}
			ItemStack stack = snapshot.inputStacks.get(entry.getKey());
			CausalLedger.Part part = CausalLedger.partOf(stack, consumed);
			if (part != null) {
				parts.add(part);
			}
		}
		if (parts.isEmpty()) {
			return;
		}
		ItemStack product = snapshot.output.copy();
		product.setCount(taken);
		MemoryRecorder.recordCraftParts(serverPlayer, serverPlayer.getServerWorld(), parts, product,
				serverPlayer.getX(), serverPlayer.getY(), serverPlayer.getZ());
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