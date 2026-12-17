package he.skill.memory;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import he.ExistenceOrNothingness;
import he.diag.SelfTestWatchdog;
import he.mixin.MinecraftServerAccessor;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.entry.RegistryEntryList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.WorldGenerationProgressListener;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructureSet;
import net.minecraft.text.Text;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 鬼母记忆基地的「每人一个动态维度」底座（A1）。
 *
 * <h2>为什么要动态维度</h2>
 * 旧方案是所有人共用 {@code existence_or_nothingness:guimu_memory} 一个维度、按 128×128
 * 地块分行分列排（{@link GuimuMemoryPlot}）。改成每人一个维度后：建筑只需要放在自己的
 * 维度中心 {@code (0,67,0)}，不需要再做地块网格与隔离带；授权访客直接进真实维度也就不会
 * 撞到别人的地。
 *
 * <h2>维度 key 与生命周期</h2>
 * <ul>
 *   <li>key：{@code existence_or_nothingness:guimu_base_<uuid>}，uuid 去掉连字符（36 → 32 字符）；</li>
 *   <li>维度类型复用数据包里既有的 {@code existence_or_nothingness:memory}
 *       （{@link MemoryDimension#TYPE_KEY}），不新增数据包文件，客户端也天然认得；</li>
 *   <li>运行时 {@code new ServerWorld} 挂进 {@code MinecraftServerAccessor#eon$worlds()}，
 *       与 {@link MemoryDimension} / {@link MemoryProjection} 同一套建世界代码；</li>
 *   <li><b>持久</b>：区块由同一个 {@link LevelStorage.Session} 写进
 *       {@code <存档>/dimensions/existence_or_nothingness/guimu_base_<uuid>/}，
 *       本类<b>从不删目录</b>；世界卸载后再次 {@link #get} 会用同一个 key 重建，读回磁盘区块；</li>
 *   <li>空置卸载：维度里连续 {@link #UNLOAD_IDLE_TICKS} tick 没有玩家就
 *       {@code chunkManager.close()}（会把区块刷盘）并从世界表摘掉，下次进入再重建。</li>
 * </ul>
 *
 * <h2>A1 边界</h2>
 * 本阶段只做底座：建 / 取 / 卸载 / 读回 + 一条只读调试命令。
 * 平台铺设、建筑、权限、迁移都在后续卡点，本类不碰 {@link GuimuMemoryBase#enter}。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuBaseDimensions {

	/** 维度 key 的命名空间。 */
	public static final String NAMESPACE = "existence_or_nothingness";
	/** 维度 key 的路径前缀；{@link #isBase} 与 {@link #ownerOf} 也用它兜底识别。 */
	public static final String KEY_PREFIX = "guimu_base_";
	/** 空置多久（tick）后卸载世界；60 秒，够玩家短时间往返不重建。 */
	public static final int UNLOAD_IDLE_TICKS = 1200;
	/** 区块坐标右移位数（区块边长 16 = 2^4）。 */
	private static final int CHUNK_SHIFT = 4;
	/** 调试命令里写探测方块的坐标（维度中心附近、地面上方）。 */
	private static final int PROBE_X = 8;
	private static final int PROBE_Y = 69;
	private static final int PROBE_Z = 8;

	private static final Logger LOGGER = LoggerFactory.getLogger("existence_or_nothingness/guimu_base");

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

	/** 已建维度：key → 世界句柄（权威表是服务端的 world 表，这里只做空置计时）。 */
	private static final Map<RegistryKey<World>, ServerWorld> WORLDS = new HashMap<>();
	/** 空置起始 tick：key → 开始空置的服务端 tick。 */
	private static final Map<RegistryKey<World>, Long> IDLE_SINCE = new HashMap<>();

	private static boolean initialized;

	private GuimuBaseDimensions() {
	}

	/** 注册 tick 卸载与停服清理；幂等，由 {@link GuimuMemoryBase#init()} 调用一次。 */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		ServerTickEvents.END_SERVER_TICK.register(GuimuBaseDimensions::tick);
		ServerLifecycleEvents.SERVER_STARTED.register(GuimuBaseDimensions::runSelfTestIfRequested);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> reset());
		CommandRegistrationCallback.EVENT.register(
				(dispatcher, registryAccess, environment) -> registerDebugCommands(dispatcher));
	}

	// ------------------------------------------------------------------
	// key
	// ------------------------------------------------------------------

	/** 主人的基地维度 key。 */
	public static RegistryKey<World> keyFor(UUID owner) {
		if (owner == null) {
			return null;
		}
		return RegistryKey.of(RegistryKeys.WORLD,
				new Identifier(NAMESPACE, KEY_PREFIX + owner.toString().replace("-", "")));
	}

	/** 是否基地维度（运行时表命中，或 key 前缀兜底命中）。 */
	public static boolean isBase(World world) {
		if (world == null) {
			return false;
		}
		RegistryKey<World> key = world.getRegistryKey();
		if (WORLDS.containsKey(key)) {
			return true;
		}
		Identifier id = key.getValue();
		return NAMESPACE.equals(id.getNamespace()) && id.getPath().startsWith(KEY_PREFIX);
	}

	/** 基地主人 UUID；非基地维度或 key 解析失败时返回 {@code null}。 */
	public static UUID ownerOf(World world) {
		if (world == null) {
			return null;
		}
		Identifier id = world.getRegistryKey().getValue();
		if (!NAMESPACE.equals(id.getNamespace()) || !id.getPath().startsWith(KEY_PREFIX)) {
			return null;
		}
		String text = id.getPath().substring(KEY_PREFIX.length());
		// 32 位无连字符 → 还原成标准 UUID
		if (text.length() != 32) {
			return null;
		}
		String dashed = text.substring(0, 8) + '-' + text.substring(8, 12) + '-'
				+ text.substring(12, 16) + '-' + text.substring(16, 20) + '-' + text.substring(20);
		try {
			return UUID.fromString(dashed);
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	// ------------------------------------------------------------------
	// 建 / 取 / 卸载
	// ------------------------------------------------------------------

	/**
	 * 拿主人的基地维度：世界表里有就复用，没有就用同一个 key 重建（磁盘区块自动读回）。
	 *
	 * @return 世界句柄；服务端为空、维度类型缺失或创建失败时返回 {@code null}
	 */
	public static ServerWorld get(MinecraftServer server, UUID owner) {
		if (server == null || owner == null) {
			return null;
		}
		RegistryKey<World> key = keyFor(owner);
		ServerWorld inMap = server.getWorld(key);
		if (inMap != null) {
			WORLDS.put(key, inMap);
			IDLE_SINCE.remove(key);
			return inMap;
		}
		// 世界表里没有：可能上次被空置卸载，也可能从没建过。两种都走同一个建世界流程，
		// 区别只在于磁盘上有没有区块 —— 有就自动读回，没有就是一块空地。
		ServerWorld created = create(server, key);
		if (created == null) {
			return null;
		}
		WORLDS.put(key, created);
		IDLE_SINCE.remove(key);
		return created;
	}

	/** 当前是否已经在服务端世界表里（不触发创建）。 */
	public static boolean isLoaded(MinecraftServer server, UUID owner) {
		if (server == null || owner == null) {
			return false;
		}
		return server.getWorld(keyFor(owner)) != null;
	}

	/**
	 * 当前已加载的基地维度快照（不触发创建）。
	 *
	 * <p>供基地 tick 遍历：玩家现在待在自己的维度里，旧共享维度的 {@code getPlayers()}
	 * 已经看不到人，平台补齐 / 边界拉回 / 实体清理都要按这个快照逐维度跑。
	 */
	public static List<ServerWorld> loadedWorlds(MinecraftServer server) {
		List<ServerWorld> list = new ArrayList<>();
		if (server == null) {
			return list;
		}
		for (RegistryKey<World> key : new ArrayList<>(WORLDS.keySet())) {
			ServerWorld world = server.getWorld(key);
			if (world != null) {
				list.add(world);
			}
		}
		return list;
	}

	/**
	 * 建一个基地维度。
	 *
	 * <p>与 {@link MemoryDimension#create} 的差别只有两处，都是本次 A1 的关键：
	 * <b>①不删同名目录</b>（持久化）；<b>②不生成结构</b>（结构集显式给空，避免要塞等未来卡死）。
	 */
	private static ServerWorld create(MinecraftServer server, RegistryKey<World> key) {
		try {
			Registry<DimensionType> types = server.getRegistryManager().get(RegistryKeys.DIMENSION_TYPE);
			RegistryEntry.Reference<DimensionType> type = types.entryOf(MemoryDimension.TYPE_KEY);

			Registry<Biome> biomes = server.getRegistryManager().get(RegistryKeys.BIOME);
			// 虚空生物群系：基地只靠平台与清理兜底，不需要原版地形与刷怪
			RegistryEntry.Reference<Biome> biome = biomes.entryOf(BiomeKeys.THE_VOID);

			// 结构集必须显式给空：Optional.empty() 会退化成「全部结构集」，
			// 其中 concentric rings（要塞）会在构造 ServerWorld 时 join 一个永远等不到的未来。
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
			LOGGER.info("[{}] 基地维度已加载/新建：{}（存档目录：{}）",
					ExistenceOrNothingness.MOD_ID, key.getValue(),
					DimensionType.getSaveDirectory(key, server.getSavePath(WorldSavePath.ROOT)));
			return world;
		} catch (Throwable throwable) {
			LOGGER.error("[{}] 创建基地维度失败：{}", ExistenceOrNothingness.MOD_ID, key.getValue(), throwable);
			return null;
		}
	}

	/** 空置计时与卸载；每 tick 由服务端调一次。 */
	private static void tick(MinecraftServer server) {
		checkIdleProbe(server);
		if (server == null || WORLDS.isEmpty()) {
			return;
		}
		long now = server.getTicks();
		for (RegistryKey<World> key : new ArrayList<>(WORLDS.keySet())) {
			ServerWorld world = server.getWorld(key);
			if (world == null) {
				// 世界已不在表里（停服 / 被别处摘掉）：只清本地登记
				WORLDS.remove(key);
				IDLE_SINCE.remove(key);
				continue;
			}
			if (!world.getPlayers().isEmpty()) {
				IDLE_SINCE.remove(key);
				continue;
			}
			Long since = IDLE_SINCE.get(key);
			if (since == null) {
				IDLE_SINCE.put(key, now);
				continue;
			}
			if (now - since < UNLOAD_IDLE_TICKS) {
				continue;
			}
			unload(server, world);
		}
	}

	/**
	 * 卸载一个空置的基地维度：关世界（区块 + 实体都会刷盘）并从世界表摘掉。
	 *
	 * <p>用 {@link ServerWorld#close()} 而不是只关 {@code chunkManager}：
	 * {@code ServerWorld.close()} 还会 {@code entityManager.close()}（内部先 flush 再关存储），
	 * 否则持久维度反复卸载重建时掉落的物品 / 动物会不落盘、实体存储句柄也会泄漏。
	 *
	 * <p><b>绝不删目录</b>：下次 {@link #get} 用同一个 key 重建即可读回。
	 */
	private static void unload(MinecraftServer server, ServerWorld world) {
		RegistryKey<World> key = world.getRegistryKey();
		if (!world.getPlayers().isEmpty()) {
			return;
		}
		try {
			world.close();
		} catch (Exception exception) {
			LOGGER.warn("[{}] 卸载基地维度时关闭世界失败：{}",
					ExistenceOrNothingness.MOD_ID, key.getValue(), exception);
		}
		if (server instanceof MinecraftServerAccessor accessor) {
			accessor.eon$worlds().remove(key);
		}
		WORLDS.remove(key);
		IDLE_SINCE.remove(key);
		LOGGER.info("[{}] 基地维度空置已卸载：{}（存档保留）",
				ExistenceOrNothingness.MOD_ID, key.getValue());
	}

	/** 强制卸载（调试命令 / 停机用）：不看空置时间，但有玩家就不动。 */
	public static boolean unloadNow(MinecraftServer server, UUID owner) {
		if (server == null || owner == null) {
			return false;
		}
		ServerWorld world = server.getWorld(keyFor(owner));
		if (world == null) {
			return false;
		}
		if (!world.getPlayers().isEmpty()) {
			return false;
		}
		unload(server, world);
		return true;
	}

	/** 基地存档目录（调试 / 自检用）。 */
	public static Path saveDirectory(MinecraftServer server, UUID owner) {
		if (server == null || owner == null) {
			return null;
		}
		return DimensionType.getSaveDirectory(keyFor(owner), server.getSavePath(WorldSavePath.ROOT));
	}

	/** 该基地维度里非空区块文件的总字节数；目录不存在返回 -1。 */
	public static long savedBytes(MinecraftServer server, UUID owner) {
		Path directory = saveDirectory(server, owner);
		if (directory == null || !Files.isDirectory(directory)) {
			return -1L;
		}
		try (Stream<Path> stream = Files.walk(directory)) {
			return stream.filter(Files::isRegularFile).mapToLong(path -> {
				try {
					return Files.size(path);
				} catch (IOException ignored) {
					return 0L;
				}
			}).sum();
		} catch (IOException exception) {
			return -1L;
		}
	}

	private static void reset() {
		WORLDS.clear();
		IDLE_SINCE.clear();
	}

	// ------------------------------------------------------------------
	// A1 自检（仅开发用：-Deon.a1selftest=write:<uuid> / read:<uuid>）
	// ------------------------------------------------------------------

	/** 自检开关的系统属性名；不设置时零开销、不打日志。 */
	private static final String SELFTEST_PROPERTY = "eon.a1selftest";

	/** 空置卸载自检：正在观察的主人（null 表示没在观察）。 */
	private static UUID idleProbeOwner;
	/** 空置卸载自检：出结论的 tick。 */
	private static long idleProbeDeadline;

	/** 空置卸载自检到点判定：世界应已被自动卸载，打印结论后停机。 */
	private static void checkIdleProbe(MinecraftServer server) {
		if (server == null || idleProbeOwner == null || server.getTicks() < idleProbeDeadline) {
			return;
		}
		UUID owner = idleProbeOwner;
		idleProbeOwner = null;
		idleProbeDeadline = 0L;
		boolean loaded = isLoaded(server, owner);
		LOGGER.info("[A1SELFTEST] idle auto-unload after {} ticks: loaded={} disk={}B => {}",
				UNLOAD_IDLE_TICKS + IDLE_PROBE_GRACE_TICKS, loaded, savedBytes(server, owner),
				loaded ? "FAIL（空置未自动卸载）" : "PASS");
		SelfTestWatchdog.done("a1:idle 判定完成");
		server.stop(false);
	}

	/** 调试命令要求的权限等级（2 = OP / 命令方块）。 */
	private static final int REQUIRED_PERMISSION_LEVEL = 2;

	/** 空置自检的宽限 tick：比 {@link #UNLOAD_IDLE_TICKS} 多等一会儿再判定。 */
	private static final int IDLE_PROBE_GRACE_TICKS = 60;

	/**
	 * 开发自检：按系统属性跑一次「建 → 写探测方块 → 卸载 → 重建读回」（write）
	 * 或「重启后读回」（read），然后把服务端停掉，便于脚本化验证。
	 */
	private static void runSelfTestIfRequested(MinecraftServer server) {
		String spec = System.getProperty(SELFTEST_PROPERTY);
		if (server == null || spec == null || spec.isBlank()) {
			return;
		}
		String[] parts = spec.split(":", 2);
		if (parts.length != 2) {
			LOGGER.warn("[A1SELFTEST] 参数格式错误：{}（应为 write:<uuid> / read:<uuid>）", spec);
			return;
		}
		String mode = parts[0].trim();
		UUID owner = parseLooseUuid(parts[1].trim());
		if (owner == null) {
			LOGGER.warn("[A1SELFTEST] UUID 不合法：{}", parts[1]);
			return;
		}
		// 退出看门狗：自检收尾 / 超时都由它结束 runClient 的客户端进程
		SelfTestWatchdog.arm("a1:" + mode);
		server.execute(() -> {
			boolean stopAfter = true;
			try {
				if ("write".equals(mode)) {
					selfTestWrite(server, owner);
				} else if ("read".equals(mode)) {
					selfTestRead(server, owner);
				} else if ("idle".equals(mode)) {
					selfTestIdle(server, owner);
					// idle 模式由 tick 里的 checkIdleProbe 结论出来后停机
					stopAfter = false;
				} else {
					LOGGER.warn("[A1SELFTEST] 未知模式：{}", mode);
				}
			} catch (Throwable throwable) {
				LOGGER.error("[A1SELFTEST] 异常", throwable);
			} finally {
				if (stopAfter) {
					SelfTestWatchdog.done("a1:" + mode + " 收尾");
					server.stop(false);
				}
			}
		});
	}

	private static void selfTestWrite(MinecraftServer server, UUID owner) {
		LOGGER.info("[A1SELFTEST] write start uuid={} key={} dir={}",
				owner, keyFor(owner).getValue(), saveDirectory(server, owner));
		ServerWorld world = get(server, owner);
		if (world == null) {
			LOGGER.error("[A1SELFTEST] write FAIL：维度创建失败");
			return;
		}
		LOGGER.info("[A1SELFTEST] write created world={} players={}",
				world.getRegistryKey().getValue(), world.getPlayers().size());
		world.getChunkManager().getChunk(PROBE_X >> CHUNK_SHIFT, PROBE_Z >> CHUNK_SHIFT,
				ChunkStatus.FULL, true);
		BlockPos pos = new BlockPos(PROBE_X, PROBE_Y, PROBE_Z);
		world.setBlockState(pos, Blocks.GOLD_BLOCK.getDefaultState(), Block.NOTIFY_LISTENERS);
		LOGGER.info("[A1SELFTEST] write pos={} -> {}", pos.toShortString(),
				world.getBlockState(pos).getBlock());

		boolean unloaded = unloadNow(server, owner);
		LOGGER.info("[A1SELFTEST] unload -> {}  loaded={}", unloaded, isLoaded(server, owner));
		LOGGER.info("[A1SELFTEST] disk after unload = {}B files={}",
				savedBytes(server, owner), listFiles(server, owner));

		ServerWorld again = get(server, owner);
		if (again == null) {
			LOGGER.error("[A1SELFTEST] write FAIL：卸载后重建失败");
			return;
		}
		again.getChunkManager().getChunk(PROBE_X >> CHUNK_SHIFT, PROBE_Z >> CHUNK_SHIFT,
				ChunkStatus.FULL, true);
		Block read = again.getBlockState(pos).getBlock();
		LOGGER.info("[A1SELFTEST] write reload read={} => {}",
				read, read == Blocks.GOLD_BLOCK ? "PASS" : "FAIL");
	}

	/**
	 * 空置卸载自检：建维度后什么都不做，等 {@link #UNLOAD_IDLE_TICKS} 到点，
	 * 由 {@link #checkIdleProbe} 判定是否被自动卸载。
	 */
	private static void selfTestIdle(MinecraftServer server, UUID owner) {
		ServerWorld world = get(server, owner);
		if (world == null) {
			LOGGER.error("[A1SELFTEST] idle FAIL：维度创建失败");
			SelfTestWatchdog.done("a1:idle 维度创建失败");
			server.stop(false);
			return;
		}
		idleProbeOwner = owner;
		idleProbeDeadline = server.getTicks() + UNLOAD_IDLE_TICKS + IDLE_PROBE_GRACE_TICKS;
		LOGGER.info("[A1SELFTEST] idle start world={} players={} now={} deadline={}",
				world.getRegistryKey().getValue(), world.getPlayers().size(),
				server.getTicks(), idleProbeDeadline);
	}

	private static void selfTestRead(MinecraftServer server, UUID owner) {
		LOGGER.info("[A1SELFTEST] read start uuid={} key={} dir={} disk={}B files={}",
				owner, keyFor(owner).getValue(), saveDirectory(server, owner),
				savedBytes(server, owner), listFiles(server, owner));
		ServerWorld world = get(server, owner);
		if (world == null) {
			LOGGER.error("[A1SELFTEST] read FAIL：维度重建失败");
			return;
		}
		world.getChunkManager().getChunk(PROBE_X >> CHUNK_SHIFT, PROBE_Z >> CHUNK_SHIFT,
				ChunkStatus.FULL, true);
		BlockPos pos = new BlockPos(PROBE_X, PROBE_Y, PROBE_Z);
		Block read = world.getBlockState(pos).getBlock();
		LOGGER.info("[A1SELFTEST] read pos={} = {} => {}",
				pos.toShortString(), read, read == Blocks.GOLD_BLOCK ? "PASS" : "FAIL");
	}

	/** 允许带不带连字符的 UUID 文本。 */
	public static UUID parseLooseUuid(String text) {
		if (text == null) {
			return null;
		}
		String trimmed = text.trim();
		if (trimmed.length() == 32) {
			trimmed = trimmed.substring(0, 8) + '-' + trimmed.substring(8, 12) + '-'
					+ trimmed.substring(12, 16) + '-' + trimmed.substring(16, 20) + '-'
					+ trimmed.substring(20);
		}
		try {
			return UUID.fromString(trimmed);
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	/** 该基地存档目录下的相对文件列表（自检 / 排障用）。 */
	private static List<String> listFiles(MinecraftServer server, UUID owner) {
		Path directory = saveDirectory(server, owner);
		List<String> files = new ArrayList<>();
		if (directory == null || !Files.isDirectory(directory)) {
			return files;
		}
		try (Stream<Path> stream = Files.walk(directory)) {
			stream.filter(Files::isRegularFile)
					.forEach(path -> files.add(directory.relativize(path).toString()));
		} catch (IOException ignored) {
			// 目录遍历失败不影响自检结论
		}
		return files;
	}

	// ------------------------------------------------------------------
	// 调试命令（A1 自检入口；正式出入口在 A3 才接）
	// ------------------------------------------------------------------

	/**
	 * {@code /guimu basedim ensure|probe|check|info|unload <uuid>}。
	 *
	 * <p>控制台可用（不需要玩家），用来做「建 → 写 → 卸载 → 重启 → 读回」的闭环自检。
	 */
	private static void registerDebugCommands(CommandDispatcher<ServerCommandSource> dispatcher) {
		if (dispatcher == null) {
			return;
		}
		CommandNode<ServerCommandSource> root = dispatcher.getRoot().getChild("guimu");
		if (root == null) {
			root = dispatcher.register(CommandManager.literal("guimu"));
		}
		addIfAbsent(root, CommandManager.literal("basedim")
				// 调试命令会把维度建/卸，必须限管理员（默认权限等级 2：命令方块 / OP）
				.requires(source -> source.hasPermissionLevel(REQUIRED_PERMISSION_LEVEL))
				.then(CommandManager.literal("ensure")
						.then(CommandManager.argument("uuid", StringArgumentType.string())
								.executes(context -> runEnsure(context.getSource(),
										StringArgumentType.getString(context, "uuid")))))
				.then(CommandManager.literal("probe")
						.then(CommandManager.argument("uuid", StringArgumentType.string())
								.executes(context -> runProbe(context.getSource(),
										StringArgumentType.getString(context, "uuid")))))
				.then(CommandManager.literal("check")
						.then(CommandManager.argument("uuid", StringArgumentType.string())
								.executes(context -> runCheck(context.getSource(),
										StringArgumentType.getString(context, "uuid")))))
				.then(CommandManager.literal("info")
						.then(CommandManager.argument("uuid", StringArgumentType.string())
								.executes(context -> runInfo(context.getSource(),
										StringArgumentType.getString(context, "uuid")))))
				.then(CommandManager.literal("unload")
						.then(CommandManager.argument("uuid", StringArgumentType.string())
								.executes(context -> runUnload(context.getSource(),
										StringArgumentType.getString(context, "uuid"))))));
	}

	private static int runEnsure(ServerCommandSource source, String uuidText) {
		UUID owner = parseUuid(source, uuidText);
		if (owner == null) {
			return 0;
		}
		MinecraftServer server = source.getServer();
		ServerWorld world = get(server, owner);
		if (world == null) {
			source.sendError(Text.literal("基地维度创建失败：" + keyFor(owner).getValue()));
			return 0;
		}
		source.sendFeedback(() -> Text.literal("已就绪 " + world.getRegistryKey().getValue()
				+ " 玩家数=" + world.getPlayers().size()
				+ " 磁盘占用=" + savedBytes(server, owner) + "B"), false);
		return 1;
	}

	private static int runProbe(ServerCommandSource source, String uuidText) {
		UUID owner = parseUuid(source, uuidText);
		if (owner == null) {
			return 0;
		}
		MinecraftServer server = source.getServer();
		ServerWorld world = get(server, owner);
		if (world == null) {
			source.sendError(Text.literal("基地维度创建失败"));
			return 0;
		}
		// 强制加载目标区块再写：未加载区块上 setBlockState 会被丢弃
		world.getChunkManager().getChunk(PROBE_X >> CHUNK_SHIFT, PROBE_Z >> CHUNK_SHIFT,
				ChunkStatus.FULL, true);
		BlockPos pos = new BlockPos(PROBE_X, PROBE_Y, PROBE_Z);
		world.setBlockState(pos, Blocks.GOLD_BLOCK.getDefaultState(), Block.NOTIFY_LISTENERS);
		Block read = world.getBlockState(pos).getBlock();
		source.sendFeedback(() -> Text.literal("写入探测方块 " + pos.toShortString()
				+ " → 读回 " + read + "（" + (read == Blocks.GOLD_BLOCK ? "一致" : "不一致") + "）"), false);
		return 1;
	}

	private static int runCheck(ServerCommandSource source, String uuidText) {
		UUID owner = parseUuid(source, uuidText);
		if (owner == null) {
			return 0;
		}
		MinecraftServer server = source.getServer();
		ServerWorld world = get(server, owner);
		if (world == null) {
			source.sendError(Text.literal("基地维度创建失败"));
			return 0;
		}
		world.getChunkManager().getChunk(PROBE_X >> CHUNK_SHIFT, PROBE_Z >> CHUNK_SHIFT,
				ChunkStatus.FULL, true);
		BlockPos pos = new BlockPos(PROBE_X, PROBE_Y, PROBE_Z);
		Block read = world.getBlockState(pos).getBlock();
		boolean ok = read == Blocks.GOLD_BLOCK;
		String text = "读回探测方块 " + pos.toShortString() + " = " + read
				+ "（" + (ok ? "持久化通过" : "持久化失败/未写入") + "）";
		source.sendFeedback(() -> Text.literal(text), false);
		LOGGER.info("[{}] A1 自检 check uuid={} → {}", ExistenceOrNothingness.MOD_ID, uuidText, text);
		return ok ? 1 : 0;
	}

	private static int runInfo(ServerCommandSource source, String uuidText) {
		UUID owner = parseUuid(source, uuidText);
		if (owner == null) {
			return 0;
		}
		MinecraftServer server = source.getServer();
		RegistryKey<World> key = keyFor(owner);
		ServerWorld world = server.getWorld(key);
		Path directory = saveDirectory(server, owner);
		List<String> files = new ArrayList<>();
		if (directory != null && Files.isDirectory(directory)) {
			try (Stream<Path> stream = Files.walk(directory)) {
				stream.filter(Files::isRegularFile).forEach(path ->
						files.add(directory.relativize(path).toString()));
			} catch (IOException ignored) {
				// 目录遍历失败不影响信息输出
			}
		}
		source.sendFeedback(() -> Text.literal("key=" + key.getValue()
				+ " 已加载=" + (world != null)
				+ " 玩家数=" + (world == null ? "-" : world.getPlayers().size())
				+ " 磁盘=" + savedBytes(server, owner) + "B"
				+ " 文件=" + files), false);
		return 1;
	}

	private static int runUnload(ServerCommandSource source, String uuidText) {
		UUID owner = parseUuid(source, uuidText);
		if (owner == null) {
			return 0;
		}
		MinecraftServer server = source.getServer();
		boolean unloaded = unloadNow(server, owner);
		source.sendFeedback(() -> Text.literal(unloaded
				? "已卸载基地维度（存档保留）"
				: "未卸载：世界未加载或里面还有玩家"), false);
		return unloaded ? 1 : 0;
	}

	private static UUID parseUuid(ServerCommandSource source, String text) {
		String trimmed = text == null ? "" : text.trim();
		if (trimmed.length() == 32) {
			trimmed = trimmed.substring(0, 8) + '-' + trimmed.substring(8, 12) + '-'
					+ trimmed.substring(12, 16) + '-' + trimmed.substring(16, 20) + '-'
					+ trimmed.substring(20);
		}
		try {
			return UUID.fromString(trimmed);
		} catch (IllegalArgumentException exception) {
			source.sendError(Text.literal("UUID 不合法：" + text));
			return null;
		}
	}

	/** 同名子节点已存在则不重复添加（幂等合并）。 */
	private static void addIfAbsent(CommandNode<ServerCommandSource> parent,
									LiteralArgumentBuilder<ServerCommandSource> builder) {
		CommandNode<ServerCommandSource> node = builder.build();
		if (parent.getChild(node.getName()) == null) {
			parent.addChild(node);
		}
	}
}