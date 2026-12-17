package he.skill;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 鬼相 · 服务端「主鬼虚拟窗口」。
 *
 * <p>本体和附属的 C2S 技能包大多只带一个按键，服务端收到后要自己查
 * 「主鬼是什么 / 主鬼几级」。鬼相化相后真实主鬼仍是 {@code guixiang_ghost}，
 * 这些包会查不到目标鬼。
 *
 * <p>客户端按 V/G/N/J 走本体自动桥时，会先发一个 {@code ACTION_GUIXIANG_ARM}
 * 把目标鬼类型/等级登记到本窗口，再发本体原来的技能包。窗口只活几 tick，
 * 正好覆盖技能包的到达与执行；窗口内 {@code PlayerEvents} 的主鬼查询返回目标鬼。
 *
 * <p>窗口只影响「临时查询」，{@link GuiXiangState} 自己用 NBT 直读真实主鬼，
 * 不会被窗口带偏而提前收域或停复苏。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangServerWindow {

	/** 技能包从客户端到服务端执行一般 1-2 tick，留 10 tick 容错。 */
	private static final int WINDOW_TICKS = 10;

	private static final Map<UUID, Window> ACTIVE = new ConcurrentHashMap<>();

	private GuiXiangServerWindow() {
	}

	/** 服务端停止时清空所有窗口，避免换存档后残留上一局的虚拟主鬼。 */
	public static void clearAll() {
		ACTIVE.clear();
	}

	/** 客户端按键时登记：只允许正在化相、主鬼仍是鬼相的人登记。 */
	public static void arm(ServerPlayerEntity player) {
		if (player == null || !GuiXiangState.isActive(player) || !GuiXiangState.isMainGuiXiang(player)) {
			return;
		}
		String type = GuiXiangState.activeType(player);
		if (type == null || type.isEmpty()) {
			return;
		}
		long now = player.getServer() == null ? 0L : player.getServer().getTicks();
		Window old = ACTIVE.get(player.getUuid());
		// 化相期间的长窗口不能被一次普通技能按键缩短，否则附属鬼域
		// 下一 tick 查主鬼时会立刻变回鬼相，域刚开就被它自己关掉。
		long until = old == null ? now + WINDOW_TICKS : Math.max(old.until, now + WINDOW_TICKS);
		ACTIVE.put(player.getUuid(), new Window(type, GuiXiangState.activeLevel(player), until));
	}

	/**
	 * 化相期间保持主鬼虚拟为目标鬼。
	 *
	 * <p>附属鬼域（例如 {@code DivineGhostBirdDomain}）的 tick 会每 tick 用
	 * {@code PlayerEvents.getGhostTypeInSlot} 复核主鬼；只在按 K 的瞬间虚拟，
	 * 域会在下一 tick 被附属自己判定“主鬼不是目标”而关闭。这里把窗口开到
	 * 化相结束，附属的常驻鬼域才能真的留下来。
	 */
	public static void armPersistent(ServerPlayerEntity player) {
		if (player == null || !GuiXiangState.isActive(player) || !GuiXiangState.isMainGuiXiang(player)) {
			return;
		}
		String type = GuiXiangState.activeType(player);
		if (type == null || type.isEmpty()) {
			return;
		}
		ACTIVE.put(player.getUuid(), new Window(type, GuiXiangState.activeLevel(player), Long.MAX_VALUE));
	}

	/** 当前窗口里的目标鬼类型；过期 / 不在窗口返回 null。 */
	public static String type(PlayerEntity player) {
		Window window = get(player);
		return window == null ? null : window.type;
	}

	/** 当前窗口里的目标鬼等级；过期 / 不在窗口返回 null。 */
	public static Integer level(PlayerEntity player) {
		Window window = get(player);
		return window == null ? null : window.level;
	}

	public static boolean isActive(PlayerEntity player) {
		return get(player) != null;
	}

	/** 化相结束 / 断线时立刻清掉窗口，别把临时主鬼带出化相。 */
	public static void clear(PlayerEntity player) {
		if (player != null) {
			ACTIVE.remove(player.getUuid());
		}
	}

	private static Window get(PlayerEntity player) {
		if (!(player instanceof ServerPlayerEntity server) || server.getServer() == null) {
			// 客户端玩家不参与服务端窗口：集成服务器和客户端共用一个 JVM，
			// 不能让客户端查询误读服务端登记的临时目标。
			return null;
		}
		Window window = ACTIVE.get(player.getUuid());
		if (window == null) {
			return null;
		}
		// 主鬼被切走 / 化相结束，窗口必须立即失效，不能把目标鬼带出化相。
		if (!GuiXiangState.isActive(server) || !GuiXiangState.isMainGuiXiang(server)) {
			ACTIVE.remove(player.getUuid());
			return null;
		}
		long now = server.getServer().getTicks();
		if (now > window.until) {
			ACTIVE.remove(player.getUuid());
			return null;
		}
		return window;
	}

	private record Window(String type, int level, long until) {
	}
}
