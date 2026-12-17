package he.player;

import com.xie.smfs.event.PlayerDeathHandler;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.class_1282;
import net.minecraft.class_1657;
import net.minecraft.class_3222;
import net.minecraft.server.MinecraftServer;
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

	private DeathCompat() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(DeathCompat::cleanup);
	}

	/** 本体（或我们）已经为这次死亡执行过 handlePlayerDeath。 */
	public static void markHandled(class_3222 player) {
		if (player == null) {
			return;
		}
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return;
		}
		HANDLED.put(player.method_5667(), (long) server.method_3780());
	}

	/** 本次死亡是否已经在去重窗口内处理过。 */
	public static boolean wasHandled(class_3222 player) {
		if (player == null) {
			return false;
		}
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return false;
		}
		Long handledAt = HANDLED.get(player.method_5667());
		return handledAt != null && server.method_3780() - handledAt <= WINDOW_TICKS;
	}

	/**
	 * 铃的 {@code ALLOW_DEATH} 已经看过这次死亡。
	 *
	 * <p>只要事件触发过，铃就该按自己的规则判断（巅峰 / 冷却 / 铃魂），
	 * 之后 {@code onDeath} 不再重复兜底，避免「身体效果期间死亡」这类
	 * 本来就该正常死的分支被二次救回。
	 */
	public static void markBellAsked(class_3222 player) {
		if (player == null) {
			return;
		}
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return;
		}
		BELL_ASKED.put(player.method_5667(), (long) server.method_3780());
	}

	/** 这次死亡是否已经问过铃（问过就按铃的结论走）。 */
	public static boolean bellAsked(class_3222 player) {
		if (player == null) {
			return false;
		}
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return false;
		}
		Long askedAt = BELL_ASKED.get(player.method_5667());
		return askedAt != null && server.method_3780() - askedAt <= WINDOW_TICKS;
	}

	/**
	 * 在 {@code ServerPlayerEntity#onDeath} 的 HEAD 调用。
	 * 如果本体没有处理过这次死亡，就补一次本体处理器。
	 */
	public static void onPlayerDeath(class_3222 player, class_1282 source) {
		if (player == null || source == null) {
			return;
		}
		MinecraftServer server = player.method_5682();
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
		if (!IN_HANDLER.add(player.method_5667())) {
			return;
		}
		try {
			ExistenceOrNothingness.LOGGER.info(
					"[{}] {} 的死亡绕过了本体 ALLOW_DEATH，补挂本体死亡流程（特殊死亡界面 / 鬼魂处理）",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
			PlayerDeathHandler.handlePlayerDeath(player, source);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 为 {} 补挂本体死亡流程失败",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
		} finally {
			IN_HANDLER.remove(player.method_5667());
		}
	}

	/**
	 * 鬼域附属自己的死亡保护：神模式 / 无限重启。用反射调用，鬼域附属没装时直接跳过。
	 */
	private static boolean isProtectedByGuiyu(class_3222 player) {
		if (player == null) {
			return false;
		}
		try {
			Class<?> godMode = Class.forName("com.bai.guiyu.patch.feature.GodModeSystem");
			Method method = godMode.getMethod("isGodPlayer", class_1657.class);
			if (Boolean.TRUE.equals(method.invoke(null, player))) {
				return true;
			}
		} catch (Throwable ignored) {
			// 没有鬼域附属 / 方法签名不同：忽略
		}
		try {
			Class<?> restart = Class.forName("com.bai.guiyu.patch.feature.InfiniteRestartSystem");
			Method method = restart.getMethod("hasInfiniteRestartProtection", class_1657.class);
			if (Boolean.TRUE.equals(method.invoke(null, player))) {
				return true;
			}
		} catch (Throwable ignored) {
			// 没有鬼域附属 / 方法签名不同：忽略
		}
		return false;
	}

	private static void cleanup(MinecraftServer server) {
		if (server == null) {
			return;
		}
		long now = server.method_3780();
		if (!HANDLED.isEmpty()) {
			HANDLED.entrySet().removeIf(entry -> now - entry.getValue() > WINDOW_TICKS);
		}
		if (!BELL_ASKED.isEmpty()) {
			BELL_ASKED.entrySet().removeIf(entry -> now - entry.getValue() > WINDOW_TICKS);
		}
	}
}
