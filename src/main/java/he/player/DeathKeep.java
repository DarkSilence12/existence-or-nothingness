/*
 * Existence or Nothingness（存在与虚无）
 * Copyright (c) 2026 长河 (ChangHe)
 *
 * 源代码：MIT License（仅限代码，详见工程根目录 LICENSE）。
 * 美术与内容资产：All Rights Reserved（详见 LICENSE-ASSETS）。
 *
 * @author 长河
 * @license MIT
 */
package he.player;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import he.bell.SoulBellState;
import he.item.SoulBellItem;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 死亡保留：驾驭物（四只鬼的驾驭物 / 本体鬼眼物品）和灵魂铃不掉在地上。
 *
 * <p>本体把「已驾驭的鬼」存在 {@code GhostSlots} 的 NBT 里，死亡本来就不会掉；
 * 但本附属的驾驭物和铃是实体物品，玩家死亡时会被原版 {@code dropAll} 甩到地上。
 * 这里在本体 {@code onDeath} 的 HEAD 打上「正在死亡」标记，随后
 * {@code PlayerEntity#dropItem} 被调用时把受保护物品收进存档级暂存区，
 * 等重生 / 重新上线后原样归还。
 *
 * <p>只有真正进入 {@code onDeath} 才会开启标记：如果死亡被别的模组取消，
 * 根本不会走到掉落逻辑，不会误收物品。
 */
public final class DeathKeep {

	/** 正在死亡、允许收走驾驭物的玩家。 */
	private static final Set<UUID> DYING = new HashSet<>();

	private DeathKeep() {
	}

	public static void init() {
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			if (newPlayer != null) {
				DYING.remove(newPlayer.getUuid());
				restore(newPlayer);
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			ServerPlayerEntity player = handler.player;
			if (player != null && player.isAlive()) {
				DYING.remove(player.getUuid());
				restore(player);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				DYING.remove(handler.player.getUuid());
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(DeathKeep::cleanup);
	}

	/**
	 * 玩家被别的模组原地复活（没有走重生事件）时，及时清掉死亡标记，
	 * 避免之后手动丢弃驾驭物被误收进暂存区。
	 */
	private static void cleanup(MinecraftServer server) {
		if (server == null || DYING.isEmpty()) {
			return;
		}
		for (UUID id : new ArrayList<>(DYING)) {
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(id);
			if (player == null || player.isAlive()) {
				DYING.remove(id);
			}
		}
	}

	/** 在 {@code ServerPlayerEntity#onDeath} 的 HEAD 调用。 */
	public static void beginDeath(ServerPlayerEntity player) {
		if (player != null) {
			DYING.add(player.getUuid());
		}
	}

	/** 这个玩家是不是正在走死亡流程（已经进过 onDeath）。 */
	public static boolean isDying(ServerPlayerEntity player) {
		return player != null && DYING.contains(player.getUuid());
	}

	/**
	 * 死亡掉落时尝试截留一件受保护物品。
	 *
	 * @return {@code true} 表示已收进暂存区，调用方应取消这次掉落
	 */
	public static boolean shouldKeep(PlayerEntity player, ItemStack stack) {
		if (!(player instanceof ServerPlayerEntity serverPlayer)
				|| stack == null || stack.isEmpty()) {
			return false;
		}
		if (!DYING.contains(serverPlayer.getUuid())) {
			return false;
		}
		if (!isProtected(stack)) {
			return false;
		}
		SoulBellState.storeDeathKeep(serverPlayer.getUuid(), stack.copy());
		return true;
	}

	/** 重生 / 上线后归还。 */
	public static void restore(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		List<ItemStack> kept = SoulBellState.drainDeathKeep(player.getUuid());
		if (kept.isEmpty()) {
			return;
		}
		for (ItemStack stack : kept) {
			if (stack.isEmpty()) {
				continue;
			}
			if (!player.getInventory().insertStack(stack)) {
				if (he.bell.BellSnapshot.isLocked(stack)) {
					// 铃 / 巅峰物品被 PeakItemDropMixin 拦着不让丢：
					// 这里再 dropItem 等于把它凭空删掉，放回死亡暂存区等下次上线。
					SoulBellState.storeDeathKeep(player.getUuid(), stack);
					ExistenceOrNothingness.LOGGER.warn(
							"[{}] 背包满，{} 的受保护物品已放回死亡暂存区",
							ExistenceOrNothingness.MOD_ID, player.getName().getString());
				} else {
					player.dropItem(stack, false);
				}
			}
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 死亡保留：已把 {} 件驾驭物 / 铃归还给 {}",
				ExistenceOrNothingness.MOD_ID, kept.size(), player.getName().getString());
	}

	/** 四只鬼的驾驭物、本体鬼眼物品、灵魂铃。 */
	private static boolean isProtected(ItemStack stack) {
		return stack.getItem() instanceof BaseGhostEyeItem
				|| stack.getItem() instanceof SoulBellItem;
	}
}
