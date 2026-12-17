package he.diag;

import he.ExistenceOrNothingness;
import net.fabricmc.api.EnvType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;

/**
 * 开发自检的退出看门狗。
 *
 * <h2>为什么要有</h2>
 * 运行时自检（{@code -Pa1selftest} / {@code -Pa2selftest} 等）走 {@code runClient} +
 * 集成服务端：自检逻辑在服务端线程里跑完就调 {@code server.stop(false)} 停服。
 * 但自检在 {@code SERVER_STARTED} 阶段就把服务端停了，客户端还停在
 * {@code MinecraftClient.startIntegratedServer} 的等待循环里（{@code while (!server.isLoading()) { render(false); sleep(16); }}），
 * 玩家永远进不了世界，客户端主循环也不再 tick —— 于是窗口挂在加载界面不动、
 * JVM 不退出、Gradle 任务不结束（详见 {@code run\logs\eon-hang-*.txt} 快照）。
 * {@code MinecraftClient.scheduleStop()} 只把 {@code running} 置 false，
 * 解除不了上面那个不检查 {@code running} 的等待循环。
 *
 * <h2>怎么兜底</h2>
 * <ul>
 *   <li>自检入口一开始就 {@link #arm(String)}：起一个守护线程，记录开始时间与超时上限
 *       （系统属性 {@code eon.selftest.timeoutSec}，默认 {@value #DEFAULT_TIMEOUT_MS}/1000 秒），
 *       并监听 {@code SERVER_STOPPED} 事件；</li>
 *   <li>主路径：服务端真正停稳（收到 {@code SERVER_STOPPED}，各维度已 {@code All chunks are saved}）后
 *       再等 {@value #STOPPED_GRACE_MS} ms，结束 java 进程；</li>
 *   <li>{@link #done(String)} 只是「自检逻辑已跑完」的收尾信号（通常紧接 {@code server.stop(false)}）：
 *       若 {@value #DONE_GRACE_MS} ms 内一直等不到 {@code SERVER_STOPPED}，也结束进程；</li>
 *   <li>未收到 done 且超过总超时（自检卡死）同样直接结束 java 进程。</li>
 * </ul>
 * 结束方式：先请客户端 {@code scheduleStop()}（正常路径下客户端会自己走停服流程），
 * 等 {@value #HALT_GRACE_MS} ms 还没退就 {@code Runtime.halt(0)} 强制结束。
 * 不设置自检属性时本类完全不会被调用，零开销。
 *
 * @author 长河
 * @license MIT
 */
public final class SelfTestWatchdog {

	/** 自检总超时（秒）的系统属性名；仅开发自检用。 */
	public static final String TIMEOUT_PROPERTY = "eon.selftest.timeoutSec";

	/** 默认超时上限：A1 idle 自检要等 1260 tick（约 63 秒），留足余量。 */
	private static final long DEFAULT_TIMEOUT_MS = 240_000L;
	/** 服务端真正停稳（{@code SERVER_STOPPED}，存档已刷盘）后到结束客户端的短宽限。 */
	private static final long STOPPED_GRACE_MS = 1_000L;
	/**
	 * 收到 done 信号后迟迟等不到 {@code SERVER_STOPPED} 时的兜底宽限。
	 * {@code server.stop(false)} 只是把 running 置 false 就返回，并不等于存档已刷完，
	 * 所以真正的退出时机以 {@code SERVER_STOPPED} 为准，这里只防「自检路径没走停服」。
	 */
	private static final long DONE_GRACE_MS = 15_000L;
	/** 请求客户端 scheduleStop 后等它自行退出的时长；超时强制 halt。 */
	private static final long HALT_GRACE_MS = 5_000L;
	/** 看门狗轮询间隔。 */
	private static final long POLL_MS = 200L;
	/** 允许配置的超时下限 / 上限（秒）。 */
	private static final long MIN_TIMEOUT_SEC = 5L;
	private static final long MAX_TIMEOUT_SEC = 3_600L;

	private static boolean armed;
	private static boolean finished;
	private static long armedAt;
	private static long finishedAt;
	private static boolean serverStopped;
	private static long serverStoppedAt;
	private static long timeoutMs = DEFAULT_TIMEOUT_MS;
	private static String tag = "selftest";

	private SelfTestWatchdog() {
	}

