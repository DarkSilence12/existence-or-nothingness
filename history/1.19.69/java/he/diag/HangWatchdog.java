package he.diag;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 卡死取证：主线程停了 8 秒就自动抓一次全线程栈。
 *
 * <h2>为什么要有</h2>
 * <p>「卡死」在日志里通常只有一片空白：没有异常、没有崩溃报告，游戏一关
 * 什么线索都不剩。这个线程就是在那片空白里补一份 {@code jstack} ——
 * 谁卡在哪一行、谁在等锁，一眼就能看出来。
 *
 * <h2>怎么判</h2>
 * <ul>
 *   <li><b>客户端</b>：{@code ClientTickEvents} 8 秒没动过就抓（渲染线程 / 主循环卡住）；</li>
 *   <li><b>服务端</b>：{@code END_SERVER_TICK} 8 秒没动过、且<b>当前没有开界面</b>时抓
 *       （单人游戏的暂停菜单会让服务端停 tick，那是正常的，不能误报）。</li>
 * </ul>
 *
 * <p>抓到的东西写到 {@code logs/eon-hang-<时间>.txt}，同时在主日志里留一行 WARN 指路。
 * 只保留最近 5 份，不会把磁盘塞满。
 *
 * @author 长河
 * @license MIT
 */
public final class HangWatchdog {

	/** 多久没 tick 算卡死（毫秒）。 */
	private static final long STALL_MS = 8_000L;

	/** 两次抓取之间至少隔多久（毫秒），免得同一个卡死刷出几十份。 */
	private static final long COOLDOWN_MS = 30_000L;

	/** 最多保留几份。 */
	private static final int KEEP = 5;

	private static final DateTimeFormatter FILE_STAMP =
			DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	private static volatile long clientTickAt;
	private static volatile long serverTickAt;
	private static volatile boolean clientUp;
	private static volatile boolean serverUp;
	/** 当前是否有界面打开（单人暂停时服务端不 tick，要排除）。 */
	private static volatile boolean screenOpen;
	/** 客户端最后一次所在的维度 / 坐标，方便对上现场。 */
	private static volatile String clientWhere = "";

	private static long lastDump;
	private static boolean started;
	private static Thread worker;

	private HangWatchdog() {
	}

