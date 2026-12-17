package he.bell;

import com.google.gson.JsonObject;
import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.util.GhostUtils;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.class_1297;
import net.minecraft.class_1799;
import net.minecraft.class_2398;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.server.MinecraftServer;
import java.util.List;
import java.util.UUID;

/**
 * 驾驭物招鬼。
 *
 * <p>铃拿在主手、副手持任意厉鬼驾驭物，右键摇铃：消耗 1 个驾驭物 + 2 点铃魂，
 * 在面前放出这只鬼的<b>野生本体</b>。招来的鬼不认主、会攻击玩家，掉落在本体规则内。
 *
 * <p>约束：
 * <ul>
 *   <li>已经驾驭同类型鬼时拒绝——“你已驾驭它，它不会回应”；</li>
 *   <li>没有实体映射的鬼拒绝，且不消耗任何东西；</li>
 *   <li>召唤上限 {@code 1 + 最大灵异强度 / 3000}（向下取整），超出时最早放出的鬼消散；</li>
 *   <li>生成后立刻关闭鬼域，并每 2 秒复查一次（鬼会自己重开）。</li>
 * </ul>
 *
 * <p>本步只统计“铃放出来的鬼”；照片残响在下一步接入时共用同一份召唤记录。
 *
 * @author 长河
 * @license MIT
 */
public final class BellSummon {

	/** 招鬼消耗的铃魂。 */
	public static final int ENERGY_COST = 2;

	/** 每多少点最大灵异强度多一个召唤位。 */
	public static final int SPIRIT_PER_SLOT = 3000;

	private static final String MSG = "msg.existence_or_nothingness.bell.summon";

	private BellSummon() {
	}

