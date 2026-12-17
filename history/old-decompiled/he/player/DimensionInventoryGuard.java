package he.player;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1937;
import net.minecraft.class_2499;
import net.minecraft.class_2561;
import net.minecraft.class_3222;
import net.minecraft.class_5321;
import net.minecraft.server.MinecraftServer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 重生 / 跨维度时的<b>背包兜底</b>。
 *
 * <h2>为什么需要这一层</h2>
 * 1.20.1 的 {@code PlayerManager.respawnPlayer} 会新建一个玩家实体，再走
 * {@code ServerPlayerEntity#copyFrom(old, alive)}：
 * <b>只有 {@code alive == true}（或者开了 keepInventory / 旧玩家是旁观）才会 clone 背包和经验</b>。
 * {@code alive == false} 时既不复制背包、也不复制经验，新玩家落地就是「空背包 + 0 级」。
 *
 * <p>正常死亡没关系：{@code onDeath} 里已经把东西掉在地上、经验清零，空着重生本来就对。
 * <b>真正出问题的是「死亡被别的模组取消 / 玩家根本没死」却仍然走了 {@code alive == false}
 * 的重生</b>：东西一件没掉（还躺在旧玩家背包里），新玩家却拿到了空背包。
 * 实测就是这种：末地回程 / 鬼域幻觉复活 / 复活被打断之后点「重生」，包里 9 组东西
 * 凭空消失，地上一个掉落物都没有，{@code minecraft:deaths} 统计也没涨。
 *
 * <h2>两层兜底</h2>
 * <ol>
 *   <li><b>重生留底（精确）</b>：{@code COPY_FROM} 时旧玩家背包里还有物品 → 全部留底（含经验）。
 *       真死过的人背包已经被 {@code dropInventory} 清空，这里拿不到东西，不可能复制物品。</li>
 *   <li><b>滚动留底（兜底）</b>：每 tick 记一份「最近的非空背包 + 经验 + 维度 + 死亡数」。
 *       一旦出现「背包突然全空」，且<b>死亡数没有涨</b>（说明东西根本没掉、不是真死），
 *       又正好在重生 / 跨维度 / 上线的还原窗口里 → 直接还原。</li>
 * </ol>
 *
 * <p>用 {@code minecraft:deaths} 统计来区分「真死」和「死亡被取消」：
 * 真死时 {@code PlayerEntity#onDeath} 会把死亡数 +1、东西掉在地上；
 * 死亡被 HEAD 取消时两者都没有。这样既不会把尸体上的东西复制回来，也不会再悄悄吞包。
 *
 * @author 长河
 * @license MIT
 */
public final class DimensionInventoryGuard {

	/** 落地后等几个 tick 再判定（让主包 / 别的模组先跑完自己的重生逻辑）。 */
	private static final int GRACE_TICKS = 2;

	/** 玩家卡在死亡界面时最多等多久（20 秒）再把留底丢掉。 */
	private static final int MAX_WAIT_TICKS = 400;

	/** 滚动留底最多多久刷新一次（物品件数变化时会立刻刷新）。 */
	private static final int ROLL_REFRESH_TICKS = 10;

	/** 滚动留底的有效期（3 分钟）。 */
	private static final int ROLL_TTL_TICKS = 20 * 180;

	/** 重生 / 跨维度 / 上线之后，多久之内允许按滚动留底还原（3 秒）。 */
	private static final int RESTORE_WINDOW_TICKS = 60;

	/** uuid -> 重生留底。 */
	private static final Map<UUID, Snapshot> PENDING = new HashMap<>();

	/** uuid -> 滚动留底。 */
	private static final Map<UUID, Snapshot> ROLLING = new HashMap<>();

	/** uuid -> 最近一次「重生 / 跨维度 / 上线」的服务器 tick。 */
	private static final Map<UUID, Long> RECENT_EVENT = new HashMap<>();

	private static long ticks;

	private DimensionInventoryGuard() {
	}

	public static void init() {
		ServerPlayerEvents.COPY_FROM.register((oldPlayer, newPlayer, alive) -> {
			if (oldPlayer == null || newPlayer == null) {
				return;
			}
			markEvent(newPlayer.method_5667());
			Snapshot snapshot = take(oldPlayer, alive);
			if (snapshot == null) {
				return;
			}
			PENDING.put(newPlayer.method_5667(), snapshot);
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 重生留底：{} 的旧背包还有 {} 件（alive={}，血量 {}），已记录",
					ExistenceOrNothingness.MOD_ID, oldPlayer.method_5477().getString(),
					snapshot.count, alive, Math.round(oldPlayer.method_6032()));
		});
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			if (newPlayer != null) {
				markEvent(newPlayer.method_5667());
			}
			// copyFrom 没被调用（别的实现差异）时补一次留底
			if (newPlayer == null || PENDING.containsKey(newPlayer.method_5667())) {
				return;
			}
			Snapshot snapshot = take(oldPlayer, alive);
			if (snapshot != null) {
				PENDING.put(newPlayer.method_5667(), snapshot);
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.field_14140 != null) {
				markEvent(handler.field_14140.method_5667());
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(DimensionInventoryGuard::tick);
	}

	private static void markEvent(UUID uuid) {
		if (uuid != null) {
			RECENT_EVENT.put(uuid, ticks);
		}
	}

	/**
	 * 留底：<b>只看旧玩家背包里还剩什么</b>。
	 *
	 * <p>这里故意<b>不</b>判 {@code oldPlayer.isAlive()}：
	 * 死亡被别的模组取消时，玩家血量已经是 0（{@code isAlive()} 为 false），
	 * 但 {@code onDeath} 被整段取消、{@code dropInventory} 根本没跑，东西还在背包里。
	 * 按血量判会把这种最需要救的情况直接放过（实测就是这样丢的包）。
	 */
	private static Snapshot take(class_3222 oldPlayer, boolean alive) {
		if (oldPlayer == null) {
			return null;
		}
		int count = countItems(oldPlayer);
		if (count <= 0) {
			// 真死过：东西已经掉在地上（或者本来就没有），不能留底，否则等于复制物品
			return null;
		}
		class_2499 items = new class_2499();
		oldPlayer.method_31548().method_7384(items);
		return new Snapshot(items, oldPlayer.method_31548().field_7545, count, alive,
				oldPlayer.field_7520, oldPlayer.field_7495, oldPlayer.field_7510,
				deaths(oldPlayer), oldPlayer.method_37908().method_27983(), ticks, GRACE_TICKS);
	}

	private static void tick(MinecraftServer server) {
		if (server == null) {
			return;
		}
		ticks++;
		if (!RECENT_EVENT.isEmpty()) {
			RECENT_EVENT.entrySet().removeIf(entry -> ticks - entry.getValue() > 200);
		}
		if (PENDING.isEmpty() && ROLLING.isEmpty()) {
			return;
		}
		for (class_3222 player : server.method_3760().method_14571()) {
			try {
				tickPlayer(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 背包兜底检查 {} 时出错", ExistenceOrNothingness.MOD_ID,
						player.method_5477().getString(), t);
			}
		}
	}

	private static void tickPlayer(class_3222 player) {
		UUID id = player.method_5667();
		long now = ticks;
		class_5321<class_1937> dimension = player.method_37908().method_27983();
		int count = countItems(player);

		// ---------- 1. 重生留底（精确） ----------
		Snapshot pending = PENDING.get(id);
		if (pending != null) {
			if (pending.grace > 0) {
				pending.grace--;
				return;
			}
			if (count > 0) {
				// 东西没被洗（正常跨维度 / keepInventory）：不用管
				PENDING.remove(id);
			} else if (player.method_6032() <= 0.0F) {
				// 还躺在死亡界面：留底别丢，等他真正重生
				if (++pending.waited > MAX_WAIT_TICKS) {
					PENDING.remove(id);
				}
				return;
			} else if (deaths(player) != pending.deaths) {
				// 真死过：东西已经掉在地上，不能还原
				PENDING.remove(id);
			} else {
				PENDING.remove(id);
				restore(player, pending, "重生");
				return;
			}
		}

		// ---------- 2. 滚动留底 ----------
		Snapshot roll = ROLLING.get(id);
		if (player.method_6032() <= 0.0F || player.method_7325()) {
			// 死了 / 旁观：不刷新，等重生后按「死亡数有没有涨」再判
			return;
		}
		if (count > 0) {
			boolean dimensionChanged = roll != null && !roll.dimension.equals(dimension);
			if (dimensionChanged) {
				markEvent(id);
			}
			if (roll == null || roll.count != count || dimensionChanged
					|| now - roll.ticks >= ROLL_REFRESH_TICKS) {
				Snapshot fresh = take(player, false);
				if (fresh != null) {
					ROLLING.put(id, fresh);
				}
			}
			return;
		}
		// 背包全空
		if (roll == null || roll.count <= 0) {
			return;
		}
		if (now - roll.ticks > ROLL_TTL_TICKS) {
			ROLLING.remove(id);
			return;
		}
		Long event = RECENT_EVENT.get(id);
		boolean recent = event != null && now - event <= RESTORE_WINDOW_TICKS;
		boolean dimensionChanged = !roll.dimension.equals(dimension);
		if (!recent && !dimensionChanged) {
			// 不是重生 / 跨维度导致的空包（可能是正常用完 / 主动丢）：留底作废
			ROLLING.remove(id);
			return;
		}
		if (deaths(player) != roll.deaths) {
			// 真死：东西掉在地上，不能还原
			ROLLING.remove(id);
			return;
		}
		ROLLING.remove(id);
		restore(player, roll, dimensionChanged ? "跨维度" : "重生");
	}

	private static void restore(class_3222 player, Snapshot snapshot, String reason) {
		try {
			player.method_31548().method_7397(snapshot.items);
			player.method_31548().field_7545 =
					Math.max(0, Math.min(8, snapshot.selected));
			player.field_7520 = snapshot.xpLevel;
			player.field_7495 = snapshot.xpTotal;
			player.field_7510 = snapshot.xpProgress;
			player.field_7512.method_34252();
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] {}把 {} 的背包洗空了（alive={}），已从留底还原 {} 件、{} 级经验",
					ExistenceOrNothingness.MOD_ID, reason, player.method_5477().getString(),
					snapshot.alive, snapshot.count, snapshot.xpLevel);
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".inventory_restored"), true);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 还原 {} 的背包失败（留底 {} 件）",
					ExistenceOrNothingness.MOD_ID,
					player.method_5477().getString(), snapshot.count, t);
		}
	}

	/** 背包里有几件非空物品。 */
	private static int countItems(class_1657 player) {
		int count = 0;
		for (int i = 0; i < player.method_31548().method_5439(); i++) {
			class_1799 stack = player.method_31548().method_5438(i);
			if (!stack.method_7960()) {
				count++;
			}
		}
		return count;
	}

	/** 死亡统计：真死时 {@code PlayerEntity#onDeath} 会 +1，死亡被取消时不会。 */
	private static int deaths(class_3222 player) {
		return DeathStats.deaths(player);
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			PENDING.remove(uuid);
			ROLLING.remove(uuid);
			RECENT_EVENT.remove(uuid);
		}
	}

	private static final class Snapshot {
		final class_2499 items;
		final int selected;
		final int count;
		final boolean alive;
		final int xpLevel;
		final int xpTotal;
		final float xpProgress;
		final int deaths;
		final class_5321<class_1937> dimension;
		final long ticks;
		int grace;
		int waited;

		Snapshot(class_2499 items, int selected, int count, boolean alive,
				 int xpLevel, int xpTotal, float xpProgress, int deaths,
				 class_5321<class_1937> dimension, long ticks, int grace) {
			this.items = items;
			this.selected = selected;
			this.count = count;
			this.alive = alive;
			this.xpLevel = xpLevel;
			this.xpTotal = xpTotal;
			this.xpProgress = xpProgress;
			this.deaths = deaths;
			this.dimension = dimension;
			this.ticks = ticks;
			this.grace = grace;
		}
	}
}
