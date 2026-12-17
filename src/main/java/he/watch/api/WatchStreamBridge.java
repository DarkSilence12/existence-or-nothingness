package he.watch.api;

import net.minecraft.server.network.ServerPlayerEntity;

import java.util.UUID;

/**
 * 推流桥（契约 §2）：B 线（面板/同意）只调这里，C 线负责实现。
 *
 * <p>实现方要保证：同一主人同时只有 1 路；{@link #stop} 之后立刻停止采集、
 * 不再向观看者转发任何帧。
 *
 * @author 长河
 * @license MIT
 */
public interface WatchStreamBridge {

	/** 空实现：C 线未注册时 B 线也能跑通控制流（用于面板联调）。 */
	WatchStreamBridge NOOP = new WatchStreamBridge() {
		@Override
		public void start(ServerPlayerEntity owner, ServerPlayerEntity viewer, WatchSettings settings) {
		}

		@Override
		public void stop(UUID owner, String reason) {
		}

		@Override
		public boolean isStreaming(UUID owner) {
			return false;
		}
	};

	/**
	 * 开始一路推流。
	 *
	 * @param owner    推流端（记忆世界主人）
	 * @param viewer   观看端
	 * @param settings 档位与帧率
	 */
	void start(ServerPlayerEntity owner, ServerPlayerEntity viewer, WatchSettings settings);

	/**
	 * 停止某个主人的推流。
	 *
	 * @param reason 停止原因（下发给双方的展示文本，如「观看者离开」「主人下线」）
	 */
	void stop(UUID owner, String reason);

	/** 该主人当前是否有正在进行的推流。 */
	boolean isStreaming(UUID owner);
}