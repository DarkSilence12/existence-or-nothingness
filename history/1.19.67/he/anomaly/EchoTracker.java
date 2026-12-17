package he.anomaly;

import com.xie.smfs.item.PhotoItem;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.network.ModNetworking;
import he.skill.WuwoRealm;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 虚影追踪：手里拿着写有失踪者名字的灵异照片，就把那个虚影的位置指给你。
 *
 * <h2>为什么要这个</h2>
 * 异类（或普通死档者）丢自我之后会被送进无我之境，主世界只留下一个
 * {@link EchoEntity 虚影}。救援的人知道「要找虚影」，但虚影不会动、不会喊、
 * 也没有粒子，出了事的地点稍微偏一点就找不着了。
 *
 * <p>所以这里把 {@link WuwoRealm.Lost 死档点记录}（本来就存着维度 + 坐标）
 * 直接下发给照片持有人：
 * <ul>
 *   <li>照片在<b>主手或副手</b>都算，名字要去掉颜色代码后完全对上；</li>
 *   <li>坐标来自死档点记录，所以<b>区块没加载也能指路</b>，不依赖实体；</li>
 *   <li>如果虚影实体正好在加载区块里，连实体 id 一起发下去，
 *       客户端就能给它描一圈紫色轮廓（见 {@code EchoTrackerClient}）。</li>
 * </ul>
 *
 * <p>只在状态变化时发包，不按 tick 刷屏。
 *
 * @author 长河
 * @license MIT
 */
public final class EchoTracker {

	/** 每 20 tick 对一次账就够：坐标不会动，只有「照片拿起 / 放下」会变。 */
	private static final int INTERVAL = 20;

	/** 找虚影实体时以死档点为中心扫这个半径（区块加载了才有结果）。 */
	private static final double SCAN_RADIUS = 8.0;

	/** 已经发过追踪的玩家：uuid -> 上次下发的目标。 */
	private static final Map<UUID, Target> SENT = new HashMap<>();

	private EchoTracker() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(EchoTracker::tick);
		// 玩家重登后客户端是空的，必须把「已发过」的记录清掉，否则不会再补发
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				SENT.remove(handler.getPlayer().getUuid()));
		ExistenceOrNothingness.LOGGER.info("[{}] 虚影追踪已挂载（照片在手 → 指路 + 描边）",
				ExistenceOrNothingness.MOD_ID);
	}

	private static void tick(MinecraftServer server) {
		if (server == null || server.getTicks() % INTERVAL != 0) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			try {
				update(server, player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 虚影追踪出错（{}）",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
		}
	}

	private static void update(MinecraftServer server, ServerPlayerEntity player) {
		String name = heldPhotoName(player);
		if (name == null) {
			forget(player);
			return;
		}
		UUID lostId = findLost(name);
		if (lostId == null) {
			forget(player);
			return;
		}
		WuwoRealm.Lost lost = WuwoRealm.lostOf(lostId);
		if (lost == null) {
			forget(player);
			return;
		}
		BlockPos spot = new BlockPos(lost.x, lost.y, lost.z);
		int echoId = findEchoId(server, lost, name);
		Target target = new Target(lost.dimension.getValue().toString(), spot, echoId, lost.name);
		Target previous = SENT.get(player.getUuid());
		if (target.equals(previous)) {
			return;
		}
		SENT.put(player.getUuid(), target);
		ModNetworking.sendEchoTrack(player, target.dimensionId, target.spot, target.echoId, target.name);
		ExistenceOrNothingness.LOGGER.info("[{}] 虚影追踪：{} 拿起了 {} 的照片 → {} @ {}（虚影实体 {}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), target.name,
				target.dimensionId, target.spot, target.echoId < 0 ? "未加载" : target.echoId);
	}

	/** 收起追踪；没发过就不发，避免每秒一个空包。 */
	private static void forget(ServerPlayerEntity player) {
		if (SENT.remove(player.getUuid()) != null) {
			ModNetworking.clearEchoTrack(player);
			ExistenceOrNothingness.LOGGER.info("[{}] 虚影追踪：{} 收起",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
		}
	}

	/** 主手 / 副手，先主手。名字去掉颜色代码并 trim。 */
	private static String heldPhotoName(ServerPlayerEntity player) {
		String name = photoName(player.getMainHandStack());
		if (name == null) {
			name = photoName(player.getOffHandStack());
		}
		return name;
	}

	private static String photoName(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !PhotoItem.isNamedPhoto(stack)) {
			return null;
		}
		String name = stack.getName().getString();
		if (name == null) {
			return null;
		}
		name = name.replaceAll("§.", "").trim();
		return name.isEmpty() ? null : name;
	}

	/**
	 * 按名字找死档记录。
	 *
	 * <p>跳过「已经开门、正在救援」的那一条：那时虚影已经被
	 * {@code WuwoRealmRescue} 收掉了，再指过去只会指向一个空坐标。
	 */
	private static UUID findLost(String name) {
		for (Map.Entry<UUID, WuwoRealm.Lost> entry : WuwoRealm.allLost().entrySet()) {
			WuwoRealm.Lost lost = entry.getValue();
			if (lost == null || lost.name == null) {
				continue;
			}
			if (lost.name == null
					|| !lost.name.replaceAll("§.", "").trim().equalsIgnoreCase(name)) {
				continue;
			}
			if (WuwoRealmRescue.isOpening(entry.getKey())) {
				continue;
			}
			return entry.getKey();
		}
		return null;
	}

	/**
	 * 虚影实体 id；区块没加载 / 实体已经没了就返回 -1。
	 *
	 * <p>只认「站着不动的虚影」：无我之境里的拦路残影已经是独立的
	 * {@link com.xie.smfs.entity.GhostEntity}，不在 {@link EchoEntity} 类型里，
	 * 所以这里扫到的都是死档点投影 / 意识残响。
	 */
	private static int findEchoId(MinecraftServer server, WuwoRealm.Lost lost, String name) {
		ServerWorld world = server.getWorld(lost.dimension);
		if (world == null) {
			return -1;
		}
		Box box = new Box(lost.x, lost.y, lost.z,
				lost.x + 1, lost.y + 1, lost.z + 1).expand(SCAN_RADIUS);
		List<EchoEntity> found = world.getEntitiesByClass(EchoEntity.class, box,
				echo -> echo.getTargetName() != null
						&& echo.getTargetName().equalsIgnoreCase(name)
						&& !he.entity.EchoEntity.isMemoryReplay(echo));
		if (found.isEmpty()) {
			return -1;
		}
		Entity echo = found.get(0);
		return echo == null || echo.isRemoved() ? -1 : echo.getId();
	}

	/** 上次下发的目标；坐标 / 实体 id / 维度任一变化才重发。 */
	private record Target(String dimensionId, BlockPos spot, int echoId, String name) {
	}
}
