package he.skill.memory;

/**
 * 合成链追溯全量日志。【唯一开关】在本文件 {@link #ENABLED} 一处切换：
 * 开发/验收期保持 true；发布时改为 false 即可整体静默，不需要改任何调用点。
 *
 * <p>所有输出统一前缀 {@code [EON-TRACE]}，便于过滤；禁止在其它类散落 System.out。
 */
public final class TraceLog {

	/**
	 * 全量追溯日志总开关：开发/验收期保持 true；只有正式发布才允许改 false。
	 *
	 * <p>1.19.77 起按验收要求恢复全量输出：不再由助手自行关闭。所有记忆录制、容器/地面/
	 * 鬼槽/合成链/结算路径都必须能从 latest.log 的 {@code [EON-TRACE]} 行完整还原。
	 * 1.19.81 起熔炉/酿造台站点追溯已删除，不再有每 tick 刷屏；合成/鬼/地面/容器链路仍全打。
	 */
	public static final boolean ENABLED = true;

	public static final String PREFIX = "[EON-TRACE] ";

	static {
		log("全量追溯日志已开启 ENABLED=%s；过滤前缀=%s", ENABLED, PREFIX.trim());
	}

	private TraceLog() {
	}

	public static void log(String format, Object... args) {
		if (!ENABLED) {
			return;
		}
		String message = args == null || args.length == 0 ? format : String.format(format, args);
		he.ExistenceOrNothingness.LOGGER.info(PREFIX + message);
	}
}
