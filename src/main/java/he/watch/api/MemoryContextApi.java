package he.watch.api;

import net.minecraft.server.network.ServerPlayerEntity;

import java.util.Optional;

/**
 * 记忆世界身份查询（契约 §2）。
 *
 * <p>由 A 线实现并注册到 {@link he.watch.WatchApi}；B 线只依赖本接口，
 * 不得直接引用 {@code GuimuMemoryBase} / {@code GuimuMemoryPlot} 等具体类。
 *
 * @author 长河
 * @license MIT
 */
public interface MemoryContextApi {

	/** 不提供任何信息的默认实现（A 线注册失败时的兜底，B 线照常编译/运行）。 */
	MemoryContextApi EMPTY = player -> Optional.empty();

	/**
	 * 查询玩家当前所在的记忆世界。
	 *
	 * @return 玩家在某个记忆维度里就是该维度的上下文；在主世界 / 普通维度返回 {@link Optional#empty()}
	 */
	Optional<MemoryContext> current(ServerPlayerEntity player);
}