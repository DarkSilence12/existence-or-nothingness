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
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.structure.StructurePiece;
import net.minecraft.structure.StructureStart;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockBox;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;
import net.minecraft.world.gen.structure.Structure;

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
 *   <li>五只鬼各自 30%，五只都没中时<b>保底 1 只</b>（每个遗迹至少有一只）；</li>
 *   <li>主世界天数门槛：无视 10 / 无闻 10 / 无念 15 / 无形 15 / 无我 20；</li>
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
 * 五只鬼各自 30% 在附近 8~24 格生成；不设天数门槛。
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

	private static final Map<Identifier, Site> SITE_BY_ID = buildSiteMap();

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

	private static void onChunkLoad(ServerWorld world, WorldChunk chunk) {
		if (!AddonConfig.enabled()) {
			return;
		}
		Map<Structure, StructureStart> starts;
		try {
			starts = chunk.getStructureStarts();
		} catch (Throwable t) {
			return;
		}
		if (starts == null || starts.isEmpty()) {
			return;
		}
		Registry<Structure> registry;
		try {
			registry = world.getRegistryManager().get(RegistryKeys.STRUCTURE);
		} catch (Throwable t) {
			return;
		}
		for (Map.Entry<Structure, StructureStart> entry : starts.entrySet()) {
			try {
				StructureStart start = entry.getValue();
				if (start == null || !start.hasChildren()) {
					continue;
				}
				Identifier id = registry.getId(entry.getKey());
				Site site = id == null ? null : SITE_BY_ID.get(id);
				if (site == null) {
					continue;
				}
				String key = id + "@" + start.getPos().x + "," + start.getPos().z;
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

	private static void processStructure(ServerWorld world, Site site,
										 StructureStart start, String key) {
		int chance = AddonConfig.spawnChance();
		if (chance <= 0) {
			ExistenceOrNothingness.LOGGER.info("[{}] 结构 {} 判定：没有厉鬼（刷新概率为 0）",
					ExistenceOrNothingness.MOD_ID, key);
			return;
		}
		List<GhostKind> hits = new ArrayList<>(2);
		List<GhostKind> eligible = new ArrayList<>(GhostKind.values().length);
		for (GhostKind kind : GhostKind.values()) {
			// 虚无异类存在后，五只鬼不再刷新
			if ((he.anomaly.WuwoAnomaly.isLocked(kind.id) || he.god.GodStore.eraEnded())) {
				continue;
			}
			eligible.add(kind);
			// 遗迹里不看天数：未被锁定的鬼都可以出
			if (RANDOM.nextInt(100) < chance) {
				hits.add(kind);
			}
		}
		// 保底：没有命中时，只从**仍可刷新**的鬼里挑一只，不能把锁定鬼/终局鬼重新放出来
		boolean guaranteed = false;
		if (hits.isEmpty()) {
			if (eligible.isEmpty()) {
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 结构 {} 判定：所有鬼种已锁定或终局，跳过刷新",
						ExistenceOrNothingness.MOD_ID, key);
				return;
			}
			hits.add(eligible.get(RANDOM.nextInt(eligible.size())));
			guaranteed = true;
		}

		List<BlockPos> coffins = findLoadedCoffins(world, start.getBoundingBox());
		for (GhostKind kind : hits) {
			boolean placed = false;
			while (!coffins.isEmpty()) {
				BlockPos coffin = coffins.remove(0);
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
	private static List<BlockPos> findLoadedCoffins(ServerWorld world, BlockBox box) {
		List<BlockPos> result = new ArrayList<>();
		int minCX = box.getMinX() >> 4;
		int maxCX = box.getMaxX() >> 4;
		int minCZ = box.getMinZ() >> 4;
		int maxCZ = box.getMaxZ() >> 4;
		for (int cx = minCX; cx <= maxCX; cx++) {
			for (int cz = minCZ; cz <= maxCZ; cz++) {
				// 只用**非阻塞**取区块：create=false，拿不到就当没加载。
				// 这里绝不能用 world.getChunk(cx, cz)（create=true 会同步生成整片区块）。
				Chunk chunk = world.getChunk(cx, cz, ChunkStatus.FULL, false);
				if (!(chunk instanceof WorldChunk worldChunk)) {
					continue;
				}
				for (BlockEntity blockEntity : worldChunk.getBlockEntities().values()) {
					if (!(blockEntity instanceof GhostCoffinBlockEntity coffin)) {
						continue;
					}
					BlockPos pos = coffin.getPos();
					if (!box.contains(pos.getX(), pos.getY(), pos.getZ())) {
						continue;
					}
					if (coffin.hasStoredGhost() || coffin.hasMarkedGhostType()) {
						continue;
					}
					BlockState state = world.getBlockState(pos);
					if (state.contains(GhostCoffinBlock.OCCUPIED)
							&& state.get(GhostCoffinBlock.OCCUPIED)) {
						continue;
					}
					result.add(pos.toImmutable());
				}
			}
		}
		Collections.shuffle(result, RANDOM);
		return result;
	}

	private static boolean markCoffin(ServerWorld world, BlockPos pos,
									  EntityType<? extends GhostEntity> type) {
		BlockState state = world.getBlockState(pos);
		if (!state.isOf(ModBlocks.GHOST_COFFIN)) {
			return false;
		}
		if (state.contains(GhostCoffinBlock.OCCUPIED)
				&& state.get(GhostCoffinBlock.OCCUPIED)) {
			return false;
		}
		if (!(world.getBlockEntity(pos) instanceof GhostCoffinBlockEntity coffin)) {
			return false;
		}
		if (coffin.hasStoredGhost() || coffin.hasMarkedGhostType()) {
			return false;
		}
		coffin.markGhostType(type);

		Vec3d center = Vec3d.ofCenter(pos);
		world.spawnParticles(ParticleTypes.SOUL,
				center.x, center.y + 0.9, center.z,
				14, 0.35, 0.25, 0.35, 0.01);
		world.playSound(null, pos, SoundEvents.BLOCK_CHEST_CLOSE,
				SoundCategory.HOSTILE, 0.55f, 0.55f);
		ExistenceOrNothingness.LOGGER.info("[{}] 黑棺已标记 {} @ {}",
				ExistenceOrNothingness.MOD_ID, type, pos);
		return true;
	}

	/** 在结构碎片里找一个合法落脚点直接生成。 */
	private static boolean spawnInStructure(ServerWorld world, StructureStart start,
											EntityType<? extends GhostEntity> type,
											String kindId) {
		List<StructurePiece> pieces = start.getChildren();
		if (pieces == null || pieces.isEmpty()) {
			return false;
		}
		for (int attempt = 0; attempt < 64; attempt++) {
			StructurePiece piece = pieces.get(RANDOM.nextInt(pieces.size()));
			BlockBox box = piece.getBoundingBox();
			int x = box.getMinX() + RANDOM.nextInt(Math.max(1, box.getBlockCountX()));
			int y = box.getMinY() + RANDOM.nextInt(Math.max(1, box.getBlockCountY()));
			int z = box.getMinZ() + RANDOM.nextInt(Math.max(1, box.getBlockCountZ()));
			BlockPos pos = new BlockPos(x, y, z);
			if (!world.isChunkLoaded(x >> 4, z >> 4)) {
				continue;
			}
			if (!validStand(world, pos)) {
				continue;
			}
			return spawnGhost(world, pos, type, kindId);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 在结构 {} 里没找到落脚点，跳过",
				ExistenceOrNothingness.MOD_ID, kindId, start.getPos());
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
	private static void drainPending(ServerWorld world) {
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
	private record Pending(ServerWorld world, Site site, StructureStart start, String key) {
	}

	// ------------------------------------------------------------------
	// 野外 / 灵异之地：按间隔随机
	// ------------------------------------------------------------------

	private static void onWorldTick(ServerWorld world) {
		drainPending(world);
		if (!AddonConfig.enabled()) {
			return;
		}
		int interval = Math.max(200, AddonConfig.spawnInterval());
		if (world.getTime() % interval != 0L) {
			return;
		}
		if (world.getRegistryKey().equals(Smfs.SPIRIT_REALM_DIMENSION)) {
			spawnInSpiritRealm(world);
		} else if (world.getRegistryKey().equals(World.OVERWORLD)) {
			spawnInWild(world);
		}
	}

	/**
	 * 灵异之地：没有遗迹，也不看天数。
	 */
	private static void spawnInSpiritRealm(ServerWorld world) {
		List<ServerPlayerEntity> players = world.getPlayers();
		if (players.isEmpty()) {
			return;
		}
		ServerPlayerEntity player = players.get(RANDOM.nextInt(players.size()));
		boolean notified = false;
		for (GhostKind kind : GhostKind.values()) {
			if ((he.anomaly.WuwoAnomaly.isLocked(kind.id) || he.god.GodStore.eraEnded())) {
				continue;
			}
			if (RANDOM.nextInt(100) >= AddonConfig.spawnChance()) {
				continue;
			}
			BlockPos pos = findSpawnNear(world, player, 8, 24);
			if (pos == null) {
				continue;
			}
			if (spawnGhost(world, pos, kind.type, kind.id) && !notified) {
				notified = true;
				player.sendMessage(Text.translatable(
								"msg." + ExistenceOrNothingness.MOD_ID + ".haunt.spawn")
						.formatted(Formatting.DARK_PURPLE), true);
			}
		}
	}

	/**
	 * 主世界野外：<b>要看天数</b>（无视 10 / 无闻 10 / 无念 15 / 无形 15）。
	 *
	 * <p>站在六个遗迹里的玩家跳过——遗迹由结构刷新判定负责，不走这套天数。
	 */
	private static void spawnInWild(ServerWorld world) {
		// 主世界野外可选夜间限定；遗迹和灵异之地不走这里，不受影响。
		if (AddonConfig.spawnNightOnly() && !isNight(world)) {
			return;
		}
		long day = currentDay(world);
		List<ServerPlayerEntity> candidates = new ArrayList<>();
		for (ServerPlayerEntity player : world.getPlayers()) {
			if (player.isCreative() || player.isSpectator()) {
				continue;
			}
			if (inStructure(world, player.getBlockPos())) {
				continue;
			}
			candidates.add(player);
		}
		if (candidates.isEmpty()) {
			return;
		}
		ServerPlayerEntity player = candidates.get(RANDOM.nextInt(candidates.size()));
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
			BlockPos pos = findSpawnNear(world, player, 8, 24);
			if (pos == null || inStructure(world, pos)) {
				continue;
			}
			if (spawnGhost(world, pos, kind.type, kind.id) && !notified) {
				notified = true;
				player.sendMessage(Text.translatable(
								"msg." + ExistenceOrNothingness.MOD_ID + ".haunt.spawn")
						.formatted(Formatting.DARK_PURPLE), true);
			}
		}
	}

	/** 原版昼夜：13000–23000 为夜晚。 */
	private static boolean isNight(ServerWorld world) {
		long time = world.getTimeOfDay() % 24000L;
		return time >= 13000L && time < 23000L;
	}

	/** 这个位置是不是在六个遗迹之一里。 */
	private static boolean inStructure(ServerWorld world, BlockPos pos) {
		for (Site site : SITES) {
			try {
				StructureStart start = world.getStructureAccessor()
						.getStructureContaining(pos, site.key);
				if (start != null && start.hasChildren()) {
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

	private static boolean spawnGhost(ServerWorld world, BlockPos pos,
									  EntityType<? extends GhostEntity> type, String kindId) {
		Entity entity = type.create(world);
		if (!(entity instanceof GhostEntity ghost)) {
			if (entity != null) {
				entity.discard();
			}
			return false;
		}
		ghost.refreshPositionAndAngles(
				pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5,
				RANDOM.nextFloat() * 360.0f, 0.0f);
		if (!world.spawnEntity(ghost)) {
			ghost.discard();
			return false;
		}
		Vec3d center = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
		world.spawnParticles(ParticleTypes.SQUID_INK,
				center.x, center.y, center.z,
				35, 0.6, 0.8, 0.6, 0.02);
		world.playSound(null, pos, SoundEvents.ENTITY_EVOKER_CAST_SPELL,
				SoundCategory.HOSTILE, 0.9f, 0.75f);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 已刷新 @ {}",
				ExistenceOrNothingness.MOD_ID, kindId, pos);
		return true;
	}

	private static BlockPos findSpawnNear(ServerWorld world, ServerPlayerEntity player,
										  int min, int max) {
		for (int attempt = 0; attempt < 32; attempt++) {
			double angle = RANDOM.nextDouble() * Math.PI * 2.0;
			int distance = min + RANDOM.nextInt(Math.max(1, max - min + 1));
			int x = player.getBlockX() + (int) Math.round(Math.cos(angle) * distance);
			int z = player.getBlockZ() + (int) Math.round(Math.sin(angle) * distance);
			int y = player.getBlockY() + RANDOM.nextInt(9) - 4;
			for (int dy = 0; dy <= 6; dy++) {
				BlockPos up = new BlockPos(x, y + dy, z);
				if (validStand(world, up)) {
					return up;
				}
				if (dy == 0) {
					continue;
				}
				BlockPos down = new BlockPos(x, y - dy, z);
				if (validStand(world, down)) {
					return down;
				}
			}
		}
		for (int attempt = 0; attempt < 8; attempt++) {
			double angle = RANDOM.nextDouble() * Math.PI * 2.0;
			BlockPos pos = player.getBlockPos().add(
					(int) Math.round(Math.cos(angle) * 3.0), 0,
					(int) Math.round(Math.sin(angle) * 3.0));
			if (validStand(world, pos)) {
				return pos;
			}
		}
		return null;
	}

	private static boolean validStand(ServerWorld world, BlockPos pos) {
		if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
			return false;
		}
		if (!world.getBlockState(pos).isAir()) {
			return false;
		}
		if (!world.getBlockState(pos.up()).isAir()) {
			return false;
		}
		return world.getBlockState(pos.down()).isSolidBlock(world, pos.down());
	}

	private static long currentDay(ServerWorld world) {
		MinecraftServer server = world.getServer();
		ServerWorld overworld = server == null ? world : server.getOverworld();
		return overworld.getTime() / 24000L + 1L;
	}

	// ------------------------------------------------------------------
	// 调试
	// ------------------------------------------------------------------

	/** 调试：不管结构判定，直接在玩家附近刷一只。 */
	public static boolean forceSpawn(ServerPlayerEntity player, String kindId) {
		GhostKind kind = GhostKind.byId(kindId);
		if (kind == null) {
			return false;
		}
		ServerWorld world = player.getServerWorld();
		BlockPos pos = findSpawnNear(world, player, 4, 16);
		return pos != null && spawnGhost(world, pos, kind.type, kind.id);
	}

	/** 调试：当前地点 / 已判结构数 / 灵异之地间隔。 */
	public static String describe(ServerPlayerEntity player) {
		if (player == null) {
			return "（无玩家）";
		}
		ServerWorld world = player.getServerWorld();
		String site = currentSite(world, player);
		return String.format(
				"地点=%s 已判结构=%d 待判=%d 野外天数=%d 灵异间隔=%d tick 概率=%d%%（遗迹保底 1 只、不看天数）",
				site, StructureHauntState.count(), PENDING.size(), currentDay(world),
				Math.max(200, AddonConfig.spawnInterval()),
				AddonConfig.spawnChance());
	}

	private static String currentSite(ServerWorld world, ServerPlayerEntity player) {
		if (world.getRegistryKey().equals(Smfs.SPIRIT_REALM_DIMENSION)) {
			return "灵异之地";
		}
		BlockPos pos = player.getBlockPos();
		for (Site site : SITES) {
			try {
				StructureStart start = world.getStructureAccessor()
						.getStructureContaining(pos, site.key);
				if (start != null && start.hasChildren()) {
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

	private static Map<Identifier, Site> buildSiteMap() {
		Map<Identifier, Site> map = new HashMap<>();
		for (Site site : SITES) {
			map.put(site.id, site);
		}
		return Map.copyOf(map);
	}

	private static final class Site {
		private final Identifier id;
		private final RegistryKey<Structure> key;
		private final String name;

		private Site(String path, String name) {
			this.id = new Identifier(ExistenceOrNothingness.SMFS_MOD_ID, path);
			this.key = RegistryKey.of(RegistryKeys.STRUCTURE, this.id);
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
		private final EntityType<? extends GhostEntity> type;
		private final int minDay;

		GhostKind(String id, EntityType<? extends GhostEntity> type, int minDay) {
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
