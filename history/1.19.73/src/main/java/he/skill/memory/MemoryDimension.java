package he.skill.memory;

import he.mixin.MinecraftServerAccessor;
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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * 临时记忆世界。
 *
 * <p>不注册常驻维度：每次入侵时用 {@code existence_or_nothingness:memory} 这个
 * 维度类型，在运行时 new 一个独立的 {@link ServerWorld} 挂进服务端世界表；
 * 退出时把玩家传回、从世界表摘掉、关掉区块管理器并删掉该世界的存档目录。
 *
 * <p>维度类型本身仍由数据包注册，客户端能认出它，所以不需要任何前置。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryDimension {

	/**
	 * 数据包里的维度类型：existence_or_nothingness:memory。
	 *
	 * <p>垂直边界不在本类硬编码：它由
	 * {@code data/existence_or_nothingness/dimension_type/memory.json} 的
	 * min_y/height 决定，必须与 {@link MemoryVolume#RADIUS_Y}（垂直半高 64）
	 * 和 MemoryShell 的 baseY/offsetY 回放映射一致：当前 JSON 为 min_y=0、height=256，
	 * baseY=64 时回放区间 y∈[0,127] 天然落在合法高度内，无需改数据包、也不越界。
	 * 若日后调整 JSON 高度或 baseY，必须同步复核这两个常量。
	 */
	public static final RegistryKey<DimensionType> TYPE_KEY = RegistryKey.of(RegistryKeys.DIMENSION_TYPE,
			new Identifier("existence_or_nothingness", "memory"));

	private static final Logger LOGGER = LoggerFactory.getLogger("existence_or_nothingness/memory");

	private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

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

	private MemoryDimension() {
	}

	/**
	 * 建一个临时记忆世界。
	 *
	 * @return 世界句柄；维度类型没加载或创建失败时返回 {@code null}
	 */
	public static Handle create(MinecraftServer server) {
		if (server == null) {
			return null;
		}
		try {
			Registry<DimensionType> types = server.getRegistryManager().get(RegistryKeys.DIMENSION_TYPE);
			RegistryEntry.Reference<DimensionType> type = types.entryOf(TYPE_KEY);

			Registry<Biome> biomes = server.getRegistryManager().get(RegistryKeys.BIOME);
			RegistryEntry.Reference<Biome> biome = biomes.entryOf(BiomeKeys.THE_VOID);

			// 结构集必须显式给空：Optional.empty() 会退化成“全部结构集”，
			// 其中 concentric rings（要塞）会在构造 ServerWorld 时 join 一个
			// 永远等不到的未来，直接把服务端线程卡死。
			Optional<RegistryEntryList<StructureSet>> noStructures =
					Optional.of(RegistryEntryList.<StructureSet>of());
			FlatChunkGeneratorConfig config = new FlatChunkGeneratorConfig(noStructures, biome, List.of());
			config.updateLayerBlocks();
			DimensionOptions options = new DimensionOptions(type, new FlatChunkGenerator(config));

			MinecraftServerAccessor accessor = (MinecraftServerAccessor) server;
			Map<RegistryKey<World>, ServerWorld> worlds = accessor.eon$worlds();

			int id = NEXT_ID.getAndIncrement();
			RegistryKey<World> key;
			do {
				key = RegistryKey.of(RegistryKeys.WORLD,
						new Identifier("existence_or_nothingness", "memory_" + id));
				id = NEXT_ID.getAndIncrement();
			} while (worlds.containsKey(key));

			// 同名的旧世界目录如果还在，先删掉，避免加载上一次崩溃留下的区块
			deleteDirectory(DimensionType.getSaveDirectory(key, server.getSavePath(WorldSavePath.ROOT)));

			ServerWorldProperties delegate = server.getSaveProperties().getMainWorldProperties();
			LevelStorage.Session session = accessor.eon$session();
			long seed = server.getOverworld().getSeed();

			ServerWorld world = new ServerWorld(server, accessor.eon$workerExecutor(), session,
					new MemoryWorldProperties(delegate), key, options, NO_PROGRESS, false, seed,
					List.of(), false, new RandomSequencesState(seed));

			worlds.put(key, world);
			return new Handle(server, world, key);
		} catch (RuntimeException exception) {
			LOGGER.error("创建临时记忆世界失败", exception);
			return null;
		}
	}

	/** 摘掉临时世界、关区块管理器、删存档目录。 */
	public static void release(Handle handle) {
		if (handle == null) {
			return;
		}
		MinecraftServer server = handle.server;
		MinecraftServerAccessor accessor = (MinecraftServerAccessor) server;
		accessor.eon$worlds().remove(handle.key);

		ServerWorld overworld = server.getOverworld();
		for (ServerPlayerEntity player : new ArrayList<>(handle.world.getPlayers())) {
			if (player.isRemoved()) {
				continue;
			}
			BlockPos spawn = overworld.getSpawnPos();
			player.teleport(overworld, spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5,
					player.getYaw(), player.getPitch());
		}

		try {
			handle.world.getChunkManager().close();
		} catch (IOException exception) {
			LOGGER.warn("关闭临时记忆世界失败: {}", handle.key.getValue(), exception);
		}

		try {
			Path directory = DimensionType.getSaveDirectory(handle.key,
					server.getSavePath(WorldSavePath.ROOT));
			deleteDirectory(directory);
		} catch (RuntimeException exception) {
			LOGGER.warn("清理临时记忆世界目录失败: {}", handle.key.getValue(), exception);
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
				}
			});
		} catch (IOException ignored) {
		}
	}

	public static final class Handle {
		public final MinecraftServer server;
		public final ServerWorld world;
		public final RegistryKey<World> key;

		private Handle(MinecraftServer server, ServerWorld world, RegistryKey<World> key) {
			this.server = server;
			this.world = world;
			this.key = key;
		}
	}
}
