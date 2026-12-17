package he.spawn;

import com.xie.smfs.Smfs;
import com.xie.smfs.block.GhostCoffinBlock;
import com.xie.smfs.block.entity.GhostCoffinBlockEntity;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.registry.ModBlocks;
import he.ExistenceOrNothingness;
import he.config.AddonConfig;
import he.registry.ModEntities;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.class_124;
import net.minecraft.class_1297;
import net.minecraft.class_1299;
import net.minecraft.class_1937;
import net.minecraft.class_2338;
import net.minecraft.class_2378;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_2586;
import net.minecraft.class_2680;
import net.minecraft.class_2791;
import net.minecraft.class_2806;
import net.minecraft.class_2818;
import net.minecraft.class_2960;
import net.minecraft.class_3195;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3341;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_3443;
import net.minecraft.class_3449;
import net.minecraft.class_5321;
import net.minecraft.class_7924;
import net.minecraft.server.MinecraftServer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 四鬼的地点刷新。
 *
 * <h2>结构：第一次加载时判一次，不是按天刷</h2>
 * 六个结构（富仁商场 / 凯撒大酒店 / 中药铺 / 墓地 / 古宅 / 学校）在<b>第一次加载</b>时
 * 判定一次：
 * <ul>
 *   <li>四只鬼各自 30%，四只都没中时<b>保底 1 只</b>（每个遗迹至少有一只）；</li>
 *   <li>主世界天数门槛：无视 10 / 无闻 10 / 无念 15 / 无形 15；</li>
 *   <li>判完就把 {@code 结构ID@起始区块} 记进 {@link StructureHauntState}，
 *       区块卸载重载、服务器重启、玩家反复进出都不会再判；</li>
 *   <li>优先找结构范围内已加载区块里的空黑棺，把鬼写进棺材，开棺才放鬼；</li>
 *   <li>没有空棺就在结构碎片里找一个合法落脚点直接生成。</li>
 * </ul>
 *
 * <p><b>判定不在 {@code CHUNK_LOAD} 回调里直接跑。</b>那里区块还在加载，做世界读写 /
 * 生成会把服务器线程卡死（富仁商场首次判定时整机无响应，日志停在判定前一行）。
 * 现在回调里只记账入队，下一 tick 在 {@link #drainPending} 里判。
 *
 * <h2>灵异之地</h2>
 * 没有结构，按间隔随机刷：每 {@code spawnInterval} tick，随机挑一个在灵异之地的玩家，
 * 四只鬼各自 30% 在附近 8~24 格生成；不设天数门槛。
 *
 * <p>不再走本体的 {@code GhostSpawnAPI}：困难模式会跳过概率判定，
 * 本体的鬼门还会拆 {@code getSpawnedGhostTypes()} 的配置表。
 * 本体的鬼类型判定由 {@code AddonGhostTypeMixin} 单独负责。
 *
 * @author 长河
 * @license MIT
 */
public final class HauntSpawner {

	private static final Random RANDOM = new Random();

	/** 等着判的结构：CHUNK_LOAD 里只入队，下一 tick 才真正判。 */
	private static final ConcurrentLinkedQueue<Pending> PENDING = new ConcurrentLinkedQueue<>();

	/** 每 tick 最多判几个结构，几个结构同 tick 加载时把压力摊开。 */
	private static final int MAX_JUDGMENTS_PER_TICK = 2;

	private static final List<Site> SITES = List.of(
			new Site("furen_mall", "富仁商场"),
			new Site("caesar_hotel", "凯撒大酒店"),
			new Site("chinese_medicine_shop", "中药铺"),
			new Site("graveyard", "墓地"),
			new Site("ancient_house", "古宅"),
			new Site("school", "学校"));

	private static final Map<class_2960, Site> SITE_BY_ID = buildSiteMap();

	private HauntSpawner() {
	}

	public static void init() {
		StructureHauntState.init();
		ServerChunkEvents.CHUNK_LOAD.register(HauntSpawner::onChunkLoad);
		ServerTickEvents.END_WORLD_TICK.register(HauntSpawner::onWorldTick);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 四鬼结构刷新已挂载（首次加载判一次 / 各自 30% / 每个遗迹保底 1 只；主世界 10/10/15/15 天）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 结构首次加载
	// ------------------------------------------------------------------

	private static void onChunkLoad(class_3218 world, class_2818 chunk) {
		if (!AddonConfig.enabled()) {
			return;
		}
		Map<class_3195, class_3449> starts;
		try {
			starts = chunk.method_12016();
		} catch (Throwable t) {
			return;
		}
		if (starts == null || starts.isEmpty()) {
			return;
		}
		class_2378<class_3195> registry;
		try {
			registry = world.method_30349().method_30530(class_7924.field_41246);
		} catch (Throwable t) {
			return;
		}
		for (Map.Entry<class_3195, class_3449> entry : starts.entrySet()) {
			try {
				class_3449 start = entry.getValue();
				if (start == null || !start.method_16657()) {
					continue;
				}
				class_2960 id = registry.method_10221(entry.getKey());
				Site site = id == null ? null : SITE_BY_ID.get(id);
				if (site == null) {
					continue;
				}
				String key = id + "@" + start.method_34000().field_9181 + "," + start.method_34000().field_9180;
				if (StructureHauntState.processed(key)) {
					continue;
				}
				// 先记账再入队：判失败也不会因为区块重载反复重试。
				// 但这里**不做**世界读写 / 生成——CHUNK_LOAD 里干这些会把服务器线程卡死。
				StructureHauntState.markProcessed(key);
				PENDING.add(new Pending(world, site, start, key));
			} catch (Throwable t) {
				// 单个结构异常不能拖垮区块加载
				ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新入队异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
	}

	private static void processStructure(class_3218 world, Site site,
										 class_3449 start, String key) {
		int chance = AddonConfig.spawnChance();
		if (chance <= 0) {
			ExistenceOrNothingness.LOGGER.info("[{}] 结构 {} 判定：没有厉鬼（刷新概率为 0）",
					ExistenceOrNothingness.MOD_ID, key);
			return;
		}
		List<GhostKind> hits = new ArrayList<>(2);
		for (GhostKind kind : GhostKind.values()) {
			// 虚无异类存在后，五只鬼不再刷新
			if ((he.anomaly.WuwoAnomaly.isLocked(kind.id) || he.god.GodStore.eraEnded())) {
				continue;
			}
			// 遗迹里不看天数：四只都可以出
			if (RANDOM.nextInt(100) < chance) {
				hits.add(kind);
			}
		}
		// 保底：四只都没中也至少放一只，遗迹不能空着
		boolean guaranteed = false;
		if (hits.isEmpty()) {
			GhostKind[] all = GhostKind.values();
			hits.add(all[RANDOM.nextInt(all.length)]);
			guaranteed = true;
		}

		List<class_2338> coffins = findLoadedCoffins(world, start.method_14969());
		for (GhostKind kind : hits) {
			boolean placed = false;
			while (!coffins.isEmpty()) {
				class_2338 coffin = coffins.remove(0);
				if (markCoffin(world, coffin, kind.type)) {
					placed = true;
					break;
				}
			}
			if (!placed) {
				spawnInStructure(world, start, kind.type, kind.id);
			}
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 结构 {} 判定：{}{}",
				ExistenceOrNothingness.MOD_ID, key, hits, guaranteed ? "（保底 1 只）" : "");
	}

	/** 结构范围内、已加载区块里的空黑棺。 */
	private static List<class_2338> findLoadedCoffins(class_3218 world, class_3341 box) {
		List<class_2338> result = new ArrayList<>();
		int minCX = box.method_35415() >> 4;
		int maxCX = box.method_35418() >> 4;
		int minCZ = box.method_35417() >> 4;
		int maxCZ = box.method_35420() >> 4;
		for (int cx = minCX; cx <= maxCX; cx++) {
			for (int cz = minCZ; cz <= maxCZ; cz++) {
				// 只用**非阻塞**取区块：create=false，拿不到就当没加载。
				// 这里绝不能用 world.getChunk(cx, cz)（create=true 会同步生成整片区块）。
				class_2791 chunk = world.method_8402(cx, cz, class_2806.field_12803, false);
				if (!(chunk instanceof class_2818 worldChunk)) {
					continue;
				}
				for (class_2586 blockEntity : worldChunk.method_12214().values()) {
					if (!(blockEntity instanceof GhostCoffinBlockEntity coffin)) {
						continue;
					}
					class_2338 pos = coffin.method_11016();
					if (!box.method_47593(pos.method_10263(), pos.method_10264(), pos.method_10260())) {
						continue;
					}
					if (coffin.hasStoredGhost() || coffin.hasMarkedGhostType()) {
						continue;
					}
					class_2680 state = world.method_8320(pos);
					if (state.method_28498(GhostCoffinBlock.OCCUPIED)
							&& state.method_11654(GhostCoffinBlock.OCCUPIED)) {
						continue;
					}
					result.add(pos.method_10062());
				}
			}
		}
		Collections.shuffle(result, RANDOM);
		return result;
	}

	private static boolean markCoffin(class_3218 world, class_2338 pos,
									  class_1299<? extends GhostEntity> type) {
		class_2680 state = world.method_8320(pos);
		if (!state.method_27852(ModBlocks.GHOST_COFFIN)) {
			return false;
		}
		if (state.method_28498(GhostCoffinBlock.OCCUPIED)
				&& state.method_11654(GhostCoffinBlock.OCCUPIED)) {
			return false;
		}
		if (!(world.method_8321(pos) instanceof GhostCoffinBlockEntity coffin)) {
			return false;
		}
		if (coffin.hasStoredGhost() || coffin.hasMarkedGhostType()) {
			return false;
		}
		coffin.markGhostType(type);

		class_243 center = class_243.method_24953(pos);
		world.method_14199(class_2398.field_23114,
				center.field_1352, center.field_1351 + 0.9, center.field_1350,
				14, 0.35, 0.25, 0.35, 0.01);
		world.method_8396(null, pos, class_3417.field_14823,
				class_3419.field_15251, 0.55f, 0.55f);
		ExistenceOrNothingness.LOGGER.info("[{}] 黑棺已标记 {} @ {}",
				ExistenceOrNothingness.MOD_ID, type, pos);
		return true;
	}

	/** 在结构碎片里找一个合法落脚点直接生成。 */
	private static boolean spawnInStructure(class_3218 world, class_3449 start,
											class_1299<? extends GhostEntity> type,
											String kindId) {
		List<class_3443> pieces = start.method_14963();
		if (pieces == null || pieces.isEmpty()) {
			return false;
		}
		for (int attempt = 0; attempt < 64; attempt++) {
			class_3443 piece = pieces.get(RANDOM.nextInt(pieces.size()));
			class_3341 box = piece.method_14935();
			int x = box.method_35415() + RANDOM.nextInt(Math.max(1, box.method_35414()));
			int y = box.method_35416() + RANDOM.nextInt(Math.max(1, box.method_14660()));
			int z = box.method_35417() + RANDOM.nextInt(Math.max(1, box.method_14663()));
			class_2338 pos = new class_2338(x, y, z);
			if (!world.method_8393(x >> 4, z >> 4)) {
				continue;
			}
			if (!validStand(world, pos)) {
				continue;
			}
			return spawnGhost(world, pos, type, kindId);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 在结构 {} 里没找到落脚点，跳过",
				ExistenceOrNothingness.MOD_ID, kindId, start.method_34000());
		return false;
	}

	// ------------------------------------------------------------------
	// 结构判定：入队 → 下一 tick 才判
	// ------------------------------------------------------------------

	/**
	 * 把这一 tick 攒下的结构判掉。
	 *
	 * <p>为什么不在 {@code CHUNK_LOAD} 里直接判：那时候区块还在加载，
	 * 做世界读写 / 生成 / 放实体都会跟区块加载抢同一把锁，
	 * 富仁商场（93×107×130）第一次判就把服务器线程卡死了。
	 * 这里只在正常 tick 里做，每 tick 最多 {@link #MAX_JUDGMENTS_PER_TICK} 个。
	 */
	private static void drainPending(class_3218 world) {
		if (PENDING.isEmpty()) {
			return;
		}
		for (int budget = MAX_JUDGMENTS_PER_TICK; budget > 0; budget--) {
			Pending next = null;
			for (Pending candidate : PENDING) {
				if (candidate.world == world) {
					next = candidate;
					break;
				}
			}
			if (next == null) {
				return;
			}
			PENDING.remove(next);
			long started = System.nanoTime();
			try {
				processStructure(next.world, next.site, next.start, next.key);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 结构刷新判定异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
			long millis = (System.nanoTime() - started) / 1_000_000L;
			if (millis >= 50L) {
				ExistenceOrNothingness.LOGGER.info("[{}] 结构 {} 判定耗时 {} ms",
						ExistenceOrNothingness.MOD_ID, next.key, millis);
			}
		}
	}

	/** 等着判的一个结构。 */
	private record Pending(class_3218 world, Site site, class_3449 start, String key) {
	}

	// ------------------------------------------------------------------
	// 野外 / 灵异之地：按间隔随机
	// ------------------------------------------------------------------

	private static void onWorldTick(class_3218 world) {
		drainPending(world);
		if (!AddonConfig.enabled()) {
			return;
		}
		int interval = Math.max(200, AddonConfig.spawnInterval());
		if (world.method_8510() % interval != 0L) {
			return;
		}
		if (world.method_27983().equals(Smfs.SPIRIT_REALM_DIMENSION)) {
			spawnInSpiritRealm(world);
		} else if (world.method_27983().equals(class_1937.field_25179)) {
			spawnInWild(world);
		}
	}

	/**
	 * 灵异之地：没有遗迹，也不看天数。
	 */
	private static void spawnInSpiritRealm(class_3218 world) {
		List<class_3222> players = world.method_18456();
		if (players.isEmpty()) {
			return;
		}
		class_3222 player = players.get(RANDOM.nextInt(players.size()));
		boolean notified = false;
		for (GhostKind kind : GhostKind.values()) {
			if ((he.anomaly.WuwoAnomaly.isLocked(kind.id) || he.god.GodStore.eraEnded())) {
				continue;
			}
			if (RANDOM.nextInt(100) >= AddonConfig.spawnChance()) {
				continue;
			}
			class_2338 pos = findSpawnNear(world, player, 8, 24);
			if (pos == null) {
				continue;
			}
			if (spawnGhost(world, pos, kind.type, kind.id) && !notified) {
				notified = true;
				player.method_7353(class_2561.method_43471(
								"msg." + ExistenceOrNothingness.MOD_ID + ".haunt.spawn")
						.method_27692(class_124.field_1064), true);
			}
		}
	}

	/**
	 * 主世界野外：<b>要看天数</b>（无视 10 / 无闻 10 / 无念 15 / 无形 15）。
	 *
	 * <p>站在六个遗迹里的玩家跳过——遗迹由结构刷新判定负责，不走这套天数。
	 */
	private static void spawnInWild(class_3218 world) {
		long day = currentDay(world);
		List<class_3222> candidates = new ArrayList<>();
		for (class_3222 player : world.method_18456()) {
			if (player.method_7337() || player.method_7325()) {
				continue;
			}
			if (inStructure(world, player.method_24515())) {
				continue;
			}
			candidates.add(player);
		}
		if (candidates.isEmpty()) {
			return;
		}
		class_3222 player = candidates.get(RANDOM.nextInt(candidates.size()));
		boolean notified = false;
		for (GhostKind kind : GhostKind.values()) {
			if ((he.anomaly.WuwoAnomaly.isLocked(kind.id) || he.god.GodStore.eraEnded())) {
				continue;
			}
			long minDay = Math.max(kind.minDay, AddonConfig.spawnMinDay());
			if (day < minDay) {
				continue;
			}
			if (RANDOM.nextInt(100) >= AddonConfig.spawnChance()) {
				continue;
			}
			class_2338 pos = findSpawnNear(world, player, 8, 24);
			if (pos == null || inStructure(world, pos)) {
				continue;
			}
			if (spawnGhost(world, pos, kind.type, kind.id) && !notified) {
				notified = true;
				player.method_7353(class_2561.method_43471(
								"msg." + ExistenceOrNothingness.MOD_ID + ".haunt.spawn")
						.method_27692(class_124.field_1064), true);
			}
		}
	}

	/** 这个位置是不是在六个遗迹之一里。 */
	private static boolean inStructure(class_3218 world, class_2338 pos) {
		for (Site site : SITES) {
			try {
				class_3449 start = world.method_27056()
						.method_41034(pos, site.key);
				if (start != null && start.method_16657()) {
					return true;
				}
			} catch (Throwable ignored) {
				// 结构未注册 / 该 chunk 没有结构数据：换下一个
			}
		}
		return false;
	}

	// ------------------------------------------------------------------
	// 生成
	// ------------------------------------------------------------------

	private static boolean spawnGhost(class_3218 world, class_2338 pos,
									  class_1299<? extends GhostEntity> type, String kindId) {
		class_1297 entity = type.method_5883(world);
		if (!(entity instanceof GhostEntity ghost)) {
			if (entity != null) {
				entity.method_31472();
			}
			return false;
		}
		ghost.method_5808(
				pos.method_10263() + 0.5, pos.method_10264(), pos.method_10260() + 0.5,
				RANDOM.nextFloat() * 360.0f, 0.0f);
		if (!world.method_8649(ghost)) {
			ghost.method_31472();
			return false;
		}
		class_243 center = new class_243(pos.method_10263() + 0.5, pos.method_10264() + 1.0, pos.method_10260() + 0.5);
		world.method_14199(class_2398.field_11233,
				center.field_1352, center.field_1351, center.field_1350,
				35, 0.6, 0.8, 0.6, 0.02);
		world.method_8396(null, pos, class_3417.field_14858,
				class_3419.field_15251, 0.9f, 0.75f);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 已刷新 @ {}",
				ExistenceOrNothingness.MOD_ID, kindId, pos);
		return true;
	}

	private static class_2338 findSpawnNear(class_3218 world, class_3222 player,
										  int min, int max) {
		for (int attempt = 0; attempt < 32; attempt++) {
			double angle = RANDOM.nextDouble() * Math.PI * 2.0;
			int distance = min + RANDOM.nextInt(Math.max(1, max - min + 1));
			int x = player.method_31477() + (int) Math.round(Math.cos(angle) * distance);
			int z = player.method_31479() + (int) Math.round(Math.sin(angle) * distance);
			int y = player.method_31478() + RANDOM.nextInt(9) - 4;
			for (int dy = 0; dy <= 6; dy++) {
				class_2338 up = new class_2338(x, y + dy, z);
				if (validStand(world, up)) {
					return up;
				}
				if (dy == 0) {
					continue;
				}
				class_2338 down = new class_2338(x, y - dy, z);
				if (validStand(world, down)) {
					return down;
				}
			}
		}
		for (int attempt = 0; attempt < 8; attempt++) {
			double angle = RANDOM.nextDouble() * Math.PI * 2.0;
			class_2338 pos = player.method_24515().method_10069(
					(int) Math.round(Math.cos(angle) * 3.0), 0,
					(int) Math.round(Math.sin(angle) * 3.0));
			if (validStand(world, pos)) {
				return pos;
			}
		}
		return null;
	}

	private static boolean validStand(class_3218 world, class_2338 pos) {
		if (!world.method_8393(pos.method_10263() >> 4, pos.method_10260() >> 4)) {
			return false;
		}
		if (!world.method_8320(pos).method_26215()) {
			return false;
		}
		if (!world.method_8320(pos.method_10084()).method_26215()) {
			return false;
		}
		return world.method_8320(pos.method_10074()).method_26212(world, pos.method_10074());
	}

	private static long currentDay(class_3218 world) {
		MinecraftServer server = world.method_8503();
		class_3218 overworld = server == null ? world : server.method_30002();
		return overworld.method_8510() / 24000L + 1L;
	}

	// ------------------------------------------------------------------
	// 调试
	// ------------------------------------------------------------------

	/** 调试：不管结构判定，直接在玩家附近刷一只。 */
	public static boolean forceSpawn(class_3222 player, String kindId) {
		GhostKind kind = GhostKind.byId(kindId);
		if (kind == null) {
			return false;
		}
		class_3218 world = player.method_51469();
		class_2338 pos = findSpawnNear(world, player, 4, 16);
		return pos != null && spawnGhost(world, pos, kind.type, kind.id);
	}

	/** 调试：当前地点 / 已判结构数 / 灵异之地间隔。 */
	public static String describe(class_3222 player) {
		if (player == null) {
			return "（无玩家）";
		}
		class_3218 world = player.method_51469();
		String site = currentSite(world, player);
		return String.format(
				"地点=%s 已判结构=%d 待判=%d 野外天数=%d 灵异间隔=%d tick 概率=%d%%（遗迹保底 1 只、不看天数）",
				site, StructureHauntState.count(), PENDING.size(), currentDay(world),
				Math.max(200, AddonConfig.spawnInterval()),
				AddonConfig.spawnChance());
	}

	private static String currentSite(class_3218 world, class_3222 player) {
		if (world.method_27983().equals(Smfs.SPIRIT_REALM_DIMENSION)) {
			return "灵异之地";
		}
		class_2338 pos = player.method_24515();
		for (Site site : SITES) {
			try {
				class_3449 start = world.method_27056()
						.method_41034(pos, site.key);
				if (start != null && start.method_16657()) {
					return site.name;
				}
			} catch (Throwable ignored) {
				// 结构未注册 / 该 chunk 没有结构数据：换下一个
			}
		}
		return "不在灵异地点";
	}

	// ------------------------------------------------------------------
	// 数据
	// ------------------------------------------------------------------

	private static Map<class_2960, Site> buildSiteMap() {
		Map<class_2960, Site> map = new HashMap<>();
		for (Site site : SITES) {
			map.put(site.id, site);
		}
		return Map.copyOf(map);
	}

	private static final class Site {
		private final class_2960 id;
		private final class_5321<class_3195> key;
		private final String name;

		private Site(String path, String name) {
			this.id = new class_2960(ExistenceOrNothingness.SMFS_MOD_ID, path);
			this.key = class_5321.method_29179(class_7924.field_41246, this.id);
			this.name = name;
		}
	}

	private enum GhostKind {
		WUSHI("wushi_ghost", ModEntities.WUSHI_GHOST, 10),
		WUWEN("wuwen_ghost", ModEntities.WUWEN_GHOST, 10),
		WUNIAN("wunian_ghost", ModEntities.WUNIAN_GHOST, 15),
		WUXING("wuxing_ghost", ModEntities.WUXING_GHOST, 15),
		WUWO("wuwo_ghost", ModEntities.WUWO_GHOST, 20);

		private final String id;
		private final class_1299<? extends GhostEntity> type;
		private final int minDay;

		GhostKind(String id, class_1299<? extends GhostEntity> type, int minDay) {
			this.id = id;
			this.type = type;
			this.minDay = minDay;
		}

		private static GhostKind byId(String id) {
			for (GhostKind kind : values()) {
				if (kind.id.equals(id)) {
					return kind;
				}
			}
			return null;
		}
	}
}
