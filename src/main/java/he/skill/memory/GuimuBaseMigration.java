package he.skill.memory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A4：旧共享维度 {@code guimu_memory} 的 128×128 地块一次性迁移到每人持久维度
 * {@code guimu_base_<owner>}。
 *
 * <h2>坐标映射规则（唯一口径，自检与交接文档共用）</h2>
 * <p>旧地块 {@link GuimuMemoryPlot#plot(int)} 的中心是 {@code (cx, cz) = (minX+64, minZ+64)}，
 * 新基地站点 {@link GuimuBaseLayout#plot()} 中心固定在世界原点 {@code (0,0)}。两者都是 128×128、
 * 同一套竖直层（基岩 y=64、泥土 65–67、草方块 68、结构垫层 y=67、建筑基准 {@code (0,67,0)}），
 * 因此映射是<b>纯水平平移、y 不变</b>：
 * <pre>
 *   targetX = oldX - cx
 *   targetZ = oldZ - cz
 *   targetY = oldY
 * 逆映射：oldX = targetX + cx；oldZ = targetZ + cz。
 * </pre>
 * 例：index=0 的旧地块中心 (64,64)，旧坐标 (0..127, 0..127) 平移到新维度 (-64..63, -64..63)。
 *
 * <h2>迁移内容与边界</h2>
 * <ul>
 *   <li>逐格复制 {@link BlockState}（含朝向/含水/属性）；</li>
 *   <li>方块实体 {@link BlockEntity} 用 {@code createNbt() → 改写 x/y/z 为目标坐标 → readNbt()}
 *       深拷贝，含箱子物品、告示牌文字、漏斗/熔炉物品与冷却等；</li>
 *   <li><b>不含任何实体</b>：动物 / 掉落物 / 经验球 / 玩家都不复制，旧维度实体原样留在原处；</li>
 *   <li><b>复制不是剪切</b>：只对源世界做 {@code getBlockState/getBlockEntity} 只读访问，
 *       不删旧维度目录、不删旧区块、不改旧方块；</li>
 *   <li>目标侧只在「源地块该坐标为非空气」时覆盖写入；源为空气的坐标一律不动，
 *       因此目标维度里主人后来新建、而旧地块对应位置为空的内容会保留（合并语义，不做清空）。</li>
 * </ul>
 *
 * <h2>一次性标记（提交点）</h2>
 * <p>存档根目录 {@code eon_guimu_base_migration.json}，按 owner 记录成功迁移结果（plotIndex、
 * 源中心、目标 key、方块数、方块实体数、时间戳）。<b>只有整个 owner 迁移成功后才写该 owner 标记</b>；
 * 再次触发（同 JVM 或新 JVM）检测到标记直接跳过并打 {@code [A4] skip(success marker)}。
 * 失败中止时不写标记，修复后可重试。
 *
 * <h2>失败中止与回滚</h2>
 * <p>每个目标坐标写入前记录「原 BlockState + 原方块实体 NBT」到回滚日志；迁移中途抛异常
 * （含可注入的 {@link MigrationHook} 故障）时逆序恢复已写坐标，然后打 {@code [A4] abort} 并返回
 * {@link Status#ABORTED}，<b>不写完成标记</b>。源世界全程只读，旧数据天然完好。
 *
 * <h2>触发时机</h2>
 * <p>{@link #init()} 在 {@link GuimuMemoryBase#init()} 末尾接线，注册一次性 SERVER_STARTED 自动扫描：
 * 枚举 {@link GuimuMemoryPlot#snapshot()} 中全部 owner，逐个迁移；单次 JVM 只自动跑一次
 * （{@code autoRan} 守卫），幂等。自检通过公开 API {@link #migrateAll}/{@link #migrateOwner}
 * 显式驱动，不依赖自动扫描时序。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuBaseMigration {

	/** 一次性标记文件名（存档根目录）。 */
	public static final String FILE_NAME = "eon_guimu_base_migration.json";
	/** 标记文件格式版本；结构不兼容时递增，旧标记按新格式重新评估。 */
	public static final int MARKER_VERSION = 1;

	private static final Logger LOGGER = LoggerFactory.getLogger("existence_or_nothingness/guimu_migration");

	private static final String LOG_PREFIX = "[A4]";

	/**
	 * 批量复制写标志：{@link Block#NOTIFY_LISTENERS} 同步客户端（服务端无玩家时为空操作），
	 * 叠加 {@link Block#FORCE_STATE} 关闭 {@code BlockState.updateNeighbors} 的递归邻居更新。
	 * 复制的是完整自洽区域（支撑方块先于作物写入），中途的邻接更新只会带来作物被弹掉等副作用，
	 * 故批量复制采用静默写；区块内存储的 BlockState 与源逐格一致，落盘/重载后世界自洽。
	 */
	private static final int BULK_WRITE_FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE;

	private static Path file;
	private static boolean loaded;
	private static boolean initialized;
	/** 单次 JVM 内 SERVER_STARTED 自动扫描只跑一次。 */
	private static boolean autoRan;

	/** owner → 成功标记（提交点）。 */
	private static final Map<UUID, Marker> MARKERS = new LinkedHashMap<>();

	/**
	 * owner → 正在迁移的目标维度 key（迁移开始前落盘、成功提交或回滚后清除）。
	 *
	 * <p>用途：R-A4-1 目标防护。若目标站点已有方块且本表没有该 owner 的记录，说明是玩家已有内容，
	 * 拒绝覆盖并跳过；若本表有记录而上次进程被杀（硬崩溃等），说明是上次未完成的迁移，允许继续重跑
	 * （逐格覆盖幂等收敛）。
	 */
	private static final Map<UUID, String> IN_PROGRESS = new LinkedHashMap<>();

	/** 自动迁移开关（系统属性 {@code eon.migration.auto}，默认 true；设为 false 则跳过 SERVER_STARTED 自动扫描）。 */
	private static final String AUTO_PROPERTY = "eon.migration.auto";

	/**
	 * 测试 / 运维可注入的故障钩子；生产代码不设置。钩子抛异常即模拟迁移中途失败，
	 * 用于 A4-06 故障注入（目标不可写 / 模拟 IOException / 提交前失败等）。
	 */
	public static volatile MigrationHook hook;

	private GuimuBaseMigration() {
	}

	/**
	 * 故障注入钩子：{@link #beforeBlock} 是唯一抽象方法（故可直接用 lambda 注入），
	 * {@link #beforeCommit} 默认空实现，自检按需覆盖。
	 */
	@FunctionalInterface
	public interface MigrationHook {
		/** 每个非空气源方块写入目标前调用；{@code written} 为已写方块数（从 0 起）。 */
		void beforeBlock(UUID owner, BlockPos targetPos, int written) throws Exception;

		/** 全部方块与方块实体写完、即将写完成标记前调用（模拟提交失败）。 */
		default void beforeCommit(UUID owner) throws Exception {
		}
	}

	/** 单个 owner 的迁移结果状态。 */
	public enum Status {
		/** 本次成功迁移并写标记。 */
		MIGRATED,
		/** 已有成功标记，跳过。 */
		SKIPPED,
		/** 迁移中途失败，已回滚且未写标记。 */
		ABORTED,
		/**
		 * 目标维度站点已有方块（非空）且不是上次未完成的迁移，拒绝覆盖、跳过、不写标记（R-A4-1 防护）。
		 * 人工确认后可删除/清空目标维度（或删除旧地块记录）后重启重试。
		 */
		SKIPPED_TARGET_OCCUPIED,
		/** 该 owner 没有旧地块记录（GuimuMemoryPlot 无索引）。 */
		NO_PLOT,
		/** 源 / 目标世界不可用。 */
		NO_WORLD
	}

	/** 一次迁移的结果（供自检断言与日志）。 */
	public static final class Result {
		public final UUID owner;
		public final Status status;
		public final int plotIndex;
		public final int blocks;
		public final int blockEntities;
		/** ABORTED 时已逆序回滚的目标坐标数；其它状态为 0。 */
		public final int rolledBack;
		public final String reason;
		public final Marker marker;

		Result(UUID owner, Status status, int plotIndex, int blocks, int blockEntities,
			   int rolledBack, String reason, Marker marker) {
			this.owner = owner;
			this.status = status;
			this.plotIndex = plotIndex;
			this.blocks = blocks;
			this.blockEntities = blockEntities;
			this.rolledBack = rolledBack;
			this.reason = reason;
			this.marker = marker;
		}

		public boolean succeeded() {
			return status == Status.MIGRATED || status == Status.SKIPPED;
		}
	}

	/** 成功标记记录（落盘 JSON 的内存形态）。 */
	public record Marker(int plotIndex, int centerX, int centerZ, String targetKey,
						 int blocks, int blockEntities, String migratedAt, int version) {
	}

	/** 回滚日志项：目标坐标写入前的原始状态。 */
	private record Change(BlockPos pos, BlockState beforeState, NbtCompound beforeBe) {
	}

	// ------------------------------------------------------------------
	// 生命周期 / 标记存档
	// ------------------------------------------------------------------

	/** 由 {@link GuimuMemoryBase#init()} 调用；幂等。 */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		ServerLifecycleEvents.SERVER_STARTING.register(GuimuBaseMigration::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			save();
			reset();
		});
		ServerLifecycleEvents.SERVER_STARTED.register(GuimuBaseMigration::onStarted);
	}

	private static void onStarted(MinecraftServer server) {
		// 单次 JVM 只自动全量扫描一次；幂等标记保证重复触发也不会重复迁移。
		if (autoRan) {
			return;
		}
		if ("false".equalsIgnoreCase(System.getProperty(AUTO_PROPERTY, "true"))) {
			LOGGER.info("{} auto-scan disabled by -D{}=false（不会自动迁移；可用 /guimu 相关入口或去掉该属性后重启）",
					LOG_PREFIX, AUTO_PROPERTY);
			return;
		}
		autoRan = true;
		try {
			migrateAll(server);
		} catch (Throwable throwable) {
			LOGGER.error("{} 自动迁移顶层异常（不影响服务器运行，可重启重试）", LOG_PREFIX, throwable);
		}
	}

	private static void reset() {
		MARKERS.clear();
		IN_PROGRESS.clear();
		file = null;
		loaded = false;
		autoRan = false;
		hook = null;
	}

	/** 标记文件路径（自检 / 排障用）。 */
	public static Path markerFile(MinecraftServer server) {
		return server == null ? null : server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
	}

	/** 该 owner 是否已有成功迁移标记。 */
	public static boolean isMigrated(UUID owner) {
		return owner != null && MARKERS.containsKey(owner);
	}

	/** 读回某 owner 的标记（无则 null）。 */
	public static Marker markerOf(UUID owner) {
		return owner == null ? null : MARKERS.get(owner);
	}

	private static void load(MinecraftServer server) {
		file = markerFile(server);
		MARKERS.clear();
		try {
			JsonObject root = JsonFiles.readOrNull(file);
			if (root != null && root.has("migrated") && root.get("migrated").isJsonObject()) {
				JsonObject migrated = root.getAsJsonObject("migrated");
				for (Map.Entry<String, JsonElement> entry : migrated.entrySet()) {
					try {
						UUID owner = UUID.fromString(entry.getKey());
						JsonObject m = entry.getValue().getAsJsonObject();
						MARKERS.put(owner, new Marker(
								m.has("plotIndex") ? m.get("plotIndex").getAsInt() : -1,
								m.has("sourceCenterX") ? m.get("sourceCenterX").getAsInt() : 0,
								m.has("sourceCenterZ") ? m.get("sourceCenterZ").getAsInt() : 0,
								m.has("target") ? m.get("target").getAsString() : "",
								m.has("blocks") ? m.get("blocks").getAsInt() : 0,
								m.has("blockEntities") ? m.get("blockEntities").getAsInt() : 0,
								m.has("migratedAt") ? m.get("migratedAt").getAsString() : "",
								m.has("version") ? m.get("version").getAsInt() : MARKER_VERSION));
					} catch (RuntimeException ignored) {
						// 单条坏标记跳过，不影响其它 owner
					}
				}
				if (root.has("inProgress") && root.get("inProgress").isJsonObject()) {
					JsonObject inProgress = root.getAsJsonObject("inProgress");
					for (Map.Entry<String, JsonElement> entry : inProgress.entrySet()) {
						try {
							UUID owner = UUID.fromString(entry.getKey());
							IN_PROGRESS.put(owner, entry.getValue().getAsString());
						} catch (RuntimeException ignored) {
							// 单条坏记录跳过
						}
					}
				}
			}
			loaded = true;
		} catch (Throwable throwable) {
			// 坏档先隔离留证，再以空标记态启动：后续成功迁移会写一份全新的原子文件，
			// 不会把坏 JSON 原地覆盖成半截。
			JsonFiles.quarantine(file);
			loaded = true;
			LOGGER.warn("{} 迁移标记文件损坏，已隔离并按无标记处理：{}", LOG_PREFIX, file, throwable);
		}
	}

	private static void save() {
		if (file == null || !loaded) {
			return;
		}
		try {
			JsonObject root = new JsonObject();
			root.addProperty("version", MARKER_VERSION);
			JsonObject migrated = new JsonObject();
			for (Map.Entry<UUID, Marker> entry : MARKERS.entrySet()) {
				Marker m = entry.getValue();
				JsonObject item = new JsonObject();
				item.addProperty("plotIndex", m.plotIndex());
				item.addProperty("sourceCenterX", m.centerX());
				item.addProperty("sourceCenterZ", m.centerZ());
				item.addProperty("target", m.targetKey());
				item.addProperty("blocks", m.blocks());
				item.addProperty("blockEntities", m.blockEntities());
				item.addProperty("migratedAt", m.migratedAt());
				item.addProperty("version", m.version());
				migrated.add(entry.getKey().toString(), item);
			}
			root.add("migrated", migrated);
			JsonObject inProgress = new JsonObject();
			for (Map.Entry<UUID, String> entry : IN_PROGRESS.entrySet()) {
				inProgress.addProperty(entry.getKey().toString(), entry.getValue());
			}
			root.add("inProgress", inProgress);
			JsonFiles.writeAtomic(file, root);
		} catch (Throwable throwable) {
			LOGGER.warn("{} 迁移标记保存失败（本次内存标记仍在，下次启动可重试）", LOG_PREFIX, throwable);
		}
	}

	// ------------------------------------------------------------------
	// 迁移入口
	// ------------------------------------------------------------------

	/**
	 * 枚举 {@link GuimuMemoryPlot#snapshot()} 中全部 owner 逐个迁移；已有标记的跳过。
	 * 单个 owner 失败不影响其它 owner。返回每个 owner 的结果（顺序与地块表一致）。
	 */
	public static List<Result> migrateAll(MinecraftServer server) {
		List<Result> results = new ArrayList<>();
		if (server == null) {
			return results;
		}
		Map<UUID, Integer> plots = GuimuMemoryPlot.snapshot();
		LOGGER.info("{} migrateAll start owners={}", LOG_PREFIX, plots.size());
		int migrated = 0;
		int skipped = 0;
		int aborted = 0;
		for (Map.Entry<UUID, Integer> entry : plots.entrySet()) {
			Result result = migrateOwner(server, entry.getKey(), entry.getValue());
			results.add(result);
			switch (result.status) {
				case MIGRATED -> migrated++;
				case SKIPPED, SKIPPED_TARGET_OCCUPIED -> skipped++;
				default -> aborted++;
			}
		}
		LOGGER.info("{} migrateAll done migrated={} skipped={} aborted={}",
				LOG_PREFIX, migrated, skipped, aborted);
		return results;
	}

	/** 按 owner 当前地块索引迁移（无旧地块记录返回 {@link Status#NO_PLOT}）。 */
	public static Result migrateOwner(MinecraftServer server, UUID owner) {
		if (server == null || owner == null) {
			return new Result(owner, Status.NO_WORLD, -1, 0, 0, 0, "server/owner null", null);
		}
		int index = GuimuMemoryPlot.existingIndex(owner);
		if (index < 0) {
			return new Result(owner, Status.NO_PLOT, -1, 0, 0, 0, "无旧地块记录", null);
		}
		return migrateOwner(server, owner, index);
	}

	/** 迁移指定 owner 的指定地块（索引来自 {@link GuimuMemoryPlot}，不硬编码 UUID）。 */
	public static Result migrateOwner(MinecraftServer server, UUID owner, int plotIndex) {
		if (server == null || owner == null) {
			return new Result(owner, Status.NO_WORLD, plotIndex, 0, 0, 0, "server/owner null", null);
		}
		GuimuMemoryPlot.Plot plot = GuimuMemoryPlot.plot(plotIndex);

		// 1) 一次性标记：成功过直接跳过（同 JVM / 跨 JVM 都走这里）
		Marker existing = MARKERS.get(owner);
		if (existing != null) {
			LOGGER.info("{} skip(success marker) owner={} plot=#{} blocks={} blockEntities={} at={}",
					LOG_PREFIX, owner, plotIndex, existing.blocks(), existing.blockEntities(),
					existing.migratedAt());
			return new Result(owner, Status.SKIPPED, plotIndex, existing.blocks(),
					existing.blockEntities(), 0, "已有成功标记", existing);
		}

		// 2) 源：旧共享维度 guimu_memory（get 会按需创建，与旧进出路径同一入口）
		ServerWorld source = GuimuMemoryBase.get(server);
		if (source == null) {
			return abort(owner, plotIndex, "源维度 guimu_memory 不可用", 0, null);
		}
		// 3) 目标：owner 的持久维度 guimu_base_<uuid>（get 会按需创建 / 读回磁盘区块）
		ServerWorld target = GuimuBaseDimensions.get(server, owner);
		if (target == null) {
			return abort(owner, plotIndex, "目标维度 guimu_base_" + owner.toString().replace("-", "") + " 不可用",
					0, null);
		}

		// 4) 强制加载源地块与目标站点的全部区块，避免未加载区块读到空气 / 写入被丢弃
		GuimuMemoryBuildings.forceLoadPlotChunks(source, plot);
		GuimuMemoryBuildings.forceLoadPlotChunks(target, GuimuBaseLayout.plot());

		// 4.5) R-A4-1 目标防护：目标站点已有方块且不是本次未完成的迁移 → 拒绝覆盖（不写标记，不碰目标）
		int targetNonAir = countNonAir(target, GuimuBaseLayout.plot());
		boolean resuming = IN_PROGRESS.containsKey(owner);
		if (targetNonAir > 0 && !resuming) {
			LOGGER.warn("{} skip(target occupied) owner={} plot=#{} targetNonAir={} target={}"
							+ "（目标维度站点已有方块，拒绝覆盖且不写完成标记；如确认要用旧地块覆盖，请先备份并清空/删除该目标维度或移除旧地块记录后重启）",
					LOG_PREFIX, owner, plotIndex, targetNonAir, GuimuBaseDimensions.keyFor(owner).getValue());
			return new Result(owner, Status.SKIPPED_TARGET_OCCUPIED, plotIndex, 0, 0, 0,
					"目标维度站点已有方块（非空=" + targetNonAir + "），拒绝覆盖", null);
		}
		if (resuming) {
			LOGGER.info("{} resume(in-progress) owner={} targetNonAir={}（上次迁移未完成，继续覆盖收敛）",
					LOG_PREFIX, owner, targetNonAir);
		}

		// 5) 事务性逐格复制（含方块实体 NBT），记录回滚日志
		List<Change> journal = new ArrayList<>();
		int blocks = 0;
		int blockEntities = 0;
		int carrotDiag = 0;
		try {
			LOGGER.info("{} migration start owner={} plot=#{} sourceCenter=({},{}) target={}",
					LOG_PREFIX, owner, plotIndex, plot.centerX(), plot.centerZ(),
					GuimuBaseDimensions.keyFor(owner).getValue());
			// 写入前把 owner 记入 inProgress 并原子落盘：若之后进程被硬杀，下次启动据此识别「上次未完成」并允许继续
			IN_PROGRESS.put(owner, GuimuBaseDimensions.keyFor(owner).getValue().toString());
			save();

			int minY = Math.max(GuimuMemoryPlot.BASE_Y, source.getBottomY());
			int maxY = source.getBottomY() + source.getHeight() - 1;
			BlockPos.Mutable sourcePos = new BlockPos.Mutable();
			BlockPos.Mutable targetPos = new BlockPos.Mutable();

			for (int x = plot.minX(); x <= plot.maxX(); x++) {
				int tx = x - plot.centerX();
				for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
					int tz = z - plot.centerZ();
					for (int y = minY; y <= maxY; y++) {
						sourcePos.set(x, y, z);
						BlockState state = source.getBlockState(sourcePos);
						if (state.isAir()) {
							continue;
						}
						targetPos.set(tx, y, tz);

						// 故障注入点：写前钩子（模拟目标不可写 / IOException 等）
						if (hook != null) {
							hook.beforeBlock(owner, targetPos.toImmutable(), blocks);
						}

						// 先记录目标原状态（回滚用），再覆盖写入。批量复制用静默写，避免中途邻居更新弹掉作物。
						journal.add(capture(target, targetPos));
						target.setBlockState(targetPos, state, BULK_WRITE_FLAGS);

						// 诊断：作物写后立即读回（前 10 个），定位任何写后即失问题
						if (state.isOf(Blocks.CARROTS) && carrotDiag < 10) {
							carrotDiag++;
							BlockPos tpImm = targetPos.toImmutable();
							BlockPos spImm = sourcePos.toImmutable();
							LOGGER.info("{} [diag] carrot#{} tp={} readback={} below={} srcBelow={}",
									LOG_PREFIX, carrotDiag, tpImm,
									target.getBlockState(tpImm),
									target.getBlockState(new BlockPos(tpImm.getX(), tpImm.getY() - 1, tpImm.getZ())),
									source.getBlockState(new BlockPos(spImm.getX(), spImm.getY() - 1, spImm.getZ())));
						}

						// 方块实体深拷贝：先 setBlockState 让目标生成对应 BE，再灌 NBT。
						BlockEntity sourceEntity = source.getBlockEntity(sourcePos);
						if (sourceEntity != null) {
							BlockEntity targetEntity = target.getBlockEntity(targetPos);
							if (targetEntity != null) {
								NbtCompound nbt = sourceEntity.createNbt();
								// 改写为目标坐标，保证复制出的 NBT 自洽（BE 的 pos 字段是 final，
								// readNbt 基类不回写 pos，但 NBT 内 x/y/z 仍应与目标一致）。
								nbt.putInt("x", targetPos.getX());
								nbt.putInt("y", targetPos.getY());
								nbt.putInt("z", targetPos.getZ());
								targetEntity.readNbt(nbt);
								targetEntity.markDirty();
								blockEntities++;
							}
						}
						blocks++;
					}
				}
			}

			// 提交前故障注入点（模拟标记写入前失败）
			if (hook != null) {
				hook.beforeCommit(owner);
			}

			// 6) 复制完成后幂等兜底确保站点：复制来的中心基岩 (0,64,0) 与建筑标记 (0,66,0)
			//    都在，ensure 两个子步骤都会命中幂等分支、不会重铺 / 重放建筑。
			BlockPos markerPos = GuimuMemoryBuildings.markerPos(GuimuBaseLayout.plot());
			BlockPos centerBedrockPos = new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0);
			LOGGER.info("{} [diag] pre-ensure owner={} carrots={} marker={} centerBedrock={}",
					LOG_PREFIX, owner, countBlock(target, GuimuBaseLayout.plot(), Blocks.CARROTS),
					target.getBlockState(markerPos).getBlock(),
					target.getBlockState(centerBedrockPos).getBlock());
			try {
				GuimuBaseLayout.ensure(target, owner);
			} catch (Throwable ensureError) {
				// ensure 失败不回滚已复制的方块（它们本身就是完整旧地块），仅告警
				LOGGER.warn("{} 复制后 ensure 站点失败 owner={}（不影响已复制内容）：{}",
						LOG_PREFIX, owner, ensureError.toString());
			}
			LOGGER.info("{} [diag] post-ensure owner={} carrots={} marker={} centerBedrock={}",
					LOG_PREFIX, owner, countBlock(target, GuimuBaseLayout.plot(), Blocks.CARROTS),
					target.getBlockState(markerPos).getBlock(),
					target.getBlockState(centerBedrockPos).getBlock());

			// 7) 提交点：写成功标记并原子落盘
			Marker marker = new Marker(plotIndex, plot.centerX(), plot.centerZ(),
					GuimuBaseDimensions.keyFor(owner).getValue().toString(),
					blocks, blockEntities, Instant.now().toString(), MARKER_VERSION);
			MARKERS.put(owner, marker);
			IN_PROGRESS.remove(owner);
			save();
			LOGGER.info("{} done owner={} blocks={} blockEntities={} marker={}",
					LOG_PREFIX, owner, blocks, blockEntities, FILE_NAME);
			return new Result(owner, Status.MIGRATED, plotIndex, blocks, blockEntities, 0, null, marker);
		} catch (Throwable throwable) {
			int rolledBack = rollback(target, journal);
			IN_PROGRESS.remove(owner);
			save();
			LOGGER.error("{} abort owner={} plot=#{} reason={} rolledBack={}（不写完成标记；源维度只读未改动）",
					LOG_PREFIX, owner, plotIndex, throwable.toString(), rolledBack, throwable);
			return new Result(owner, Status.ABORTED, plotIndex, blocks, blockEntities,
					rolledBack, throwable.toString(), null);
		}
	}

	// ------------------------------------------------------------------
	// 坐标映射（公开给自检 / 交接文档复用）
	// ------------------------------------------------------------------

	/** 旧地块坐标 → 新基地坐标（纯水平平移，y 不变）。 */
	public static BlockPos toTargetPos(GuimuMemoryPlot.Plot plot, BlockPos oldPos) {
		return new BlockPos(oldPos.getX() - plot.centerX(), oldPos.getY(),
				oldPos.getZ() - plot.centerZ());
	}

	/** 新基地坐标 → 旧地块坐标（逆映射）。 */
	public static BlockPos toSourcePos(GuimuMemoryPlot.Plot plot, BlockPos targetPos) {
		return new BlockPos(targetPos.getX() + plot.centerX(), targetPos.getY(),
				targetPos.getZ() + plot.centerZ());
	}

	// ------------------------------------------------------------------
	// 回滚 / 工具
	// ------------------------------------------------------------------

	private static Change capture(ServerWorld target, BlockPos pos) {
		BlockState beforeState = target.getBlockState(pos);
		BlockEntity beforeEntity = target.getBlockEntity(pos);
		NbtCompound beforeNbt = beforeEntity == null ? null : beforeEntity.createNbt();
		return new Change(pos.toImmutable(), beforeState, beforeNbt);
	}

	/** 逆序恢复已写坐标；返回成功恢复的项数。单项失败不阻断其余回滚。 */
	private static int rollback(ServerWorld target, List<Change> journal) {
		int restored = 0;
		for (int i = journal.size() - 1; i >= 0; i--) {
			Change change = journal.get(i);
			try {
				target.setBlockState(change.pos(), change.beforeState(), Block.NOTIFY_LISTENERS);
				if (change.beforeBe() != null) {
					BlockEntity entity = target.getBlockEntity(change.pos());
					if (entity != null) {
						entity.readNbt(change.beforeBe());
						entity.markDirty();
					}
				}
				restored++;
			} catch (Throwable rollbackError) {
				LOGGER.warn("{} 回滚单项失败 at {}: {}", LOG_PREFIX, change.pos(), rollbackError.toString());
			}
		}
		return restored;
	}

	private static Result abort(UUID owner, int plotIndex, String reason, int rolledBack,
								Marker marker) {
		LOGGER.error("{} abort owner={} plot=#{} reason={} rolledBack={}（未开始写入 / 世界不可用，不写标记）",
				LOG_PREFIX, owner, plotIndex, reason, rolledBack);
		return new Result(owner, Status.ABORTED, plotIndex, 0, 0, rolledBack, reason, marker);
	}

	/** 统计目标地块区域内的非空气方块数（R-A4-1 目标非空防护用）。 */
	private static int countNonAir(ServerWorld world, GuimuMemoryPlot.Plot plot) {
		int minY = Math.max(GuimuMemoryPlot.BASE_Y, world.getBottomY());
		int maxY = world.getBottomY() + world.getHeight() - 1;
		BlockPos.Mutable p = new BlockPos.Mutable();
		int count = 0;
		for (int x = plot.minX(); x <= plot.maxX(); x++) {
			for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
				for (int y = minY; y <= maxY; y++) {
					p.set(x, y, z);
					if (!world.getBlockState(p).isAir()) {
						count++;
					}
				}
			}
		}
		return count;
	}

	/** 统计目标地块区域内某方块数量（仅诊断用）。 */
	private static int countBlock(ServerWorld world, GuimuMemoryPlot.Plot plot, Block block) {
		int minY = Math.max(GuimuMemoryPlot.BASE_Y, world.getBottomY());
		int maxY = world.getBottomY() + world.getHeight() - 1;
		BlockPos.Mutable p = new BlockPos.Mutable();
		int count = 0;
		for (int x = plot.minX(); x <= plot.maxX(); x++) {
			for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
				for (int y = minY; y <= maxY; y++) {
					p.set(x, y, z);
					if (world.getBlockState(p).isOf(block)) {
						count++;
					}
				}
			}
		}
		return count;
	}
}
