package he.watch;

import he.watch.api.MemoryContext;
import he.watch.api.MemoryContextApi;
import he.watch.api.WatchStreamBridge;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.Optional;

/**
 * 记忆投影三条线的公共接入点（契约 §2）。
 *
 * <p>A 线注册 {@link MemoryContextApi}，C 线注册 {@link WatchStreamBridge}，
 * B 线只通过本类拿接口实例。任何一方没注册时都有安全兜底，不会 NPE，
 * 因此三条线可以并行开发、各自单测。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchApi {

	private static volatile MemoryContextApi memoryContext = MemoryContextApi.EMPTY;
	private static volatile WatchStreamBridge streamBridge = WatchStreamBridge.NOOP;

	private WatchApi() {
	}

	/** A 线在初始化时注册身份查询实现。 */
	public static void installMemoryContext(MemoryContextApi api) {
		memoryContext = api == null ? MemoryContextApi.EMPTY : api;
	}

	/** C 线在初始化时注册推流实现。 */
	public static void installStreamBridge(WatchStreamBridge bridge) {
		streamBridge = bridge == null ? WatchStreamBridge.NOOP : bridge;
	}

	/** 查询玩家当前所在的记忆世界（不在记忆世界时为空）。 */
	public static Optional<MemoryContext> context(ServerPlayerEntity player) {
		return memoryContext.current(player);
	}

	/** 取推流桥。 */
	public static WatchStreamBridge stream() {
		return streamBridge;
	}
}