	public static void init() {
		// 放出来的鬼死了：立刻腾出召唤位，否则记录会一直占着上限
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof GhostEntity) {
				SoulBellState.removeSummon(entity.method_5667());
			}
		});
	}

	// ------------------------------------------------------------------
	// 查询
	// ------------------------------------------------------------------

	/** 召唤上限：1 + 最大灵异强度 / 3000（向下取整）。 */
	public static int cap(class_3222 player) {
		if (player == null) {
			return 1;
		}
		float max = Math.max(0.0F, PlayerEvents.getMaxSpirit(player));
		return 1 + (int) (max / SPIRIT_PER_SLOT);
	}

	/** 当前占用的召唤位；找不到实体的记录按“还活着”算（可能在未加载区块）。 */
	public static int count(MinecraftServer server, UUID player) {
		if (server == null || player == null) {
			return 0;
		}
		int count = 0;
		for (JsonObject record : SoulBellState.summons(player)) {
			if (isPendingReturn(record)) {
				// 已下线、等上线送回：残响已经不在了，不占召唤位
				continue;
			}
			class_1297 entity = find(server, uuidOf(record));
			if (entity == null || (!entity.method_31481() && entity.method_5805())) {
				count++;
			}
		}
		return count;
	}

	public static int count(class_3222 player) {
		return player == null ? 0 : SoulBellState.summons(player.method_5667()).size();
	}

	// ------------------------------------------------------------------
	// 招鬼
	// ------------------------------------------------------------------

	/**
	 * 尝试用副手的驾驭物招鬼。
	 *
	 * @return {@code true} 表示这次右键已经被“招鬼”处理（无论成功失败），不要再走念头；
	 *         {@code false} 表示副手不是驾驭物，交给念头逻辑
	 */
	public static boolean trySummon(class_3222 player, class_1799 bell) {
		TameableItemAPI tameable = ExistenceOrNothingness.tameable();
		if (player == null || tameable == null) {
			return false;
		}
		class_1799 offhand = player.method_6079();
		if (BellSnapshot.isPeak(offhand)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.body.peak_item"), true);
			return true;
		}
		// 碎片不是完整的驾驭物，不参与招鬼
		if (com.xie.smfs.item.BaseGhostEyeItem.isShard(offhand)) {
			return false;
		}
		String type = tameable.getGhostType(offhand);
		if (type == null || type.isEmpty()) {
			return false;
		}

		String name = GhostUtils.getGhostDisplayName(type);
		if (name == null || name.isEmpty()) {
			name = type;
		}

		if (tameable.hasTamedGhost(player, type)) {
			player.method_7353(class_2561.method_43469(MSG + ".tamed", name), true);
			return true;
		}
		if (BellEnergy.get(bell) < ENERGY_COST) {
			player.method_7353(class_2561.method_43469(MSG + ".no_energy", ENERGY_COST), true);
			return true;
		}

		// 先建实体：没有实体映射的鬼不消耗东西
		GhostEntity ghost = GhostUtils.createGhostEntityByType(type, player.method_37908());
		if (ghost == null) {
			player.method_7353(class_2561.method_43471(MSG + ".no_response"), true);
			return true;
		}
		MinecraftServer server = player.method_5682();
		if (server == null) {
			ghost.method_31472();
			return true;
		}

		class_3218 world = (class_3218) player.method_37908();
		double yaw = Math.toRadians(player.method_36454());
		double dx = -Math.sin(yaw);
		double dz = Math.cos(yaw);
		ghost.method_5808(
				player.method_23317() + dx * 2.0,
				player.method_23318(),
				player.method_23321() + dz * 2.0,
				player.method_36454(),
				0.0F);
		// 驾驭物放出来的是野生鬼，但要长期留在世界里
		ghost.method_5971();
		if (!world.method_8649(ghost)) {
			ghost.method_31472();
			player.method_7353(class_2561.method_43471(MSG + ".no_response"), true);
			return true;
		}

		// 落地成功后再腾位置：满了就消散最早放出的那只
		makeRoom(server, player);

		// 鬼会自己重开鬼域：生成后立刻关，之后每 2 秒复查
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api != null) {
			api.disableGhostDomain(ghost);
		}
		SoulBellState.addSummon(player.method_5667(), ghost.method_5667(), type);

		BellEnergy.consume(bell, ENERGY_COST);
		offhand.method_7934(1);

		world.method_43128(null, ghost.method_23317(), ghost.method_23318(), ghost.method_23321(),
				class_3417.field_19167, class_3419.field_15248, 0.9F, 1.35F);
		world.method_14199(class_2398.field_23114,
				ghost.method_23317(), ghost.method_23318() + 1.0, ghost.method_23321(),
				24, 0.5, 0.8, 0.5, 0.02);
		player.method_7353(class_2561.method_43469(MSG + ".summoned",
				name, count(server, player.method_5667()), cap(player)), true);
		return true;
	}

	// ------------------------------------------------------------------
	// 每 2 秒
	// ------------------------------------------------------------------

	public static void tick(MinecraftServer server) {
		GhostAPI api = ExistenceOrNothingness.ghost();
		boolean changed = false;
		for (List<JsonObject> list : SoulBellState.summonsView().values()) {
			for (JsonObject record : list) {
				class_1297 entity = find(server, uuidOf(record));
				if (entity instanceof GhostEntity ghost && !ghost.method_31481()
						&& api != null && api.hasGhostDomain(ghost)) {
					api.disableGhostDomain(ghost);
				}
			}
			changed |= prune(server, list);
		}
		if (changed) {
			SoulBellState.save();
		}
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 上限满了就消散最早放出的那只（鬼或残响）。 */
	public static void makeRoom(MinecraftServer server, class_3222 player) {
		List<JsonObject> list = SoulBellState.summons(player.method_5667());
		boolean changed = prune(server, list);
		int cap = cap(player);
		boolean evicted = false;
		while (count(server, player.method_5667()) >= cap) {
			JsonObject oldest = null;
			long oldestBorn = Long.MAX_VALUE;
			for (JsonObject record : list) {
				if (isPendingReturn(record)) {
					continue;
				}
				long born = bornOf(record);
				if (oldest == null || born < oldestBorn) {
					oldest = record;
					oldestBorn = born;
				}
			}
			if (oldest == null) {
				break;
			}
			String kind = oldest.has("kind") ? oldest.get("kind").getAsString() : "ghost";
			if ("echo".equals(kind)) {
				// 残响：可能正被本尊“进入”，要先把他送回去再删
				BellEcho.evict(server, oldest);
				if (isPendingReturn(oldest)) {
					// 本尊不在线，记录留着等上线送回；它已经不占召唤位
					continue;
				}
			} else {
				class_1297 entity = find(server, uuidOf(oldest));
				if (entity instanceof GhostEntity ghost && !ghost.method_31481()) {
					burst(ghost);
					ghost.method_31472();
				}
			}
			list.remove(oldest);
			changed = true;
			evicted = true;
		}
		if (changed) {
			SoulBellState.save();
		}
		if (evicted) {
			player.method_7353(class_2561.method_43471(MSG + ".evicted"), false);
		}
	}

	/** 清掉已经死掉/被移除的记录；找不到实体的（未加载区块）保留。 */
	private static boolean prune(MinecraftServer server, List<JsonObject> list) {
		return list.removeIf(record -> {
			// 已进入残响的记录：残响实体已经移除，但人还在里面，不能删
			if (record.has("entered") && record.get("entered").getAsBoolean()) {
				return false;
			}
			UUID id = uuidOf(record);
			if (id == null) {
				return true;
			}
			class_1297 entity = find(server, id);
			return entity != null && (entity.method_31481() || !entity.method_5805());
		});
	}

	private static boolean isPendingReturn(JsonObject record) {
		try {
			return record != null && record.has("pendingReturn")
					&& record.get("pendingReturn").getAsBoolean();
		} catch (Throwable ignored) {
			return false;
		}
	}

	public static class_1297 find(MinecraftServer server, UUID id) {
		if (server == null || id == null) {
			return null;
		}
		for (class_3218 world : server.method_3738()) {
			class_1297 entity = world.method_14190(id);
			if (entity != null) {
				return entity;
			}
		}
		return null;
	}

	private static void burst(GhostEntity ghost) {
		if (ghost.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_23114,
					ghost.method_23317(), ghost.method_23318() + 1.0, ghost.method_23321(),
					20, 0.4, 0.7, 0.4, 0.02);
			world.method_43128(null, ghost.method_23317(), ghost.method_23318(), ghost.method_23321(),
					class_3417.field_19167, class_3419.field_15248, 0.7F, 0.7F);
		}
	}

	private static UUID uuidOf(JsonObject record) {
		try {
			return record != null && record.has("uuid")
					? UUID.fromString(record.get("uuid").getAsString())
					: null;
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static long bornOf(JsonObject record) {
		try {
			return record != null && record.has("born") ? record.get("born").getAsLong() : Long.MAX_VALUE;
		} catch (Throwable ignored) {
			return Long.MAX_VALUE;
		}
	}
}
