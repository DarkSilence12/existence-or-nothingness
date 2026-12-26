package he.god;

import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BeaconBlockEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 满级信标：造物、绑定、钉子、归来点。
 *
 * @author 长河
 * @license MIT
 */
public final class GodBeacon {

	private GodBeacon() {
	}

	/** 信标的存档键。 */
	public static String key(World world, BlockPos pos) {
		return world.getRegistryKey().getValue() + "|" + pos.getX() + "|" + pos.getY() + "|" + pos.getZ();
	}

	public static BlockPos parsePos(String key) {
		try {
			String[] parts = key.split("\\|");
			if (parts.length != 4) {
				return null;
			}
			return new BlockPos(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]),
					Integer.parseInt(parts[3]));
		} catch (RuntimeException t) {
			return null;
		}
	}

	public static String parseDim(String key) {
		int index = key.indexOf('|');
		return index < 0 ? "" : key.substring(0, index);
	}

	/**
	 * 在目标位置造一座满级信标（4 层金字塔 + 信标），不动已有方块。
	 *
	 * <p>1.20.71：按用户要求恢复 1.12.1 及更早的<b>倒置摆法</b>——信标压在金字塔顶上，
	 * 贴着信标的是 9×9，往下 7×7 / 5×5 / 3×3（下尖上宽）。1.12.2 曾把它「改正」成原版正放，
	 * 那不是用户要的；绑定 key、信标域锚点仍以信标本体坐标 pos 为准。
	 */
	public static boolean placeFull(ServerWorld world, BlockPos pos) {
		if (!world.getBlockState(pos).isAir() && !world.getBlockState(pos).isReplaceable()) {
			return false;
		}
		// 先验空间：倒置金字塔（贴信标 9x9 / 7x7 / 5x5 / 3x3）
		for (int layer = 1; layer <= 4; layer++) {
			int half = 5 - layer;
			int y = pos.getY() - layer;
			for (int dx = -half; dx <= half; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					BlockPos p = new BlockPos(pos.getX() + dx, y, pos.getZ() + dz);
					if (!world.getBlockState(p).isAir() && !world.getBlockState(p).isReplaceable()
							&& !world.getBlockState(p).isOf(Blocks.IRON_BLOCK)) {
						return false;
					}
				}
			}
		}
		for (int layer = 1; layer <= 4; layer++) {
			int half = 5 - layer;
			int y = pos.getY() - layer;
			for (int dx = -half; dx <= half; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					world.setBlockState(new BlockPos(pos.getX() + dx, y, pos.getZ() + dz),
							Blocks.IRON_BLOCK.getDefaultState());
				}
			}
		}
		world.setBlockState(pos, Blocks.BEACON.getDefaultState());
		if (world.getBlockEntity(pos) instanceof BeaconBlockEntity beacon) {
			beacon.setCustomName(Text.translatable("block.existence_or_nothingness.god_beacon"));
		}
		GodStore.bind(key(world, pos));
		return true;
	}

	/** 右键信标：绑定 / 解绑。 */
	public static void toggleBind(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
		String key = key(world, pos);
		if (GodStore.bound().contains(key)) {
			GodStore.unbind(key);
			player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.unbind")
					.formatted(Formatting.GRAY), true);
		} else {
			GodStore.bind(key);
			player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.bind")
					.formatted(Formatting.GOLD), true);
		}
	}

	/** 归来：传送到最近的绑定信标；一座都没有就在出生点立一座。 */
	public static void respawn(ServerPlayerEntity player) {
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		Point point = respawnPoint(server, player);
		player.teleport(point.world, point.pos.getX() + 0.5, point.pos.getY(),
				point.pos.getZ() + 0.5, player.getYaw(), player.getPitch());
	}

	/**
	 * 这座碑还在不在。
	 *
	 * <p>只查<b>已加载</b>的区块：绑定信标可以跨维度、数量也不封顶，
	 * 为了「校验」去读冷区块，等于把那一整块同步生成出来。没加载就当它还在
	 * ——没加载的区块里的方块不可能被人拆掉。
	 */
	static boolean isBeaconStillThere(ServerWorld world, BlockPos pos) {
		var chunk = world.getChunkManager().getWorldChunk(pos.getX() >> 4, pos.getZ() >> 4, false);
		if (chunk == null) {
			return true;
		}
		return chunk.getBlockState(pos).getBlock() instanceof net.minecraft.block.BeaconBlock;
	}

	public static Point respawnPoint(MinecraftServer server, ServerPlayerEntity god) {
		Point best = null;
		double bestDistance = Double.MAX_VALUE;
		// 异维度信标单独记：跨维度的方块坐标平方距离没有意义，同维度有候选时绝不让
		// 异维度信标凭一个巨大 / 偶然的数值「更近」。同维度一座都没有时才退回异维度，
		// 保留跨维度归来能力。
		Point bestOtherDim = null;
		double bestOtherDimDistance = Double.MAX_VALUE;
		for (String key : GodStore.bound()) {
			BlockPos pos = parsePos(key);
			if (pos == null) {
				continue;
			}
			ServerWorld world = worldOf(server, parseDim(key));
			if (world == null || !isBeaconStillThere(world, pos)) {
				continue;
			}
			boolean sameDimension = god != null && world == god.getWorld();
			double distance = god == null ? 0 : god.getBlockPos().getSquaredDistance(pos);
			if (sameDimension) {
				if (distance < bestDistance) {
					bestDistance = distance;
					best = new Point(world, pos.up());
				}
			} else if (distance < bestOtherDimDistance) {
				bestOtherDimDistance = distance;
				bestOtherDim = new Point(world, pos.up());
			}
		}
		if (best != null) {
			return best;
		}
		if (bestOtherDim != null) {
			return bestOtherDim;
		}
		ServerWorld overworld = server.getOverworld();
		BlockPos spawn = overworld.getSpawnPos();
		for (int i = 0; i < 8; i++) {
			BlockPos candidate = spawn.add(0, i + 1, 0);
			if (placeFull(overworld, candidate)) {
				return new Point(overworld, candidate.up());
			}
		}
		return new Point(overworld, spawn.up());
	}

	private static ServerWorld worldOf(MinecraftServer server, String dim) {
		for (ServerWorld world : server.getWorlds()) {
			if (world.getRegistryKey().getValue().toString().equals(dim)) {
				return world;
			}
		}
		return null;
	}

	public record Point(ServerWorld world, BlockPos pos) {
	}
}
