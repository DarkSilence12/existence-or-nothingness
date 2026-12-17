package he.client;

/**
 * 客户端「临时把当前鬼类型改成目标鬼」的线程局部开关。
 *
 * <p>只在鬼相化相成<b>非本模组五鬼</b>时使用：
 * 按 V/G/N/J 的那一刻，把本体 {@code GhostSkillSystem.getCurrentSkillType}
 * 临时改成目标鬼的类型，让本体自己的技能分发、等级判定、冷却、鬼域门槛
 * 全部按目标鬼走；调用结束立刻清掉，不污染正常主鬼状态。
 *
 * @author 长河
 * @license MIT
 */
public final class GhostSkillTypeOverride {

	private static final ThreadLocal<String> TYPE = new ThreadLocal<>();

	private GhostSkillTypeOverride() {
	}

	public static boolean isActive() {
		return TYPE.get() != null;
	}

	public static void run(String ghostType, Runnable action) {
		if (ghostType == null || ghostType.isEmpty() || action == null) {
			return;
		}
		String previous = TYPE.get();
		TYPE.set(ghostType);
		try {
			action.run();
		} finally {
			if (previous == null) {
				TYPE.remove();
			} else {
				TYPE.set(previous);
			}
		}
	}

	public static String get() {
		return TYPE.get();
	}
}
