package he.client;

import java.util.List;

/**
 * 记忆线列表的客户端缓存。
 *
 * <p>服务端 S2C 列表包到达时由客户端接收器调用 {@link #apply} 缓存最近一次列表，
 * 之后玩家按 Esc 关掉界面、或由其它入口重新打开时，可直接用
 * {@link #entries()} / {@link #pending()} 重建 {@link MemoryLineUi}，不必等服务端重发。
 *
 * <p>只做缓存，不做任何判定；断线 / 换存档时由客户端入口调用 {@link #clear()} 复位，
 * 避免上一个存档的记忆线残留到下一个存档。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineClientState {

	/** 最近一次下发的列表（不可变副本）；尚未收到包时为空列表。 */
	private static List<MemoryLineUi.Entry> entries = List.of();
	/** 最近一次下发的 pending 标记，决定界面是否显示「放弃复活」。 */
	private static boolean pending;

	private MemoryLineClientState() {
	}

	/**
	 * 缓存最近一次列表。
	 *
	 * @param entries 服务端下发的条目；为 {@code null} 时按空列表处理
	 * @param pending 是否处于待复活状态
	 */
	public static void apply(List<MemoryLineUi.Entry> entries, boolean pending) {
		MemoryLineClientState.entries = entries == null ? List.of() : List.copyOf(entries);
		MemoryLineClientState.pending = pending;
	}

	/** 最近一次缓存的条目（不可变）；供界面重开使用。 */
	public static List<MemoryLineUi.Entry> entries() {
		return entries;
	}

	/** 最近一次缓存的待复活标记。 */
	public static boolean pending() {
		return pending;
	}

	/** 清空缓存（断线 / 换存档 / 列表已被消费后调用）。 */
	public static void clear() {
		entries = List.of();
		pending = false;
	}
}
