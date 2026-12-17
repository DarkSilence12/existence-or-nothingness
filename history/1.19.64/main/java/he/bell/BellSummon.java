package he.bell;

import com.google.gson.JsonObject;
import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.util.GhostUtils;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;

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
				SoulBellState.removeSummon(entity.getUuid());
			}
		});
	}

	// ------------------------------------------------------------------
	// 查询
	// ------------------------------------------------------------------

	/** 召唤上限：1 + 最大灵异强度 / 3000（向下取整）。 */
	public static int cap(ServerPlayerEntity player) {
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
			Entity entity = find(server, uuidOf(record));
			if (entity == null || (!entity.isRemoved() && entity.isAlive())) {
				count++;
			}
		}
		return count;
	}

	public static int count(ServerPlayerEntity player) {
		return player == null ? 0 : SoulBellState.summons(player.getUuid()).size();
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
	public static boolean trySummon(ServerPlayerEntity player, ItemStack bell) {
		TameableItemAPI tameable = ExistenceOrNothingness.tameable();
		if (player == null || tameable == null) {
			return false;
		}
		ItemStack offhand = player.getOffHandStack();
		if (BellSnapshot.isPeak(offhand)) {
			player.sendMessage(Text.translatable(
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
			player.sendMessage(Text.translatable(MSG + ".tamed", name), true);
			return true;
		}
		if (BellEnergy.get(bell) < ENERGY_COST) {
			player.sendMessage(Text.translatable(MSG + ".no_energy", ENERGY_COST), true);
			return true;
		}

		// 先建实体：没有实体映射的鬼不消耗东西
		GhostEntity ghost = GhostUtils.createGhostEntityByType(type, player.getWorld());
		if (ghost == null) {
			player.sendMessage(Text.translatable(MSG + ".no_response"), true);
			return true;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			ghost.discard();
			return true;
		}

		ServerWorld world = (ServerWorld) player.getWorld();
		double yaw = Math.toRadians(player.getYaw());
		double dx = -Math.sin(yaw);
		double dz = Math.cos(yaw);
		ghost.refreshPositionAndAngles(
				player.getX() + dx * 2.0,
				player.getY(),
				player.getZ() + dz * 2.0,
				player.getYaw(),
				0.0F);
		// 驾驭物放出来的是野生鬼，但要长期留在世界里
		ghost.setPersistent();
		if (!world.spawnEntity(ghost)) {
			ghost.discard();
			player.sendMessage(Text.translatable(MSG + ".no_response"), true);
			return true;
		}

		// 落地成功后再腾位置：满了就消散最早放出的那只
		makeRoom(server, player);

		// 鬼会自己重开鬼域：生成后立刻关，之后每 2 秒复查
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api != null) {
			api.disableGhostDomain(ghost);
		}
		SoulBellState.addSummon(player.getUuid(), ghost.getUuid(), type);

		BellEnergy.consume(bell, ENERGY_COST);
		offhand.decrement(1);

		world.playSound(null, ghost.getX(), ghost.getY(), ghost.getZ(),
				SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.9F, 1.35F);
		world.spawnParticles(ParticleTypes.SOUL,
				ghost.getX(), ghost.getY() + 1.0, ghost.getZ(),
				24, 0.5, 0.8, 0.5, 0.02);
		player.sendMessage(Text.translatable(MSG + ".summoned",
				name, count(server, player.getUuid()), cap(player)), true);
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
				Entity entity = find(server, uuidOf(record));
				if (entity instanceof GhostEntity ghost && !ghost.isRemoved()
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
	public static void makeRoom(MinecraftServer server, ServerPlayerEntity player) {
		List<JsonObject> list = SoulBellState.summons(player.getUuid());
		boolean changed = prune(server, list);
		int cap = cap(player);
		boolean evicted = false;
		while (count(server, player.getUuid()) >= cap) {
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
				Entity entity = find(server, uuidOf(oldest));
				if (entity instanceof GhostEntity ghost && !ghost.isRemoved()) {
					burst(ghost);
					ghost.discard();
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
			player.sendMessage(Text.translatable(MSG + ".evicted"), false);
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
			Entity entity = find(server, id);
			return entity != null && (entity.isRemoved() || !entity.isAlive());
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

	public static Entity find(MinecraftServer server, UUID id) {
		if (server == null || id == null) {
			return null;
		}
		for (ServerWorld world : server.getWorlds()) {
			Entity entity = world.getEntity(id);
			if (entity != null) {
				return entity;
			}
		}
		return null;
	}

	private static void burst(GhostEntity ghost) {
		if (ghost.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(ParticleTypes.SOUL,
					ghost.getX(), ghost.getY() + 1.0, ghost.getZ(),
					20, 0.4, 0.7, 0.4, 0.02);
			world.playSound(null, ghost.getX(), ghost.getY(), ghost.getZ(),
					SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.7F, 0.7F);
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
