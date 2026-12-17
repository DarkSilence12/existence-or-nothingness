package he.omen;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import he.player.PlayerFlags;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 四鬼同驭后的三条紫色提示。
 *
 * <p>顺序固定、间隔 2 秒，一个玩家一辈子只播一次（存在存档里，
 * 重登 / 重启不会重播）。提示只是「引子」，不改变任何属性；
 * 异类仪式的设计见 {@code docs/异类仪式.md}。
 *
 * @author 长河
 * @license MIT
 */
public final class FourGhostOmen {

	/** 三条提示之间的间隔（毫秒）。 */
	private static final long GAP_MS = 2000L;

	/** 正在播的提示；key = 玩家 uuid。 */
	private static final Map<UUID, Deque<Scheduled>> PENDING = new HashMap<>();

	private FourGhostOmen() {
	}

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(FourGhostOmen::onWorldTick);
		ServerLifecycleEvents.SERVER_STARTED.register(server -> PENDING.clear());
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> PENDING.clear());
		ExistenceOrNothingness.LOGGER.info("[{}] 四鬼提示已挂载", ExistenceOrNothingness.MOD_ID);
	}

	private static void onWorldTick(ServerWorld world) {
		if (world.getTime() % 20L != 0L) {
			return;
		}
		long now = System.currentTimeMillis();
		for (ServerPlayerEntity player : world.getPlayers()) {
			try {
				tickPlayer(player, now);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 四鬼提示 tick 异常: {}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
		}
	}

	private static void tickPlayer(ServerPlayerEntity player, long now) {
		UUID id = player.getUuid();

		// 刚凑齐四只：排三条
		if (!PlayerFlags.omenShown(id) && hasAllFour(player)) {
			PlayerFlags.markOmenShown(id);
			Deque<Scheduled> queue = new ArrayDeque<>(3);
			queue.add(new Scheduled(now, line(1)));
			queue.add(new Scheduled(now + GAP_MS, line(2)));
			queue.add(new Scheduled(now + GAP_MS * 2L, line(3)));
			PENDING.put(id, queue);
		}

		Deque<Scheduled> queue = PENDING.get(id);
		if (queue == null) {
			return;
		}
		while (!queue.isEmpty() && queue.peekFirst().at() <= now) {
			player.sendMessage(queue.pollFirst().text, false);
		}
		if (queue.isEmpty()) {
			PENDING.remove(id);
		}
	}

	/** 三条提示的正文；颜色和斜体在这里统一。 */
	private static Text line(int index) {
		return Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".omen." + index)
				.formatted(Formatting.LIGHT_PURPLE)
				.styled(style -> style.withItalic(true));
	}

	/** 是否同时驾驭了无视 / 无闻 / 无念 / 无形。 */
	public static boolean hasAllFour(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ExistenceOrNothingness.WUSHI_GHOST)
					&& api.hasTamedGhost(player, ExistenceOrNothingness.WUWEN_GHOST)
					&& api.hasTamedGhost(player, ExistenceOrNothingness.WUNIAN_GHOST)
					&& api.hasTamedGhost(player, ExistenceOrNothingness.WUXING_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	/** 调试：立即再播一遍（会先把「已播过」标记清掉）。 */
	public static void replay(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		PlayerFlags.resetOmen(player.getUuid());
		PENDING.remove(player.getUuid());
		long now = System.currentTimeMillis();
		Deque<Scheduled> queue = new ArrayDeque<>(3);
		queue.add(new Scheduled(now, line(1)));
		queue.add(new Scheduled(now + GAP_MS, line(2)));
		queue.add(new Scheduled(now + GAP_MS * 2L, line(3)));
		PENDING.put(player.getUuid(), queue);
		PlayerFlags.markOmenShown(player.getUuid());
	}

	/** 调试：清掉已播标记和正在播的队列。 */
	public static void reset(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		PlayerFlags.resetOmen(player.getUuid());
		PENDING.remove(player.getUuid());
	}

	private record Scheduled(long at, Text text) {
	}
}
