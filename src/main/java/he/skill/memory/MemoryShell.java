package he.skill.memory;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 记忆地表的流式重建器。
 *
 * <p>把 {@link MemoryTerrain} 的高度图铺到世界顶部往下 40 格的空域：
 * 每个采样点铺 4×4 的两层，形成一个没有墙的开放地表。
 *
 * <p>只建玩家附近 2 个区块内的地块，每 tick 最多 2 块；
 * 走远了再补，离开时整片清掉。这样不会一次性铺 25 万块把 TPS 打死。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryShell {

	/** 记忆维度里的基准高度。 */
	private static final int MEMORY_BASE_Y = 64;

	/** 玩家周围预建的区块半径。 */
	private static final int BUILD_RADIUS = 2;

	/** 每 tick 最多铺几个区块。 */
	private static final int CHUNKS_PER_TICK = 1;

	/**
	 * v19：铺壳隔 tick 进行。中心块在传送前已同步铺好，周围 5×5 块用约 2.5 秒补完，
	 * 把原来连续 25 tick 的方块更新尖峰摊开，优先保住客户端帧率。
	 */
	private static final boolean SPREAD_BUILD = true;

	private static final Logger LOGGER =
			LoggerFactory.getLogger("existence_or_nothingness/memory");
	private static final boolean PERF = Boolean.getBoolean("eon.perf");

	/** 记忆范围半宽（区块）。 */
	private static final int AREA_RADIUS = 8;

	private final ServerWorld world;
	private final MemorySegment segment;
	private final MemoryTerrain terrain;
	private final MemoryVolume volume;
	private final int baseY;
	private final int originX;
	private final int originZ;
	private final int centerChunkX;
	private final int centerChunkZ;

	private final Set<Long> built = new HashSet<>();
	private final ArrayDeque<Long> queue = new ArrayDeque<>();
	private final Set<Long> queued = new HashSet<>();
	private boolean cleared;
	/**
	 * v12：已回放到的方块变更（世界坐标 → 状态）。
	 * 区块被重建时按此补铺，保证走远再走回来时放置/破坏的结果不丢。
	 */
	private Map<BlockPos, BlockState> blockOverlay = Map.of();

	/** v19：地表 id → BlockState 缓存，避免每个采样点都查注册表。 */
	private final Map<String, BlockState> terrainStates = new HashMap<>();
	/** v19：铺壳节拍计数（隔 tick 铺一块）。 */
	private int buildTick;

	/** 记忆维度里按记忆台原样铺，不做重叠避让。 */
	public MemoryShell(ServerWorld world, MemorySegment segment, int originX, int originZ) {
		this(world, segment, originX, originZ, MEMORY_BASE_Y);
	}

	private MemoryShell(ServerWorld world, MemorySegment segment, int originX, int originZ, int baseY) {
		this.world = world;
		this.segment = segment;
		this.terrain = segment.terrain;
		this.volume = segment.volume;
		this.baseY = baseY;
		this.originX = originX;
		this.originZ = originZ;
		this.centerChunkX = originX >> 4;
		this.centerChunkZ = originZ >> 4;
	}

	/** 进记忆前先铺脚下这一块，别让玩家掉下去。 */
	public void buildCenter() {
		buildChunk(centerChunkX, centerChunkZ);
	}

	/**
	 * v20：传送前把整片出生区一次铺完。
	 *
	 * <p>玩家还在现实维度时铺壳，客户端收不到逐方块更新，进入记忆后就不会再因为
	 * 25 个区块接连重建网格而掉帧；铺壳耗时留在传送前的加载阶段。
	 */
	public void buildArea() {
		long start = PERF ? System.nanoTime() : 0L;
		int builtBefore = built.size();
		for (int dx = -BUILD_RADIUS; dx <= BUILD_RADIUS; dx++) {
			for (int dz = -BUILD_RADIUS; dz <= BUILD_RADIUS; dz++) {
				buildChunk(centerChunkX + dx, centerChunkZ + dz);
			}
		}
		if (PERF) {
			LOGGER.info("[EON-PERF] shell area {}x{} built {} chunks in {} ms (total {})",
					BUILD_RADIUS * 2 + 1, BUILD_RADIUS * 2 + 1, built.size() - builtBefore,
					String.format("%.2f", (System.nanoTime() - start) / 1_000_000.0), built.size());
		}
	}

	/** 把某个世界坐标所在的区块先铺出来；记忆容器落地前用。 */
	public void buildAt(int worldX, int worldZ) {
		buildChunk(worldX >> 4, worldZ >> 4);
	}

	public Vec3d spawn() {
		int y = baseY + terrain.height(MemoryTerrain.GRID / 2, MemoryTerrain.GRID / 2) + 1;
		y = Math.max(baseY, Math.min(baseY + 24, y));
		return new Vec3d(originX + 0.5, y, originZ + 0.5);
	}

	public int originX() {
		return originX;
	}

	public int originZ() {
		return originZ;
	}

	public int baseY() {
		return baseY;
	}
	/** 每 tick 补玩家附近的区块，并兜住掉出记忆的人。 */
	public void tick(ServerPlayerEntity player) {
		if (cleared) {
			return;
		}
		int pcx = player.getBlockX() >> 4;
		int pcz = player.getBlockZ() >> 4;
		long center = key(pcx, pcz);
		if (!built.contains(center)) {
			enqueue(pcx, pcz);
			buildChunk(pcx, pcz);
		}
		for (int dx = -BUILD_RADIUS; dx <= BUILD_RADIUS; dx++) {
			for (int dz = -BUILD_RADIUS; dz <= BUILD_RADIUS; dz++) {
				enqueue(pcx + dx, pcz + dz);
			}
		}
		int budget = SPREAD_BUILD
				? ((++buildTick & 1) == 0 ? CHUNKS_PER_TICK : 0)
				: CHUNKS_PER_TICK;
		while (budget-- > 0 && !queue.isEmpty()) {
			long next = queue.poll();
			queued.remove(next);
			buildChunk(unpackX(next), unpackZ(next));
		}

		// 掉出地表就送回中心
		if (player.getY() < baseY - 10) {
			Vec3d spawn = spawn();
			player.teleport(world, spawn.x, spawn.y, spawn.z, player.getYaw(), player.getPitch());
		}
		// 记忆到头：没有墙，只有软边界
		if (Math.abs(player.getBlockX() - originX) > MemoryTerrain.HALF + 16
				|| Math.abs(player.getBlockZ() - originZ) > MemoryTerrain.HALF + 16) {
			Vec3d spawn = spawn();
			player.teleport(world, spawn.x, spawn.y, spawn.z, player.getYaw(), player.getPitch());
			player.sendMessage(net.minecraft.text.Text.literal("§7记忆到头了"), true);
		}
	}

	private void enqueue(int cx, int cz) {
		if (cx < centerChunkX - AREA_RADIUS || cx > centerChunkX + AREA_RADIUS
				|| cz < centerChunkZ - AREA_RADIUS || cz > centerChunkZ + AREA_RADIUS) {
			return;
		}
		long key = key(cx, cz);
		if (built.contains(key) || queued.contains(key)) {
			return;
		}
		queued.add(key);
		queue.add(key);
	}

	/** v19：同一个地表 id 在一个壳里只解析一次。 */
	private BlockState terrainState(String id) {
		BlockState cached = terrainStates.get(id);
		if (cached != null) {
			return cached;
		}
		BlockState state = Registries.BLOCK.getOrEmpty(new Identifier(id))
				.orElse(Blocks.STONE).getDefaultState();
		terrainStates.put(id, state);
		return state;
	}

	private void buildChunk(int cx, int cz) {
		long key = key(cx, cz);
		if (built.contains(key)
				|| cx < centerChunkX - AREA_RADIUS || cx > centerChunkX + AREA_RADIUS
				|| cz < centerChunkZ - AREA_RADIUS || cz > centerChunkZ + AREA_RADIUS) {
			return;
		}
		long buildStart = PERF ? System.nanoTime() : 0L;
		int gx0 = (cx * 16 - (originX - MemoryTerrain.HALF)) >> 2;
		int gz0 = (cz * 16 - (originZ - MemoryTerrain.HALF)) >> 2;
		for (int i = 0; i < 4; i++) {
			for (int j = 0; j < 4; j++) {
				int gx = gx0 + i;
				int gz = gz0 + j;
				String id = terrain.block(gx, gz);
				if (id == null || id.isEmpty() || id.equals("minecraft:air")) {
					continue;
				}
				BlockState surfaceState = terrainState(id);
				int y = baseY + terrain.height(gx, gz);
				y = Math.max(baseY - 8, Math.min(baseY + 24, y));
				for (int dx = 0; dx < 4; dx++) {
					for (int dz = 0; dz < 4; dz++) {
						int worldX = cx * 16 + i * 4 + dx;
						int worldZ = cz * 16 + j * 4 + dz;
						// 三维快照覆盖的地方由 volume 精确铺；这里只补远景高度图。
						if (volume != null && !volume.isEmpty()
								&& volume.coversColumn(worldX - originX, worldZ - originZ)) {
							continue;
						}
						BlockPos pos = new BlockPos(worldX, y, worldZ);
						// 只往空气里铺，绝不覆盖现实里本来就有的方块
						if (world.isAir(pos)) {
							world.setBlockState(pos, surfaceState, Block.NOTIFY_LISTENERS);
						}
						BlockPos below = pos.down();
						if (world.isAir(below)) {
							world.setBlockState(below, surfaceState, Block.NOTIFY_LISTENERS);
						}
					}
				}
			}
		}

		if (volume != null && !volume.isEmpty() && intersectsChunk(cx, cz)) {
			int vx0 = originX + volume.offsetX();
			int vz0 = originZ + volume.offsetZ();
			int vy0 = baseY + volume.offsetY();
			int lxStart = Math.max(0, cx * 16 - vx0);
			int lxEnd = Math.min(MemoryVolume.SIZE_XZ, cx * 16 + 16 - vx0);
			int lzStart = Math.max(0, cz * 16 - vz0);
			int lzEnd = Math.min(MemoryVolume.SIZE_XZ, cz * 16 + 16 - vz0);
			// 垂直半径裁决为 64（SIZE_Y=128、offsetY=-64、baseY=64 → 世界 y∈[0,127]）。
			// 用 D 组统一的 replayLocalYRange 按目标世界实际高度裁剪局部 y 区间，
			// 不再写死 0..SIZE_Y 上界，避免换维度高度/baseY 时越界或漏铺。
			int[] yRange = MemoryVolume.replayLocalYRange(world.getBottomY(), world.getTopY(), baseY);
			for (int lx = lxStart; lx < lxEnd; lx++) {
				int worldX = vx0 + lx;
				for (int lz = lzStart; lz < lzEnd; lz++) {
					int worldZ = vz0 + lz;
					for (int ly = yRange[0]; ly < yRange[1]; ly++) {
						BlockState state = volume.stateAt(lx, ly, lz);
						if (state.isAir()) {
							continue;
						}
						BlockPos pos = new BlockPos(worldX, vy0 + ly, worldZ);
						if (world.isAir(pos)) {
							world.setBlockState(pos, state, Block.NOTIFY_LISTENERS);
						}
					}
					// 体积快照可能是在空中/地下截的，整列都是空气；
					// 按高度图给这一列补一块地表，避免出生点和容器悬空。
					int gx = (worldX - (originX - MemoryTerrain.HALF)) >> 2;
					int gz = (worldZ - (originZ - MemoryTerrain.HALF)) >> 2;
					int gy = baseY + terrain.height(gx, gz);
					gy = Math.max(baseY - 8, Math.min(baseY + 24, gy));
					BlockPos surface = new BlockPos(worldX, gy, worldZ);
					if (world.isAir(surface)) {
						String id = terrain.block(gx, gz);
						if (id != null && !id.isEmpty() && !id.equals("minecraft:air")) {
							world.setBlockState(surface, terrainState(id), Block.NOTIFY_LISTENERS);
						}
					}
				}
			}
		}
		if (PERF) {
			double ms = (System.nanoTime() - buildStart) / 1_000_000.0;
			if (ms >= 8.0) {
				LOGGER.info("[EON-PERF] shell chunk {},{} took {} ms", cx, cz,
						String.format("%.2f", ms));
			}
		}
		built.add(key);
		applyOverlay(cx, cz);
	}

	/**
	 * v12：登记方块增量轨道已回放的结果。由 {@code MemoryInvasion.tickBlockChanges} 调用，
	 * 之后任何区块重建都会把这些位置重新铺一遍。
	 */
	public void setBlockOverlay(Map<BlockPos, BlockState> overlay) {
		this.blockOverlay = overlay == null ? Map.of() : overlay;
	}

	/**
	 * 把落在本区块内的方块变更无条件铺回去。
	 *
	 * <p>与体积快照不同，这里必须覆盖而不是「只往空气里铺」：
	 * 破坏掉的方块要变回空气，放置的方块要盖掉快照里的旧状态。
	 */
	private void applyOverlay(int cx, int cz) {
		if (blockOverlay.isEmpty()) {
			return;
		}
		int x0 = cx * 16;
		int z0 = cz * 16;
		for (Map.Entry<BlockPos, BlockState> entry : blockOverlay.entrySet()) {
			BlockPos pos = entry.getKey();
			if (pos.getX() < x0 || pos.getX() >= x0 + 16 || pos.getZ() < z0 || pos.getZ() >= z0 + 16) {
				continue;
			}
			if (pos.getY() < world.getBottomY() || pos.getY() >= world.getTopY()) {
				continue;
			}
			world.setBlockState(pos, entry.getValue(), Block.NOTIFY_LISTENERS);
		}
	}

	private boolean intersectsChunk(int cx, int cz) {
		int vx0 = originX + volume.offsetX();
		int vz0 = originZ + volume.offsetZ();
		int vx1 = vx0 + MemoryVolume.SIZE_XZ - 1;
		int vz1 = vz0 + MemoryVolume.SIZE_XZ - 1;
		return cx * 16 + 15 >= vx0 && cx * 16 <= vx1
				&& cz * 16 + 15 >= vz0 && cz * 16 <= vz1;
	}

	/** 退出时把铺过的地块清回空气。 */
	public void clear() {
		if (cleared) {
			return;
		}
		cleared = true;
		for (long key : built) {
			clearChunk(unpackX(key), unpackZ(key));
		}
		built.clear();
		queue.clear();
		queued.clear();
	}

	private void clearChunk(int cx, int cz) {
		if (volume != null && !volume.isEmpty() && intersectsChunk(cx, cz)) {
			int vx0 = originX + volume.offsetX();
			int vz0 = originZ + volume.offsetZ();
			int vy0 = baseY + volume.offsetY();
			int lxStart = Math.max(0, cx * 16 - vx0);
			int lxEnd = Math.min(MemoryVolume.SIZE_XZ, cx * 16 + 16 - vx0);
			int lzStart = Math.max(0, cz * 16 - vz0);
			int lzEnd = Math.min(MemoryVolume.SIZE_XZ, cz * 16 + 16 - vz0);
			// 与铺块同一套垂直裁剪，保证清块区间和铺块区间严格一致。
			int[] yRange = MemoryVolume.replayLocalYRange(world.getBottomY(), world.getTopY(), baseY);
			for (int lx = lxStart; lx < lxEnd; lx++) {
				int worldX = vx0 + lx;
				for (int lz = lzStart; lz < lzEnd; lz++) {
					int worldZ = vz0 + lz;
					for (int ly = yRange[0]; ly < yRange[1]; ly++) {
						BlockState state = volume.stateAt(lx, ly, lz);
						if (state.isAir()) {
							continue;
						}
						BlockPos pos = new BlockPos(worldX, vy0 + ly, worldZ);
						// 类型守卫必须保留：只有当前方块与记录 state 完全相等才置 AIR，
						// 绝不无条件清块，避免误删玩家/其它系统后来放的方块。
						if (world.getBlockState(pos) == state) {
							world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
						}
					}
				}
			}
		}

		int gx0 = (cx * 16 - (originX - MemoryTerrain.HALF)) >> 2;
		int gz0 = (cz * 16 - (originZ - MemoryTerrain.HALF)) >> 2;
		for (int i = 0; i < 4; i++) {
			for (int j = 0; j < 4; j++) {
				int gx = gx0 + i;
				int gz = gz0 + j;
				String id = terrain.block(gx, gz);
				if (id == null || id.isEmpty() || id.equals("minecraft:air")) {
					continue;
				}
				Block block = Registries.BLOCK.getOrEmpty(new Identifier(id)).orElse(Blocks.STONE);
				int y = baseY + terrain.height(gx, gz);
				y = Math.max(baseY - 8, Math.min(baseY + 24, y));
				for (int dx = 0; dx < 4; dx++) {
					for (int dz = 0; dz < 4; dz++) {
						int worldX = cx * 16 + i * 4 + dx;
						int worldZ = cz * 16 + j * 4 + dz;
						if (volume != null && !volume.isEmpty()
								&& volume.coversColumn(worldX - originX, worldZ - originZ)) {
							continue;
						}
						BlockPos pos = new BlockPos(worldX, y, worldZ);
						// 只清掉自己铺的那一层，别误删现实方块
						if (world.getBlockState(pos).getBlock() == block) {
							world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
						}
						BlockPos below = pos.down();
						if (world.getBlockState(below).getBlock() == block) {
							world.setBlockState(below, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
						}
					}
				}
			}
		}
		// v12：方块增量轨道铺出来的也要清掉，否则退出记忆后残留。
		if (!blockOverlay.isEmpty()) {
			int x0 = cx * 16;
			int z0 = cz * 16;
			for (BlockPos pos : blockOverlay.keySet()) {
				if (pos.getX() < x0 || pos.getX() >= x0 + 16 || pos.getZ() < z0 || pos.getZ() >= z0 + 16) {
					continue;
				}
				if (pos.getY() < world.getBottomY() || pos.getY() >= world.getTopY()) {
					continue;
				}
				world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
			}
		}
	}

	private static long key(int cx, int cz) {
		return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
	}

	private static int unpackX(long key) {
		return (int) (key >> 32);
	}

	private static int unpackZ(long key) {
		return (int) key;
	}
}
