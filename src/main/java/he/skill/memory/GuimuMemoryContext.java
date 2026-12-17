package he.skill.memory;

import he.watch.api.MemoryContext;
import he.watch.api.MemoryContextApi;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.world.World;

import java.util.Optional;
import java.util.UUID;

/**
 * A3：{@link MemoryContextApi} 的真实实现（总控已在 {@code WatchModule} 装配）。
 *
 * <p>语义（契约 §2 / A3 任务书）：
 * <ul>
 *   <li>玩家在主人的真实基地维度 {@code existence_or_nothingness:guimu_base_<owner32>}
 *       （{@link GuimuBaseDimensions#isBase(World)}）：
 *       {@code ownerUuid=owner}；{@code owner} 表示当前玩家是否主人本人；
 *       {@code canEdit = 主人 || 已授权访客}（授权访客拥有完全权限），未授权混入者为 {@code false}；</li>
 *   <li>玩家在 {@link MemoryProjection} 镜像副本（READ_ONLY 预览 / COMBAT 战斗副本）：
 *       返回对应 owner 的上下文（owner 由 {@link MemoryProjection#ownerOf(World)} 提供），
 *       {@code owner} 表示当前玩家是否主人本人；{@code canEdit} 按 A3 收尾裁定：
 *       READ_ONLY 预览副本任何人都只读（主人本人也为 {@code false}），COMBAT 战斗副本与真实
 *       服务端权限一致（仅主人本人为 {@code true}，施法者/进入者为 {@code false}）；</li>
 *   <li>其它维度（主世界 / 旧 {@code guimu_memory} 共享维度等）：返回 {@link Optional#empty()}；</li>
 *   <li>任何异常都吞掉并返回 empty，绝不向 B 线 / 网络包处理抛异常或 NPE。</li>
 * </ul>
 *
 * <p>本类只依赖 {@link MemoryContext} record 与 {@code WatchApi.context(player)}，
 * 不修改 {@code he.watch.api.**} 的任何签名。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuMemoryContext implements MemoryContextApi {

	/** 总控 {@code new GuimuMemoryContext()} 装配需要 public 无参构造。 */
	public GuimuMemoryContext() {
	}

	@Override
	public Optional<MemoryContext> current(ServerPlayerEntity player) {
		if (player == null) {
			return Optional.empty();
		}
		try {
			World world = player.getWorld();
			if (world == null) {
				return Optional.empty();
			}
			UUID playerId = player.getUuid();

			// 1) 主人的真实基地维度 guimu_base_<owner32>
			if (GuimuBaseDimensions.isBase(world)) {
				UUID owner = GuimuBaseDimensions.ownerOf(world);
				if (owner == null) {
					return Optional.empty();
				}
				boolean isOwner = owner.equals(playerId);
				// 主人本人恒可编辑；访客仅在授权表内可编辑（A3-04/05/06）
				boolean canEdit = isOwner || GuimuMemoryAccess.isAllowed(owner, playerId);
				return Optional.of(new MemoryContext(
						owner,
						GuimuMemoryAccess.ownerDisplayName(player.getServer(), owner),
						isOwner,
						canEdit));
			}

			// 2) 记忆镜像副本（READ_ONLY 预览 / COMBAT 战斗）：归属 owner
			if (MemoryProjection.isProjection(world)) {
				UUID owner = MemoryProjection.ownerOf(world);
				if (owner == null) {
					return Optional.empty();
				}
				boolean isOwner = owner.equals(playerId);
				MemoryProjection.Mode mode = MemoryProjection.modeOf(world);
				// A3 收尾裁定：READ_ONLY 预览副本一律只读（主人也不可改）；
				// COMBAT 战斗副本与真实服务端权限一致——仅主人本人可编辑。
				boolean canEdit = mode == MemoryProjection.Mode.COMBAT && isOwner;
				return Optional.of(new MemoryContext(
						owner,
						GuimuMemoryAccess.ownerDisplayName(player.getServer(), owner),
						isOwner,
						canEdit));
			}

			// 3) 其它维度（主世界 / 旧 guimu_memory 等）不是「别人的记忆世界」
			return Optional.empty();
		} catch (Throwable throwable) {
			// 安全兜底：上下文查询永远不能影响 B 线包处理 / 玩家 tick
			return Optional.empty();
		}
	}
}
