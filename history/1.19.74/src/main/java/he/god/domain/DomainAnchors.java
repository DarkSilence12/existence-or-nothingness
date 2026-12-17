package he.god.domain;

import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 神域锚的看守：每一座钉死的<b>信标域</b>配一只 {@link DomainAnchorEntity}，
 * 多出来的锚收掉。
 *
 * <h2>为什么只有信标域用锚</h2>
 * 随身域是<b>玩家域</b> —— 跟着神走，神本人就是域主，用 guiyu 的
 * {@code setPlayerDomainLevel} / {@code setPlayerDomainRange} 表达就够了，
 * 不需要、也不该再造一只实体（实体会跟着跑、会分叉出「谁才是域主」的问题）。
 * 信标域不一样：它钉在坐标上，guiyu 没有「在某个坐标放一座玩家域」的 API，
 * 所以用一只隐形实体当域源。
 *
 * <h2>边界</h2>
 * 只在<b>已加载区块</b>里干活：不为了立一只锚去把远处的区块生成出来。
 * 区块没加载时那座信标域在 guiyu 眼里暂时不存在（我们的五无 / 压制照旧由
 * {@link DomainServer} 按坐标算，和实体无关）。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainAnchors {

	/** 认领旧锚的距离（格²）：跨存档 / 重进后靠位置把锚找回来。 */
	private static final double MATCH_DISTANCE_SQ = 6.25;

	private static final int INTERVAL = 10;

	private static int ticks;
	private static boolean logged;
	/** 上一次对账后是否还存在锚（false 时"空 desired"可以整段跳过）。 */
	private static boolean anyAnchors;

	private DomainAnchors() {
	}

	/** 由 {@link DomainServer} 每 tick 调一次；内部自己降频。 */
	public static void tick(MinecraftServer server, List<DomainCenter> desired) {
		if (server == null || !GuiyuDomainCompat.available()) {
			return;
		}
		if (++ticks % INTERVAL != 0) {
			return;
		}
		apply(server, desired);
	}

	/** 立刻对账一次（关域 / 换维度时用）。 */
	public static void apply(MinecraftServer server, List<DomainCenter> desired) {
		if (server == null || !GuiyuDomainCompat.available()) {
			return;
		}
		// 没有要立的锚、库里也没有遗留锚：直接返回。
		// 否则每次空对账都要把每个世界的实体表全扫一遍（非神阶段每 tick 一次）。
		if (desired.isEmpty() && !anyAnchors) {
			return;
		}
		Map<ServerWorld, List<DomainCenter>> byWorld = new HashMap<>();
		for (DomainCenter center : desired) {
			ServerWorld world = worldOf(server, center.dim());
			if (world != null) {
				byWorld.computeIfAbsent(world, key -> new ArrayList<>()).add(center);
			}
		}
		boolean kept = false;
		for (ServerWorld world : server.getWorlds()) {
			List<DomainCenter> want = byWorld.getOrDefault(world, List.of());
			List<DomainAnchorEntity> existing = anchorsIn(world);
			boolean[] used = new boolean[existing.size()];
			for (DomainCenter center : want) {
				int match = bestMatch(existing, used, center);
				if (match >= 0) {
					used[match] = true;
					kept = true;
					refresh(existing.get(match), center);
				} else {
					spawn(world, center);
				}
			}
			for (int i = 0; i < existing.size(); i++) {
				if (!used[i]) {
					retire(existing.get(i));
				}
			}
		}
		anyAnchors = kept || !desired.isEmpty();
		if (!logged && !desired.isEmpty()) {
			logged = true;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 神域锚已接管：{} 座信标域在 guiyu 眼里成为真正的鬼域（第 {} 层，调色板 {}）",
					ExistenceOrNothingness.MOD_ID, desired.size(),
					GuiyuDomainCompat.LEVEL_GOD, GuiyuDomainCompat.PALETTE_ID);
		}
	}

	private static List<DomainAnchorEntity> anchorsIn(ServerWorld world) {
		List<DomainAnchorEntity> list = new ArrayList<>();
		for (Entity entity : world.iterateEntities()) {
			if (entity instanceof DomainAnchorEntity anchor && !anchor.isRemoved()) {
				list.add(anchor);
			}
		}
		return list;
	}

	private static int bestMatch(List<DomainAnchorEntity> existing, boolean[] used, DomainCenter center) {
		int best = -1;
		double bestSq = MATCH_DISTANCE_SQ;
		for (int i = 0; i < existing.size(); i++) {
			if (used[i]) {
				continue;
			}
			double sq = existing.get(i).squaredDistanceTo(center.x(), center.y(), center.z());
			if (sq <= bestSq) {
				bestSq = sq;
				best = i;
			}
		}
		return best;
	}

	private static void refresh(DomainAnchorEntity anchor, DomainCenter center) {
		anchor.configure(center.radius(), GuiyuDomainCompat.LEVEL_GOD);
		GuiyuDomainCompat.setEntityTier(anchor.getUuid(), GuiyuDomainCompat.LEVEL_GOD);
	}

	private static void spawn(ServerWorld world, DomainCenter center) {
		int chunkX = ((int) Math.floor(center.x())) >> 4;
		int chunkZ = ((int) Math.floor(center.z())) >> 4;
		// 没加载就别硬来：spawn 会顺手把区块生出来，每 10 tick 给远处的信标来一次，
		// 服务端会被拖死
		if (!world.isChunkLoaded(chunkX, chunkZ)) {
			return;
		}
		DomainAnchorEntity anchor = new DomainAnchorEntity(world,
				center.x(), center.y(), center.z(), center.radius());
		anchor.configure(center.radius(), GuiyuDomainCompat.LEVEL_GOD);
		if (!world.spawnEntity(anchor)) {
			anchor.discard();
			return;
		}
		GuiyuDomainCompat.setEntityTier(anchor.getUuid(), GuiyuDomainCompat.LEVEL_GOD);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 神域锚就位：信标域 @ {}/{} 半径 {}",
				ExistenceOrNothingness.MOD_ID,
				String.format(java.util.Locale.ROOT, "%.1f", center.x()),
				String.format(java.util.Locale.ROOT, "%.1f", center.z()),
				center.radius());
	}

	private static void retire(DomainAnchorEntity anchor) {
		GuiyuDomainCompat.clearEntityTier(anchor.getUuid());
		anchor.discard();
	}

	private static ServerWorld worldOf(MinecraftServer server, String dim) {
		for (ServerWorld world : server.getWorlds()) {
			if (world.getRegistryKey().getValue().toString().equals(dim)) {
				return world;
			}
		}
		return null;
	}
}
