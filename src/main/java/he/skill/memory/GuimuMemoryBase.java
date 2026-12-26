package he.skill.memory;

import he.ExistenceOrNothingness;
import he.mixin.MinecraftServerAccessor;
import he.skill.GuimuRevival;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.passive.TameableEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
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
import net.minecraft.util.math.Box;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.random.Random;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 鬼母的持久记忆基地。
 *
 * <p>固定维度 {@code existence_or_nothingness:guimu_memory}，不随退出删除。
 * 每个玩家一块 {@link GuimuMemoryPlot} 的 128×128 地块：
 * 基岩 1 层、泥土 3 层、草方块 1 层，y=64 起步。
 *
 * <p>地块之间是 128 格虚空隔离带，不放屏障；服务端每 tick 检查位置，
 * 出界就拉回最近合法点并清零速度（末影珍珠 / 鞘翅 / 传送门 / 坐骑走同一条拉回）。
 * 每 5 tick 清一次怪物 / 野生鬼 / 继承鬼，只留玩家、动物、掉落物和经验球；
 * 被动动物以 {@link SpawnReason#DISPENSER} 原因低频生成，数量有上限。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuMemoryBase {

	public static final RegistryKey<World> KEY = RegistryKey.of(RegistryKeys.WORLD,
			new Identifier("existence_or_nothingness", "guimu_memory"));

	public static final RegistryKey<DimensionType> TYPE_KEY = RegistryKey.of(RegistryKeys.DIMENSION_TYPE,
			new Identifier("existence_or_nothingness", "guimu_memory"));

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

	private static final Map<UUID, ReturnPoint> RETURNS = new HashMap<>();
	private static ServerWorld world;

	/** 坠入虚空判定：玩家 Y 低于基地基准多少格即拉回中心。 */
	private static final int VOID_FALL_MARGIN = 8;
	/** 飞出维度顶判定：玩家 Y 高于基地基准多少格即拉回中心（维度高 256，留余量）。 */
	private static final int CEILING_MARGIN = 160;
	/** 怪物 / 野生鬼 / 继承鬼清理间隔（tick），设计 §八：每 5 tick。 */
	private static final int CLEANUP_INTERVAL_TICKS = 5;
	/** 被动动物生成间隔（tick）：低频，约 5 秒一次尝试。 */
	private static final int ANIMAL_SPAWN_INTERVAL_TICKS = 100;
	/** 每块地动物数量上限（按地块 Box 内已加载实体计数），超限不再生成。 */
	private static final int MAX_ANIMALS_PER_PLOT = 8;
	/** 每个生成周期每块地的尝试次数。 */
	private static final int ANIMAL_SPAWN_ATTEMPTS = 6;
	/** 动物生成点距在场玩家的最大水平距离（格），保证目标区块已加载。 */
	private static final int ANIMAL_NEAR_PLAYER = 24;
	/** 动物生成点距地块边缘的内缩（格），避免刷在隔离带 / 边界外。 */
	private static final int ANIMAL_EDGE_MARGIN = 4;
	/** 动物生成点上方需要的净空高度（格）。 */
	private static final int ANIMAL_CLEARANCE = 2;
	/** 动物计数 Box 的纵向高度（从 BASE_Y 起），覆盖整个地块高度。 */
	private static final int ANIMAL_BOX_HEIGHT = 128;
	/** 维度创建失败后的重试冷却（tick），避免每 tick 刷错误日志。 */
	private static final int CREATE_FAIL_COOLDOWN_TICKS = 100;
	/** 动物朝向随机范围（一整圈的角度，度）。 */
	private static final float FULL_TURN_DEGREES = 360.0F;
	/** 确定性随机种子混合用的黄金比例常数。 */
	private static final long GOLDEN_RATIO = 0x9E3779B97F4A7C15L;

	/** 允许在基地地块内生成的被动动物种类（全部为原版友好动物）。 */
	private static final List<EntityType<? extends AnimalEntity>> ANIMAL_TYPES = List.of(
			EntityType.PIG, EntityType.COW, EntityType.SHEEP, EntityType.CHICKEN, EntityType.RABBIT);

	/** 维度创建失败的剩余冷却 tick；>0 时 tick 不再重复尝试创建。 */
	private static int createFailCooldown;

	private GuimuMemoryBase() {
	}

	public static void init() {
		GuimuMemoryPlot.init();
		GuimuMemoryBuildings.init();
		// A1：每人一个动态基地维度的底座（建/取/空置卸载/重启读回），与旧共享维度并存
		GuimuBaseDimensions.init();
		// A2：独立维度里的站点布局（128×128 平台 + 居中建筑 + 落点判定）
		GuimuBaseLayout.init();
		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			try {
				get(server);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆基地维度创建失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			// 停服清空静态表，避免同一 JVM 内重启服务端后残留旧世界引用与返回点
			world = null;
			RETURNS.clear();
			createFailCooldown = 0;
		});
		ServerTickEvents.END_SERVER_TICK.register(GuimuMemoryBase::tick);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.player != null) {
				try {
					onJoin(handler.player);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 基地玩家上线处理异常，已隔离：{}",
							ExistenceOrNothingness.MOD_ID, handler.player.getName().getString(), t);
				}
			}
		});
		// A4：旧 128 地块 → guimu_base_<owner> 一次性迁移（无旧地块记录时自动扫描为空转，零行为影响）
		GuimuBaseMigration.init();
		// A4：a4selftest 自检入口（无 -Pa4selftest 时内部直接返回，零行为影响）
		GuimuBaseMigrationSelfTest.init();
		// A3：a3selftest 自检入口（无 -Pa3selftest 时内部直接返回，零行为影响）
		GuimuBasePermissionSelfTest.init();
	}

	/** 拿基地世界；没有就创建。 */
	public static ServerWorld get(MinecraftServer server) {
		if (server == null) {
			return null;
		}
		if (world != null && world.getServer() == server) {
			return world;
		}
		MinecraftServerAccessor accessor = (MinecraftServerAccessor) server;
		ServerWorld existing = accessor.eon$worlds().get(KEY);
		if (existing != null) {
			world = existing;
			return existing;
		}
		world = create(server);
		return world;
	}

	private static ServerWorld create(MinecraftServer server) {
		try {
			Registry<DimensionType> types = server.getRegistryManager().get(RegistryKeys.DIMENSION_TYPE);
			RegistryEntry.Reference<DimensionType> type = types.entryOf(TYPE_KEY);

			Registry<Biome> biomes = server.getRegistryManager().get(RegistryKeys.BIOME);
			// 用平原：有正常草色、动物生成；怪物由 5 tick 清理兜底
			RegistryEntry.Reference<Biome> biome = biomes.entryOf(BiomeKeys.PLAINS);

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

			ServerWorld created = new ServerWorld(server, accessor.eon$workerExecutor(), session,
					new MemoryWorldProperties(delegate), KEY, options, NO_PROGRESS, false, seed,
					List.of(), false, new RandomSequencesState(seed));
			accessor.eon$worlds().put(KEY, created);
			ExistenceOrNothingness.LOGGER.info("[{}] 鬼母记忆基地维度已创建：{}",
					ExistenceOrNothingness.MOD_ID, KEY.getValue());
			return created;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.error("[{}] 创建鬼母记忆基地维度失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	// ------------------------------------------------------------------
	// 进出
	// ------------------------------------------------------------------

	/** 进入自己的记忆地块。 */
	public static boolean enter(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		// 1.20.54：鬼母潜行袭击（记忆基地）仅限存在异类，直接 API 同样二次校验。
		if (!MemoryAccess.requireExistenceAnomaly(player)) {
			return false;
		}
		if (!MemoryAccess.hasGuimu(player)) {
			return false;
		}
		try {
			// 玩家正在别人的记忆副本 / 回忆杀战斗副本里时，不允许再进入自己的基地，
			// 否则会把人从副本里直接拽走、留下未销毁的副本。副本退出走 GuimuMemoryAccess / E 包。
			if (MemoryProjection.isProjection(player.getWorld())) {
				player.sendMessage(net.minecraft.text.Text.literal(
						"§7你正在记忆副本里，请先离开副本再进入自己的记忆。"), true);
				return false;
			}
			// A2：进入自己的独立基地维度（每人一个），建筑固定在维度中心 (0,67,0)。
			// 旧共享维度 guimu_memory 仍保留，作为 A4 迁移源与只读投影源，不走这条进出路径。
			ServerWorld target = GuimuBaseDimensions.get(player.getServer(), player.getUuid());
			if (target == null) {
				player.sendMessage(net.minecraft.text.Text.literal("§7记忆基地暂时无法打开"), true);
				return false;
			}
			GuimuBaseLayout.ensure(target, player.getUuid());
			int standY = GuimuBaseLayout.arrivalY(target);
			if (standY < 0) {
				// 平台 / 建筑还没铺好（或落点被堵）：宁可不传送，也不把人塞进方块里
				player.sendMessage(net.minecraft.text.Text.literal("§7记忆基地正在准备，请稍后再试"), true);
				return false;
			}

			// 1.20.52：仅在「从未在自己的基地内 → 成功进入」时结算一次复苏值，避免重复调用叠加。
			boolean alreadyInside = isInside(player);
			if (player.getWorld() != target) {
				RETURNS.put(player.getUuid(), new ReturnPoint(
						player.getWorld().getRegistryKey(),
						player.getX(), player.getY(), player.getZ(),
						player.getYaw(), player.getPitch()));
			}
			player.teleport(target,
					GuimuBaseLayout.ARRIVAL_X, standY, GuimuBaseLayout.ARRIVAL_Z,
					player.getYaw(), player.getPitch());
			if (!alreadyInside) {
				GuimuRevival.addBaseEnter(player);
			}
			player.sendMessage(net.minecraft.text.Text.literal("§5记忆基地"), true);
			return true;
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 进入记忆基地失败，已隔离：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), throwable);
			return false;
		}
	}

	/** 离开记忆基地，回到进入前的位置；没有记录就回主世界出生点。 */
	public static void exit(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		try {
			// 在镜像副本（别人的记忆 / 战斗副本）里时，不走自己基地的退出与返回点逻辑；
			// 只读副本由 GuimuMemoryAccess.exitOther 负责送回并销毁，战斗副本由 E 包结算。
			if (MemoryProjection.isProjection(player.getWorld())) {
				return;
			}
			// A3：访客在别人的真实基地维度里时，交给访问层用访客自己的 RETURNS 送回
			if (GuimuBaseDimensions.isBase(player.getWorld())) {
				UUID baseOwner = GuimuBaseDimensions.ownerOf(player.getWorld());
				if (baseOwner != null && !baseOwner.equals(player.getUuid())) {
					GuimuMemoryAccess.exitOther(player);
					return;
				}
			}
			// 1.20.52：仅当离开前确实在自己的记忆基地内，且成功传送离开时结算一次复苏值。
			boolean wasInsideOwn = isInside(player);
			ReturnPoint point = RETURNS.remove(player.getUuid());
			MinecraftServer server = player.getServer();
			if (point != null && server != null) {
				ServerWorld back = server.getWorld(point.dimension());
				if (back != null) {
					player.teleport(back, point.x(), point.y(), point.z(), point.yaw(), point.pitch());
					if (wasInsideOwn) {
						GuimuRevival.addBaseExit(player);
					}
					return;
				}
			}
			if (server != null) {
				ServerWorld overworld = server.getOverworld();
				BlockPos spawn = overworld.getSpawnPos();
				player.teleport(overworld, spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5,
						player.getYaw(), player.getPitch());
				if (wasInsideOwn) {
					GuimuRevival.addBaseExit(player);
				}
			}
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 离开记忆基地失败，已隔离：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), throwable);
		}
	}

	public static boolean isInside(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		// A2：独立基地维度只认「自己是这个维度主人 + 站在站点范围内」
		if (GuimuBaseDimensions.isBase(player.getWorld())) {
			UUID owner = GuimuBaseDimensions.ownerOf(player.getWorld());
			return player.getUuid().equals(owner)
					&& GuimuBaseLayout.contains(player.getX(), player.getZ());
		}
		if (!player.getWorld().getRegistryKey().equals(KEY)) {
			return false;
		}
		GuimuMemoryPlot.Plot plot = GuimuMemoryPlot.forPlayer(player.getUuid());
		return GuimuMemoryPlot.contains(plot, player.getX(), player.getZ());
	}

	public static int plotIndex(ServerPlayerEntity player) {
		return player == null ? -1 : GuimuMemoryPlot.forPlayer(player.getUuid()).index();
	}

	/**
	 * 确保某玩家自己的地块平台与中心那栋建筑已生成，但<b>不传送玩家</b>。
	 *
	 * <p>用于「只打开过 UI（{@link #plotIndex} 会分配 plotIndex）却还没真正进入基地」的入口：
	 * 若不补齐，别人的只读投影（{@code GuimuMemoryAccess.enterOther} → {@code MemoryProjection}）
	 * 可能复制到一块还没铺平台、没盖房子的空地块。幂等，失败只告警不影响 UI 打开。
	 */
	public static void ensurePlotFor(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		try {
			ServerWorld target = get(player.getServer());
			if (target == null) {
				return;
			}
			GuimuMemoryPlot.Plot plot = GuimuMemoryPlot.forPlayer(player.getUuid());
			ensurePlatform(target, plot);
			GuimuMemoryBuildings.ensure(target, plot, player.getUuid());
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 预生成玩家地块失败，已忽略：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), throwable);
		}
	}

	// ------------------------------------------------------------------
	// tick
	// ------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		try {
			if (createFailCooldown > 0) {
				createFailCooldown--;
			}
			// 旧共享维度：A4 迁移源 / 只读投影源，仍然每 tick 维护（玩家已不在这里，通常为空转）
			ServerWorld legacy = get(server);
			if (legacy == null) {
				// 维度创建失败时限流重试，避免每 tick 刷错误日志
				if (createFailCooldown <= 0) {
					createFailCooldown = CREATE_FAIL_COOLDOWN_TICKS;
				}
			}

			// 1) 每 tick 边界拉回：只遍历当前就在该维度内的玩家；
			//    离线 / 在其它维度（含只读投影副本）的玩家不会被扫描其地块。
			if (legacy != null) {
				for (ServerPlayerEntity player : new ArrayList<>(legacy.getPlayers())) {
					try {
						tickPlayer(legacy, player);
					} catch (Throwable throwable) {
						// 单个玩家异常不能拖垮整个基地 tick
						ExistenceOrNothingness.LOGGER.warn("[{}] 基地玩家 tick 异常，已隔离：{}",
								ExistenceOrNothingness.MOD_ID, player.getName().getString(), throwable);
					}
				}
			}
			// 1b) 每人独立基地维度（A2 起玩家真正的家在各自维度里）
			for (ServerWorld base : GuimuBaseDimensions.loadedWorlds(server)) {
				for (ServerPlayerEntity player : new ArrayList<>(base.getPlayers())) {
					try {
						tickBasePlayer(base, player);
					} catch (Throwable throwable) {
						ExistenceOrNothingness.LOGGER.warn("[{}] 基地玩家 tick 异常，已隔离：{}",
								ExistenceOrNothingness.MOD_ID, player.getName().getString(), throwable);
					}
				}
			}

			// 2) 每 5 tick 清理怪物 / 野生鬼 / 继承鬼。
			//    顺序上先清理、后生成动物，避免刚生成的动物被同一轮清理误删。
			if (server.getTicks() % CLEANUP_INTERVAL_TICKS == 0) {
				if (legacy != null) {
					cleanupEntities(legacy);
				}
				for (ServerWorld base : GuimuBaseDimensions.loadedWorlds(server)) {
					// 没人待的独立维度不用扫实体（空置 60 秒后就整体卸载了）
					if (!base.getPlayers().isEmpty()) {
						cleanupEntities(base);
					}
				}
			}

			// 3) 低频生成被动动物（DISPENSER 原因，数量有上限）
			if (server.getTicks() % ANIMAL_SPAWN_INTERVAL_TICKS == 0) {
				if (legacy != null) {
					spawnAnimalsForPresentPlayers(legacy);
				}
				for (ServerWorld base : GuimuBaseDimensions.loadedWorlds(server)) {
					if (!base.getPlayers().isEmpty()) {
						spawnAnimalsForPresentPlayers(base);
					}
				}
			}
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.error("[{}] 鬼母记忆基地 tick 顶层异常",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	/** 独立基地维度里的单个玩家：补平台/建筑（仅主人）→ 越界拉回。 */
	private static void tickBasePlayer(ServerWorld base, ServerPlayerEntity player) {
		if (MemoryProjection.isProjection(player.getWorld())) {
			return;
		}
		UUID owner = GuimuBaseDimensions.ownerOf(base);
		if (player.getUuid().equals(owner)) {
			// 只有主人自己的维度才补站点：访客（A3 起）不能把「自己的基地」盖到别人维度里
			GuimuBaseLayout.ensure(base, player.getUuid());
		}
		pullBackIfOutOfBounds(base, player, GuimuBaseLayout.plot());
	}

	/** 单个在场玩家的每 tick 处理：补平台 / 补房子 → 越界拉回。 */
	private static void tickPlayer(ServerWorld base, ServerPlayerEntity player) {
		// 投影 / 战斗副本里的玩家不归本基地地块与边界逻辑管（防御：base.getPlayers() 本就只含基地维度玩家）
		if (MemoryProjection.isProjection(player.getWorld())) {
			return;
		}
		GuimuMemoryPlot.Plot plot = GuimuMemoryPlot.forPlayer(player.getUuid());
		ensurePlatform(base, plot);
		GuimuMemoryBuildings.ensure(base, plot, player.getUuid());
		pullBackIfOutOfBounds(base, player, plot);
	}

	/**
	 * 越界拉回：水平出地块、坠入虚空、飞出维度顶都走这里。
	 * 末影珍珠 / 鞘翅 / 传送门 / 坐骑等所有位移来源统一在此收口：
	 * 位置回拉 + 速度清零 + 清传送门冷却 + 清飞行中的末影珍珠。
	 */
	private static void pullBackIfOutOfBounds(ServerWorld base, ServerPlayerEntity player,
											  GuimuMemoryPlot.Plot plot) {
		double x = player.getX();
		double y = player.getY();
		double z = player.getZ();
		boolean outsidePlot = !GuimuMemoryPlot.contains(plot, x, z);
		boolean badY = y < GuimuMemoryPlot.BASE_Y - VOID_FALL_MARGIN
				|| y > GuimuMemoryPlot.BASE_Y + CEILING_MARGIN;
		if (!outsidePlot && !badY) {
			return;
		}

		double safeX;
		double safeZ;
		// 地块中心那一格现在是建筑所在的室内落脚层，不能用平台站立层（会落在小屋地板方块里）
		double standY = GuimuMemoryPlot.STAND_Y;
		if (badY) {
			// 坠入虚空 / 飞出顶：直接回地块中心，避免 clamp 到边缘仍在虚空
			safeX = plot.centerX() + 0.5D;
			safeZ = plot.centerZ() + 0.5D;
			standY = GuimuMemoryBuildings.ARRIVAL_Y;
		} else {
			// 水平越界（末影珍珠 / 鞘翅 / 传送门 / 坐骑等）：拉回最近合法点
			safeX = GuimuMemoryPlot.clampX(plot, x);
			safeZ = GuimuMemoryPlot.clampZ(plot, z);
		}
		float yaw = player.getYaw();
		float pitch = player.getPitch();

		// 坐骑 / 载具（马、船、矿车等）：先把载具挪到合法点并清速度，再让玩家下坐骑，
		// 避免只拉玩家、载具留在虚空，或骑乘状态下传送的位置歧义。
		Entity vehicle = player.getVehicle();
		if (vehicle != null) {
			try {
				vehicle.refreshPositionAndAngles(safeX, standY, safeZ, yaw, pitch);
				vehicle.setVelocity(0.0D, 0.0D, 0.0D);
				vehicle.velocityModified = true;
				player.stopRiding();
			} catch (Throwable ignored) {
				// 载具处理失败不阻断玩家本体拉回
			}
		}

		player.teleport(base, safeX, standY, safeZ, yaw, pitch);
		player.setVelocity(0.0D, 0.0D, 0.0D);
		player.velocityModified = true;
		player.fallDistance = 0.0F;
		// 清传送门冷却，避免被下界传送门方块反复传送造成无限往返
		player.setPortalCooldown(0);
		// 顺带清掉该玩家仍在飞行的末影珍珠，防止珍珠落点再次把人带出界
		discardFlyingPearls(base, player);
	}

	/** 清除指定玩家仍在基地世界飞行的末影珍珠（拉回时调用，防止二次传送出界）。 */
	private static void discardFlyingPearls(ServerWorld base, ServerPlayerEntity owner) {
		try {
			List<Entity> pearls = new ArrayList<>();
			for (Entity entity : base.iterateEntities()) {
				if (entity instanceof EnderPearlEntity pearl && pearl.getOwner() == owner) {
					pearls.add(entity);
				}
			}
			for (Entity pearl : pearls) {
				pearl.discard();
			}
		} catch (Throwable ignored) {
			// 清理珍珠失败不影响拉回主流程
		}
	}

	// ------------------------------------------------------------------
	// 被动动物生成（DISPENSER 原因）
	// ------------------------------------------------------------------

	/** 只为当前在场（该维度内）的玩家生成动物；离线玩家的地块不扫描。 */
	private static void spawnAnimalsForPresentPlayers(ServerWorld base) {
		for (ServerPlayerEntity player : new ArrayList<>(base.getPlayers())) {
			try {
				if (MemoryProjection.isProjection(player.getWorld())) {
					continue;
				}
				GuimuMemoryPlot.Plot plot = plotFor(base, player);
				spawnAnimals(base, plot, player);
			} catch (Throwable throwable) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 基地动物生成异常，已隔离：{}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), throwable);
			}
		}
	}

	/** 该玩家所在维度的地块范围：独立基地维度用固定站点，旧共享维度用网格地块。 */
	private static GuimuMemoryPlot.Plot plotFor(ServerWorld world, ServerPlayerEntity player) {
		if (GuimuBaseDimensions.isBase(world)) {
			return GuimuBaseLayout.plot();
		}
		return GuimuMemoryPlot.forPlayer(player.getUuid());
	}

	/** 在玩家自己地块内、玩家附近低频生成少量被动动物；达到上限即停。 */
	private static void spawnAnimals(ServerWorld base, GuimuMemoryPlot.Plot plot, ServerPlayerEntity player) {
		// 只统计地块范围内的动物（Box 上界用 maxX+1 / maxZ+1，符合半开区间）
		Box plotBox = new Box(plot.minX(), GuimuMemoryPlot.BASE_Y, plot.minZ(),
				plot.maxX() + 1, GuimuMemoryPlot.BASE_Y + ANIMAL_BOX_HEIGHT, plot.maxZ() + 1);
		List<AnimalEntity> existing = base.getEntitiesByClass(AnimalEntity.class, plotBox, entity -> true);
		if (existing.size() >= MAX_ANIMALS_PER_PLOT) {
			return;
		}

		// 确定性随机：同一玩家、同一生成周期结果一致，不使用 Math.random()
		long cycle = base.getServer().getTicks() / ANIMAL_SPAWN_INTERVAL_TICKS;
		Random random = Random.create(
				player.getUuid().getMostSignificantBits() ^ player.getUuid().getLeastSignificantBits()
						^ (cycle * GOLDEN_RATIO));

		for (int attempt = 0; attempt < ANIMAL_SPAWN_ATTEMPTS; attempt++) {
			if (existing.size() >= MAX_ANIMALS_PER_PLOT) {
				break;
			}
			int x = plot.minX() + ANIMAL_EDGE_MARGIN
					+ random.nextInt(GuimuMemoryPlot.SIZE - ANIMAL_EDGE_MARGIN * 2);
			int z = plot.minZ() + ANIMAL_EDGE_MARGIN
					+ random.nextInt(GuimuMemoryPlot.SIZE - ANIMAL_EDGE_MARGIN * 2);
			// 只在玩家附近生成，保证目标区块已加载
			if (Math.abs(x - player.getX()) > ANIMAL_NEAR_PLAYER
					|| Math.abs(z - player.getZ()) > ANIMAL_NEAR_PLAYER) {
				continue;
			}
			int chunkX = x >> 4;
			int chunkZ = z >> 4;
			if (!base.getChunkManager().isChunkLoaded(chunkX, chunkZ)) {
				continue;
			}
			BlockPos ground = new BlockPos(x, GuimuMemoryPlot.BASE_Y + GuimuMemoryPlot.GRASS_OFFSET, z);
			if (!base.getBlockState(ground).isOf(Blocks.GRASS_BLOCK)) {
				continue;
			}
			boolean clear = true;
			for (int dy = 1; dy <= ANIMAL_CLEARANCE; dy++) {
				if (!base.getBlockState(ground.up(dy)).isAir()) {
					clear = false;
					break;
				}
			}
			if (!clear) {
				continue;
			}

			EntityType<? extends AnimalEntity> type =
					ANIMAL_TYPES.get(random.nextInt(ANIMAL_TYPES.size()));
			AnimalEntity animal;
			try {
				animal = type.create(base);
			} catch (Throwable throwable) {
				continue;
			}
			if (animal == null) {
				continue;
			}
			double spawnX = x + 0.5D;
			double spawnZ = z + 0.5D;
			animal.refreshPositionAndAngles(spawnX, GuimuMemoryPlot.STAND_Y, spawnZ,
					random.nextFloat() * FULL_TURN_DEGREES, 0.0F);
			try {
				// 关键：用 DISPENSER 原因生成。配合继承补丁 Mixin 的维度守卫，
				// 以及区块重载后的 Mixin 兜底，避免动物被当成继承鬼抽中。
				animal.initialize(base,
						base.getLocalDifficulty(new BlockPos(x, GuimuMemoryPlot.STAND_Y, z)),
						SpawnReason.DISPENSER, null, null);
			} catch (Throwable ignored) {
				// initialize 失败仍尝试 spawnEntity；若实体无效 spawnEntity 会返回 false
			}
			if (base.spawnEntity(animal)) {
				existing.add(animal);
			}
		}
	}

	private static void onJoin(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		ServerWorld base = player.getWorld() instanceof ServerWorld serverWorld ? serverWorld : null;
		if (base == null) {
			return;
		}
		if (GuimuBaseDimensions.isBase(base)) {
			// 独立基地维度：主人上线先补齐平台/建筑；人不在站点范围内就送回中心落点
			UUID owner = GuimuBaseDimensions.ownerOf(base);
			if (owner != null && owner.equals(player.getUuid())) {
				GuimuBaseLayout.ensure(base, player.getUuid());
			} else if (owner != null) {
				// A3：访客重连落在别人基地：未授权立即送回（撤销后离线重连兜底），已授权放行
				GuimuMemoryAccess.handleVisitorJoin(player.getServer(), player, owner);
				// 若已被送回其它维度，后续站点拉回不再适用
				if (player.getWorld() != base) {
					return;
				}
			}
			if (!GuimuBaseLayout.contains(player.getX(), player.getZ())) {
				int standY = GuimuBaseLayout.arrivalY(base);
				if (standY > 0) {
					player.teleport(base, GuimuBaseLayout.ARRIVAL_X, standY, GuimuBaseLayout.ARRIVAL_Z,
							player.getYaw(), player.getPitch());
				}
			}
			return;
		}
		if (!base.getRegistryKey().equals(KEY)) {
			return;
		}
		GuimuMemoryPlot.Plot plot = GuimuMemoryPlot.forPlayer(player.getUuid());
		ensurePlatform(base, plot);
		GuimuMemoryBuildings.ensure(base, plot, player.getUuid());
		if (!GuimuMemoryPlot.contains(plot, player.getX(), player.getZ())) {
			player.teleport(base, plot.centerX() + 0.5, GuimuMemoryBuildings.ARRIVAL_Y,
					plot.centerZ() + 0.5, player.getYaw(), player.getPitch());
		}
	}

	/**
	 * 只留玩家、动物、掉落物、经验球；怪物 / 野生鬼 / 继承鬼 / 其它实体全清。
	 * 玩家正在乘坐的载具（船 / 矿车 / 坐骑）保留，避免把玩家从坐骑上拽下来；
	 * 单个实体清理异常不影响其它实体。
	 */
	private static void cleanupEntities(ServerWorld base) {
		List<Entity> entities = new ArrayList<>();
		for (Entity entity : base.iterateEntities()) {
			entities.add(entity);
		}
		for (Entity entity : entities) {
			try {
				if (isAllowedEntity(entity)) {
					continue;
				}
				entity.discard();
			} catch (Throwable throwable) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 清理基地实体异常，已跳过：{}",
						ExistenceOrNothingness.MOD_ID, entity.getClass().getSimpleName(), throwable);
			}
		}
	}

	/** 白名单判定：玩家 / 动物 / 可驯服生物 / 掉落物 / 经验球，以及载有玩家的载具。 */
	private static boolean isAllowedEntity(Entity entity) {
		if (entity instanceof PlayerEntity
				|| entity instanceof AnimalEntity
				|| entity instanceof TameableEntity
				|| entity instanceof ItemEntity
				|| entity instanceof ExperienceOrbEntity) {
			return true;
		}
		for (Entity passenger : entity.getPassengerList()) {
			if (passenger instanceof PlayerEntity) {
				return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------
	// 地块平台
	// ------------------------------------------------------------------

	/**
	 * 第一次进入时铺 128×128 平台。中心 y=64 的基岩是「已铺好」标记；
	 * 基岩不可破坏，所以不会被玩家误触发重建。首次铺设前强制加载整个地块区块，
	 * 避免在未加载区块上批量 setBlockState 导致方块丢失。
	 *
	 * <p>地块只由中心点与 {@link GuimuMemoryPlot#SIZE} 决定，因此旧共享维度的网格地块
	 * 与每人独立基地维度的站点（中心 (0,0)）共用这一套铺设逻辑。
	 */
	public static void ensurePlatform(ServerWorld world, GuimuMemoryPlot.Plot plot) {
		BlockPos center = new BlockPos(plot.centerX(), GuimuMemoryPlot.BASE_Y, plot.centerZ());
		if (world.getBlockState(center).isOf(Blocks.BEDROCK)) {
			return;
		}
		// 首次铺设前强制加载整个地块覆盖的区块（与 MemoryProjection.copyPlot 的范式一致）
		GuimuMemoryBuildings.forceLoadPlotChunks(world, plot);
		if (world.getBlockState(center).isOf(Blocks.BEDROCK)) {
			return; // 加载后复查，避免并发 / 重复铺设
		}
		BlockPos.Mutable pos = new BlockPos.Mutable();
		for (int x = plot.minX(); x <= plot.maxX(); x++) {
			for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
				if (x == plot.centerX() && z == plot.centerZ()) {
					continue; // 中心柱最后铺，作为「整块铺完」的标记
				}
				pos.set(x, GuimuMemoryPlot.BASE_Y + GuimuMemoryPlot.BEDROCK_OFFSET, z);
				world.setBlockState(pos, Blocks.BEDROCK.getDefaultState(), Block.NOTIFY_LISTENERS);
				for (int layer = 1; layer <= GuimuMemoryPlot.DIRT_LAYER_COUNT; layer++) {
					pos.set(x, GuimuMemoryPlot.BASE_Y + layer, z);
					world.setBlockState(pos, Blocks.DIRT.getDefaultState(), Block.NOTIFY_LISTENERS);
				}
				pos.set(x, GuimuMemoryPlot.BASE_Y + GuimuMemoryPlot.GRASS_OFFSET, z);
				world.setBlockState(pos, Blocks.GRASS_BLOCK.getDefaultState(), Block.NOTIFY_LISTENERS);
			}
		}
		pos.set(plot.centerX(), GuimuMemoryPlot.BASE_Y + GuimuMemoryPlot.BEDROCK_OFFSET, plot.centerZ());
		world.setBlockState(pos, Blocks.BEDROCK.getDefaultState(), Block.NOTIFY_LISTENERS);
		for (int layer = 1; layer <= GuimuMemoryPlot.DIRT_LAYER_COUNT; layer++) {
			pos.set(plot.centerX(), GuimuMemoryPlot.BASE_Y + layer, plot.centerZ());
			world.setBlockState(pos, Blocks.DIRT.getDefaultState(), Block.NOTIFY_LISTENERS);
		}
		pos.set(plot.centerX(), GuimuMemoryPlot.BASE_Y + GuimuMemoryPlot.GRASS_OFFSET, plot.centerZ());
		world.setBlockState(pos, Blocks.GRASS_BLOCK.getDefaultState(), Block.NOTIFY_LISTENERS);
		ExistenceOrNothingness.LOGGER.info("[{}] 已铺设鬼母记忆地块 #{}（{}×{}）",
				ExistenceOrNothingness.MOD_ID, plot.index() + 1,
				GuimuMemoryPlot.SIZE, GuimuMemoryPlot.SIZE);
	}

	private record ReturnPoint(RegistryKey<World> dimension,
							   double x, double y, double z, float yaw, float pitch) {
	}
}
