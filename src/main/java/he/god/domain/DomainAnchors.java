package he.god.domain;

import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.Entity;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
	/**
	 * 已知可能存在锚实体的区块（维度 + 区块坐标）。
	 *
	 * <p>锚实体只在区块已加载时才扫得到。空对账时若集合里还有未加载区块，
	 * 不能把 {@link #anyAnchors} 复位成 false，否则未加载区块里的锚会永久漏清，
	 * 等区块重载后变成孤儿鬼域源。区块加载且对账干净后才从集合移除。
	 */
	private static final Set<ChunkKey> KNOWN_CHUNKS = new HashSet<>();
	/** 区块刚加载：下一次对账即使 desired 为空也要扫一遍，兜住跨重启后才加载的旧锚。 */
	private static boolean chunkLoadPending;

	private DomainAnchors() {
	}

	/** 由 {@link DomainServer#init()} 调用一次。 */
	public static void init() {
		// 回调里只置位、不做世界读写：CHUNK_LOAD 中访问区块可能触发同步加载套娃
		// （见 BlockErasure 类注释），真正的扫描交给下一次 apply。
		ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> chunkLoadPending = true);
		// 跨档不残留：KNOWN_CHUNKS / anyAnchors 是 JVM 静态态，同 JVM 退档再进新档时，
		// 旧维度 key 虽因维度限定不会误删新档锚，却会让早退条件永久不成立、每 10t 全维扫描。
		// 停服后清空，下一档从空集合重新发现锚（与 BlockErasure 清队列同用 SERVER_STOPPED）。
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> resetRuntime());
	}

	/** 停服后清空本轮对账的全部运行时态，下一档从空集合重新发现锚。 */
	private static void resetRuntime() {
		anyAnchors = false;
		chunkLoadPending = false;
		logged = false;
		KNOWN_CHUNKS.clear();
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
		// 没有要立的锚、没有遗留锚、也没有刚加载待扫的区块：直接返回。
		// 否则每次空对账都要把每个世界的实体表全扫一遍（非神阶段每 10 tick 一次）。
		if (desired.isEmpty() && !anyAnchors && !chunkLoadPending && KNOWN_CHUNKS.isEmpty()) {
			return;
		}
		chunkLoadPending = false;
		Map<ServerWorld, List<DomainCenter>> byWorld = new HashMap<>();
		for (DomainCenter center : desired) {
			ServerWorld world = worldOf(server, center.dim());
			if (world != null) {
				byWorld.computeIfAbsent(world, key -> new ArrayList<>()).add(center);
				// 想要的锚所在区块也登记：区块没加载时 spawn 会跳过，之后 desired 清空，
				// 也要等这个区块加载并对账干净才能复位标志位。
				KNOWN_CHUNKS.add(chunkKey(world, center.x(), center.z()));
			}
		}
		boolean kept = false;
		for (ServerWorld world : server.getWorlds()) {
			List<DomainCenter> want = byWorld.getOrDefault(world, List.of());
			List<DomainAnchorEntity> existing = anchorsIn(world);
			// 本轮扫到的锚所在区块全部登记（含跨重启后从存档加载的旧锚）
			for (DomainAnchorEntity anchor : existing) {
				KNOWN_CHUNKS.add(chunkKey(world, anchor.getX(), anchor.getZ()));
			}
			boolean[] used = new boolean[existing.size()];
			// 本轮对账后仍有锚留下的区块：匹配保留的 + 新生成的
			Set<ChunkKey> keptChunks = new HashSet<>();
			for (DomainCenter center : want) {
				int match = bestMatch(existing, used, center);
				if (match >= 0) {
					used[match] = true;
					kept = true;
					refresh(existing.get(match), center);
					keptChunks.add(chunkKey(world, existing.get(match).getX(),
							existing.get(match).getZ()));
				} else if (spawn(world, center)) {
					kept = true;
					keptChunks.add(chunkKey(world, center.x(), center.z()));
				}
			}
			for (int i = 0; i < existing.size(); i++) {
				if (!used[i]) {
					retire(existing.get(i));
				}
			}
			// 已加载且本轮没有锚留下的区块才移除；未加载区块保留 pending 继续重试。
			KNOWN_CHUNKS.removeIf(key -> key.dim().equals(world.getRegistryKey())
					&& world.isChunkLoaded(key.cx(), key.cz())
					&& !keptChunks.contains(key));
		}
		// 只要还有已知区块（含未加载的）就保持 pending，不能在空对账时提前复位 false。
		anyAnchors = kept || !desired.isEmpty() || !KNOWN_CHUNKS.isEmpty();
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

	/** @return 锚是否真的生成成功（区块未加载 / spawn 失败返回 false，调用方据此保留 pending）。 */
	private static boolean spawn(ServerWorld world, DomainCenter center) {
		int chunkX = ((int) Math.floor(center.x())) >> 4;
		int chunkZ = ((int) Math.floor(center.z())) >> 4;
		// 没加载就别硬来：spawn 会顺手把区块生出来，每 10 tick 给远处的信标来一次，
		// 服务端会被拖死
		if (!world.isChunkLoaded(chunkX, chunkZ)) {
			return false;
		}
		DomainAnchorEntity anchor = new DomainAnchorEntity(world,
				center.x(), center.y(), center.z(), center.radius());
		anchor.configure(center.radius(), GuiyuDomainCompat.LEVEL_GOD);
		if (!world.spawnEntity(anchor)) {
			anchor.discard();
			return false;
		}
		GuiyuDomainCompat.setEntityTier(anchor.getUuid(), GuiyuDomainCompat.LEVEL_GOD);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 神域锚就位：信标域 @ {}/{} 半径 {}",
				ExistenceOrNothingness.MOD_ID,
				String.format(java.util.Locale.ROOT, "%.1f", center.x()),
				String.format(java.util.Locale.ROOT, "%.1f", center.z()),
				center.radius());
		return true;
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

	/** 方块坐标所在区块的唯一键（负坐标用算术右移，与 chunk 坐标一致）。 */
	private static ChunkKey chunkKey(ServerWorld world, double x, double z) {
		return new ChunkKey(world.getRegistryKey(),
				(int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
	}

	/** 一个区块的唯一标识（维度 + chunk 坐标）。 */
	private record ChunkKey(RegistryKey<World> dim, int cx, int cz) {
	}
}
