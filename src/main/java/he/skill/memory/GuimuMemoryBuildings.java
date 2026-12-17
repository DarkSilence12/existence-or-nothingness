package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.structure.StructureTemplate;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockBox;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.chunk.ChunkStatus;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 鬼母记忆基地「樱溪小筑」的单栋生成器（设计 §八）。
 *
 * <p>契约要点：
 * <ul>
 *   <li>每个玩家地块<b>只有一栋</b>建筑，锚点在地块 {@code 128×128} 的正中心，
 *       不再四角各盖一座；</li>
 *   <li>建筑来源是随 jar 分发的原版结构 {@code existence_or_nothingness:sakura_cabin}
 *       （源作品「樱溪小筑 · 花窗下的午后」，{@code 44×17×40}，X×Y×Z），
 *       结构只放方块、不放实体，避免把敌对生物一起带进记忆基地；</li>
 *   <li>结构自带院落、花窗小屋、菜畦、水池与树，因此代码里不再额外铺小路 / 种树 / 挖水池；</li>
 *   <li>生成幂等：存档标记 {@code eon_guimu_memory_buildings.json} 记录已建地块与版本，
 *       标记丢失时用内容探测（中心柱下方的标记方块）兜底，重复进入不会重复堆叠；</li>
 *   <li>旧版「四角鬼梦屋」（版本 &lt; {@link #BUILDING_VERSION}）会先按同一套确定性方案
 *       清掉四角遗址并复原地表，保证换版本后地块里只剩中间那一栋；</li>
 *   <li>生成前强制加载整个地块的区块，避免在未加载区块上批量 {@code setBlockState} 丢方块。</li>
 * </ul>
 *
 * <h2>竖直对齐</h2>
 * <p>结构与平台的层对应关系（草方块层 {@link #GROUND_Y} = 68）：
 * <table border="1">
 *   <caption>结构局部层 → 世界层</caption>
 *   <tr><th>结构局部 y</th><th>世界 y</th><th>内容</th></tr>
 *   <tr><td>0</td><td>67</td><td>垫层（黏土 / 沙砾 / 沙 / 园木墩）</td></tr>
 *   <tr><td>1</td><td>68</td><td>院落地面：石砖小径、耕田、水池、草径，正好替换平台草方块层</td></tr>
 *   <tr><td>2</td><td>69</td><td>小屋地板（比院落高一格，与原作品一致）</td></tr>
 *   <tr><td>3</td><td>{@link #ARRIVAL_Y} = 70</td><td>室内落脚层，门的下半块也在这层</td></tr>
 * </table>
 * <p>因此进入基地的落点必须用 {@link #ARRIVAL_Y}，直接用平台站立层 {@code STAND_Y}（69）
 * 会落在小屋地板方块里。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuMemoryBuildings {

	/** 建筑结构在资源包里的命名空间（结构随 jar 分发，不依赖 smfs）。 */
	private static final String STRUCTURE_NAMESPACE = ExistenceOrNothingness.MOD_ID;
	/** 建筑结构路径：{@code data/<namespace>/structures/<path>.nbt}。 */
	private static final String STRUCTURE_PATH = "sakura_cabin";

	/** 地表草方块层 y（平台最上层，顶面为 y+1）。 */
	private static final int GROUND_Y = GuimuMemoryPlot.BASE_Y + GuimuMemoryPlot.GRASS_OFFSET;
	/** 结构局部 y=0（垫层）的世界层：比草方块低一层，好让局部 y=1 的院落地面顶替草方块层。 */
	private static final int STRUCTURE_BASE_Y = GROUND_Y - 1;
	/** 室内落脚层（结构局部 y=3）：进入基地时的传送高度，也用于坠入虚空后的回拉。 */
	public static final int ARRIVAL_Y = STRUCTURE_BASE_Y + 3;
	/** 重建前清空体积时向上多清的层数（屋顶上方余量）。 */
	private static final int CLEAR_HEADROOM = 3;

	/** 当前建筑版本；旧存档里低于此版本的地块会重建成单栋居中。 */
	private static final int BUILDING_VERSION = 3;
	/** 幂等标记方块：藏在中心柱草方块下方两格，结构自身不会写到那一层。 */
	private static final Block BUILDING_MARKER = Blocks.DEEPSLATE_TILES;
	/** 标记相对草方块层的下移量（格）。 */
	private static final int MARKER_DEPTH = 2;

	/** 旧版四角鬼梦屋的角数量，只用于换版本后清遗址。 */
	private static final int LEGACY_CORNER_COUNT = 4;
	/** 旧版房子 X 方向宽度。 */
	private static final int LEGACY_HOUSE_WIDTH_X = 25;
	/** 旧版房子 Y 方向高度。 */
	private static final int LEGACY_HOUSE_HEIGHT_Y = 20;
	/** 旧版房子 Z 方向深度。 */
	private static final int LEGACY_HOUSE_DEPTH_Z = 30;
	/** 旧版房子距地块边缘的留白（格）。 */
	private static final int LEGACY_CORNER_MARGIN = 6;
	/** splitmix64 / 种子混合用的黄金比例常数。 */
	private static final long GOLDEN_RATIO = 0x9E3779B97F4A7C15L;
	/** 区块坐标右移位数（区块边长 16 = 2^4），用于把地块坐标换算成区块坐标强制加载。 */
	private static final int CHUNK_SHIFT = 4;

	/** 单地块生成失败后的重试退避（毫秒），避免持续失败时每 tick 重铺上万方块。 */
	private static final long FAIL_RETRY_BACKOFF_MS = 10_000L;
	/** 存档文件名（站点键 → 已建标记）。 */
	private static final String FILE_NAME = "eon_guimu_memory_buildings.json";
	/** 旧共享维度地块网格的站点键前缀；存档 json 同时写回整型 {@code plot} 字段便于查档。 */
	private static final String PLOT_KEY_PREFIX = "plot:";

	/** 已建站点的建筑版本（站点键 → 版本）。 */
	private static final Map<String, Integer> BUILT_VERSION = new HashMap<>();
	/** 生成失败站点的重试退避表（站点键 → 最早可重试的系统时间毫秒）。 */
	private static final Map<String, Long> RETRY_AFTER = new HashMap<>();

	private static Path file;
	private static boolean loaded;
	private static boolean initialized;
	private static boolean missingStructureWarned;

	private GuimuMemoryBuildings() {
	}

	/** 注册存档生命周期；幂等，由 {@link GuimuMemoryBase#init()} 调用一次。 */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		ServerLifecycleEvents.SERVER_STARTING.register(GuimuMemoryBuildings::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			save();
			reset();
		});
	}

	/**
	 * 确保某玩家地块中心那一栋建筑已生成（旧共享维度的地块网格站点）。
	 * 幂等：已建标记（且版本不旧）直接返回；标记丢失时用内容探测兜底；
	 * 任何异常都不向上抛，避免拖垮基地 tick。
	 */
	public static void ensure(ServerWorld world, GuimuMemoryPlot.Plot plot, UUID owner) {
		ensure(world, plot, owner, siteKeyForPlot(plot == null ? -1 : plot.index()), true);
	}

	/**
	 * 确保某站点中心那一栋建筑已生成。
	 *
	 * @param siteKey    幂等标记的存储键：旧共享维度的地块网格用 {@link #siteKeyForPlot(int)}，
	 *                   每人独立维度用 {@link #siteKeyForOwner(UUID)}。存档 json 按此键记账，
	 *                   因此不同玩家维度里的同一种站点不会互相串标记
	 * @param legacyGrid 是否属于旧的「四角鬼梦屋」地块网格：只有这种站点才需要清四角遗址；
	 *                   独立维度是全新世界，没有旧房子，跳过探测省掉每站点一次方块读
	 */
	public static void ensure(ServerWorld world, GuimuMemoryPlot.Plot plot, UUID owner,
							  String siteKey, boolean legacyGrid) {
		if (world == null || plot == null || owner == null || siteKey == null) {
			return;
		}
		try {
			Integer builtVersion = BUILT_VERSION.get(siteKey);
			boolean marked = builtVersion != null;
			if (marked && builtVersion >= BUILDING_VERSION) {
				return;
			}
			Long retryAfter = RETRY_AFTER.get(siteKey);
			if (retryAfter != null && System.currentTimeMillis() < retryAfter) {
				return; // 失败退避期内不热重试，避免持续失败时每 tick 重铺上万方块
			}
			// 先加载地块区块：探测和放置都必须看到真实方块，未加载区块会被当成空气
			forceLoadPlotChunks(world, plot);
			if (!marked && world.getBlockState(markerPos(plot)).isOf(BUILDING_MARKER)) {
				// 标记丢了但建筑还在：补标记，不重铺，避免覆盖玩家改动
				markBuilt(siteKey);
				RETRY_AFTER.remove(siteKey);
				save();
				return;
			}
			// 旧版四角鬼梦屋：按同一套确定性方案清遗址并复原地表，保证地块里只剩中间这一栋
			if (legacyGrid) {
				LegacyPlan[] legacyPlans = legacyPlansFor(plot, owner);
				if (marked || probeLegacyBuilt(world, plot, legacyPlans)) {
					clearLegacyCorners(world, plot, legacyPlans);
				}
			}
			if (!placeHouse(world, plot)) {
				throw new IllegalStateException("单栋建筑结构未加载或放置失败");
			}
			markBuilt(siteKey);
			RETRY_AFTER.remove(siteKey);
			save();
			ExistenceOrNothingness.LOGGER.info("[{}] 已生成鬼母记忆基地建筑：site={} center=({}, {}, {}) owner={}",
					ExistenceOrNothingness.MOD_ID, siteKey,
					plot.centerX(), STRUCTURE_BASE_Y, plot.centerZ(), owner);
		} catch (Throwable throwable) {
			// 单站点生成失败不影响其它玩家；不写标记，退避后重试（setBlockState 幂等，不会堆叠）
			RETRY_AFTER.put(siteKey, System.currentTimeMillis() + FAIL_RETRY_BACKOFF_MS);
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆基地建筑生成失败（site={}），{}ms 后重试",
					ExistenceOrNothingness.MOD_ID, siteKey, FAIL_RETRY_BACKOFF_MS, throwable);
		}
	}

	/** 旧共享维度地块网格的站点键。 */
	public static String siteKeyForPlot(int plotIndex) {
		return "plot:" + plotIndex;
	}

	/** 每人独立基地维度的站点键（uuid 去连字符，与维度 key 同构）。 */
	public static String siteKeyForOwner(UUID owner) {
		return "base:" + (owner == null ? "unknown" : owner.toString().replace("-", ""));
	}

	/**
	 * 建筑结构的三维尺寸 {@code [width, height, depth]}；结构缺失返回 {@code null}。
	 * 供自检与外部校验使用（放置逻辑内部仍是同一套包围盒计算）。
	 */
	public static int[] structureSize(ServerWorld world) {
		if (world == null) {
			return null;
		}
		try {
			StructureTemplate template = world.getServer().getStructureTemplateManager()
					.getTemplate(new Identifier(STRUCTURE_NAMESPACE, STRUCTURE_PATH)).orElse(null);
			if (template == null) {
				return null;
			}
			BlockBox box = template.calculateBoundingBox(new StructurePlacementData()
					.setIgnoreEntities(true).setBoundingBox(BlockBox.infinite()), BlockPos.ORIGIN);
			return new int[]{box.getBlockCountX(), box.getBlockCountY(), box.getBlockCountZ()};
		} catch (Throwable throwable) {
			return null;
		}
	}

	/** 强制同步加载整个地块覆盖的区块，避免未加载区块上批量写方块被丢弃。 */
	public static void forceLoadPlotChunks(ServerWorld world, GuimuMemoryPlot.Plot plot) {
		if (world == null || plot == null) {
			return;
		}
		int minChunkX = plot.minX() >> CHUNK_SHIFT;
		int maxChunkX = plot.maxX() >> CHUNK_SHIFT;
		int minChunkZ = plot.minZ() >> CHUNK_SHIFT;
		int maxChunkZ = plot.maxZ() >> CHUNK_SHIFT;
		for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
			for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
				world.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
			}
		}
	}

	// ------------------------------------------------------------------
	// 单栋建筑
	// ------------------------------------------------------------------

	/**
	 * 在地块正中心放一栋 {@code existence_or_nothingness:sakura_cabin}。
	 *
	 * <p>水平锚点取「结构包围盒的水平中心 = 地块中心」：宽度为偶数时方块中心正好落在
	 * {@code centerX + 0.5}，看上去就是正中。竖直锚点见类注释的层对应表。
	 *
	 * @return 结构缺失或放置失败时返回 false，由调用方退避重试
	 */
	private static boolean placeHouse(ServerWorld world, GuimuMemoryPlot.Plot plot) {
		StructureTemplate template = world.getServer().getStructureTemplateManager()
				.getTemplate(new Identifier(STRUCTURE_NAMESPACE, STRUCTURE_PATH)).orElse(null);
		if (template == null) {
			if (!missingStructureWarned) {
				missingStructureWarned = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 找不到建筑结构 {}:{}，记忆基地暂不生成建筑",
						ExistenceOrNothingness.MOD_ID, STRUCTURE_NAMESPACE, STRUCTURE_PATH);
			}
			return false;
		}
		StructurePlacementData data = new StructurePlacementData()
				.setIgnoreEntities(true)
				.setPlaceFluids(true)
				.setBoundingBox(BlockBox.infinite());
		// 结构未做旋转 / 镜像：作品本身是完整院落，保持原朝向（门朝 −Z）最好看也最确定
		BlockBox localBox = template.calculateBoundingBox(data, BlockPos.ORIGIN);
		int width = localBox.getBlockCountX();
		int depth = localBox.getBlockCountZ();
		int height = localBox.getBlockCountY();
		BlockPos placePos = new BlockPos(
				plot.centerX() - width / 2 - localBox.getMinX(),
				STRUCTURE_BASE_Y - localBox.getMinY(),
				plot.centerZ() - depth / 2 - localBox.getMinZ());
		clearCenterVolume(world, plot, width, depth, height);
		boolean placed = template.place(world, placePos, BlockPos.ORIGIN, data,
				Random.create(plot.index() * 31L), Block.NOTIFY_ALL);
		if (!placed) {
			return false;
		}
		world.setBlockState(markerPos(plot), BUILDING_MARKER.getDefaultState(), Block.NOTIFY_LISTENERS);
		return true;
	}

	/**
	 * 清掉中心建筑占地范围内的残留（上一次没放完的墙、玩家搭的棚子等）。
	 *
	 * <p>只清草方块层以上：草方块层与下面的泥土层保留，结构自己会在需要的位置覆盖地面；
	 * 院落里没有方块的地方正好留着平台草地，水池的水也不会因为边上被挖空而漫出来。
	 */
	private static void clearCenterVolume(ServerWorld world, GuimuMemoryPlot.Plot plot,
										  int width, int depth, int height) {
		int minX = plot.centerX() - width / 2;
		int minZ = plot.centerZ() - depth / 2;
		int maxY = STRUCTURE_BASE_Y + height + CLEAR_HEADROOM;
		BlockPos.Mutable pos = new BlockPos.Mutable();
		for (int x = minX; x < minX + width; x++) {
			for (int z = minZ; z < minZ + depth; z++) {
				for (int y = GROUND_Y + 1; y <= maxY; y++) {
					pos.set(x, y, z);
					if (!world.getBlockState(pos).isAir()) {
						world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
					}
				}
			}
		}
	}

	/** 中心柱下方的幂等标记位置（自检 / 外部校验也要读它）。 */
	public static BlockPos markerPos(GuimuMemoryPlot.Plot plot) {
		return new BlockPos(plot.centerX(), GROUND_Y - MARKER_DEPTH, plot.centerZ());
	}

	/** 平台草方块层 y（= 68）；自检与外部校验用。 */
	public static int groundY() {
		return GROUND_Y;
	}

	/** 结构局部 y=0 对应的世界层（= 67，即「建筑落在 (0,67,0)」的那个 67）；自检与外部校验用。 */
	public static int structureBaseY() {
		return STRUCTURE_BASE_Y;
	}

	// ------------------------------------------------------------------
	// 旧版四角鬼梦屋的遗址清理
	// ------------------------------------------------------------------

	/**
	 * 清掉四角旧房子并复原地表。
	 *
	 * <p>旧版的旋转 / 镜像由玩家 UUID 确定性派生，这里用同一套派生重新算出四角占地，
	 * 只拆房子本身，不动房子以外玩家自己的改动。
	 */
	private static void clearLegacyCorners(ServerWorld world, GuimuMemoryPlot.Plot plot, LegacyPlan[] plans) {
		for (int corner = 0; corner < LEGACY_CORNER_COUNT; corner++) {
			LegacyPlan plan = plans[corner];
			int width = legacyFootprintWidth(plan.rotation());
			int depth = legacyFootprintDepth(plan.rotation());
			int[] anchor = legacyCornerAnchor(plot, corner, width, depth);
			clearLegacyCorner(world, anchor, width, depth);
		}
	}

	/** 单个旧房子占地：草方块层复原、草方块层以上清空。 */
	private static void clearLegacyCorner(ServerWorld world, int[] anchor, int width, int depth) {
		BlockPos.Mutable pos = new BlockPos.Mutable();
		int restoreY = GROUND_Y - 1;
		int maxY = GROUND_Y + LEGACY_HOUSE_HEIGHT_Y + 2;
		for (int x = 0; x < width; x++) {
			for (int z = 0; z < depth; z++) {
				int wx = anchor[0] + x;
				int wz = anchor[1] + z;
				pos.set(wx, restoreY, wz);
				if (!world.getBlockState(pos).isOf(Blocks.DIRT)) {
					world.setBlockState(pos, Blocks.DIRT.getDefaultState(), Block.NOTIFY_LISTENERS);
				}
				pos.set(wx, GROUND_Y, wz);
				if (!world.getBlockState(pos).isOf(Blocks.GRASS_BLOCK)) {
					world.setBlockState(pos, Blocks.GRASS_BLOCK.getDefaultState(), Block.NOTIFY_LISTENERS);
				}
				for (int y = GROUND_Y + 1; y <= maxY; y++) {
					pos.set(wx, y, wz);
					if (!world.getBlockState(pos).isAir()) {
						world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
					}
				}
			}
		}
	}

	/** 由玩家 UUID + 地块序号派生旧版四角的确定性方案（与旧版本实现逐位一致）。 */
	private static LegacyPlan[] legacyPlansFor(GuimuMemoryPlot.Plot plot, UUID owner) {
		long base = mixSeed(owner.getMostSignificantBits() ^ owner.getLeastSignificantBits()
				^ (long) plot.index() * GOLDEN_RATIO);
		LegacyPlan[] plans = new LegacyPlan[LEGACY_CORNER_COUNT];
		for (int corner = 0; corner < LEGACY_CORNER_COUNT; corner++) {
			Random random = Random.create(base ^ (GOLDEN_RATIO * (corner + 1L)));
			int[] allowedRotations = legacyAllowedRotations(corner);
			int rotation = allowedRotations[random.nextInt(allowedRotations.length)];
			plans[corner] = new LegacyPlan(rotation);
		}
		return plans;
	}

	/** splitmix64 混合，把 UUID 位打散成分布均匀的种子。 */
	private static long mixSeed(long value) {
		long x = value + GOLDEN_RATIO;
		x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
		x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
		return x ^ (x >>> 31);
	}

	/** 旧版每个角允许的旋转集合（门朝地块中心）。 */
	private static int[] legacyAllowedRotations(int corner) {
		return switch (corner) {
			case 0 -> new int[]{2, 3}; // 西北：东 / 南
			case 1 -> new int[]{0, 3}; // 东北：西 / 南
			case 2 -> new int[]{1, 2}; // 西南：北 / 东
			default -> new int[]{0, 1}; // 东南：西 / 北
		};
	}

	/** 旧版旋转后的世界占地宽度（X）。 */
	private static int legacyFootprintWidth(int rotation) {
		return (rotation == 1 || rotation == 3) ? LEGACY_HOUSE_DEPTH_Z : LEGACY_HOUSE_WIDTH_X;
	}

	/** 旧版旋转后的世界占地深度（Z）。 */
	private static int legacyFootprintDepth(int rotation) {
		return (rotation == 1 || rotation == 3) ? LEGACY_HOUSE_WIDTH_X : LEGACY_HOUSE_DEPTH_Z;
	}

	/** 旧版四角房子的世界最小角锚点（旋转后盒子的 minX / minZ）。 */
	private static int[] legacyCornerAnchor(GuimuMemoryPlot.Plot plot, int corner, int width, int depth) {
		return switch (corner) {
			case 0 -> new int[]{plot.minX() + LEGACY_CORNER_MARGIN, plot.minZ() + LEGACY_CORNER_MARGIN};
			case 1 -> new int[]{plot.maxX() - LEGACY_CORNER_MARGIN - (width - 1),
					plot.minZ() + LEGACY_CORNER_MARGIN};
			case 2 -> new int[]{plot.minX() + LEGACY_CORNER_MARGIN,
					plot.maxZ() - LEGACY_CORNER_MARGIN - (depth - 1)};
			default -> new int[]{plot.maxX() - LEGACY_CORNER_MARGIN - (width - 1),
					plot.maxZ() - LEGACY_CORNER_MARGIN - (depth - 1)};
		};
	}

	/**
	 * 旧版房子的内容探测：西北角锚点的墙基仍是原木 / 木板就说明四角鬼梦屋还在。
	 * 标记仍在的旧存档直接走清理，不依赖这个探测。
	 */
	private static boolean probeLegacyBuilt(ServerWorld world, GuimuMemoryPlot.Plot plot, LegacyPlan[] plans) {
		try {
			LegacyPlan first = plans[0];
			int width = legacyFootprintWidth(first.rotation());
			int depth = legacyFootprintDepth(first.rotation());
			int[] anchor = legacyCornerAnchor(plot, 0, width, depth);
			Block block = world.getBlockState(new BlockPos(anchor[0], GROUND_Y + 1, anchor[1])).getBlock();
			return block == Blocks.SPRUCE_LOG || block == Blocks.OAK_LOG
					|| block == Blocks.JUNGLE_LOG || block == Blocks.DARK_OAK_LOG
					|| block == Blocks.SPRUCE_PLANKS || block == Blocks.OAK_PLANKS
					|| block == Blocks.JUNGLE_PLANKS || block == Blocks.DARK_OAK_PLANKS;
		} catch (Throwable throwable) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void markBuilt(String siteKey) {
		BUILT_VERSION.put(siteKey, BUILDING_VERSION);
	}

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		BUILT_VERSION.clear();
		try {
			JsonObject root = JsonFiles.readOrNull(file);
			if (root != null && root.has("built") && root.get("built").isJsonArray()) {
				JsonArray array = root.getAsJsonArray("built");
				for (JsonElement element : array) {
					if (!element.isJsonObject()) {
						continue;
					}
					try {
						JsonObject object = element.getAsJsonObject();
						// 新格式按 "key" 记账；旧存档只有 "plot"（整型地块序号），换算成同一套站点键
						String key;
						if (object.has("key")) {
							key = object.get("key").getAsString();
						} else if (object.has("plot")) {
							key = siteKeyForPlot(object.get("plot").getAsInt());
						} else {
							continue;
						}
						int version = object.has("version") ? object.get("version").getAsInt() : 0;
						BUILT_VERSION.put(key, version);
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			loaded = true;
		} catch (Throwable throwable) {
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆基地建筑标记载入失败，本次不覆盖",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	private static void save() {
		if (file == null || !loaded) {
			return;
		}
		try {
			JsonObject root = new JsonObject();
			JsonArray array = new JsonArray();
			for (Map.Entry<String, Integer> entry : BUILT_VERSION.entrySet()) {
				JsonObject item = new JsonObject();
				item.addProperty("key", entry.getKey());
				// 旧键同时写回 "plot"，让手工查档的人一眼看出是第几块地
				String key = entry.getKey();
				if (key.startsWith(PLOT_KEY_PREFIX)) {
					try {
						item.addProperty("plot", Integer.parseInt(key.substring(PLOT_KEY_PREFIX.length())));
					} catch (NumberFormatException ignored) {
						// 非数字的 plot 键只写 key
					}
				}
				item.addProperty("version", entry.getValue());
				array.add(item);
			}
			root.add("built", array);
			JsonFiles.writeAtomic(file, root);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆基地建筑标记保存失败",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	private static void reset() {
		BUILT_VERSION.clear();
		RETRY_AFTER.clear();
		missingStructureWarned = false;
		file = null;
		loaded = false;
	}

	/** 旧版一座房子的确定性方案（只有旋转参与遗址清理，其它变体不影响占地）。 */
	private record LegacyPlan(int rotation) {
	}
}