	/** 自检开始：挂上看门狗（幂等；同一 JVM 只挂一次）。 */
	public static synchronized void arm(String selfTestTag) {
		if (armed) {
			return;
		}
		armed = true;
		tag = selfTestTag == null || selfTestTag.isBlank() ? "selftest" : selfTestTag;
		armedAt = System.currentTimeMillis();
		timeoutMs = readTimeoutMs();
		// 服务端完全停稳（各维度 All chunks are saved 之后）才触发；这是最可靠的退出时机
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> markServerStopped());
		Thread worker = new Thread(SelfTestWatchdog::loop, "eon-selftest-watchdog");
		worker.setDaemon(true);
		worker.start();
		ExistenceOrNothingness.LOGGER.info(
				"[SELFTEST] 退出看门狗已挂载 tag={} timeout={}s（SERVER_STOPPED 后 {}ms 结束客户端；done 后 {}ms 兜底；超时强制结束）",
				tag, timeoutMs / 1000L, STOPPED_GRACE_MS, DONE_GRACE_MS);
	}

	/** 自检收尾信号：表示自检逻辑已跑完、随后会停服。 */
	public static synchronized void done(String reason) {
		if (!armed || finished) {
			return;
		}
		finished = true;
		finishedAt = System.currentTimeMillis();
		ExistenceOrNothingness.LOGGER.info(
				"[SELFTEST] 收尾信号（{}，tag={}）：等待服务端停稳（SERVER_STOPPED），{}ms 内未等到则兜底结束客户端进程",
				reason == null ? "done" : reason, tag, DONE_GRACE_MS);
	}

	/** 服务端停稳：存档已刷盘，{@value #STOPPED_GRACE_MS} ms 后结束客户端。 */
	private static synchronized void markServerStopped() {
		if (!armed || serverStopped) {
			return;
		}
		serverStopped = true;
		serverStoppedAt = System.currentTimeMillis();
		ExistenceOrNothingness.LOGGER.info(
				"[SELFTEST] 服务端已停稳（SERVER_STOPPED，tag={}）：{}ms 后结束客户端进程",
				tag, STOPPED_GRACE_MS);
	}

	private static long readTimeoutMs() {
		String raw = System.getProperty(TIMEOUT_PROPERTY);
		if (raw == null || raw.isBlank()) {
			return DEFAULT_TIMEOUT_MS;
		}
		try {
			long seconds = Long.parseLong(raw.trim());
			long clamped = Math.max(MIN_TIMEOUT_SEC, Math.min(MAX_TIMEOUT_SEC, seconds));
			return clamped * 1000L;
		} catch (NumberFormatException ignored) {
			return DEFAULT_TIMEOUT_MS;
		}
	}

	private static void loop() {
		while (true) {
			try {
				Thread.sleep(POLL_MS);
			} catch (InterruptedException exception) {
				return;
			}
			long now = System.currentTimeMillis();
			String trigger = null;
			synchronized (SelfTestWatchdog.class) {
				if (serverStopped && now - serverStoppedAt >= STOPPED_GRACE_MS) {
					trigger = "服务端已停稳（SERVER_STOPPED）";
				} else if (finished && !serverStopped && now - finishedAt >= DONE_GRACE_MS) {
					trigger = "自检已 done 且等不到 SERVER_STOPPED";
				} else if (now - armedAt >= timeoutMs) {
					trigger = "自检超时（" + timeoutMs / 1000L + "s）";
				}
			}
			if (trigger != null) {
				exit(trigger);
				return;
			}
		}
	}

	private static void exit(String why) {
		ExistenceOrNothingness.LOGGER.warn("[SELFTEST] 看门狗触发（{}，tag={}）：结束客户端进程",
				why, tag);
		boolean requested = false;
		try {
			if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) {
				requested = he.client.SelfTestExit.requestStop();
			}
		} catch (Throwable throwable) {
			// 专用服务端环境没有客户端类；或客户端尚未初始化完。都直接走下面的 halt。
			ExistenceOrNothingness.LOGGER.warn("[SELFTEST] 看门狗请求客户端 scheduleStop 失败：{}",
					throwable.toString());
		}
		if (requested) {
			// 正常路径：running=false 后主循环退出并自己 stop()。给一点时间；
			// 若客户端像自检停服场景那样卡在加载界面等待循环里，超时后强制结束。
			long deadline = System.currentTimeMillis() + HALT_GRACE_MS;
			while (System.currentTimeMillis() < deadline) {
				try {
					Thread.sleep(POLL_MS);
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		ExistenceOrNothingness.LOGGER.warn(
				"[SELFTEST] 看门狗：客户端未能在 {}ms 内自行退出，halt(0) 强制结束 java 进程（tag={}）",
				HALT_GRACE_MS, tag);
		Runtime.getRuntime().halt(0);
	}
}