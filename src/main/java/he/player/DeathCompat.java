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

import com.xie.smfs.event.PlayerDeathHandler;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 主包死亡流程兜底。
 *
 * <p>本体的特殊死亡界面由 {@code PlayerDeathHandler.handlePlayerDeath} 发送，
 * 而它只挂在 {@code ServerLivingEntityEvents.ALLOW_DEATH} 上。只要死亡绕过
 * {@code LivingEntity#damage}（例如本体自己的 {@code InstantKillUtil}、
 * 鬼域附属的强制击杀、以及「复苏度满 1000」触发的秒杀），
 * {@code ALLOW_DEATH} 就不会触发，主包的特殊死亡界面和鬼魂处理都会整个消失，
 * 只留下原版死亡界面 + 全物品掉落。
 *
 * <p>这里在 {@code ServerPlayerEntity#onDeath} 的 HEAD 检查：这一次死亡是否已经
 * 走过本体处理器。没走过就补一次 {@code handlePlayerDeath}，让界面、
 * 「重新入侵 / 重生 / 旁观」和鬼魂继承逻辑跟主包正常死亡完全一致。
 *
 * <p>用「同一 tick 内已处理」做去重：正常死亡时本体在 {@code ALLOW_DEATH}
 * 里已经处理过，{@code onDeath} 紧接着在同一个 tick 执行，因此不会重复。
 */
public final class DeathCompat {

	/** 已处理死亡的 tick：uuid -> server tick。 */
	private static final Map<UUID, Long> HANDLED = new HashMap<>();
	/** 铃的 ALLOW_DEATH 已看过这次死亡的 tick：uuid -> server tick。 */
	private static final Map<UUID, Long> BELL_ASKED = new HashMap<>();
	/** 补处理中的玩家，防止 handlePlayerDeath 内部再次触发 onDeath 时递归。 */
	private static final Set<UUID> IN_HANDLER = new HashSet<>();
	/** 去重窗口：正常死亡与 onDeath 在同一个 tick 内完成。 */
	private static final long WINDOW_TICKS = 2L;
	/** 上一次见到的 server tick；同一 JVM 重开世界后新 server 从 0 计数，用于检测回退。 */
	private static long lastTick = -1L;

	private DeathCompat() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(DeathCompat::cleanup);
	}

	/** 本体（或我们）已经为这次死亡执行过 handlePlayerDeath。 */
	public static void markHandled(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		checkTickRollback(server);
		HANDLED.put(player.getUuid(), (long) server.getTicks());
	}

	/** 本次死亡是否已经在去重窗口内处理过。 */
	public static boolean wasHandled(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return false;
		}
		checkTickRollback(server);
		Long handledAt = HANDLED.get(player.getUuid());
		return handledAt != null && server.getTicks() - handledAt <= WINDOW_TICKS;
	}

	/**
	 * 铃的 {@code ALLOW_DEATH} 已经看过这次死亡。
	 *
	 * <p>只要事件触发过，铃就该按自己的规则判断（巅峰 / 冷却 / 铃魂），
	 * 之后 {@code onDeath} 不再重复兜底，避免「身体效果期间死亡」这类
	 * 本来就该正常死的分支被二次救回。
	 */
	public static void markBellAsked(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		checkTickRollback(server);
		BELL_ASKED.put(player.getUuid(), (long) server.getTicks());
	}

	/** 这次死亡是否已经问过铃（问过就按铃的结论走）。 */
	public static boolean bellAsked(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return false;
		}
		checkTickRollback(server);
		Long askedAt = BELL_ASKED.get(player.getUuid());
		return askedAt != null && server.getTicks() - askedAt <= WINDOW_TICKS;
	}

	/**
	 * 在 {@code ServerPlayerEntity#onDeath} 的 HEAD 调用。
	 * 如果本体没有处理过这次死亡，就补一次本体处理器。
	 */
	public static void onPlayerDeath(ServerPlayerEntity player, DamageSource source) {
		if (player == null || source == null) {
			return;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		if (wasHandled(player)) {
			return;
		}
		// 鬼域附属会在 onDeath HEAD 取消「神模式 / 无限重启保护」的死亡；
		// 这里主动跳过，避免我们的 HEAD 注入恰好排在它前面时误发死亡界面。
		if (isProtectedByGuiyu(player)) {
			return;
		}
		if (!IN_HANDLER.add(player.getUuid())) {
			return;
		}
		try {
			ExistenceOrNothingness.LOGGER.info(
					"[{}] {} 的死亡绕过了本体 ALLOW_DEATH，补挂本体死亡流程（特殊死亡界面 / 鬼魂处理）",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
			PlayerDeathHandler.handlePlayerDeath(player, source);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 为 {} 补挂本体死亡流程失败",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
		} finally {
			IN_HANDLER.remove(player.getUuid());
		}
	}

	/**
	 * 鬼域附属自己的死亡保护：神模式 / 无限重启。用反射调用，鬼域附属没装时直接跳过。
	 */
	private static boolean isProtectedByGuiyu(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		try {
			Class<?> godMode = Class.forName("com.bai.guiyu.patch.feature.GodModeSystem");
			Method method = godMode.getMethod("isGodPlayer", PlayerEntity.class);
			if (Boolean.TRUE.equals(method.invoke(null, player))) {
				return true;
			}
		} catch (Throwable ignored) {
			// 没有鬼域附属 / 方法签名不同：忽略
		}
		try {
			Class<?> restart = Class.forName("com.bai.guiyu.patch.feature.InfiniteRestartSystem");
			Method method = restart.getMethod("hasInfiniteRestartProtection", PlayerEntity.class);
			if (Boolean.TRUE.equals(method.invoke(null, player))) {
				return true;
			}
		} catch (Throwable ignored) {
			// 没有鬼域附属 / 方法签名不同：忽略
		}
		return false;
	}

	/**
	 * 检测 tick 回退并清空跨存档残留的去重时间戳。
	 *
	 * <p>同一 JVM 里换存档 / 重开世界时，新 {@link MinecraftServer} 的 tick 从 0 重新计数，
	 * 旧表里的时间戳会变成「未来 tick」，使 {@code now - handledAt} 为负、被误判成窗口内。
	 * 检测到 {@code now < lastTick} 就清空两张去重表并重置基准；正常单调递增时不做任何事。
	 * 只清带 tick 时间戳的两张表，不改变「同一 tick 内只处理一次」的去重语义。
	 */
	private static void checkTickRollback(MinecraftServer server) {
		long now = server.getTicks();
		if (lastTick >= 0L && now < lastTick) {
			HANDLED.clear();
			BELL_ASKED.clear();
		}
		lastTick = now;
	}

	private static void cleanup(MinecraftServer server) {
		if (server == null) {
			return;
		}
		checkTickRollback(server);
		long now = server.getTicks();
		if (!HANDLED.isEmpty()) {
			HANDLED.entrySet().removeIf(entry -> now - entry.getValue() > WINDOW_TICKS);
		}
		if (!BELL_ASKED.isEmpty()) {
			BELL_ASKED.entrySet().removeIf(entry -> now - entry.getValue() > WINDOW_TICKS);
		}
	}
}
