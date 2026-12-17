package he.skill.memory;

import he.ExistenceOrNothingness;
import he.diag.SelfTestWatchdog;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

/**
 * 每人独立记忆基地维度里的「站点」布局（A2）。
 *
 * <h2>为什么需要这一层</h2>
 * A1 只做了维度底座（建 / 取 / 卸载 / 读回），里面还是一片虚空。旧方案靠
 * {@link GuimuMemoryPlot} 的 16 列网格给每人分一块 128×128 地、再在 {@link GuimuMemoryBuildings}
 * 里居中盖房；改成每人一个维度后，网格与隔离带都不需要了——<b>站点固定在世界原点</b>：
 * 平台占 {@code [-64, 63]} × {@code [-64, 63]}，建筑水平居中落在 {@code (0, 67, 0)}。
 *
 * <h2>竖直对齐（沿用旧地块那套层对应，不变）</h2>
 * <table border="1">
 *   <caption>结构局部层 → 世界层</caption>
 *   <tr><th>世界 y</th><th>内容</th></tr>
 *   <tr><td>64</td><td>基岩（平台「已铺好」标记）</td></tr>
 *   <tr><td>65–67</td><td>泥土 3 层</td></tr>
 *   <tr><td>68</td><td>草方块（结构局部 y=1 的院落地面顶替这一层）</td></tr>
 *   <tr><td>67</td><td>结构局部 y=0 垫层，即「建筑落在 (0,67,0)」的 67</td></tr>
 *   <tr><td>69</td><td>小屋地板</td></tr>
 *   <tr><td>70</td><td>室内落脚层（{@link GuimuMemoryBuildings#ARRIVAL_Y}）</td></tr>
 * </table>
 *
 * <h2>落点不卡</h2>
 * {@link #arrivalY(ServerWorld)} 不直接返回常量：它先验证 {@code (0.5, 70, 0.5)} 的脚下方块与
 * 头顶方块都能站人，再退到平台站立层 {@code 69}；两层都不行就返回 {@code -1}，由调用方拒绝传送。
 * 这样「结构没放好 / 被玩家堵住门口」时宁可不进，也不会把人塞进方块窒息。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuBaseLayout {

	/** 站点边长：128×128（与旧地块一致，玩家熟悉的手感不变）。 */
	public static final int SIZE = GuimuMemoryPlot.SIZE;
	/** 站点 X / Z 最小坐标（含）。 */
	public static final int MIN_X = -SIZE / 2;
	/** 站点 X / Z 最大坐标（含）。 */
	public static final int MAX_X = MIN_X + SIZE - 1;
	public static final int MIN_Z = MIN_X;
	public static final int MAX_Z = MAX_X;
	/** 站点水平中心：世界原点，建筑就居中在这里。 */
	public static final int CENTER_X = 0;
	public static final int CENTER_Z = 0;
	/** 传送落点的水平坐标（方块中心，避免站在边界线上被拉回）。 */
	public static final double ARRIVAL_X = CENTER_X + 0.5D;
	public static final double ARRIVAL_Z = CENTER_Z + 0.5D;

	/** 站点地块对象：中心在原点的 128×128，复用旧地块那套铺设 / 放置 / 拉回逻辑。 */
	private static final GuimuMemoryPlot.Plot PLOT =
			new GuimuMemoryPlot.Plot(0, MIN_X, MIN_Z, MAX_X, MAX_Z, CENTER_X, CENTER_Z);

	private static final Logger LOGGER = LoggerFactory.getLogger("existence_or_nothingness/guimu_base");

	private GuimuBaseLayout() {
	}

	/** 站点地块（中心 (0,0)，128×128）。 */
	public static GuimuMemoryPlot.Plot plot() {
		return PLOT;
	}

	/** 水平是否站在站点内（半开区间，与 {@link GuimuMemoryPlot#contains} 一致）。 */
	public static boolean contains(double x, double z) {
		return x >= MIN_X && x < MIN_X + SIZE && z >= MIN_Z && z < MIN_Z + SIZE;
	}

	public static double clampX(double x) {
		return Math.max(MIN_X + 1.0, Math.min(MAX_X - 0.5, x));
	}

	public static double clampZ(double z) {
		return Math.max(MIN_Z + 1.0, Math.min(MAX_Z - 0.5, z));
	}

	/**
	 * 确保站点就绪：铺 128×128 平台 + 在中心放那一栋 {@code sakura_cabin}。
	 *
	 * <p>两个子步骤各自幂等（平台靠中心基岩判定，建筑靠站点键 + 世界内的标记方块），
	 * 所以每次进基地 / 每 tick 调用都只是几次方块读，不会重铺。
	 */
	public static void ensure(ServerWorld world, UUID owner) {
		if (world == null || owner == null) {
			return;
		}
		GuimuMemoryBase.ensurePlatform(world, PLOT);
		// 站点键按主人 UUID 记账：每个玩家一个独立维度，标记不会互相串
		GuimuMemoryBuildings.ensure(world, PLOT, owner,
				GuimuMemoryBuildings.siteKeyForOwner(owner), false);
	}

	/**
	 * 传送落点的 y：优先室内落脚层 70，退到平台站立层 69，两层都站不了返回 -1。
	 *
	 * @return 可站立的脚部 y；-1 表示当前不适合传送
	 */
	public static int arrivalY(ServerWorld world) {
		if (world == null) {
			return -1;
		}
		int indoor = GuimuMemoryBuildings.ARRIVAL_Y;
		if (standable(world, ARRIVAL_X, indoor, ARRIVAL_Z)) {
			return indoor;
		}
		int platform = GuimuMemoryPlot.STAND_Y;
		if (standable(world, ARRIVAL_X, platform, ARRIVAL_Z)) {
			return platform;
		}
		return -1;
	}

	/** 某个脚部坐标能否站人：脚下有支撑、脚部与头部都不被实体方块占住。 */
	private static boolean standable(ServerWorld world, double x, int y, double z) {
		BlockPos feet = BlockPos.ofFloored(x, y, z);
		BlockState feetState = world.getBlockState(feet);
		BlockState headState = world.getBlockState(feet.up());
		if (blocking(feetState, world, feet) || blocking(headState, world, feet.up())) {
			return false;
		}
		BlockPos below = feet.down();
		BlockState belowState = world.getBlockState(below);
		return belowState.isSolidBlock(world, below) || !belowState.getFluidState().isEmpty();
	}

	private static boolean blocking(BlockState state, World world, BlockPos pos) {
		return !state.isAir() && state.isSolidBlock(world, pos);
	}

	// ------------------------------------------------------------------
	// A2 自检（仅开发用：-Deon.a2selftest=build:<uuid>）
	// ------------------------------------------------------------------

	/** 自检开关的系统属性名；不设置时零开销。 */
	private static final String SELFTEST_PROPERTY = "eon.a2selftest";
	/** 到结论后等多久再停服（毫秒）：留时间把存档刷完，日志更好读。 */
	private static final long STOP_DELAY_MS = 1000L;

	private static boolean initialized;

	/** 注册自检入口；幂等，由 {@link GuimuMemoryBase#init()} 调用一次。 */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		ServerLifecycleEvents.SERVER_STARTED.register(GuimuBaseLayout::runSelfTestIfRequested);
	}

	private static void runSelfTestIfRequested(MinecraftServer server) {
		String spec = System.getProperty(SELFTEST_PROPERTY);
		if (server == null || spec == null || spec.isBlank()) {
			return;
		}
		String[] parts = spec.split(":", 2);
		if (parts.length != 2) {
			LOGGER.warn("[A2SELFTEST] 参数格式错误：{}（应为 build:<uuid>）", spec);
			return;
		}
		UUID owner = GuimuBaseDimensions.parseLooseUuid(parts[1].trim());
		if (owner == null) {
			LOGGER.warn("[A2SELFTEST] UUID 不合法：{}", parts[1]);
			return;
		}
		String mode = parts[0].trim();
		// 退出看门狗：自检收尾 / 超时都由它结束 runClient 的客户端进程
		SelfTestWatchdog.arm("a2:" + mode);
		server.execute(() -> {
			try {
				if ("build".equals(mode)) {
					selfTestBuild(server, owner);
				} else {
					LOGGER.warn("[A2SELFTEST] 未知模式：{}", mode);
				}
			} catch (Throwable throwable) {
				LOGGER.error("[A2SELFTEST] 异常", throwable);
			} finally {
				// 留一拍把区块刷盘，再停机
				try {
					Thread.sleep(STOP_DELAY_MS);
				} catch (InterruptedException ignored) {
					Thread.currentThread().interrupt();
				}
				LOGGER.info("[A2SELFTEST] done, stopping server");
				SelfTestWatchdog.done("a2:" + mode + " 收尾");
				server.stop(false);
			}
		});
	}

	/**
	 * 自检：建站点 → 平台/建筑/水池/落点四项断言 → 再跑一次验证幂等 →
	 * 卸载 → 重建读回再断言一次（证明落盘）。
	 */
	private static void selfTestBuild(MinecraftServer server, UUID owner) {
		LOGGER.info("[A2SELFTEST] build start owner={} key={} site={}",
				owner, GuimuBaseDimensions.keyFor(owner).getValue(),
				GuimuMemoryBuildings.siteKeyForOwner(owner));
		ServerWorld world = GuimuBaseDimensions.get(server, owner);
		if (world == null) {
			LOGGER.error("[A2SELFTEST] build FAIL：维度创建失败");
			return;
		}
		// 先把站点覆盖的区块强制加载，后面所有断言都读到真实方块
		GuimuMemoryBuildings.forceLoadPlotChunks(world, PLOT);

		long begin = System.currentTimeMillis();
		ensure(world, owner);
		LOGGER.info("[A2SELFTEST] ensure#1 用时 {}ms", System.currentTimeMillis() - begin);

		boolean platform1 = reportPlatform(world);
		int[] size = GuimuMemoryBuildings.structureSize(world);
		if (size == null) {
			LOGGER.error("[A2SELFTEST] build FAIL：拿不到 sakura_cabin 结构尺寸（结构未随 jar 分发？）");
			return;
		}
		LOGGER.info("[A2SELFTEST] structure size = {}", "X" + size[0] + "×Y" + size[1] + "×Z" + size[2]);
		int nonAir1 = countNonAir(world, size);
		int water1 = countWater(world, size);
		LOGGER.info("[A2SELFTEST] 建筑方块数（非空气）={} 水体方块数={}", nonAir1, water1);
		reportBuildingAnchors(world);
		reportArrival(world);

		// 幂等：再 ensure 一次，方块数必须一字不差
		long second = System.currentTimeMillis();
		ensure(world, owner);
		int nonAir2 = countNonAir(world, size);
		int water2 = countWater(world, size);
		LOGGER.info("[A2SELFTEST] ensure#2 用时 {}ms；非空气 {}→{} 水 {}→{} => {}",
				System.currentTimeMillis() - second, nonAir1, nonAir2, water1, water2,
				(nonAir1 == nonAir2 && water1 == water2) ? "PASS" : "FAIL（重复放置）");

		// 卸载 → 重建读回：平台、标记、建筑、水池、落点都要在
		boolean unloaded = GuimuBaseDimensions.unloadNow(server, owner);
		boolean clearArrivalAfterUnload = GuimuBaseDimensions.isLoaded(server, owner);
		LOGGER.info("[A2SELFTEST] unload -> {} loaded={} disk={}B",
				unloaded, clearArrivalAfterUnload, GuimuBaseDimensions.savedBytes(server, owner));

		ServerWorld again = GuimuBaseDimensions.get(server, owner);
		if (again == null) {
			LOGGER.error("[A2SELFTEST] build FAIL：卸载后重建失败");
			return;
		}
		GuimuMemoryBuildings.forceLoadPlotChunks(again, PLOT);
		boolean platform2 = reportPlatform(again);
		int nonAir3 = countNonAir(again, size);
		int water3 = countWater(again, size);
		boolean marker = again.getBlockState(GuimuMemoryBuildings.markerPos(PLOT))
				.isOf(Blocks.DEEPSLATE_TILES);
		int standY = arrivalY(again);
		boolean reloadOk = platform2 && nonAir3 == nonAir1 && water3 == water1 && marker && standY > 0;
		LOGGER.info("[A2SELFTEST] reload 非空气={} 水={} 标记方块={} 落点y={} => {}",
				nonAir3, water3, marker, standY, reloadOk ? "PASS" : "FAIL");
		boolean summaryOk = platform1 && platform2 && nonAir1 > 0 && water1 > 0
				&& nonAir1 == nonAir3 && water1 == water3 && marker && standY > 0;
		LOGGER.info("[A2SELFTEST] build 汇总：{}", summaryOk ? "PASS" : "FAIL");
	}

	/** 平台四角与中心柱的方块断言；返回整体是否通过（供 build 汇总聚合）。 */
	private static boolean reportPlatform(ServerWorld world) {
		boolean cornerMin = world.getBlockState(new BlockPos(MIN_X, GuimuMemoryPlot.BASE_Y, MIN_Z))
				.isOf(Blocks.BEDROCK);
		boolean cornerMax = world.getBlockState(new BlockPos(MAX_X, GuimuMemoryPlot.BASE_Y, MAX_Z))
				.isOf(Blocks.BEDROCK);
		boolean grassMin = world.getBlockState(new BlockPos(MIN_X, GuimuMemoryBuildings.groundY(), MIN_Z))
				.isOf(Blocks.GRASS_BLOCK);
		boolean grassMax = world.getBlockState(new BlockPos(MAX_X, GuimuMemoryBuildings.groundY(), MAX_Z))
				.isOf(Blocks.GRASS_BLOCK);
		boolean centerBedrock = world.getBlockState(new BlockPos(CENTER_X, GuimuMemoryPlot.BASE_Y, CENTER_Z))
				.isOf(Blocks.BEDROCK);
		boolean ok = cornerMin && cornerMax && grassMin && grassMax && centerBedrock;
		LOGGER.info("[A2SELFTEST] 平台 128×128：角落({},{}) 基岩={} 草={}；角落({},{}) 基岩={} 草={}；中心基岩={} => {}",
				MIN_X, MIN_Z, cornerMin, grassMin, MAX_X, MAX_Z, cornerMax, grassMax, centerBedrock,
				ok ? "PASS" : "FAIL");
		return ok;
	}

	/** 建筑锚点断言：垫层起点 y=67、标记方块在中心柱下两格。 */
	private static void reportBuildingAnchors(ServerWorld world) {
		BlockPos marker = GuimuMemoryBuildings.markerPos(PLOT);
		boolean markerOk = world.getBlockState(marker).isOf(Blocks.DEEPSLATE_TILES);
		BlockPos floor = new BlockPos(CENTER_X, GuimuMemoryPlot.STAND_Y, CENTER_Z);
		LOGGER.info("[A2SELFTEST] 建筑锚点：baseY={} 标记{} = {} 室内地板{} = {}",
				GuimuMemoryBuildings.structureBaseY(), marker.toShortString(),
				world.getBlockState(marker).getBlock(), floor.toShortString(),
				world.getBlockState(floor).getBlock());
		LOGGER.info("[A2SELFTEST] 幂等标记方块 = {} => {}", world.getBlockState(marker).getBlock(),
				markerOk ? "PASS" : "FAIL");
	}

	/** 落点断言：脚部与头部方块必须能站人。 */
	private static void reportArrival(ServerWorld world) {
		BlockPos feet = BlockPos.ofFloored(ARRIVAL_X, GuimuMemoryBuildings.ARRIVAL_Y, ARRIVAL_Z);
		int standY = arrivalY(world);
		LOGGER.info("[A2SELFTEST] 落点 ({}, {}, {}) 脚部={} 头部={} → 采用 y={} => {}",
				ARRIVAL_X, GuimuMemoryBuildings.ARRIVAL_Y, ARRIVAL_Z,
				world.getBlockState(feet).getBlock(), world.getBlockState(feet.up()).getBlock(),
				standY, standY > 0 ? "PASS" : "FAIL");
	}

	/** 建筑包围盒内的非空气方块数；结构缺失返回 -1。 */
	private static int countNonAir(ServerWorld world, int[] size) {
		if (size == null) {
			return -1;
		}
		return count(world, size, state -> !state.isAir());
	}

	/** 建筑包围盒内的水体方块数（水池）：{@code setPlaceFluids(true)} 生效的证据。 */
	private static int countWater(ServerWorld world, int[] size) {
		if (size == null) {
			return -1;
		}
		return count(world, size, state -> !state.getFluidState().isEmpty());
	}

	private static int count(ServerWorld world, int[] size, java.util.function.Predicate<BlockState> filter) {
		int minX = CENTER_X - size[0] / 2;
		int minZ = CENTER_Z - size[2] / 2;
		int baseY = GuimuMemoryBuildings.structureBaseY();
		int counted = 0;
		BlockPos.Mutable pos = new BlockPos.Mutable();
		for (int x = minX; x < minX + size[0]; x++) {
			for (int z = minZ; z < minZ + size[2]; z++) {
				for (int y = baseY; y < baseY + size[1]; y++) {
					pos.set(x, y, z);
					if (filter.test(world.getBlockState(pos))) {
						counted++;
					}
				}
			}
		}
		return counted;
	}
}