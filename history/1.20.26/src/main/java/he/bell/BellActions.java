package he.bell;

import com.google.gson.JsonObject;
import com.xie.smfs.common.events.PlayerEvents;
import he.item.SoulBellItem;
import he.registry.ModItems;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;

import java.util.UUID;

/**
 * 「？？？」铃的服务端行为。
 *
 * <p>认主 / 唯一性回收 / 铃魂充能 / 念头切换 / 视力听力召回 / 招鬼 / 残响 / 身体，
 * 具体实现分别在 {@link BellSenses}、{@link BellSummon}、{@link BellEcho}、
 * {@link BellBody}。
 *
 * @author 长河
 * @license MIT
 */
public final class BellActions {

	/** 需要镜像到物品 NBT 的两个感官模式（视力 / 听力）。 */
	private static final String[] SENSE_MODES = {
			BellMode.VISION.id(), BellMode.HEARING.id()
	};
	/** 与 {@link #SENSE_MODES} 一一对应的召回结束时间键。 */
	private static final String[] SENSE_RESTORE_KEYS = {
			"Restore_" + BellMode.VISION.id(), "Restore_" + BellMode.HEARING.id()
	};
	/** 与 {@link #SENSE_MODES} 一一对应的副作用结束时间键。 */
	private static final String[] SENSE_PENALTY_KEYS = {
			"Penalty_" + BellMode.VISION.id(), "Penalty_" + BellMode.HEARING.id()
	};

	private BellActions() {
	}

	// ------------------------------------------------------------------
	// 右键
	// ------------------------------------------------------------------

	public static void onUse(ServerPlayerEntity player, ItemStack stack) {
		if (player == null || stack == null || stack.isEmpty()
				|| !(stack.getItem() instanceof SoulBellItem)) {
			return;
		}
		if (!ensureBound(player, stack)) {
			return;
		}
		// 虚无神破境：仪式里右键（身体念头）= 叠层
		if (he.god.GodRitual.onBellUse(player, stack)) {
			return;
		}
		// 仪式进行中：铃只做「逆转」这一件事，其余念头全部让路
		if (he.ritual.AnomalyRitual.onBellUse(player, stack)) {
			return;
		}
		if (player.isSneaking()) {
			// 仪式外：唤回巅峰之后，潜行+右键（身体）= 叠层
			if (he.god.GodRitual.onSneakBell(player, stack)) {
				return;
			}
			charge(player, stack);
			return;
		}
		// 副手拿驾驭物：这次右键是招鬼，不再走念头
		if (BellSummon.trySummon(player, stack)) {
			return;
		}
		// 副手拿改名灵异照片：召来对方的意识残响
		if (BellEcho.trySummon(player, stack)) {
			return;
		}

		BellMode mode = BellMode.get(stack);
		switch (mode) {
			case VISION, HEARING -> BellSenses.trigger(player, stack, mode);
			case BODY -> BellBody.trigger(player, stack);
			case FIFTH -> FifthBell.trigger(player, stack);
			case SELF -> he.god.GodRitual.restoreSelf(player, stack);
			default -> {
			}
		}
	}

