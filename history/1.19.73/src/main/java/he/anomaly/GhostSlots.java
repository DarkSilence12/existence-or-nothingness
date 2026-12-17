package he.anomaly;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 鬼槽的小工具：解锁、找空槽、放鬼、顶配。
 *
 * <h2>为什么要单独抽出来</h2>
 * <p>本体 {@code PlayerEvents#setGhostSlotData} 在槽位没解锁时会<b>静默 return</b>，
 * 调用方什么都读不到。之前 {@link WuwoAnomaly#ensureFiveGhosts} 只按
 * {@code isGhostSlotOccupied} 找槽，撞上 0 / 3 号这类默认锁着的槽就会反复补失败。
 *
 * <p>这里把「解锁 → 放鬼 → 校验」串起来，失败都能在日志里看见。
 *
 * @author 长河
 * @license MIT
 */
final class GhostSlots {

	private GhostSlots() {
	}

	/** 解锁一个鬼槽（和仪式路径 {@code AnomalyRitual#unlockGhostSlots} 一致）。 */
	static boolean unlock(ServerPlayerEntity player, int slot) {
		if (player == null || slot < 0 || slot >= 10) {
			return false;
		}
		try {
			NbtCompound data = com.xie.smfs.common.events.PlayerEvents.getCachedData(player);
			NbtCompound slots = data.getCompound("GhostSlots");
			String key = "Slot" + slot;
			NbtCompound entry = slots.contains(key) ? slots.getCompound(key) : new NbtCompound();
			entry.putBoolean("unlocked", true);
			slots.put(key, entry);
			data.put("GhostSlots", slots);
			com.xie.smfs.common.events.PlayerEvents.setSpiritAttributes(player, data);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 解锁 {} 号鬼槽失败",
					ExistenceOrNothingness.MOD_ID, slot, t);
			return false;
		}
	}

	/**
	 * 找一个能真正写进去的空槽：已解锁优先，其次尝试解锁一个空槽。
	 *
	 * @return 槽号；没有可用槽返回 -1
	 */
	static int firstWritableSlot(TameableItemAPI api, ServerPlayerEntity player) {
		if (api == null || player == null) {
			return -1;
		}
		// 第一轮：已解锁且空的槽（setGhostSlotItem 一定会成功）
		int fallback = -1;
		for (int i = 0; i < 10; i++) {
			try {
				if (api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (isUnlocked(player, i)) {
					return i;
				}
				if (fallback < 0) {
					fallback = i;
				}
			} catch (Throwable ignored) {
				// 未解锁槽位读不出来，继续
			}
		}
		// 第二轮：实在没有已解锁空槽，就解锁一个
		if (fallback >= 0 && unlock(player, fallback)) {
			return fallback;
		}
		return -1;
	}

	static boolean isUnlocked(ServerPlayerEntity player, int slot) {
		try {
			NbtCompound data = com.xie.smfs.common.events.PlayerEvents.getCachedData(player);
			NbtCompound slots = data.getCompound("GhostSlots");
			String key = "Slot" + slot;
			return slots.contains(key) && slots.getCompound(key).getBoolean("unlocked");
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * 把鬼放进槽位并校验，然后顶配。
	 *
	 * @return 是否成功写入
	 */
	static boolean place(TameableItemAPI api, ServerPlayerEntity player, int slot,
						 ItemStack stack, String type) {
		if (api == null || player == null || stack == null || stack.isEmpty()) {
			return false;
		}
		try {
			api.setGhostSlotItem(player, slot, stack);
			if (!api.isGhostSlotOccupied(player, slot)) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 把 {} 写进 {} 号槽失败（槽未解锁？）",
						ExistenceOrNothingness.MOD_ID, type, slot);
				return false;
			}
			String got = api.getGhostTypeInSlot(player, slot);
			if (got == null || !got.equals(type)) {
				ExistenceOrNothingness.LOGGER.warn("[{}] {} 号槽写进去的是 {}，期望 {}",
						ExistenceOrNothingness.MOD_ID, slot, got, type);
				return false;
			}
			tameFull(api, player, slot);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 写入 {} 号槽异常",
					ExistenceOrNothingness.MOD_ID, slot, t);
			return false;
		}
	}

	/**
	 * 鬼槽顶配：等级 10 + 面板属性按 10 级重算 + 复苏值归 0。
	 *
	 * <p><b>绝对不能把复苏值补到 required（1000）</b>：本体
	 * {@code GhostDomainManager#checkRevivalDegree} 一旦看到任意槽复苏值 >= 1000，
	 * 会立刻 {@code InstantKillUtil.executePlayerSelfKill} 把玩家处决。
	 *
	 * <p>本体「复苏值写入」只会升级不会降级（新等级不大于当前等级时不动），
	 * 所以这里先写 900 触发升到 10 级并重算属性，再写 0 把复苏值压回去，
	 * 等级保持 10，面板属性也已经是 10 级的值。
	 */
	static void tameFull(TameableItemAPI api, ServerPlayerEntity player, int slot) {
		try {
			int required = api.getGhostSlotRequiredRevivalDegree(player, slot);
			if (required <= 0) {
				required = 1000;
			}
			int seed = Math.max(1, required - 100);
			api.setGhostSlotRevivalDegree(player, slot, seed);
			api.setGhostSlotRevivalDegree(player, slot, 0);
			api.setGhostSlotLevel(player, slot, 10);

			int revival = api.getGhostSlotRevivalDegree(player, slot);
			if (revival >= required) {
				// 保险：任何情况下都不能把「满复苏」留在玩家身上
				api.setGhostSlotRevivalDegree(player, slot, 0);
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] {} 号槽复苏值 {} >= {}，已强制压回 0",
						ExistenceOrNothingness.MOD_ID, slot, revival, required);
			}
			ExistenceOrNothingness.LOGGER.info("[{}] 顶配鬼槽 {}：等级 {} / 复苏 {}",
					ExistenceOrNothingness.MOD_ID, slot,
					api.getGhostSlotLevel(player, slot),
					api.getGhostSlotRevivalDegree(player, slot));
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 顶配鬼槽 {} 失败",
					ExistenceOrNothingness.MOD_ID, slot, t);
		}
	}
}
