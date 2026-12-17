package he.god;

import net.minecraft.class_124;
import net.minecraft.class_1937;
import net.minecraft.class_2246;
import net.minecraft.class_2338;
import net.minecraft.class_2561;
import net.minecraft.class_2580;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;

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
	public static String key(class_1937 world, class_2338 pos) {
		return world.method_27983().method_29177() + "|" + pos.method_10263() + "|" + pos.method_10264() + "|" + pos.method_10260();
	}

	public static class_2338 parsePos(String key) {
		try {
			String[] parts = key.split("\\|");
			if (parts.length != 4) {
				return null;
			}
			return new class_2338(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]),
					Integer.parseInt(parts[3]));
		} catch (RuntimeException t) {
			return null;
		}
	}

	public static String parseDim(String key) {
		int index = key.indexOf('|');
		return index < 0 ? "" : key.substring(0, index);
	}

	/** 在目标位置造一座满级信标（4 层金字塔 + 信标），不动已有方块。 */
	public static boolean placeFull(class_3218 world, class_2338 pos) {
		if (!world.method_8320(pos).method_26215() && !world.method_8320(pos).method_45474()) {
			return false;
		}
		// 先验空间：金字塔 + 信标（原版：3x3 / 5x5 / 7x7 / 9x9，最底下最大）
		for (int layer = 1; layer <= 4; layer++) {
			int half = layer;
			int y = pos.method_10264() - layer;
			for (int dx = -half; dx <= half; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					class_2338 p = new class_2338(pos.method_10263() + dx, y, pos.method_10260() + dz);
					if (!world.method_8320(p).method_26215() && !world.method_8320(p).method_45474()
							&& !world.method_8320(p).method_27852(class_2246.field_10085)) {
						return false;
					}
				}
			}
		}
		for (int layer = 1; layer <= 4; layer++) {
			int half = layer;
			int y = pos.method_10264() - layer;
			for (int dx = -half; dx <= half; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					world.method_8501(new class_2338(pos.method_10263() + dx, y, pos.method_10260() + dz),
							class_2246.field_10085.method_9564());
				}
			}
		}
		world.method_8501(pos, class_2246.field_10327.method_9564());
		if (world.method_8321(pos) instanceof class_2580 beacon) {
			beacon.method_10936(class_2561.method_43471("block.existence_or_nothingness.god_beacon"));
		}
		GodStore.bind(key(world, pos));
		return true;
	}

	/** 右键信标：绑定 / 解绑。 */
	public static void toggleBind(class_3222 player, class_3218 world, class_2338 pos) {
		String key = key(world, pos);
		if (GodStore.bound().contains(key)) {
			GodStore.unbind(key);
			player.method_7353(class_2561.method_43471("msg.existence_or_nothingness.god.unbind")
					.method_27692(class_124.field_1080), true);
		} else {
			GodStore.bind(key);
			player.method_7353(class_2561.method_43471("msg.existence_or_nothingness.god.bind")
					.method_27692(class_124.field_1065), true);
		}
	}

	/** 归来点：最近的一座；没有就回世界出生点。 */
	public static class_3218 respawnWorld(MinecraftServer server) {
		return server.method_30002();
	}

	/** 归来：传送到最近的绑定信标；一座都没有就在出生点立一座。 */
	public static void respawn(class_3222 player) {
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return;
		}
		Point point = respawnPoint(server, player);
		player.method_14251(point.world, point.pos.method_10263() + 0.5, point.pos.method_10264(),
				point.pos.method_10260() + 0.5, player.method_36454(), player.method_36455());
	}

	/**
	 * 这座碑还在不在。
	 *
	 * <p>只查<b>已加载</b>的区块：绑定信标可以跨维度、数量也不封顶，
	 * 为了「校验」去读冷区块，等于把那一整块同步生成出来。没加载就当它还在
	 * ——没加载的区块里的方块不可能被人拆掉。
	 */
	private static boolean isBeaconStillThere(class_3218 world, class_2338 pos) {
		var chunk = world.method_14178().method_12126(pos.method_10263() >> 4, pos.method_10260() >> 4, false);
		if (chunk == null) {
			return true;
		}
		return chunk.method_8320(pos).method_26204() instanceof net.minecraft.class_2238;
	}

	public static Point respawnPoint(MinecraftServer server, class_3222 god) {
		Point best = null;
		double bestDistance = Double.MAX_VALUE;
		for (String key : GodStore.bound()) {
			class_2338 pos = parsePos(key);
			if (pos == null) {
				continue;
			}
			class_3218 world = worldOf(server, parseDim(key));
			if (world == null || !isBeaconStillThere(world, pos)) {
				continue;
			}
			double distance = god == null ? 0 : god.method_24515().method_10262(pos);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = new Point(world, pos.method_10084());
			}
		}
		if (best != null) {
			return best;
		}
		class_3218 overworld = server.method_30002();
		class_2338 spawn = overworld.method_43126();
		for (int i = 0; i < 8; i++) {
			class_2338 candidate = spawn.method_10069(0, i + 1, 0);
			if (placeFull(overworld, candidate)) {
				return new Point(overworld, candidate.method_10084());
			}
		}
		return new Point(overworld, spawn.method_10084());
	}

	private static class_3218 worldOf(MinecraftServer server, String dim) {
		for (class_3218 world : server.method_3738()) {
			if (world.method_27983().method_29177().toString().equals(dim)) {
				return world;
			}
		}
		return null;
	}

	public static class_2338 respawnPos(MinecraftServer server) {
		class_3222 god = GodRoute.godPlayer(server);
		return respawnPoint(server, god).pos;
	}

	public record Point(class_3218 world, class_2338 pos) {
	}

	public static String describe(String key) {
		class_2338 pos = parsePos(key);
		if (pos == null) {
			return key;
		}
		String dim = parseDim(key);
		dim = dim.substring(dim.indexOf(':') + 1);
		return dim + " " + pos.method_10263() + " " + pos.method_10264() + " " + pos.method_10260();
	}

	public static String displayName(String key) {
		return class_7923.field_41175.method_10221(class_2246.field_10327) + " " + describe(key);
	}
}
