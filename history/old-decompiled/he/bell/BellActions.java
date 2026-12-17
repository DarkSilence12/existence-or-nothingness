package he.bell;

import com.google.gson.JsonObject;
import com.xie.smfs.common.events.PlayerEvents;
import he.ExistenceOrNothingness;
import he.item.SoulBellItem;
import he.registry.ModItems;
import net.minecraft.class_1657;
import net.minecraft.class_1661;
import net.minecraft.class_1799;
import net.minecraft.class_2398;
import net.minecraft.class_2487;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.server.MinecraftServer;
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

	public static void onUse(class_3222 player, class_1799 stack) {
		if (player == null || stack == null || stack.method_7960()
				|| !(stack.method_7909() instanceof SoulBellItem)) {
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
		if (player.method_5715()) {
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

	private static boolean ensureBound(class_3222 player, class_1799 stack) {
		if (!SoulBellState.exists()) {
			SoulBellState.bind(player);
			stack.method_7948().method_10582("OwnerName", player.method_5477().getString());
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.bound"), true);
			return true;
		}
		if (!SoulBellState.isOwner(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.not_owner"), true);
			return false;
		}
		return true;
	}

	// ------------------------------------------------------------------
	// 充能 / 念头
	// ------------------------------------------------------------------

	public static void charge(class_3222 player, class_1799 stack) {
		if (BellBody.isActive(player)) {
			// 巅峰期间的灵异强度是临时借来的，不能拿来给铃充能
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.body.no_charge"), true);
			return;
		}
		if (SoulBellState.weak(player.method_5667()) != null) {
			// 虚弱结束后面板会回填，虚弱期间充能等于白嫖铃魂
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.body.weak_no_charge"), true);
			return;
		}
		if (BellEnergy.get(stack) >= BellEnergy.cap(stack)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.energy_full"), true);
			return;
		}
		float before = BellEnergy.currentSpirit(player);
		int gained = BellEnergy.charge(player, stack, 1);
		if (gained <= 0) {
			float current = BellEnergy.currentSpirit(player);
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.bell.energy_short",
					Math.round(BellEnergy.SPIRIT_PER_POINT), Math.round(current)), true);
			return;
		}
		float after = BellEnergy.currentSpirit(player);
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.bell.energy_gain",
				BellEnergy.get(stack), BellEnergy.displayMax(stack),
				Math.round(before), Math.round(after)), true);
		ring(player, 1.25f);
	}

	public static void cycleMode(class_3222 player) {
		if (he.ritual.AnomalyRitual.isBusy(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.ritual.busy"), true);
			return;
		}
		class_1799 stack = player.method_6047();
		if (!(stack.method_7909() instanceof SoulBellItem)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.hold_in_main_hand"), true);
			return;
		}
		if (!ensureBound(player, stack)) {
			return;
		}
		BellMode next = BellMode.get(stack).next();
		// 第五声只有异类能选：普通玩家循环时跳过它，免得切到一个永远没用的念头
		if (next == BellMode.FIFTH && !he.ritual.AnomalyEffects.isAnomaly(player)) {
			next = next.next();
		}
		BellMode.set(stack, next);
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.bell.mode_switched", next.displayName()), true);
		ring(player, 1.1f);
	}

	/**
	 * 轮盘直选念头：序号就是 {@link BellMode} 的 ordinal。
	 *
	 * <p>校验和 {@link #cycleMode} 一致：正在办仪式、铃不在主手、没绑定都拒绝；
	 * 「第五声」仍然只有异类能选。
	 */
	public static void setMode(class_3222 player, int ordinal) {
		BellMode[] values = BellMode.values();
		if (player == null || ordinal < 0 || ordinal >= values.length) {
			return;
		}
		if (he.ritual.AnomalyRitual.isBusy(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.ritual.busy"), true);
			return;
		}
		class_1799 stack = player.method_6047();
		if (!(stack.method_7909() instanceof SoulBellItem)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.hold_in_main_hand"), true);
			return;
		}
		if (!ensureBound(player, stack)) {
			return;
		}
		BellMode mode = values[ordinal];
		if (mode == BellMode.FIFTH && !he.ritual.AnomalyEffects.isAnomaly(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.fifth_only"), true);
			return;
		}
		if (BellMode.get(stack) == mode) {
			return;
		}
		BellMode.set(stack, mode);
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.bell.mode_switched", mode.displayName()), true);
		ring(player, 1.1f);
	}

	public static void recordPeak(class_3222 player) {
		BellBody.recordPeak(player);
	}

	// ------------------------------------------------------------------
	// 发放 / 回收
	// ------------------------------------------------------------------

	public static class_1799 createStack(class_1657 owner) {
		class_1799 stack = new class_1799(ModItems.SOUL_BELL);
		if (owner != null) {
			stack.method_7948().method_10582("OwnerName", owner.method_5477().getString());
		}
		BellEnergy.set(stack, 0);
		BellMode.set(stack, BellMode.VISION);
		return stack;
	}

	public static boolean giveTo(class_3222 player) {
		class_1799 stack = createStack(player);
		if (!player.method_31548().method_7394(stack)) {
			// 铃被锁定，不能走 dropItem；先放暂存区，等背包有空位再还
			SoulBellState.storePending(stack);
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.inventory_full"), true);
			return false;
		}
		return true;
	}

	/** 找到玩家身上第一把铃（主手优先）。 */
	public static class_1799 findBell(class_1657 player) {
		if (player == null) {
			return class_1799.field_8037;
		}
		class_1799 main = player.method_6047();
		if (main.method_7909() instanceof SoulBellItem) {
			return main;
		}
		class_1799 off = player.method_6079();
		if (off.method_7909() instanceof SoulBellItem) {
			return off;
		}
		class_1661 inventory = player.method_31548();
		for (int i = 0; i < inventory.method_5439(); i++) {
			class_1799 stack = inventory.method_5438(i);
			if (stack.method_7909() instanceof SoulBellItem) {
				return stack;
			}
		}
		return class_1799.field_8037;
	}

	public static boolean hasBell(class_1657 player) {
		if (player == null) {
			return false;
		}
		if (!findBell(player).method_7960()) {
			return true;
		}
		return player.field_7512 != null
				&& player.field_7512.method_34255().method_7909() instanceof SoulBellItem;
	}

	/** 把玩家身上所有铃取下来（死亡保护用）；返回第一把的副本。 */
	public static class_1799 takeBell(class_1657 player) {
		if (player == null) {
			return class_1799.field_8037;
		}
		class_1799 found = class_1799.field_8037;
		class_1661 inventory = player.method_31548();
		for (int i = 0; i < inventory.method_5439(); i++) {
			class_1799 stack = inventory.method_5438(i);
			if (stack.method_7909() instanceof SoulBellItem) {
				if (found.method_7960()) {
					found = stack.method_7972();
				}
				inventory.method_5447(i, class_1799.field_8037);
			}
		}
		if (player.field_7512 != null) {
			class_1799 cursor = player.field_7512.method_34255();
			if (cursor.method_7909() instanceof SoulBellItem) {
				if (found.method_7960()) {
					found = cursor.method_7972();
				}
				player.field_7512.method_34254(class_1799.field_8037);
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
		if (server.method_3780() % 40 != 0) {
			return;
		}
		// 招来的鬼会自己重开鬼域：每 2 秒关一次，顺便清掉已死鬼的召唤记录
		BellSummon.tick(server);
		// 铃被玩家捡到（不管认没认主）以后，宝藏箱里不再生成新的铃
		if (!SoulBellState.obtained()) {
			for (class_3222 player : server.method_3760().method_14571()) {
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
		class_3222 ownerPlayer = null;
		if (SoulBellState.owner() != null) {
			ownerPlayer = server.method_3760().method_14602(SoulBellState.owner());
		}
		// 修掉旧版本“扣成负数”留下的欠账：归零，不往回倒扣
		if (ownerPlayer != null && BellEnergy.currentSpirit(ownerPlayer) < 0.0F) {
			PlayerEvents.setCurrentSpirit(ownerPlayer, 0.0F);
			ownerPlayer.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.debt_repaired"), true);
		}
		// 把服务端权威冷却镜像到物品 NBT，客户端 tooltip 才能显示各效果剩余时间
		if (ownerPlayer != null) {
			class_1799 ownerBell = findBell(ownerPlayer);
			if (!ownerBell.method_7960()) {
				BellCooldowns.syncToStack(ownerPlayer, ownerBell);
				BellBody.mirror(ownerPlayer, ownerBell);
				class_2487 nbt = ownerBell.method_7948();
				UUID ownerId = ownerPlayer.method_5667();
				for (int i = 0; i < SENSE_MODES.length; i++) {
					JsonObject sense = SoulBellState.sense(ownerId, SENSE_MODES[i]);
					if (sense != null && sense.has("restoreEnd")) {
						nbt.method_10544(SENSE_RESTORE_KEYS[i], sense.get("restoreEnd").getAsLong());
					} else {
						nbt.method_10551(SENSE_RESTORE_KEYS[i]);
					}
					if (sense != null && sense.has("penaltyEnd")) {
						nbt.method_10544(SENSE_PENALTY_KEYS[i], sense.get("penaltyEnd").getAsLong());
					} else {
						nbt.method_10551(SENSE_PENALTY_KEYS[i]);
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

		for (class_3222 player : server.method_3760().method_14571()) {
			class_1661 inventory = player.method_31548();
			int kept = 0;
			for (int i = 0; i < inventory.method_5439(); i++) {
				class_1799 stack = inventory.method_5438(i);
				if (!(stack.method_7909() instanceof SoulBellItem)) {
					continue;
				}
				if (!SoulBellState.isOwner(player)) {
					if (bellEscort) {
						continue;
					}
					inventory.method_5447(i, class_1799.field_8037);
					player.method_7353(class_2561.method_43471(
							"msg.existence_or_nothingness.bell.not_owner"), true);
					player.method_37908().method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
							class_3417.field_19167, class_3419.field_15248, 0.6f, 0.6f);
					// 铃是唯一的：只暂存一把等主人认领，其余直接销毁
					if (!pendingQueued && (ownerPlayer == null || !hasBell(ownerPlayer))) {
						SoulBellState.storePending(stack.method_7972());
						pendingQueued = true;
					}
					continue;
				}
				kept++;
				if (kept > 1) {
					inventory.method_5447(i, class_1799.field_8037);
					player.method_7353(class_2561.method_43471(
							"msg.existence_or_nothingness.bell.duplicate"), true);
				}
			}
		}

		if (ownerPlayer != null && ownerPlayer.method_5805() && !hasBell(ownerPlayer)
				&& !bellEscort
				&& SoulBellState.bodyActive(ownerPlayer.method_5667()) == null
				&& SoulBellState.hasPending()) {
			boolean all = true;
			for (class_1799 stack : SoulBellState.drainPending()) {
				if (!ownerPlayer.method_31548().method_7394(stack)) {
					// 背包满：放回暂存区，下一轮再还；绝不能走 dropItem（铃被锁了）
					SoulBellState.storePending(stack);
					all = false;
				}
			}
			if (all) {
				ownerPlayer.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.bell.returned"), true);
				ring(ownerPlayer, 0.7f);
			} else {
				ownerPlayer.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.bell.inventory_full"), true);
			}
		}
	}

	// ------------------------------------------------------------------
	// 表现
	// ------------------------------------------------------------------

	private static void ring(class_3222 player, float pitch) {
		player.method_37908().method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
				class_3417.field_17265, class_3419.field_15248, 0.9f, pitch);
		if (player.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_23114,
					player.method_23317(), player.method_23318() + 1.0, player.method_23321(),
					8, 0.3, 0.4, 0.3, 0.01);
		}
	}

	public static void logState() {
		ExistenceOrNothingness.LOGGER.info("[{}] 铃铛状态：owner={} exists={} pending={}",
				ExistenceOrNothingness.MOD_ID,
				SoulBellState.ownerName(), SoulBellState.exists(), SoulBellState.hasPending());
	}
}
