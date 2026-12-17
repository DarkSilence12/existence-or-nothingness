package he.skill.memory;

/**
 * 合成链追溯全量日志。【唯一开关】在本文件 {@link #ENABLED} 一处切换：
 * 开发/验收期保持 true；发布时改为 false 即可整体静默，不需要改任何调用点。
 *
 * <p>所有输出统一前缀 {@code [EON-TRACE]}，便于过滤；禁止在其它类散落 System.out。
 */
public final class TraceLog {

	/** 全量追溯日志总开关：发布前一键改 false。 */
	public static final boolean ENABLED = true;

	public static final String PREFIX = "[EON-TRACE] ";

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