	/** 服务端入口调用一次。 */
	public static void init() {
		// 注意：SERVER_STARTED 之后还要「准备生成区域」，那段时间还没开始 tick，
		// 所以 serverUp 只在第一次真正 tick 时才置位，免得开图时误报。
		ServerLifecycleEvents.SERVER_STARTED.register(server -> serverTickAt = System.currentTimeMillis());
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> serverUp = false);
		ServerTickEvents.END_SERVER_TICK.register(HangWatchdog::onServerTick);
		startWorker();
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 卡死取证已挂载（主循环停 {} 秒自动 dump 全线程栈 → logs/eon-hang-*.txt）",
				ExistenceOrNothingness.MOD_ID, STALL_MS / 1000);
	}

	private static void onServerTick(MinecraftServer server) {
		serverTickAt = System.currentTimeMillis();
		serverUp = true;
	}

	/** 客户端每 tick 调一次；{@code screenOpen} 表示当前是否开着界面。 */
	public static void clientTick(boolean hasScreen, String where) {
		clientUp = true;
		clientTickAt = System.currentTimeMillis();
		screenOpen = hasScreen;
		if (where != null) {
			clientWhere = where;
		}
	}

	/** 客户端断线 / 退出世界。 */
	public static void clientStop() {
		clientUp = false;
	}

	private static synchronized void startWorker() {
		if (started) {
			return;
		}
		started = true;
		worker = new Thread(HangWatchdog::loop, "eon-hang-watchdog");
		worker.setDaemon(true);
		worker.setPriority(Thread.MIN_PRIORITY);
		worker.start();
	}

	private static void loop() {
		while (true) {
			try {
				Thread.sleep(1_000L);
			} catch (InterruptedException e) {
				return;
			}
			try {
				check();
			} catch (Throwable t) {
				// 取证线程自己不能把游戏带走
				ExistenceOrNothingness.LOGGER.warn("[EON] 卡死取证线程异常", t);
			}
		}
	}

	private static void check() {
		long now = System.currentTimeMillis();
		boolean clientStalled = clientUp && now - clientTickAt > STALL_MS;
		boolean serverStalled = serverUp && now - serverTickAt > STALL_MS && !screenOpen;
		if (!clientStalled && !serverStalled) {
			return;
		}
		if (now - lastDump < COOLDOWN_MS) {
			return;
		}
		lastDump = now;
		String side = clientStalled ? "客户端" : "服务端";
		long stall = clientStalled ? now - clientTickAt : now - serverTickAt;
		dump(side, stall, now);
	}

	private static void dump(String side, long stallMs, long now) {
		Path file = null;
		try {
			Path dir = FabricLoader.getInstance().getGameDir().resolve("logs");
			Files.createDirectories(dir);
			String name = "eon-hang-" + LocalDateTime.now().format(FILE_STAMP) + ".txt";
			file = dir.resolve(name);
			Files.writeString(file, buildReport(side, stallMs, now), StandardCharsets.UTF_8);
			ExistenceOrNothingness.LOGGER.warn(
					"[EON] {} 卡死 {} ms，全线程栈已写入 logs/{}（把这份文件发给长河即可定位）",
					side, stallMs, name);
			prune(dir);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[EON] 卡死 dump 写入失败（目标 {}）",
					file == null ? "?" : file, t);
		}
	}

	private static String buildReport(String side, long stallMs, long now) {
		StringBuilder sb = new StringBuilder(16_384);
		sb.append("=== Existence or Nothingness · 卡死取证 ===\n");
		sb.append("时间        : ").append(LocalDateTime.now()).append('\n');
		sb.append("卡住的一侧  : ").append(side).append("（停了 ").append(stallMs).append(" ms）\n");
		sb.append("客户端 tick : ").append(ago(now, clientTickAt, clientUp)).append('\n');
		sb.append("服务端 tick : ").append(ago(now, serverTickAt, serverUp)).append('\n');
		sb.append("界面打开    : ").append(screenOpen).append('\n');
		sb.append("客户端位置  : ").append(clientWhere).append('\n');
		Runtime rt = Runtime.getRuntime();
		sb.append(String.format("内存        : used=%dMB total=%dMB max=%dMB%n",
				(rt.totalMemory() - rt.freeMemory()) / 1024 / 1024,
				rt.totalMemory() / 1024 / 1024,
				rt.maxMemory() / 1024 / 1024));

		Map<Thread, StackTraceElement[]> traces = Thread.getAllStackTraces();
		sb.append("线程数      : ").append(traces.size()).append("\n\n");
		List<Thread> threads = new ArrayList<>(traces.keySet());
		// 先把「主线程」和「服务器线程」「渲染线程」排前面
		threads.sort(Comparator
				.comparingInt((Thread t) -> priority(t.getName()))
				.thenComparing(Thread::getName));
		for (Thread thread : threads) {
			sb.append("--- \"").append(thread.getName()).append("\" #").append(thread.getId())
					.append(" state=").append(thread.getState())
					.append(" daemon=").append(thread.isDaemon()).append('\n');
			StackTraceElement[] stack = traces.get(thread);
			if (stack == null) {
				sb.append("    <no stack>\n");
			} else {
				for (StackTraceElement element : stack) {
					sb.append("    at ").append(element).append('\n');
				}
			}
			sb.append('\n');
		}
		return sb.toString();
	}

	private static int priority(String name) {
		if (name == null) {
			return 9;
		}
		return switch (name) {
			case "Render thread" -> 0;
			case "Server thread" -> 1;
			case "main" -> 2;
			default -> 5;
		};
	}

	private static String ago(long now, long at, boolean up) {
		if (!up) {
			return "未运行";
		}
		return "上次 " + (now - at) + " ms 前";
	}

	private static void prune(Path dir) {
		try {
			List<Path> files = new ArrayList<>();
			try (var stream = Files.list(dir)) {
				stream.filter(p -> p.getFileName().toString().startsWith("eon-hang-")
						&& p.getFileName().toString().endsWith(".txt")).forEach(files::add);
			}
			files.sort(Comparator.comparingLong(p -> p.toFile().lastModified()));
			for (int i = 0; i < files.size() - KEEP; i++) {
				Files.deleteIfExists(files.get(i));
			}
		} catch (Throwable ignored) {
			// 清理失败不影响主流程
		}
	}
}
