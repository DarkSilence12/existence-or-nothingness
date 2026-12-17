package he.spawn;

import he.ExistenceOrNothingness;
import he.entity.ZhangHeEntity;
import he.registry.ModEntities;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.JigsawBlockEntity;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructureStart;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockBox;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.gen.structure.Structure;
import net.minecraft.world.chunk.WorldChunk;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 学校里的张和刷新器。
 *
 * <p>只在 {@link ServerChunkEvents#CHUNK_GENERATE} 的“当时”扫一次：
 * 新 chunk 里出现 {@code smfs:school}，就按学校中心做一次 50% 判定。
 * 之后不管区块卸载重载、服务器重启还是玩家进出，都不会再补——
 * 旧存档已经生成过的学校也不会自动补，只能命令手动放。
 *
 * <p>这样做的代价是旧存档学校没有张和；好处是不会在服务器启动时
 * 扫 512 格、不会每 5 分钟补扫、不会进服扫 100 chunks。
 *
 * @author 长河
 * @license MIT
 */
public final class SchoolZhangHeSpawner {

	private static final Identifier SCHOOL_ID = new Identifier("smfs", "school");
	private static final Identifier CENTER_JIGSAW = new Identifier("smfs", "school_center");

	private static final Queue<Pending> PENDING = new ConcurrentLinkedQueue<>();

	private SchoolZhangHeSpawner() {
	}

	public static void init() {
		// Fabric 0.92.6 没有 CHUNK_GENERATE，只有 CHUNK_LOAD；
		// 用状态去重后，第一次加载 = 当时扫一次，之后不再扫。
		ServerChunkEvents.CHUNK_LOAD.register(SchoolZhangHeSpawner::onChunkLoad);
		ServerTickEvents.END_SERVER_TICK.register(SchoolZhangHeSpawner::onServerTick);
	}

	private static void onChunkLoad(ServerWorld world, WorldChunk chunk) {
		if (world.isClient()) {
			return;
		}
		Registry<Structure> registry;
		try {
			registry = world.getRegistryManager().get(RegistryKeys.STRUCTURE);
		} catch (Throwable t) {
			return;
		}
		for (Map.Entry<Structure, StructureStart> entry : chunk.getStructureStarts().entrySet()) {
			StructureStart start = entry.getValue();
			if (start == null || start.getStructure() == null) {
				continue;
			}
			if (!SCHOOL_ID.equals(registry.getId(entry.getKey()))) {
				continue;
			}

			BlockBox box = start.getBoundingBox();
			BlockPos schoolPos = center(box);
			ZhangHeWorldState.SchoolEntry state = ZhangHeWorldState.find(world, schoolPos);
			if (state != null && (state.zhangHeSpawned || state.zhangHeDead)) {
				continue;
			}

			state = ZhangHeWorldState.getOrCreate(world, schoolPos);
			if (state.zhangHeSpawned || state.zhangHeDead) {
				continue;
			}

			// 先占位，防止同一座学校的多个 chunk 同时生成时重复 roll。
			state.zhangHeSpawned = true;
			ZhangHeWorldState.save();

			if (world.getRandom().nextFloat() >= 0.5F) {
				continue;
			}
			PENDING.add(new Pending(world, schoolPos, box));
		}
	}

	private static void onServerTick(MinecraftServer server) {
		if (PENDING.isEmpty()) {
			return;
		}
		int size = PENDING.size();
		for (int i = 0; i < size; i++) {
			Pending pending = PENDING.poll();
			if (pending == null) {
				return;
			}
			if (pending.world.getServer() != server) {
				continue;
			}
			if (pending.attempts++ > 100) {
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 张和刷新超时：学校 {}", ExistenceOrNothingness.MOD_ID, pending.schoolPos);
				continue;
			}
			if (!pending.world.isChunkLoaded(
					pending.schoolPos.getX() >> 4, pending.schoolPos.getZ() >> 4)) {
				PENDING.add(pending);
				continue;
			}
			spawn(pending);
		}
	}

	private static void spawn(Pending pending) {
		BlockPos anchor = findAnchor(pending.world, pending.box);
		ZhangHeEntity zhangHe = ModEntities.ZHANG_HE.create(pending.world);
		if (zhangHe == null) {
			return;
		}
		zhangHe.refreshPositionAndAngles(
				anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D,
				pending.world.getRandom().nextFloat() * 360.0F, 0.0F);
		zhangHe.setSchoolPos(pending.schoolPos);
		zhangHe.setPersistent();

		if (!pending.world.spawnEntity(zhangHe)) {
			PENDING.add(pending);
			return;
		}

		ZhangHeWorldState.markZhangHeSpawned(
				pending.world, pending.schoolPos, zhangHe.getUuid(), zhangHe.getBlockPos());
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 学校张和已刷新：{} @ {}", ExistenceOrNothingness.MOD_ID,
				pending.schoolPos, zhangHe.getBlockPos());
	}

	private static BlockPos findAnchor(ServerWorld world, BlockBox box) {
		BlockPos center = center(box);
		BlockPos min = center.add(-16, -8, -16);
		BlockPos max = center.add(16, 8, 16);

		for (BlockPos pos : BlockPos.iterate(min, max)) {
			if (!world.getBlockState(pos).isOf(Blocks.JIGSAW)) {
				continue;
			}
			BlockEntity blockEntity = world.getBlockEntity(pos);
			if (blockEntity instanceof JigsawBlockEntity jigsaw
					&& CENTER_JIGSAW.equals(jigsaw.getName())) {
				return floorAbove(world, pos);
			}
		}
		return floorAt(world, center);
	}

	private static BlockPos floorAbove(ServerWorld world, BlockPos pos) {
		for (int i = 1; i <= 4; i++) {
			BlockPos check = pos.up(i);
			if (world.getBlockState(check).isSolidBlock(world, check)) {
				return check.up();
			}
		}
		return pos.up();
	}

	private static BlockPos floorAt(ServerWorld world, BlockPos center) {
		for (int dy = 8; dy >= -8; dy--) {
			BlockPos check = center.add(0, dy, 0);
			if (world.getBlockState(check).isSolidBlock(world, check)) {
				return check.up();
			}
		}
		return center;
	}

	private static BlockPos center(BlockBox box) {
		return new BlockPos(
				(box.getMinX() + box.getMaxX()) / 2,
				(box.getMinY() + box.getMaxY()) / 2,
				(box.getMinZ() + box.getMaxZ()) / 2);
	}

	private static final class Pending {
		private final ServerWorld world;
		private final BlockPos schoolPos;
		private final BlockBox box;
		private int attempts;

		private Pending(ServerWorld world, BlockPos schoolPos, BlockBox box) {
			this.world = world;
			this.schoolPos = schoolPos;
			this.box = box;
		}
	}
}
