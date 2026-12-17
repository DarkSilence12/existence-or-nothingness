package he.player;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import he.bell.SoulBellState;
import he.item.SoulBellItem;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_3222;
import net.minecraft.server.MinecraftServer;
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
				DYING.remove(newPlayer.method_5667());
				restore(newPlayer);
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			class_3222 player = handler.field_14140;
			if (player != null && player.method_5805()) {
				DYING.remove(player.method_5667());
				restore(player);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.field_14140 != null) {
				DYING.remove(handler.field_14140.method_5667());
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
			class_3222 player = server.method_3760().method_14602(id);
			if (player == null || player.method_5805()) {
				DYING.remove(id);
			}
		}
	}

	/** 在 {@code ServerPlayerEntity#onDeath} 的 HEAD 调用。 */
	public static void beginDeath(class_3222 player) {
		if (player != null) {
			DYING.add(player.method_5667());
		}
	}

	/** 这个玩家是不是正在走死亡流程（已经进过 onDeath）。 */
	public static boolean isDying(class_3222 player) {
		return player != null && DYING.contains(player.method_5667());
	}

	/**
	 * 死亡掉落时尝试截留一件受保护物品。
	 *
	 * @return {@code true} 表示已收进暂存区，调用方应取消这次掉落
	 */
	public static boolean shouldKeep(class_1657 player, class_1799 stack) {
		if (!(player instanceof class_3222 serverPlayer)
				|| stack == null || stack.method_7960()) {
			return false;
		}
		if (!DYING.contains(serverPlayer.method_5667())) {
			return false;
		}
		if (!isProtected(stack)) {
			return false;
		}
		SoulBellState.storeDeathKeep(serverPlayer.method_5667(), stack.method_7972());
		return true;
	}

	/** 重生 / 上线后归还。 */
	public static void restore(class_3222 player) {
		if (player == null) {
			return;
		}
		List<class_1799> kept = SoulBellState.drainDeathKeep(player.method_5667());
		if (kept.isEmpty()) {
			return;
		}
		for (class_1799 stack : kept) {
			if (stack.method_7960()) {
				continue;
			}
			if (!player.method_31548().method_7394(stack)) {
				if (he.bell.BellSnapshot.isLocked(stack)) {
					// 铃 / 巅峰物品被 PeakItemDropMixin 拦着不让丢：
					// 这里再 dropItem 等于把它凭空删掉，放回死亡暂存区等下次上线。
					SoulBellState.storeDeathKeep(player.method_5667(), stack);
					ExistenceOrNothingness.LOGGER.warn(
							"[{}] 背包满，{} 的受保护物品已放回死亡暂存区",
							ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
				} else {
					player.method_7328(stack, false);
				}
			}
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 死亡保留：已把 {} 件驾驭物 / 铃归还给 {}",
				ExistenceOrNothingness.MOD_ID, kept.size(), player.method_5477().getString());
	}

	/** 四只鬼的驾驭物、本体鬼眼物品、灵魂铃。 */
	private static boolean isProtected(class_1799 stack) {
		return stack.method_7909() instanceof BaseGhostEyeItem
				|| stack.method_7909() instanceof SoulBellItem;
	}
}