	private static boolean ensureBound(ServerPlayerEntity player, ItemStack stack) {
		if (!SoulBellState.exists()) {
			SoulBellState.bind(player);
			stack.getOrCreateNbt().putString("OwnerName", player.getName().getString());
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.bound"), true);
			return true;
		}
		if (!SoulBellState.isOwner(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.not_owner"), true);
			return false;
		}
		return true;
	}

	// ------------------------------------------------------------------
	// 充能 / 念头
	// ------------------------------------------------------------------

	public static void charge(ServerPlayerEntity player, ItemStack stack) {
		if (BellBody.isActive(player)) {
			// 巅峰期间的灵异强度是临时借来的，不能拿来给铃充能
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.body.no_charge"), true);
			return;
		}
		if (SoulBellState.weak(player.getUuid()) != null) {
			// 虚弱结束后面板会回填，虚弱期间充能等于白嫖铃魂
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.body.weak_no_charge"), true);
			return;
		}
		if (BellEnergy.get(stack) >= BellEnergy.cap(stack)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.energy_full"), true);
			return;
		}
		float before = BellEnergy.currentSpirit(player);
		int gained = BellEnergy.charge(player, stack, 1);
		if (gained <= 0) {
			float current = BellEnergy.currentSpirit(player);
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.energy_short",
					Math.round(BellEnergy.SPIRIT_PER_POINT), Math.round(current)), true);
			return;
		}
		float after = BellEnergy.currentSpirit(player);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.bell.energy_gain",
				BellEnergy.get(stack), BellEnergy.displayMax(stack),
				Math.round(before), Math.round(after)), true);
		ring(player, 1.25f);
	}

	public static void cycleMode(ServerPlayerEntity player) {
		cycleMode(player, true);
	}

	/** 潜行 + 手持铃 + 鬼域技能三：念头向后切。 */
	public static void cycleModeBack(ServerPlayerEntity player) {
		cycleMode(player, false);
	}

	private static void cycleMode(ServerPlayerEntity player, boolean forward) {
		if (he.ritual.AnomalyRitual.isBusy(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.ritual.busy"), true);
			return;
		}
		ItemStack stack = heldBell(player);
		if (stack.isEmpty()) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.hold_in_main_hand"), true);
			return;
		}
		if (!ensureBound(player, stack)) {
			return;
		}
		BellMode next = forward ? BellMode.get(stack).next() : BellMode.get(stack).previous();
		// 第五声只有异类能选：普通玩家循环时跳过它，免得切到一个永远没用的念头
		if (next == BellMode.FIFTH && !he.ritual.AnomalyEffects.isAnomaly(player)) {
			next = forward ? next.next() : next.previous();
		}
		BellMode.set(stack, next);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.bell.mode_switched", next.displayName()), true);
		ring(player, 1.1f);
	}

	/**
	 * 轮盘直选念头：序号就是 {@link BellMode} 的 ordinal。
	 *
	 * <p>校验和 {@link #cycleMode} 一致：正在办仪式、铃不在主手、没绑定都拒绝；
	 * 「第五声」仍然只有异类能选。
	 */
	public static void setMode(ServerPlayerEntity player, int ordinal) {
		BellMode[] values = BellMode.values();
		if (player == null || ordinal < 0 || ordinal >= values.length) {
			return;
		}
		if (he.ritual.AnomalyRitual.isBusy(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.ritual.busy"), true);
			return;
		}
		ItemStack stack = heldBell(player);
		if (stack.isEmpty()) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.hold_in_main_hand"), true);
			return;
		}
		if (!ensureBound(player, stack)) {
			return;
		}
		BellMode mode = values[ordinal];
		if (mode == BellMode.FIFTH && !he.ritual.AnomalyEffects.isAnomaly(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.fifth_only"), true);
			return;
		}
		if (BellMode.get(stack) == mode) {
			return;
		}
		BellMode.set(stack, mode);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.bell.mode_switched", mode.displayName()), true);
		ring(player, 1.1f);
	}

	public static void recordPeak(ServerPlayerEntity player) {
		BellBody.recordPeak(player);
	}

	/** 主手优先，其次副手；铃手势允许手持在任一只手上。 */
	private static ItemStack heldBell(PlayerEntity player) {
		if (player == null) {
			return ItemStack.EMPTY;
		}
		ItemStack main = player.getMainHandStack();
		if (main.getItem() instanceof SoulBellItem) {
			return main;
		}
		ItemStack off = player.getOffHandStack();
		return off.getItem() instanceof SoulBellItem ? off : ItemStack.EMPTY;
	}

	// ------------------------------------------------------------------
	// 发放 / 回收
	// ------------------------------------------------------------------

	public static ItemStack createStack(PlayerEntity owner) {
		ItemStack stack = new ItemStack(ModItems.SOUL_BELL);
		if (owner != null) {
			stack.getOrCreateNbt().putString("OwnerName", owner.getName().getString());
		}
		BellEnergy.set(stack, 0);
		BellMode.set(stack, BellMode.VISION);
		return stack;
	}

	public static boolean giveTo(ServerPlayerEntity player) {
		ItemStack stack = createStack(player);
		if (!player.getInventory().insertStack(stack)) {
			// 铃被锁定，不能走 dropItem；先放暂存区，等背包有空位再还
			SoulBellState.storePending(stack);
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.inventory_full"), true);
			return false;
		}
		return true;
	}

	/** 找到玩家身上第一把铃（主手优先）。 */
	public static ItemStack findBell(PlayerEntity player) {
		if (player == null) {
			return ItemStack.EMPTY;
		}
		ItemStack main = player.getMainHandStack();
		if (main.getItem() instanceof SoulBellItem) {
			return main;
		}
		ItemStack off = player.getOffHandStack();
		if (off.getItem() instanceof SoulBellItem) {
			return off;
		}
		PlayerInventory inventory = player.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.getItem() instanceof SoulBellItem) {
				return stack;
			}
		}
		return ItemStack.EMPTY;
	}

	public static boolean hasBell(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		if (!findBell(player).isEmpty()) {
			return true;
		}
		return player.currentScreenHandler != null
				&& player.currentScreenHandler.getCursorStack().getItem() instanceof SoulBellItem;
	}

	/** 把玩家身上所有铃取下来（死亡保护用）；返回第一把的副本。 */
	public static ItemStack takeBell(PlayerEntity player) {
		if (player == null) {
			return ItemStack.EMPTY;
		}
		ItemStack found = ItemStack.EMPTY;
		PlayerInventory inventory = player.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.getItem() instanceof SoulBellItem) {
				if (found.isEmpty()) {
					found = stack.copy();
				}
				inventory.setStack(i, ItemStack.EMPTY);
			}
		}
		if (player.currentScreenHandler != null) {
			ItemStack cursor = player.currentScreenHandler.getCursorStack();
			if (cursor.getItem() instanceof SoulBellItem) {
				if (found.isEmpty()) {
					found = cursor.copy();
				}
				player.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
			}
		}
		return found;
	}

	// ------------------------------------------------------------------
	// 唯一性
	// ------------------------------------------------------------------

	/**
	 * 每 2 秒扫一次：
	 * <ul>
	 *   <li>主人身上超过一把 → 多余的销毁；</li>
	 *   <li>非主人身上的铃 → 收走；主人没有铃就暂存归还，否则销毁；</li>
	 *   <li>主人上线 / 手里没铃 → 把暂存的还回去。</li>
	 * </ul>
	 */
	public static void tick(MinecraftServer server) {
		if (server.getTicks() % 40 != 0) {
			return;
		}
		// 招来的鬼会自己重开鬼域：每 2 秒关一次，顺便清掉已死鬼的召唤记录
		BellSummon.tick(server);
		// 铃被玩家捡到（不管认没认主）以后，宝藏箱里不再生成新的铃
		if (!SoulBellState.obtained()) {
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				if (hasBell(player)) {
					SoulBellState.markObtained();
					break;
				}
			}
		}
		// 还没认主的铃不回收：它会在第一次右键时自己认主。
		if (!SoulBellState.exists()) {
			return;
		}
		ServerPlayerEntity ownerPlayer = null;
		if (SoulBellState.owner() != null) {
			ownerPlayer = server.getPlayerManager().getPlayer(SoulBellState.owner());
		}
		// 修掉旧版本“扣成负数”留下的欠账：归零，不往回倒扣
		if (ownerPlayer != null && BellEnergy.currentSpirit(ownerPlayer) < 0.0F) {
			PlayerEvents.setCurrentSpirit(ownerPlayer, 0.0F);
			ownerPlayer.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.debt_repaired"), true);
		}
		// 把服务端权威冷却镜像到物品 NBT，客户端 tooltip 才能显示各效果剩余时间
		if (ownerPlayer != null) {
			ItemStack ownerBell = findBell(ownerPlayer);
			if (!ownerBell.isEmpty()) {
				BellCooldowns.syncToStack(ownerPlayer, ownerBell);
				BellBody.mirror(ownerPlayer, ownerBell);
				NbtCompound nbt = ownerBell.getOrCreateNbt();
				UUID ownerId = ownerPlayer.getUuid();
				for (int i = 0; i < SENSE_MODES.length; i++) {
					JsonObject sense = SoulBellState.sense(ownerId, SENSE_MODES[i]);
					if (sense != null && sense.has("restoreEnd")) {
						nbt.putLong(SENSE_RESTORE_KEYS[i], sense.get("restoreEnd").getAsLong());
					} else {
						nbt.remove(SENSE_RESTORE_KEYS[i]);
					}
					if (sense != null && sense.has("penaltyEnd")) {
						nbt.putLong(SENSE_PENALTY_KEYS[i], sense.get("penaltyEnd").getAsLong());
					} else {
						nbt.remove(SENSE_PENALTY_KEYS[i]);
					}
				}
			}
		}
		boolean pendingQueued = SoulBellState.hasPending();
		// 仪式把铃锁在棺材里时，允许别人暂时拿着它去救归零者，
		// 所以这一轮不做「非主人收走 / 暂存归还」。
		boolean ritualLocked = SoulBellState.owner() != null
				&& he.ritual.RitualStore.bellLocked(SoulBellState.owner());
		// 虚无异类丢在无我之境里：铃掉在原地，谁捡到都能拿去救人，
		// 这一轮同样不做「非主人收走 / 暂存归还」。
		boolean selflessLocked = SoulBellState.owner() != null
				&& he.skill.WuwoRealm.lostOf(SoulBellState.owner()) != null;
		boolean bellEscort = ritualLocked || selflessLocked;

		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			PlayerInventory inventory = player.getInventory();
			int kept = 0;
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (!(stack.getItem() instanceof SoulBellItem)) {
					continue;
				}
				if (!SoulBellState.isOwner(player)) {
					if (bellEscort) {
						continue;
					}
					inventory.setStack(i, ItemStack.EMPTY);
					player.sendMessage(Text.translatable(
							"msg.existence_or_nothingness.bell.not_owner"), true);
					player.getWorld().playSound(null, player.getX(), player.getY(), player.getZ(),
							SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.6f, 0.6f);
					// 铃是唯一的：只暂存一把等主人认领，其余直接销毁
					if (!pendingQueued && (ownerPlayer == null || !hasBell(ownerPlayer))) {
						SoulBellState.storePending(stack.copy());
						pendingQueued = true;
					}
					continue;
				}
				kept++;
				if (kept > 1) {
					inventory.setStack(i, ItemStack.EMPTY);
					player.sendMessage(Text.translatable(
							"msg.existence_or_nothingness.bell.duplicate"), true);
				}
			}
			// 光标上的铃也要纳入周期没收：打开容器界面时铃可能被拖在光标栈上，
			// inventory.size() 只覆盖背包槽、漏掉光标栈；口径与上面背包槽完全一致。
			if (player.currentScreenHandler != null) {
				ItemStack cursor = player.currentScreenHandler.getCursorStack();
				if (cursor.getItem() instanceof SoulBellItem) {
					if (!SoulBellState.isOwner(player)) {
						if (!bellEscort) {
							player.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
							player.sendMessage(Text.translatable(
									"msg.existence_or_nothingness.bell.not_owner"), true);
							player.getWorld().playSound(null, player.getX(), player.getY(), player.getZ(),
									SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.6f, 0.6f);
							// 铃是唯一的：只暂存一把等主人认领，其余直接销毁
							if (!pendingQueued && (ownerPlayer == null || !hasBell(ownerPlayer))) {
								SoulBellState.storePending(cursor.copy());
								pendingQueued = true;
							}
						}
					} else {
						kept++;
						if (kept > 1) {
							player.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
							player.sendMessage(Text.translatable(
									"msg.existence_or_nothingness.bell.duplicate"), true);
						}
					}
				}
			}
		}

		if (ownerPlayer != null && ownerPlayer.isAlive() && !hasBell(ownerPlayer)
				&& !bellEscort
				&& SoulBellState.bodyActive(ownerPlayer.getUuid()) == null
				&& SoulBellState.hasPending()) {
			boolean all = true;
			for (ItemStack stack : SoulBellState.drainPending()) {
				if (!ownerPlayer.getInventory().insertStack(stack)) {
					// 背包满：放回暂存区，下一轮再还；绝不能走 dropItem（铃被锁了）
					SoulBellState.storePending(stack);
					all = false;
				}
			}
			if (all) {
				ownerPlayer.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.bell.returned"), true);
				ring(ownerPlayer, 0.7f);
			} else {
				ownerPlayer.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.bell.inventory_full"), true);
			}
		}
	}

	// ------------------------------------------------------------------
	// 表现
	// ------------------------------------------------------------------

	private static void ring(ServerPlayerEntity player, float pitch) {
		player.getWorld().playSound(null, player.getX(), player.getY(), player.getZ(),
				SoundEvents.BLOCK_BELL_USE, SoundCategory.PLAYERS, 0.9f, pitch);
		if (player.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(ParticleTypes.SOUL,
					player.getX(), player.getY() + 1.0, player.getZ(),
					8, 0.3, 0.4, 0.3, 0.01);
		}
	}
}
