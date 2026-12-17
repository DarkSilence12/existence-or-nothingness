package he.player;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_3222;
import net.minecraft.server.MinecraftServer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 「死亡被取消、血量却停在 0」的兜底：把血拉回 1 点。
 *
 * <h2>为什么需要这一层</h2>
 * 死亡的正常收尾（掉落 / 死亡界面 / {@code minecraft:deaths} +1）全在
 * {@code ServerPlayerEntity#onDeath} 里。别的模组（鬼域附属的幻觉复活、无限重启
 * 保护等）在 {@code ALLOW_DEATH} 里 {@code cancel} 掉之后，这段根本不跑：
 * 东西不掉、死亡数不涨，但<b>血量也未必被回满</b>——有的实现只取消、不回血。
 *
 * <p>玩家就停在 0 血。这本身不会立刻丢东西，但后面任何一次重生都会按
 * {@code alive == false} 走 {@code copyFrom}：背包和经验都不复制，旧实体一换，
 * 整包蒸发（{@link DimensionInventoryGuard} 就是给这条兜底的）。
 * 与其等洗空了再还原，不如在这一刻把「死没死」掰回活着。
 *
 * <h2>怎么区分「真死」和「死亡被取消」</h2>
 * 只看 {@code minecraft:deaths} 统计（见 {@link DeathStats}）：
 * <ul>
 *   <li>血量 ≤ 0 且统计<b>涨了</b> → 真死。玩家在死亡界面里等重生，<b>绝不复活</b>；</li>
 *   <li>血量 ≤ 0 且统计<b>几 tick 都没涨</b> → 死亡被取消但没回血 → 拉回 1 点。</li>
 * </ul>
 * 统计每 tick 都会先记一份基线，所以「同一 tick 里死掉」也能被认出来。
 *
 * <p>只回 1 点而不是回满：这不是治疗，只是让玩家保持在「活着」这一侧，
 * 剩下的交给原版／其它模组的正常逻辑。全程 try/catch，坏了也不能拖垮 tick。
 *
 * @author 长河
 * @license MIT
 */
public final class CancelledDeathGuard {

	/** 血量 ≤ 0 之后等几 tick，给真正走死亡流程的那一方留出执行时间。 */
	private static final int GRACE_TICKS = 2;

	/** 每 600 tick（30 秒）清一次离线玩家，避免 UUID 表只增不减。 */
	private static final int CLEANUP_TICKS = 600;

	/** uuid -> 上一 tick 看到的死亡数（每个在线玩家都记）。 */
	private static final Map<UUID, Integer> LAST_DEATHS = new HashMap<>();

	/** uuid -> 血量 ≤ 0 且死亡数没涨的连续 tick 数。 */
	private static final Map<UUID, Integer> ZERO_TICKS = new HashMap<>();

	/** 已经确认为「真死」的玩家：在重生／回血之前不碰。 */
	private static final Set<UUID> REAL_DEATH = new HashSet<>();

	private static long ticks;

	private CancelledDeathGuard() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(CancelledDeathGuard::tick);
		ServerPlayerEvents.COPY_FROM.register((oldPlayer, newPlayer, alive) -> {
			if (newPlayer != null) {
				forget(newPlayer.method_5667());
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.field_14140 != null) {
				forget(handler.field_14140.method_5667());
			}
		});
	}

	private static void forget(UUID uuid) {
		if (uuid == null) {
			return;
		}
		LAST_DEATHS.remove(uuid);
		ZERO_TICKS.remove(uuid);
		REAL_DEATH.remove(uuid);
	}

	private static void tick(MinecraftServer server) {
		if (server == null) {
			return;
		}
		ticks++;
		for (class_3222 player : server.method_3760().method_14571()) {
			try {
				tickPlayer(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 零血兜底检查 {} 时出错",
						ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
			}
		}
		if (ticks % CLEANUP_TICKS == 0) {
			cleanup(server);
		}
	}

	private static void tickPlayer(class_3222 player) {
		UUID id = player.method_5667();
		int deaths = DeathStats.deaths(player);
		if (deaths < 0) {
			// 统计读不到：不猜，什么都不做
			return;
		}
		Integer previous = LAST_DEATHS.put(id, deaths);

		if (player.method_6032() > 0.0F) {
			// 活着：一切归零（重生后新实体也走这里）
			ZERO_TICKS.remove(id);
			REAL_DEATH.remove(id);
			return;
		}
		if (previous == null) {
			// 第一次看到这个玩家：先记基线，这一 tick 不下结论
			return;
		}
		if (previous != deaths) {
			// 死亡数涨了：真死，之后等他在死亡界面里点重生，绝不复活
			REAL_DEATH.add(id);
			ZERO_TICKS.remove(id);
			return;
		}
		if (REAL_DEATH.contains(id) || player.method_7325()) {
			return;
		}
		int zero = ZERO_TICKS.merge(id, 1, Integer::sum);
		if (zero <= GRACE_TICKS) {
			return;
		}
		ZERO_TICKS.remove(id);
		rescue(player);
	}

	private static void rescue(class_3222 player) {
		try {
			player.method_6033(1.0F);
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] {} 的死亡被取消，但血量停在 0（deaths 未涨，维度 {}）——"
							+ "已拉回 1 点血，避免后面的重生按「死过」复制空背包",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
					player.method_37908().method_27983().method_29177());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 零血兜底救回 {} 失败",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
		}
	}

	private static void cleanup(MinecraftServer server) {
		Set<UUID> online = new HashSet<>();
		for (class_3222 player : server.method_3760().method_14571()) {
			online.add(player.method_5667());
		}
		LAST_DEATHS.keySet().retainAll(online);
		ZERO_TICKS.keySet().retainAll(online);
		REAL_DEATH.retainAll(online);
	}
}
