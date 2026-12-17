package he.skill.memory;

import he.ExistenceOrNothingness;
import he.mixin.MinecraftServerAccessor;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.PressurePlateBlock;
import net.minecraft.block.TripwireBlock;
import net.minecraft.block.TripwireHookBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.entry.RegistryEntryList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.WorldGenerationProgressListener;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructureSet;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.random.RandomSequencesState;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.BiomeKeys;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.dimension.DimensionOptions;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.gen.chunk.FlatChunkGenerator;
import net.minecraft.world.gen.chunk.FlatChunkGeneratorConfig;
import net.minecraft.world.level.ServerWorldProperties;
import net.minecraft.world.level.storage.LevelStorage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 鬼母记忆线的「镜像副本」生命周期与只读保护（接口契约「三 · D」）。
 *
 * <p>两种模式：
 * <ul>
 *   <li>{@link Mode#READ_ONLY}：别人的记忆。复制 owner 真实地块（含箱子等方块实体 NBT）
 *       到一个独立临时世界，进入者只能看：不能改方块、不能开箱子拿东西、压力板/绊线
 *       等触发型陷阱在复制时直接不复制、副本内一切伤害取消（战斗关闭）。</li>
 *   <li>{@link Mode#COMBAT}：回忆杀对人分支（E 包 {@link GuimuMemoryCombat}）。同样复制
 *       owner 地块，但机关/陷阱/箱子全部保留生效；方块保护策略由
 *       {@link #blocksProtected} 统一给出——只有副本 owner（基地主人）能改，其余人拦。
 *       战斗内的死亡/结算由 E 包自己管，本类只负责建副本、查身份、销毁。</li>
 * </ul>
 *
 * <h2>为什么是「真临时世界」而不是降级成同维度镜像地块</h2>
 * 本工程已有 {@link MemoryDimension} 验证过的临时世界做法：运行时 new 一个独立
 * {@link ServerWorld} 挂进 {@link MinecraftServerAccessor#eon$worlds()}（世界 tick、
 * 玩家传送、区块加载都依赖这张表，所以存活期间必须在表里），{@link #destroy} 时把玩家
 * 送出、从世界表摘除、{@code chunkManager.close()} 并删掉该世界的存档目录。正常销毁后
 * 不残留任何区块；若服务器在副本存活时崩溃，会留下同名目录，下次 {@link #create} 时
 * 按 key 先删旧目录再建，不会读到上一次崩溃的区块。因此这里不降级到「同一持久维度里的
 * 镜像地块」。
 *
 * <h2>世界 key 规则</h2>
 * {@code existence_or_nothingness:guimu_mirror_<ownerUuid>_<mode>}，其中 mode 为
 * {@code read_only} / {@code combat}。同一 owner 同一 mode 全局只有一份（幂等返回），
 * 只读与战斗互不复用同一个 key。维度类型复用数据包里既有的
 * {@code existence_or_nothingness:memory}（{@link MemoryDimension#TYPE_KEY}，
 * min_y=0/height=256、无怪物生成），不新增数据包文件。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryProjection {

	/** 镜像世界 key 的命名空间，与本模组其它维度一致。 */
	public static final String NAMESPACE = "existence_or_nothingness";
	/** 镜像世界 key 的路径前缀；{@link #isProjection} 也用它做兜底识别。 */
	public static final String KEY_PREFIX = "guimu_mirror_";
	/** 只读副本里不复制的触发型方块后缀（压力板）。 */
	private static final String MODE_READ_ONLY = "read_only";
	/** 战斗副本的 key 后缀。 */
	private static final String MODE_COMBAT = "combat";

	/** 区块边长（格），用于把地块坐标换算成区块坐标强制加载源/目标区块。 */
	private static final int CHUNK_SIZE = 16;

	/** 镜像副本使用的维度类型：复用旧临时记忆世界的 memory 类型，不新增数据包。 */
	public static final RegistryKey<DimensionType> TYPE_KEY = MemoryDimension.TYPE_KEY;

	private static final WorldGenerationProgressListener NO_PROGRESS = new WorldGenerationProgressListener() {
		@Override
		public void start(ChunkPos spawnPos) {
		}

		@Override
		public void setChunkStatus(ChunkPos pos, ChunkStatus status) {
		}

		@Override
		public void start() {
		}

		@Override
		public void stop() {
		}
	};

	/** 世界 key → 副本信息（运行时权威表）。 */
	private static final Map<RegistryKey<World>, Info> BY_KEY = new HashMap<>();
	/** owner+mode 复合键 → 世界 key，保证同一 owner 同一 mode 只有一份。 */
	private static final Map<String, RegistryKey<World>> BY_OWNER_MODE = new HashMap<>();

	/** 只读保护事件只注册一次。 */
	private static boolean eventsRegistered;

	private MemoryProjection() {
	}

	/** 副本模式。 */
	public enum Mode {
		/** 只读投影：进入者只能看，不能改/拿/触发陷阱，伤害全取消。 */
		READ_ONLY(MODE_READ_ONLY),
		/** 战斗副本：机关生效，只有 owner 能改方块，战斗逻辑归 E 包。 */
		COMBAT(MODE_COMBAT);

		private final String path;

		Mode(String path) {
			this.path = path;
		}

		/** 世界 key 里使用的路径后缀。 */
		public String path() {
			return path;
		}
	}

	/** 一份存活副本的运行时信息（世界 key 即 {@link #BY_KEY} 的键，无需重复存）。 */
	private record Info(UUID owner, Mode mode) {
	}

	// ------------------------------------------------------------------
	// 生命周期
	// ------------------------------------------------------------------

	/**
	 * 注册只读保护事件。幂等，可重复调用；{@link #create} 内部也会兜底调一次。
	 *
	 * <p>只对 {@link Mode#READ_ONLY} 生效；{@link Mode#COMBAT} 的方块保护由 E 包
	 * {@code GuimuMemoryCombat} 自己的事件处理，这里直接放行，避免重复拦截。
	 */
	public static void init() {
		if (eventsRegistered) {
			return;
		}
		eventsRegistered = true;

		// 右键方块：开箱子/按按钮/开门/放置方块等一切方块交互，只读副本一律 FAIL。
		// 只门控 READ_ONLY；COMBAT 副本的方块保护由 E 包 GuimuMemoryCombat 自己的事件处理。
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (player instanceof ServerPlayerEntity serverPlayer
					&& world instanceof ServerWorld serverWorld
					&& modeOf(serverWorld) == Mode.READ_ONLY
					&& blocksProtected(serverWorld, serverPlayer)) {
				return ActionResult.FAIL;
			}
			return ActionResult.PASS;
		});

		// 左键攻击方块：只读副本禁止
		AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
			if (player instanceof ServerPlayerEntity serverPlayer
					&& world instanceof ServerWorld serverWorld
					&& modeOf(serverWorld) == Mode.READ_ONLY
					&& blocksProtected(serverWorld, serverPlayer)) {
				return ActionResult.FAIL;
			}
			return ActionResult.PASS;
		});

		// 破坏方块：只读副本取消（返回 false）
		PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
			if (player instanceof ServerPlayerEntity serverPlayer
					&& world instanceof ServerWorld serverWorld
					&& modeOf(serverWorld) == Mode.READ_ONLY
					&& blocksProtected(serverWorld, serverPlayer)) {
				return false;
			}
			return true;
		});

		// 只读副本战斗关闭：副本内一切伤害取消（陷阱/ PVP / 掉落伤害都不造成伤害）
		ServerLivingEntityEvents.ALLOW_DAMAGE.register((LivingEntity entity, DamageSource source, float amount) -> {
			World world = entity.getWorld();
			if (world != null && modeOf(world) == Mode.READ_ONLY) {
				return false;
			}
			return true;
		});

		ExistenceOrNothingness.LOGGER.info("[{}] 记忆镜像副本（MemoryProjection）保护事件已注册",
				ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 创建（或复用）一份 owner 的镜像副本，并把 owner 真实地块复制进去。
	 *
	 * @param server 服务端
	 * @param owner  地块主人 UUID（副本 owner，也是唯一可在战斗副本里改方块的人）
	 * @param mode   只读 / 战斗
	 * @return 副本世界；参数非法、维度类型缺失或创建失败时返回 {@code null}
	 */
	public static ServerWorld create(MinecraftServer server, UUID owner, Mode mode) {
		if (server == null || owner == null || mode == null) {
			return null;
		}
		init();

		String composite = compositeKey(owner, mode);
		RegistryKey<World> existingKey = BY_OWNER_MODE.get(composite);
		if (existingKey != null) {
			ServerWorld existing = server.getWorld(existingKey);
			if (existing != null) {
				return existing;
			}
			// 旧句柄已失效（世界已从服务器 world 表卸载），清掉登记后重建
			BY_OWNER_MODE.remove(composite);
			BY_KEY.remove(existingKey);
		}

		RegistryKey<World> key = worldKey(owner, mode);
		ServerWorld inMap = server.getWorld(key);
		if (inMap != null) {
			register(owner, mode, key);
			return inMap;
		}

		// 同名旧目录（上次崩溃残留）先删，避免读到旧区块
		deleteDirectory(DimensionType.getSaveDirectory(key, server.getSavePath(WorldSavePath.ROOT)));

		ServerWorld world = buildWorld(server, key);
		if (world == null) {
			return null;
		}
		copyPlot(server, world, owner, mode);
		register(owner, mode, key);
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆镜像副本已创建：{} owner={} mode={}",
				ExistenceOrNothingness.MOD_ID, key.getValue(), owner, mode);
		return world;
	}

	/**
	 * 销毁副本：把残留玩家送回主世界出生点、从世界表摘除、关区块管理器、删存档目录。
	 *
	 * <p>正常流程里调用方（{@code GuimuMemoryAccess.exitOther} / E 包结算）会先把玩家
	 * 传送回各自原坐标，这里的玩家疏散只是兜底。
	 */
	public static void destroy(MinecraftServer server, ServerWorld copy) {
		if (server == null || copy == null) {
			return;
		}
		RegistryKey<World> key = copy.getRegistryKey();
		Info info = BY_KEY.remove(key);
		if (info != null) {
			BY_OWNER_MODE.remove(compositeKey(info.owner(), info.mode()));
		}

		MinecraftServerAccessor accessor = (MinecraftServerAccessor) server;
		accessor.eon$worlds().remove(key);

		// 兜底：副本里若还有人，先送回主世界出生点，避免玩家卡在已卸载维度
		ServerWorld overworld = server.getOverworld();
		if (overworld != null) {
			BlockPos spawn = overworld.getSpawnPos();
			for (ServerPlayerEntity player : new ArrayList<>(copy.getPlayers())) {
				if (player.isRemoved()) {
					continue;
				}
				player.teleport(overworld, spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D,
						player.getYaw(), player.getPitch());
			}
		}

		try {
			copy.getChunkManager().close();
		} catch (IOException exception) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 关闭记忆镜像副本区块管理器失败：{}",
					ExistenceOrNothingness.MOD_ID, key.getValue(), exception);
		}

		try {
			Path directory = DimensionType.getSaveDirectory(key, server.getSavePath(WorldSavePath.ROOT));
			deleteDirectory(directory);
		} catch (RuntimeException exception) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 清理记忆镜像副本目录失败：{}",
					ExistenceOrNothingness.MOD_ID, key.getValue(), exception);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆镜像副本已销毁：{}", ExistenceOrNothingness.MOD_ID, key.getValue());
	}

	// ------------------------------------------------------------------
	// 查询
	// ------------------------------------------------------------------

	/** 是否为记忆镜像副本世界（运行时表命中，或 key 前缀兜底命中）。 */
	public static boolean isProjection(World world) {
		if (world == null) {
			return false;
		}
		RegistryKey<World> key = world.getRegistryKey();
		if (BY_KEY.containsKey(key)) {
			return true;
		}
		Identifier id = key.getValue();
		return NAMESPACE.equals(id.getNamespace()) && id.getPath().startsWith(KEY_PREFIX);
	}

	/** 副本模式；非副本或无法识别时返回 {@code null}。 */
	public static Mode modeOf(World world) {
		if (world == null) {
			return null;
		}
		Info info = BY_KEY.get(world.getRegistryKey());
		if (info != null) {
			return info.mode();
		}
		Info parsed = parseKey(world.getRegistryKey());
		return parsed == null ? null : parsed.mode();
	}

	/** 副本 owner UUID；非副本或无法识别时返回 {@code null}。 */
	public static UUID ownerOf(World world) {
		if (world == null) {
			return null;
		}
		Info info = BY_KEY.get(world.getRegistryKey());
		if (info != null) {
			return info.owner();
		}
		Info parsed = parseKey(world.getRegistryKey());
		return parsed == null ? null : parsed.owner();
	}

	/**
	 * 该玩家在这个世界里是否被禁止改动方块（统一保护策略，E 包战斗副本也走这里）。
	 *
	 * <ul>
	 *   <li>非副本世界：{@code false}，主人自己的真实地块完全不受影响；</li>
	 *   <li>{@link Mode#READ_ONLY}：对所有人生效（只读副本谁都不能改）；</li>
	 *   <li>{@link Mode#COMBAT}：只有 owner（基地主人）能改，其余人（施法者/进入者）拦截。</li>
	 * </ul>
	 */
	public static boolean blocksProtected(World world, ServerPlayerEntity player) {
		if (world == null || player == null || !isProjection(world)) {
			return false;
		}
		Mode mode = modeOf(world);
		if (mode == Mode.READ_ONLY) {
			return true;
		}
		if (mode == Mode.COMBAT) {
			UUID owner = ownerOf(world);
			return owner == null || !owner.equals(player.getUuid());
		}
		// 识别不出模式时按最严处理，避免误放行
		return true;
	}

	// ------------------------------------------------------------------
	// 世界构建 / 地块复制
	// ------------------------------------------------------------------

	private static ServerWorld buildWorld(MinecraftServer server, RegistryKey<World> key) {
		try {
			Registry<DimensionType> types = server.getRegistryManager().get(RegistryKeys.DIMENSION_TYPE);
			RegistryEntry.Reference<DimensionType> type = types.entryOf(TYPE_KEY);

			Registry<Biome> biomes = server.getRegistryManager().get(RegistryKeys.BIOME);
			// 临时镜像用虚空生物群系：与 MemoryDimension 一致，避免额外生物/草色干扰
			RegistryEntry.Reference<Biome> biome = biomes.entryOf(BiomeKeys.THE_VOID);

			// 结构集必须显式给空：Optional.empty() 会退化成「全部结构集」，
			// 其中 concentric rings 会在构造 ServerWorld 时 join 一个永远等不到的未来。
			Optional<RegistryEntryList<StructureSet>> noStructures =
					Optional.of(RegistryEntryList.<StructureSet>of());
			FlatChunkGeneratorConfig config = new FlatChunkGeneratorConfig(noStructures, biome, List.of());
			config.updateLayerBlocks();
			DimensionOptions options = new DimensionOptions(type, new FlatChunkGenerator(config));

			MinecraftServerAccessor accessor = (MinecraftServerAccessor) server;
			ServerWorldProperties delegate = server.getSaveProperties().getMainWorldProperties();
			LevelStorage.Session session = accessor.eon$session();
			long seed = server.getOverworld().getSeed();

			ServerWorld world = new ServerWorld(server, accessor.eon$workerExecutor(), session,
					new MemoryWorldProperties(delegate), key, options, NO_PROGRESS, false, seed,
					List.of(), false, new RandomSequencesState(seed));
			accessor.eon$worlds().put(key, world);
			return world;
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.error("[{}] 创建记忆镜像副本失败：{}",
					ExistenceOrNothingness.MOD_ID, key.getValue(), throwable);
			return null;
		}
	}

	/**
	 * 把 owner 真实基地维度 {@code guimu_base_<owner>} 中心 128×128 站点的方块与方块实体 NBT
	 * 按相同坐标复制进镜像世界（A3-08：复制源从旧 {@link GuimuMemoryBase#KEY} 共享维度的
	 * 网格地块，改为 owner 的真实基地维度，含平台 / 建筑 / 箱子等方块实体）。
	 *
	 * <p>只读模式下跳过压力板/绊线等触发型方块，从源头保证「陷阱不响应」；
	 * 战斗模式全部复制，机关生效。
	 */
	private static void copyPlot(MinecraftServer server, ServerWorld target, UUID owner, Mode mode) {
		// A3-08：源 = owner 的真实基地维度（get 会按需创建 / 加载，与访客进入走同一入口）
		ServerWorld source = GuimuBaseDimensions.get(server, owner);
		if (source == null) {
			return;
		}
		// 幂等确保源站点已铺平台与主建筑：owner 可能从未真正进入过；COMBAT 由 E 包在 owner
		// 在线时触发，READ_ONLY 预览路径保留，这里统一兜底，避免复制出空站点。
		try {
			GuimuBaseLayout.ensure(source, owner);
		} catch (Throwable ensureError) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 复制前确保源基地站点失败 owner={}: {}",
					ExistenceOrNothingness.MOD_ID, owner, ensureError.toString());
		}
		// 真实基地维度的站点固定为中心 (0,0) 的 128×128（GuimuBaseLayout.plot），与维度内建筑一致
		GuimuMemoryPlot.Plot plot = GuimuBaseLayout.plot();

		// owner 可能不在线、源地块区块已卸载：先同步强制加载整个地块的区块，
		// 否则 getBlockState 会读到空气，复制出空地块。
		int minChunkX = plot.minX() / CHUNK_SIZE;
		int maxChunkX = plot.maxX() / CHUNK_SIZE;
		int minChunkZ = plot.minZ() / CHUNK_SIZE;
		int maxChunkZ = plot.maxZ() / CHUNK_SIZE;
		for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
			for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
				// owner 可能离线、源区块未加载；目标是刚建的空世界，两边都强制加载，
				// 否则 getBlockState 会读到空气、setBlockState 可能打到未加载区块导致复制不全。
				source.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
				target.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
			}
		}

		BlockPos.Mutable pos = new BlockPos.Mutable();
		// 纵向按源维度完整高度复制（从地块平台 BASE_Y 到维度顶），避免截断玩家建的高楼；
		// 目标副本复用同一个 memory 维度类型（min_y=0/height=256），坐标天然合法。
		int bottomY = Math.max(GuimuMemoryPlot.BASE_Y, source.getBottomY());
		int topY = source.getBottomY() + source.getHeight() - 1;
		for (int x = plot.minX(); x <= plot.maxX(); x++) {
			for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
				for (int y = bottomY; y <= topY; y++) {
					pos.set(x, y, z);
					BlockState state = source.getBlockState(pos);
					if (state.isAir()) {
						continue;
					}
					if (mode == Mode.READ_ONLY && isTrapTrigger(state)) {
						// 只读副本不复制触发型陷阱：压力板/绊线/绊线钩不响应
						continue;
					}
					target.setBlockState(pos, state, Block.NOTIFY_LISTENERS);

					// 箱子/熔炉/酿造台等方块实体：复制完整 NBT（含物品栏），
					// 先 setBlockState 让目标生成对应 BlockEntity，再 readNbt 灌数据。
					BlockEntity sourceEntity = source.getBlockEntity(pos);
					if (sourceEntity != null) {
						BlockEntity targetEntity = target.getBlockEntity(pos);
						if (targetEntity != null) {
							try {
								targetEntity.readNbt(sourceEntity.createNbt());
							} catch (Throwable throwable) {
								// 单个方块实体复制失败不影响其余方块
								ExistenceOrNothingness.LOGGER.warn("[{}] 复制方块实体失败 at {}: {}",
										ExistenceOrNothingness.MOD_ID, pos, throwable.toString());
							}
						}
					}
				}
			}
		}
	}

	/** 压力板（含重型/轻型称重板）、绊线、绊线钩这类会被实体碰撞触发的方块。 */
	private static boolean isTrapTrigger(BlockState state) {
		Block block = state.getBlock();
		return block instanceof PressurePlateBlock
				|| block instanceof TripwireBlock
				|| block instanceof TripwireHookBlock;
	}

	// ------------------------------------------------------------------
	// key / 登记 / 目录清理
	// ------------------------------------------------------------------

	private static void register(UUID owner, Mode mode, RegistryKey<World> key) {
		BY_KEY.put(key, new Info(owner, mode));
		BY_OWNER_MODE.put(compositeKey(owner, mode), key);
	}

	private static String compositeKey(UUID owner, Mode mode) {
		return owner.toString() + '|' + mode.name();
	}

	private static RegistryKey<World> worldKey(UUID owner, Mode mode) {
		return RegistryKey.of(RegistryKeys.WORLD,
				new Identifier(NAMESPACE, KEY_PREFIX + owner.toString() + '_' + mode.path()));
	}

	/** 从 key 路径反解 owner/mode（运行时表丢失时的兜底识别）。 */
	private static Info parseKey(RegistryKey<World> key) {
		if (key == null) {
			return null;
		}
		Identifier id = key.getValue();
		if (!NAMESPACE.equals(id.getNamespace()) || !id.getPath().startsWith(KEY_PREFIX)) {
			return null;
		}
		String rest = id.getPath().substring(KEY_PREFIX.length());
		Mode mode;
		String ownerText;
		if (rest.endsWith('_' + MODE_READ_ONLY)) {
			mode = Mode.READ_ONLY;
			ownerText = rest.substring(0, rest.length() - MODE_READ_ONLY.length() - 1);
		} else if (rest.endsWith('_' + MODE_COMBAT)) {
			mode = Mode.COMBAT;
			ownerText = rest.substring(0, rest.length() - MODE_COMBAT.length() - 1);
		} else {
			return null;
		}
		try {
			return new Info(UUID.fromString(ownerText), mode);
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	private static void deleteDirectory(Path directory) {
		if (directory == null || !Files.exists(directory)) {
			return;
		}
		try (Stream<Path> paths = Files.walk(directory)) {
			paths.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (IOException ignored) {
					// 删不掉的残留文件不阻断销毁流程
				}
			});
		} catch (IOException ignored) {
			// 目录遍历失败时留给下次 create 的同名清理兜底
		}
	}
}
