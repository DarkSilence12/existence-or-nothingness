package he.skill.memory;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import he.diag.SelfTestWatchdog;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.HopperBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.block.entity.SignText;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.passive.PigEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A4 旧 128 地块 → guimu_base_&lt;owner&gt; 一次性迁移自检。
 *
 * <p>经 {@code -Pa4selftest=<mode>} 由 build.gradle 映射到 {@code eon.a4selftest}。
 * 三个独立 run（各自干净 JVM / 存档状态）：
 * <ul>
 *   <li>{@code migrate}：在专门副本铺 ownerA/ownerB 两个旧地块（平台+真实樱溪小筑+箱子/告示牌/漏斗+
 *       边界/高度差+动物/掉落物/经验球），触发迁移，逐条断言 A4-01..05、A4-07、A4-08，并写标记；</li>
 *   <li>{@code restart}：<b>新 JVM</b> 读回标记，重复触发必须全部 SKIPPED、目标零写入，
 *       且新维度与旧维度数据跨 JVM 仍在（A4-01 跨重启 / A4-05 跨重启）；</li>
 *   <li>{@code abort}：故障注入（写 N 个方块后抛 IOException）→ 中止 / 无标记 / 目标回滚为空 /
 *       源完好；清除故障后重试成功（A4-06）。</li>
 * </ul>
 *
 * <p>所有测试 UUID 仅为自检常量，业务代码 {@link GuimuBaseMigration} 不硬编码任何 UUID。
 * 必须挂 {@link SelfTestWatchdog}，结束 {@code done(...)} + {@code server.stop(false)}，
 * 保证自动退出、退出码 0、无残留客户端窗口。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuBaseMigrationSelfTest {

	private static final Logger LOGGER = LoggerFactory.getLogger("existence_or_nothingness/a4selftest");
	private static final String TAG = "[A4SELFTEST]";

	// ---- 仅自检使用的固定测试 UUID（业务代码禁止硬编码 UUID）----
	private static final UUID OWNER_A = UUID.fromString("a4a4a4a4-a4a4-4a4a-8a4a-a4a4a4a4a4a4");
	private static final UUID OWNER_B = UUID.fromString("b4b4b4b4-b4b4-4b4b-8b4b-b4b4b4b4b4b4");
	private static final UUID OWNER_C = UUID.fromString("c4c4c4c4-c4c4-4c4c-8c4c-c4c4c4c4c4c4");
	/** R-A4-1 目标非空防护自检用。 */
	private static final UUID OWNER_G = UUID.fromString("d4d4d4d4-d4d4-4d4d-8d4d-d4d4d4d4d4d4");

	/** abort 模式：写入多少个非空气方块后注入故障（落在平台层中段，确保已有部分写入需回滚）。 */
	private static final int FAIL_AFTER_BLOCKS = 3000;

	private static int pass;
	private static int fail;

	private GuimuBaseMigrationSelfTest() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(GuimuBaseMigrationSelfTest::onStarted);
	}

	private static void onStarted(MinecraftServer server) {
		String mode = System.getProperty("eon.a4selftest", "");
		if (mode == null || mode.isBlank()) {
			return;
		}
		SelfTestWatchdog.arm("a4:" + mode);
		server.execute(() -> run(server, mode.trim()));
	}

	private static void run(MinecraftServer server, String mode) {
		try {
			switch (mode) {
				case "migrate" -> runMigrate(server);
				case "restart" -> runRestart(server);
				case "abort" -> runAbort(server);
				case "guard" -> runGuard(server);
				default -> check("未知 a4selftest 模式: " + mode, false);
			}
		} catch (Throwable throwable) {
			log("自检顶层异常", throwable);
			check("自检过程未抛出未捕获异常", false);
		} finally {
			finish(server);
		}
	}

	private static void finish(MinecraftServer server) {
		LOGGER.info("{} summary pass={} fail={}", TAG, pass, fail);
		// 显式同步刷盘（flush=true），保证 restart 模式在新 JVM 能从磁盘读回迁移后的区块与 BE NBT。
		try {
			server.saveAll(false, true, false);
		} catch (Throwable throwable) {
			LOGGER.warn("{} finish saveAll 异常（仍继续停机）: {}", TAG, throwable.toString());
		}
		SelfTestWatchdog.done("a4selftest pass=" + pass + " fail=" + fail);
		try {
			server.stop(false);
		} catch (Throwable ignored) {
			// 停止异常不影响看门狗收尾
		}
	}

	// ==================================================================
	// migrate：A4-01/02/03/04/05/07/08
	// ==================================================================

	private static void runMigrate(MinecraftServer server) {
		ServerWorld legacy = GuimuMemoryBase.get(server);
		check("migrate 旧维度 guimu_memory 可用", legacy != null);
		if (legacy == null) {
			return;
		}

		// 铺两个 owner 的旧地块（不同索引 → 不同旧坐标中心，验证多玩家不串）
		Fixture a = preparePlot(server, legacy, OWNER_A, Blocks.GOLD_BLOCK, Items.DIAMOND, "A4-OWNER-A");
		Fixture b = preparePlot(server, legacy, OWNER_B, Blocks.DIAMOND_BLOCK, Items.EMERALD, "A4-OWNER-B");
		check("migrate ownerA/ownerB 旧地块准备完成", a != null && b != null);
		if (a == null || b == null) {
			return;
		}

		// 迁移前源指纹 + 实体计数（A4-04/A4-05 基线）
		String fpABefore = sourceFingerprint(legacy, a.plot);
		String fpBBefore = sourceFingerprint(legacy, b.plot);
		int[] entABefore = countSourceEntities(legacy, a.plot);
		int[] entBBefore = countSourceEntities(legacy, b.plot);

		// 触发迁移（与 SERVER_STARTED 自动扫描同一公开入口）
		List<GuimuBaseMigration.Result> results = GuimuBaseMigration.migrateAll(server);
		GuimuBaseMigration.Result ra = findResult(results, OWNER_A);
		GuimuBaseMigration.Result rb = findResult(results, OWNER_B);
		check("A4-01 migrateAll 返回 ownerA MIGRATED", ra != null && ra.status == GuimuBaseMigration.Status.MIGRATED
				&& ra.blocks > 0 && ra.blockEntities > 0,
				"ra=" + (ra == null ? "null" : ra.status + " blocks=" + ra.blocks + " be=" + ra.blockEntities));
		check("A4-01 migrateAll 返回 ownerB MIGRATED", rb != null && rb.status == GuimuBaseMigration.Status.MIGRATED
				&& rb.blocks > 0 && rb.blockEntities > 0,
				"rb=" + (rb == null ? "null" : rb.status + " blocks=" + rb.blocks + " be=" + rb.blockEntities));

		// A4-01 一次性标记落盘 + 同 JVM 二次触发跳过
		JsonObject markerRoot = readMarker(server);
		check("A4-01 标记文件 eon_guimu_base_migration.json 存在且含 ownerA/ownerB",
				markerRoot != null && markerRoot.has("migrated")
						&& markerRoot.getAsJsonObject("migrated").has(OWNER_A.toString())
						&& markerRoot.getAsJsonObject("migrated").has(OWNER_B.toString()));
		check("A4-01 内存标记 isMigrated(A/B)=true",
				GuimuBaseMigration.isMigrated(OWNER_A) && GuimuBaseMigration.isMigrated(OWNER_B));
		GuimuBaseMigration.Result raAgain = GuimuBaseMigration.migrateOwner(server, OWNER_A);
		check("A4-01 同 JVM 二次触发 ownerA 直接 SKIPPED",
				raAgain != null && raAgain.status == GuimuBaseMigration.Status.SKIPPED);
		ServerWorld targetA = GuimuBaseDimensions.get(server, OWNER_A);
		String targetAFpAfterSkip = targetFingerprint(targetA);
		GuimuBaseMigration.migrateOwner(server, OWNER_A);
		check("A4-01 跳过后目标维度零写入（指纹不变）",
				targetAFpAfterSkip.equals(targetFingerprint(targetA)));

		// A4-02 逐格方块状态双向比对（含边界、高度差、平台、建筑）
		CompareResult ca = compareRegions(legacy, a.plot, targetA);
		check("A4-02 ownerA 源→目标逐格 BlockState 一致（mismatch=0）",
				ca.stateMismatch == 0, ca.summary());
		check("A4-02 ownerA 目标无多余方块（反向 extra=0）", ca.extraTarget == 0, ca.summary());
		check("A4-02 ownerA 比对覆盖方块数>80000（128×128 平台量级）", ca.blocks > 80000, "blocks=" + ca.blocks);

		ServerWorld targetB = GuimuBaseDimensions.get(server, OWNER_B);
		CompareResult cb = compareRegions(legacy, b.plot, targetB);
		check("A4-02 ownerB 源→目标逐格 BlockState 一致（mismatch=0）",
				cb.stateMismatch == 0, cb.summary());
		check("A4-02 ownerB 目标无多余方块（反向 extra=0）", cb.extraTarget == 0, cb.summary());

		// A4-03 方块实体 NBT（箱子物品 / 告示牌文字 / 漏斗物品 + 全量 NBT 深比对）
		assertBlockEntities("A4-03", a, targetA, Items.DIAMOND, "A4-OWNER-A");
		assertBlockEntities("A4-03", b, targetB, Items.EMERALD, "A4-OWNER-B");
		check("A4-03 ownerA 全量方块实体 NBT 深拷贝一致（beMismatch=0）", ca.beMismatch == 0, ca.summary());
		check("A4-03 ownerB 全量方块实体 NBT 深拷贝一致（beMismatch=0）", cb.beMismatch == 0, cb.summary());
		check("A4-03 ownerA 复制方块实体数>=3（箱/牌/漏斗）", ca.bes >= 3, "bes=" + ca.bes);
		check("A4-03 ownerB 复制方块实体数>=3（箱/牌/漏斗）", cb.bes >= 3, "bes=" + cb.bes);

		// A4-04 不含实体：迁移不复制任何旧实体（猪/掉落物/经验球/玩家）；旧维度实体仍在。
		// 目标维度可能有整合包其它模组在新建维度时产生的环境实体，故硬断言聚焦「被复制的旧实体类型」，
		// 同时打印总实体数 / world 归属 / 类型分布作为取证。
		String entBdA = entityBreakdown(targetA);
		String entBdB = entityBreakdown(targetB);
		LOGGER.info("{} [A4-04 diag] targetA {}", TAG, entBdA);
		LOGGER.info("{} [A4-04 diag] targetB {}", TAG, entBdB);
		check("A4-04 ownerA 新维度不含被复制的旧实体（猪/掉落物/经验球/玩家）",
				noCopiedEntities(targetA), entBdA);
		check("A4-04 ownerB 新维度不含被复制的旧实体（猪/掉落物/经验球/玩家）",
				noCopiedEntities(targetB), entBdB);
		check("A4-04 ownerA 目标维度自身归属实体数=0（e.getWorld()==target）",
				genuineEntityCount(targetA) == 0, entBdA);
		check("A4-04 ownerB 目标维度自身归属实体数=0（e.getWorld()==target）",
				genuineEntityCount(targetB) == 0, entBdB);
		int[] entAAfter = countSourceEntities(legacy, a.plot);
		int[] entBAfter = countSourceEntities(legacy, b.plot);
		check("A4-04 旧维度 ownerA 猪/掉落物/经验球均保留",
				entAAfter[0] >= entABefore[0] && entAAfter[1] >= entABefore[1] && entAAfter[2] >= entABefore[2]
						&& entABefore[0] >= 1 && entABefore[1] >= 1 && entABefore[2] >= 1,
				"before=" + java.util.Arrays.toString(entABefore) + " after=" + java.util.Arrays.toString(entAAfter));
		check("A4-04 旧维度 ownerB 猪/掉落物/经验球均保留",
				entBAfter[0] >= entBBefore[0] && entBAfter[1] >= entBBefore[1] && entBAfter[2] >= entBBefore[2]
						&& entBBefore[0] >= 1 && entBBefore[1] >= 1 && entBBefore[2] >= 1,
				"before=" + java.util.Arrays.toString(entBBefore) + " after=" + java.util.Arrays.toString(entBAfter));

		// A4-05 旧数据原样保留：源地块方块/BE 指纹迁移前后一致；旧维度目录仍在
		String fpAAfter = sourceFingerprint(legacy, a.plot);
		String fpBAfter = sourceFingerprint(legacy, b.plot);
		check("A4-05 ownerA 旧地块方块/BE 指纹迁移前后完全一致（复制非剪切）",
				fpABefore.equals(fpAAfter), "before=" + fpABefore.substring(0, 16) + " after=" + fpAAfter.substring(0, 16));
		check("A4-05 ownerB 旧地块方块/BE 指纹迁移前后完全一致",
				fpBBefore.equals(fpBAfter));
		Path legacyDir = net.minecraft.world.dimension.DimensionType.getSaveDirectory(
				GuimuMemoryBase.KEY, server.getSavePath(net.minecraft.util.WorldSavePath.ROOT));
		check("A4-05 旧维度目录 guimu_memory 仍存在且未被删除",
				legacyDir != null && java.nio.file.Files.isDirectory(legacyDir), legacyDir.toString());

		// A4-07 迁移后新维度可玩：落点有效 + 主人 A3 权限上下文 + 箱子可读
		check("A4-07 ownerA 新维度 arrivalY>0（有可站立落点）",
				GuimuBaseLayout.arrivalY(targetA) > 0, "arrivalY=" + GuimuBaseLayout.arrivalY(targetA));
		check("A4-07 ownerB 新维度 arrivalY>0",
				GuimuBaseLayout.arrivalY(targetB) > 0);
		FakePlayer ownerAFake = FakePlayer.get(targetA, new GameProfile(OWNER_A, "A4OwnerA"));
		check("A4-07 主人在迁移后基地 canEdit=true（A3 权限贯通）",
				GuimuMemoryAccess.canEdit(ownerAFake, targetA));
		Optional<he.watch.api.MemoryContext> ctx = new GuimuMemoryContext().current(ownerAFake);
		check("A4-07 主人 MemoryContext owner=true/canEdit=true/ownerUuid 正确",
				ctx.isPresent() && ctx.get().owner() && ctx.get().canEdit()
						&& OWNER_A.equals(ctx.get().ownerUuid()),
				ctx.map(c -> "owner=" + c.owner() + " canEdit=" + c.canEdit()).orElse("empty"));
		ChestBlockEntity migratedChest = (ChestBlockEntity) targetA.getBlockEntity(a.chestTarget());
		check("A4-07 迁移后箱子方块实体可直接读取（容器可用）",
				migratedChest != null && migratedChest.getStack(0).isOf(Items.DIAMOND));

		// A4-08 多玩家不串数据：维度 key / ownerOf / 各自特征方块隔离
		check("A4-08 targetA ownerOf=A 且 key=guimu_base_<A32>",
				OWNER_A.equals(GuimuBaseDimensions.ownerOf(targetA))
						&& GuimuBaseDimensions.keyFor(OWNER_A).getValue().toString()
						.equals("existence_or_nothingness:guimu_base_" + OWNER_A.toString().replace("-", "")));
		check("A4-08 targetB ownerOf=B", OWNER_B.equals(GuimuBaseDimensions.ownerOf(targetB)));
		check("A4-08 A 特征金块在 A 维度、不在 B 维度",
				targetA.getBlockState(a.sigTarget()).isOf(Blocks.GOLD_BLOCK)
						&& !targetB.getBlockState(a.sigTarget()).isOf(Blocks.GOLD_BLOCK)
						&& countBlockType(targetB, Blocks.GOLD_BLOCK) == 0);
		check("A4-08 B 特征钻石块在 B 维度、不在 A 维度",
				targetB.getBlockState(b.sigTarget()).isOf(Blocks.DIAMOND_BLOCK)
						&& !targetA.getBlockState(b.sigTarget()).isOf(Blocks.DIAMOND_BLOCK)
						&& countBlockType(targetA, Blocks.DIAMOND_BLOCK) == 0);
		check("A4-08 两维度物理隔离（不同 ServerWorld 实例）", targetA != targetB);
	}

	// ==================================================================
	// restart：新 JVM 读回标记，重复触发跳过 + 跨 JVM 数据仍在
	// ==================================================================

	private static void runRestart(MinecraftServer server) {
		JsonObject markerRoot = readMarker(server);
		check("A4-01-restart 新 JVM 读回标记文件含 ownerA/ownerB",
				markerRoot != null && markerRoot.has("migrated")
						&& markerRoot.getAsJsonObject("migrated").has(OWNER_A.toString())
						&& markerRoot.getAsJsonObject("migrated").has(OWNER_B.toString()));
		check("A4-01-restart 内存标记已加载 isMigrated(A/B)=true",
				GuimuBaseMigration.isMigrated(OWNER_A) && GuimuBaseMigration.isMigrated(OWNER_B));

		ServerWorld targetA = GuimuBaseDimensions.get(server, OWNER_A);
		ServerWorld targetB = GuimuBaseDimensions.get(server, OWNER_B);
		GuimuMemoryBuildings.forceLoadPlotChunks(targetA, GuimuBaseLayout.plot());
		GuimuMemoryBuildings.forceLoadPlotChunks(targetB, GuimuBaseLayout.plot());
		String fpABefore = targetFingerprint(targetA);
		String fpBBefore = targetFingerprint(targetB);

		// 跨 JVM 再次触发：必须全部 SKIPPED，且目标零写入
		List<GuimuBaseMigration.Result> results = GuimuBaseMigration.migrateAll(server);
		GuimuBaseMigration.Result ra = findResult(results, OWNER_A);
		GuimuBaseMigration.Result rb = findResult(results, OWNER_B);
		check("A4-01-restart 重复触发 ownerA=SKIPPED", ra != null && ra.status == GuimuBaseMigration.Status.SKIPPED);
		check("A4-01-restart 重复触发 ownerB=SKIPPED", rb != null && rb.status == GuimuBaseMigration.Status.SKIPPED);
		check("A4-01-restart 跳过后目标 A 指纹不变（无重复迁移/无重复方块）",
				fpABefore.equals(targetFingerprint(targetA)));
		check("A4-01-restart 跳过后目标 B 指纹不变",
				fpBBefore.equals(targetFingerprint(targetB)));

		// 跨 JVM 新维度数据仍在（从磁盘读回）
		Fixture a = fixtureForRestart(server, OWNER_A, Blocks.GOLD_BLOCK, Items.DIAMOND, "A4-OWNER-A");
		Fixture b = fixtureForRestart(server, OWNER_B, Blocks.DIAMOND_BLOCK, Items.EMERALD, "A4-OWNER-B");
		check("A4-01-restart 新维度 A 特征方块/箱子/告示牌跨 JVM 仍在",
				a != null && targetA.getBlockState(a.sigTarget()).isOf(Blocks.GOLD_BLOCK)
						&& chestHas(targetA, a.chestTarget(), Items.DIAMOND)
						&& signHas(targetA, a.signTarget(), "A4-OWNER-A"));
		check("A4-01-restart 新维度 B 特征方块/箱子/告示牌跨 JVM 仍在",
				b != null && targetB.getBlockState(b.sigTarget()).isOf(Blocks.DIAMOND_BLOCK)
						&& chestHas(targetB, b.chestTarget(), Items.EMERALD)
						&& signHas(targetB, b.signTarget(), "A4-OWNER-B"));

		// A4-05 跨 JVM：旧 guimu_memory 维度与旧地块数据原样保留
		ServerWorld legacy = GuimuMemoryBase.get(server);
		check("A4-05-restart 旧维度 guimu_memory 可重新加载", legacy != null);
		if (legacy != null && a != null && b != null) {
			GuimuMemoryBuildings.forceLoadPlotChunks(legacy, a.plot);
			GuimuMemoryBuildings.forceLoadPlotChunks(legacy, b.plot);
			check("A4-05-restart 旧地块 A 特征方块/箱子/告示牌仍在旧维度",
					legacy.getBlockState(a.sigOld()).isOf(Blocks.GOLD_BLOCK)
							&& chestHas(legacy, a.chestOld(), Items.DIAMOND)
							&& signHas(legacy, a.signOld(), "A4-OWNER-A"));
			check("A4-05-restart 旧地块 B 特征方块/箱子/告示牌仍在旧维度",
					legacy.getBlockState(b.sigOld()).isOf(Blocks.DIAMOND_BLOCK)
							&& chestHas(legacy, b.chestOld(), Items.EMERALD)
							&& signHas(legacy, b.signOld(), "A4-OWNER-B"));
		}
	}

	// ==================================================================
	// abort：A4-06 故障注入 → 中止/无标记/回滚/源完好 → 修复后重试成功
	// ==================================================================

	private static void runAbort(MinecraftServer server) {
		ServerWorld legacy = GuimuMemoryBase.get(server);
		check("abort 旧维度可用", legacy != null);
		if (legacy == null) {
			return;
		}
		Fixture c = preparePlot(server, legacy, OWNER_C, Blocks.EMERALD_BLOCK, Items.GOLD_INGOT, "A4-OWNER-C");
		check("abort ownerC 旧地块准备完成", c != null);
		if (c == null) {
			return;
		}
		ServerWorld targetC = GuimuBaseDimensions.get(server, OWNER_C);
		GuimuMemoryBuildings.forceLoadPlotChunks(targetC, GuimuBaseLayout.plot());
		String fpBefore = sourceFingerprint(legacy, c.plot);

		// 注入故障：写满 FAIL_AFTER_BLOCKS 个方块后抛 IOException（模拟目标不可写 / 磁盘错误）
		GuimuBaseMigration.hook = (owner, pos, written) -> {
			if (written >= FAIL_AFTER_BLOCKS) {
				throw new java.io.IOException("A4 injected disk fault at written=" + written);
			}
		};
		GuimuBaseMigration.Result failed = GuimuBaseMigration.migrateOwner(server, OWNER_C);
		GuimuBaseMigration.hook = null;

		check("A4-06 故障注入后迁移 ABORTED",
				failed != null && failed.status == GuimuBaseMigration.Status.ABORTED,
				"status=" + (failed == null ? "null" : failed.status) + " reason=" + (failed == null ? "" : failed.reason));
		check("A4-06 abort 原因含注入故障文本",
				failed != null && failed.reason != null && failed.reason.contains("A4 injected disk fault"));
		check("A4-06 abort 已回滚部分写入（rolledBack=" + FAIL_AFTER_BLOCKS + "）",
				failed != null && failed.rolledBack == FAIL_AFTER_BLOCKS,
				"rolledBack=" + (failed == null ? "null" : failed.rolledBack));
		check("A4-06 abort 后不写完成标记（isMigrated=false）", !GuimuBaseMigration.isMigrated(OWNER_C));
		JsonObject markerRoot = readMarker(server);
		check("A4-06 abort 后标记文件不含 ownerC",
				markerRoot == null || !markerRoot.has("migrated")
						|| !markerRoot.getAsJsonObject("migrated").has(OWNER_C.toString()));

		// 目标已写部分必须回滚干净：全新目标维度区域内非空气方块数为 0
		int nonAir = countNonAir(targetC, GuimuBaseLayout.plot());
		check("A4-06 回滚后目标维度区域非空气方块数=0（部分写入已丢弃）", nonAir == 0, "nonAir=" + nonAir);
		check("A4-06 回滚后平台首格 (-64,64,-64) 为空气",
				targetC.getBlockState(new BlockPos(-64, GuimuMemoryPlot.BASE_Y, -64)).isAir());
		check("A4-06 回滚后特征方块位置为空气",
				targetC.getBlockState(c.sigTarget()).isAir());

		// 源数据完好（迁移失败不得影响旧地块）
		check("A4-06 失败后旧地块指纹不变（源只读未损坏）",
				fpBefore.equals(sourceFingerprint(legacy, c.plot)));

		// 修复（清除钩子）后重试成功
		GuimuBaseMigration.Result retry = GuimuBaseMigration.migrateOwner(server, OWNER_C);
		check("A4-06 修复后重试 MIGRATED",
				retry != null && retry.status == GuimuBaseMigration.Status.MIGRATED
						&& retry.blocks > 0 && retry.blockEntities > 0,
				"retry=" + (retry == null ? "null" : retry.status + " blocks=" + retry.blocks));
		check("A4-06 重试成功后写标记 isMigrated=true", GuimuBaseMigration.isMigrated(OWNER_C));
		JsonObject markerAfter = readMarker(server);
		check("A4-06 重试成功后标记文件含 ownerC",
				markerAfter != null && markerAfter.has("migrated")
						&& markerAfter.getAsJsonObject("migrated").has(OWNER_C.toString()));
		CompareResult cc = compareRegions(legacy, c.plot, targetC);
		check("A4-06 重试后 ownerC 逐格一致（stateMismatch=0）", cc.stateMismatch == 0, cc.summary());
		check("A4-06 重试后 ownerC 无多余方块（extra=0）", cc.extraTarget == 0, cc.summary());
		check("A4-06 重试后 ownerC 方块实体 NBT 一致（beMismatch=0）", cc.beMismatch == 0, cc.summary());
		check("A4-06 重试后特征方块/箱子/告示牌就位",
				targetC.getBlockState(c.sigTarget()).isOf(Blocks.EMERALD_BLOCK)
						&& chestHas(targetC, c.chestTarget(), Items.GOLD_INGOT)
						&& signHas(targetC, c.signTarget(), "A4-OWNER-C"));
	}

	// ==================================================================
	// guard：R-A4-1 目标非空防护（已有内容的 guimu_base 站点不被旧地块覆盖）
	// ==================================================================

	private static void runGuard(MinecraftServer server) {
		ServerWorld legacy = GuimuMemoryBase.get(server);
		check("guard 旧维度 guimu_memory 可用", legacy != null);
		if (legacy == null) {
			return;
		}
		Fixture g = preparePlot(server, legacy, OWNER_G, Blocks.GOLD_BLOCK, Items.DIAMOND, "A4-OWNER-G");
		check("guard ownerG 旧地块准备完成", g != null);
		if (g == null) {
			return;
		}
		ServerWorld target = GuimuBaseDimensions.get(server, OWNER_G);
		check("guard 目标维度 guimu_base_<G> 可用", target != null);
		if (target == null) {
			return;
		}
		GuimuMemoryBuildings.forceLoadPlotChunks(target, GuimuBaseLayout.plot());

		// 模拟主人已经在自己的 guimu_base 站点里建了东西：一个箱子存下界合金锭 + 一处黑曜石（与旧地块特征方块同坐标）
		BlockPos chestPos = new BlockPos(10, 69, 10);
		target.setBlockState(chestPos, Blocks.CHEST.getDefaultState(), Block.NOTIFY_LISTENERS);
		ChestBlockEntity chest = target.getBlockEntity(chestPos) instanceof ChestBlockEntity c ? c : null;
		check("guard 预置目标箱子 BE 就绪", chest != null);
		if (chest != null) {
			chest.setStack(0, new ItemStack(Items.NETHERITE_INGOT));
			chest.markDirty();
		}
		BlockPos conflictPos = g.sigTarget(); // 旧地块这里是非空气 GOLD_BLOCK；目标预置 OBSIDIAN 验证不被覆盖
		target.setBlockState(conflictPos, Blocks.OBSIDIAN.getDefaultState(), Block.NOTIFY_LISTENERS);
		int nonAirBefore = countNonAir(target, GuimuBaseLayout.plot());
		check("guard 预置后目标站点非空气数>=2", nonAirBefore >= 2, "nonAir=" + nonAirBefore);

		// 第一次迁移：目标非空且无 inProgress → 必须跳过、不覆盖、不写标记
		GuimuBaseMigration.Result blocked = GuimuBaseMigration.migrateOwner(server, OWNER_G);
		check("R-A4-1 目标非空时迁移被跳过（SKIPPED_TARGET_OCCUPIED）",
				blocked != null && blocked.status == GuimuBaseMigration.Status.SKIPPED_TARGET_OCCUPIED,
				"status=" + (blocked == null ? "null" : blocked.status) + " reason=" + (blocked == null ? "" : blocked.reason));
		check("R-A4-1 跳过后不写成功标记 isMigrated=false", !GuimuBaseMigration.isMigrated(OWNER_G));
		JsonObject markerRoot = readMarker(server);
		boolean markerHasNoG = markerRoot == null
				|| (markerRoot.has("migrated") && !markerRoot.getAsJsonObject("migrated").has(OWNER_G.toString()))
				|| !markerRoot.has("migrated");
		check("R-A4-1 标记文件不含 ownerG（文件可不存在=完全未写）", markerHasNoG);
		check("R-A4-1 目标已有箱子未被覆盖且物品仍在",
				target.getBlockState(chestPos).isOf(Blocks.CHEST)
						&& target.getBlockEntity(chestPos) instanceof ChestBlockEntity c2
						&& chestHas(target, chestPos, Items.NETHERITE_INGOT));
		check("R-A4-1 目标冲突坐标黑曜石未被旧地块覆盖",
				target.getBlockState(conflictPos).isOf(Blocks.OBSIDIAN));
		check("R-A4-1 跳过后目标站点非空气数与预置一致（零写入）",
				countNonAir(target, GuimuBaseLayout.plot()) == nonAirBefore,
				"after=" + countNonAir(target, GuimuBaseLayout.plot()) + " before=" + nonAirBefore);

		// 人工清空目标站点后重试：应成功迁移
		for (int x = GuimuBaseLayout.MIN_X; x <= GuimuBaseLayout.MAX_X; x++) {
			for (int z = GuimuBaseLayout.MIN_Z; z <= GuimuBaseLayout.MAX_Z; z++) {
				for (int y = Math.max(GuimuMemoryPlot.BASE_Y, target.getBottomY());
					 y <= target.getBottomY() + target.getHeight() - 1; y++) {
					BlockPos p = new BlockPos(x, y, z);
					if (!target.getBlockState(p).isAir()) {
						target.setBlockState(p, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
					}
				}
			}
		}
		check("guard 清空目标站点后非空气=0", countNonAir(target, GuimuBaseLayout.plot()) == 0);
		GuimuBaseMigration.Result retried = GuimuBaseMigration.migrateOwner(server, OWNER_G);
		check("R-A4-1 清空目标后重试 MIGRATED",
				retried != null && retried.status == GuimuBaseMigration.Status.MIGRATED
						&& retried.blocks > 0 && retried.blockEntities > 0,
				"status=" + (retried == null ? "null" : retried.status));
		check("R-A4-1 重试成功后 isMigrated=true", GuimuBaseMigration.isMigrated(OWNER_G));
		CompareResult cg = compareRegions(legacy, g.plot, target);
		check("R-A4-1 重试后源→目标逐格一致（mismatch=0/extra=0）",
				cg.stateMismatch == 0 && cg.extraTarget == 0, cg.summary());

		// inProgress 应在成功提交后清除
		JsonObject after = readMarker(server);
		boolean inProgressEmpty = after != null && after.has("inProgress")
				&& after.getAsJsonObject("inProgress").size() == 0;
		check("R-A4-1 提交后 inProgress 已清空", inProgressEmpty);
	}

	// ==================================================================
	// 测试夹具
	// ==================================================================

	/** 一个旧地块的确定性夹具：真实平台+建筑，外加特征方块/箱/牌/漏斗/边界/高度差。 */
	private static Fixture preparePlot(MinecraftServer server, ServerWorld legacy, UUID owner,
										Block signatureBlock, net.minecraft.item.Item chestItem,
										String signLine) {
		try {
			GuimuMemoryPlot.Plot plot = GuimuMemoryPlot.forPlayer(owner);
			GuimuMemoryBuildings.forceLoadPlotChunks(legacy, plot);
			// 真实旧地块底座 + 樱溪小筑（与生产旧地块同一套生成逻辑）
			GuimuMemoryBase.ensurePlatform(legacy, plot);
			GuimuMemoryBuildings.ensure(legacy, plot, owner);

			int cx = plot.centerX();
			int cz = plot.centerZ();
			BlockPos sigOld = new BlockPos(cx - 48, 69, cz - 48);
			BlockPos chestOld = new BlockPos(cx - 40, 69, cz - 48);
			BlockPos signOld = new BlockPos(cx - 37, 69, cz - 48);
			BlockPos hopperOld = new BlockPos(cx - 40, 69, cz - 45);
			BlockPos boundaryMinOld = new BlockPos(plot.minX() + 2, 69, plot.minZ() + 2);
			BlockPos boundaryMaxOld = new BlockPos(plot.maxX() - 2, 69, plot.maxZ() - 2);
			BlockPos highOld = new BlockPos(cx + 48, 80, cz + 48);

			// 特征方块 + 边界两点 + 高柱顶（共 4 个同类型特征块）
			legacy.setBlockState(sigOld, signatureBlock.getDefaultState(), Block.NOTIFY_LISTENERS);
			legacy.setBlockState(boundaryMinOld, signatureBlock.getDefaultState(), Block.NOTIFY_LISTENERS);
			legacy.setBlockState(boundaryMaxOld, signatureBlock.getDefaultState(), Block.NOTIFY_LISTENERS);
			for (int y = 69; y <= 79; y++) {
				legacy.setBlockState(new BlockPos(cx + 48, y, cz + 48),
						Blocks.STONE.getDefaultState(), Block.NOTIFY_LISTENERS);
			}
			legacy.setBlockState(highOld, signatureBlock.getDefaultState(), Block.NOTIFY_LISTENERS);

			// 箱子：两件物品（验证 NBT 物品深拷贝）
			legacy.setBlockState(chestOld,
					Blocks.CHEST.getDefaultState().with(ChestBlock.FACING, Direction.NORTH),
					Block.NOTIFY_LISTENERS);
			ChestBlockEntity chest = (ChestBlockEntity) legacy.getBlockEntity(chestOld);
			if (chest != null) {
				chest.setStack(0, new ItemStack(chestItem));
				chest.setStack(1, new ItemStack(Items.BREAD, 3));
				chest.markDirty();
			}

			// 告示牌：文字（验证 sign NBT 深拷贝）。立式告示牌用 ROTATION 而非 FACING，
			// 这里直接用默认朝向即可，NBT 文字才是断言重点。
			legacy.setBlockState(signOld, Blocks.OAK_SIGN.getDefaultState(), Block.NOTIFY_LISTENERS);
			SignBlockEntity sign = (SignBlockEntity) legacy.getBlockEntity(signOld);
			if (sign != null) {
				SignText text = new SignText().withMessage(0, Text.literal(signLine));
				sign.setText(text, true);
				sign.markDirty();
			}

			// 漏斗：物品（验证漏斗 BE）
			legacy.setBlockState(hopperOld,
					Blocks.HOPPER.getDefaultState().with(HopperBlock.FACING, Direction.DOWN),
					Block.NOTIFY_LISTENERS);
			HopperBlockEntity hopper = (HopperBlockEntity) legacy.getBlockEntity(hopperOld);
			if (hopper != null) {
				hopper.setStack(0, new ItemStack(Items.REDSTONE, 7));
				hopper.markDirty();
			}

			// 实体：猪（动物）+ 掉落物 + 经验球，均不得被复制
			spawnEntities(legacy, cx + 48, cz - 48);

			return new Fixture(plot, sigOld, chestOld, signOld, hopperOld,
					boundaryMinOld, boundaryMaxOld, highOld, signLine);
		} catch (Throwable throwable) {
			log("preparePlot 异常 owner=" + owner, throwable);
			return null;
		}
	}

	/** restart 模式不重新铺地块，只根据 owner 重建坐标夹具（用于跨 JVM 读回断言）。 */
	private static Fixture fixtureForRestart(MinecraftServer server, UUID owner, Block signatureBlock,
											 net.minecraft.item.Item chestItem, String signLine) {
		try {
			int index = GuimuMemoryPlot.existingIndex(owner);
			if (index < 0) {
				return null;
			}
			GuimuMemoryPlot.Plot plot = GuimuMemoryPlot.plot(index);
			int cx = plot.centerX();
			int cz = plot.centerZ();
			return new Fixture(plot,
					new BlockPos(cx - 48, 69, cz - 48),
					new BlockPos(cx - 40, 69, cz - 48),
					new BlockPos(cx - 37, 69, cz - 48),
					new BlockPos(cx - 40, 69, cz - 45),
					new BlockPos(plot.minX() + 2, 69, plot.minZ() + 2),
					new BlockPos(plot.maxX() - 2, 69, plot.maxZ() - 2),
					new BlockPos(cx + 48, 80, cz + 48),
					signLine);
		} catch (Throwable throwable) {
			log("fixtureForRestart 异常 owner=" + owner, throwable);
			return null;
		}
	}

	private static void spawnEntities(ServerWorld world, int x, int z) {
		try {
			PigEntity pig = EntityType.PIG.create(world);
			if (pig != null) {
				pig.refreshPositionAndAngles(x + 0.5, 69, z + 0.5, 0f, 0f);
				pig.initialize(world, world.getLocalDifficulty(new BlockPos(x, 69, z)),
						SpawnReason.DISPENSER, null, null);
				world.spawnEntity(pig);
			}
			ItemEntity item = new ItemEntity(world, x + 0.5, 70.2, z + 0.5, new ItemStack(Items.DIAMOND));
			item.setPickupDelayInfinite();
			world.spawnEntity(item);
			ExperienceOrbEntity orb = new ExperienceOrbEntity(world, x + 0.5, 70.5, z + 0.5, 7);
			world.spawnEntity(orb);
		} catch (Throwable throwable) {
			log("spawnEntities 异常（不阻断方块断言）", throwable);
		}
	}

	// ==================================================================
	// 断言 / 比对 / 统计工具
	// ==================================================================

	private static void assertBlockEntities(String prefix, Fixture f, ServerWorld target,
											 net.minecraft.item.Item expectedChestItem, String signLine) {
		ChestBlockEntity chest = (ChestBlockEntity) target.getBlockEntity(f.chestTarget());
		check(prefix + " 箱子 BE 存在且槽0物品正确",
				chest != null && chest.getStack(0).isOf(expectedChestItem)
						&& chest.getStack(1).isOf(Items.BREAD) && chest.getStack(1).getCount() == 3);
		SignBlockEntity sign = (SignBlockEntity) target.getBlockEntity(f.signTarget());
		String line = sign == null ? null : sign.getText(true).getMessage(0, false).getString();
		check(prefix + " 告示牌 BE 存在且文字完整",
				sign != null && signLine.equals(line), "line=" + line);
		HopperBlockEntity hopper = (HopperBlockEntity) target.getBlockEntity(f.hopperTarget());
		check(prefix + " 漏斗 BE 存在且物品/数量正确",
				hopper != null && hopper.getStack(0).isOf(Items.REDSTONE)
						&& hopper.getStack(0).getCount() == 7);
	}

	private static boolean chestHas(ServerWorld world, BlockPos pos, net.minecraft.item.Item item) {
		BlockEntity be = world.getBlockEntity(pos);
		return be instanceof ChestBlockEntity chest && chest.getStack(0).isOf(item);
	}

	private static boolean signHas(ServerWorld world, BlockPos pos, String line) {
		BlockEntity be = world.getBlockEntity(pos);
		if (!(be instanceof SignBlockEntity sign)) {
			return false;
		}
		String actual = sign.getText(true).getMessage(0, false).getString();
		return line.equals(actual);
	}

	private static GuimuBaseMigration.Result findResult(List<GuimuBaseMigration.Result> results, UUID owner) {
		for (GuimuBaseMigration.Result r : results) {
			if (owner.equals(r.owner)) {
				return r;
			}
		}
		return null;
	}

	private static JsonObject readMarker(MinecraftServer server) {
		Path path = GuimuBaseMigration.markerFile(server);
		try {
			return JsonFiles.readOrNull(path);
		} catch (java.io.IOException e) {
			return null;
		}
	}

	/** 源地块方块+BE 指纹（SHA-256 前 16 位），迁移前后必须一致。 */
	private static String sourceFingerprint(ServerWorld world, GuimuMemoryPlot.Plot plot) {
		return regionFingerprint(world, plot.minX(), plot.maxX(), plot.minZ(), plot.maxZ(),
				Math.max(GuimuMemoryPlot.BASE_Y, world.getBottomY()),
				world.getBottomY() + world.getHeight() - 1);
	}

	/** 目标基地站点区域指纹（[-64,63]×[-64,63]），跳过时必须不变。 */
	private static String targetFingerprint(ServerWorld world) {
		return regionFingerprint(world, GuimuBaseLayout.MIN_X, GuimuBaseLayout.MAX_X,
				GuimuBaseLayout.MIN_Z, GuimuBaseLayout.MAX_Z,
				Math.max(GuimuMemoryPlot.BASE_Y, world.getBottomY()),
				world.getBottomY() + world.getHeight() - 1);
	}

	private static String regionFingerprint(ServerWorld world, int minX, int maxX, int minZ, int maxZ,
											int minY, int maxY) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			BlockPos.Mutable pos = new BlockPos.Mutable();
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					for (int y = minY; y <= maxY; y++) {
						pos.set(x, y, z);
						BlockState state = world.getBlockState(pos);
						if (state.isAir()) {
							continue;
						}
						md.update(state.toString().getBytes(StandardCharsets.UTF_8));
						BlockEntity be = world.getBlockEntity(pos);
						if (be != null) {
							md.update(be.createNbt().toString().getBytes(StandardCharsets.UTF_8));
						}
					}
				}
			}
			return HexFormat.of().formatHex(md.digest());
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	/** 双向逐格比对：源非空气→目标一致（状态+BE NBT）；目标非空气→源必须也非空气（无多余）。 */
	private static CompareResult compareRegions(ServerWorld source, GuimuMemoryPlot.Plot plot,
												ServerWorld target) {
		CompareResult r = new CompareResult();
		int minY = Math.max(GuimuMemoryPlot.BASE_Y, source.getBottomY());
		int maxY = source.getBottomY() + source.getHeight() - 1;
		BlockPos.Mutable sp = new BlockPos.Mutable();
		BlockPos.Mutable tp = new BlockPos.Mutable();

		// 正向：源 → 目标
		for (int x = plot.minX(); x <= plot.maxX(); x++) {
			int tx = x - plot.centerX();
			for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
				int tz = z - plot.centerZ();
				for (int y = minY; y <= maxY; y++) {
					sp.set(x, y, z);
					BlockState s = source.getBlockState(sp);
					if (s.isAir()) {
						continue;
					}
					tp.set(tx, y, tz);
					BlockState t = target.getBlockState(tp);
					r.blocks++;
					if (!s.equals(t)) {
						r.stateMismatch++;
						if (r.stateMismatch <= 5) {
							r.firstMismatch = "state@" + tp.toImmutable() + " src=" + s + " dst=" + t;
						}
					}
					BlockEntity sbe = source.getBlockEntity(sp);
					if (sbe != null) {
						r.bes++;
						BlockEntity tbe = target.getBlockEntity(tp);
						if (tbe == null) {
							r.beMismatch++;
							if (r.firstBeMismatch == null) {
								r.firstBeMismatch = "missing BE@" + tp.toImmutable() + " type=" + sbe.getType();
							}
						} else {
							// createNbt() 只含 BE 专属数据（不含 x/y/z/id），直接逐键深比较；
							// 位置正确性单独用 tbe.getPos() 校验（BE 的 pos 为 final，由 setBlockState 落点决定）。
							NbtCompound expected = sbe.createNbt();
							NbtCompound actual = tbe.createNbt();
							boolean posOk = tbe.getPos().equals(tp);
							if (!posOk || !expected.equals(actual)) {
								r.beMismatch++;
								if (r.firstBeMismatch == null) {
									r.firstBeMismatch = "nbt@" + tp.toImmutable()
											+ " posOk=" + posOk + " exp=" + expected + " got=" + actual;
								}
							}
						}
					}
				}
			}
		}

		// 反向：目标 → 源（抓目标多出的方块）
		for (int tx = GuimuBaseLayout.MIN_X; tx <= GuimuBaseLayout.MAX_X; tx++) {
			int sx = tx + plot.centerX();
			for (int tz = GuimuBaseLayout.MIN_Z; tz <= GuimuBaseLayout.MAX_Z; tz++) {
				int sz = tz + plot.centerZ();
				for (int y = minY; y <= maxY; y++) {
					tp.set(tx, y, tz);
					BlockState t = target.getBlockState(tp);
					if (t.isAir()) {
						continue;
					}
					sp.set(sx, y, sz);
					if (source.getBlockState(sp).isAir()) {
						r.extraTarget++;
						if (r.firstExtra == null) {
							r.firstExtra = "extra@" + tp.toImmutable() + " " + t;
						}
					}
				}
			}
		}
		return r;
	}

	private static int countNonAir(ServerWorld world, GuimuMemoryPlot.Plot plot) {
		int minY = Math.max(GuimuMemoryPlot.BASE_Y, world.getBottomY());
		int maxY = world.getBottomY() + world.getHeight() - 1;
		BlockPos.Mutable pos = new BlockPos.Mutable();
		int n = 0;
		for (int x = plot.minX(); x <= plot.maxX(); x++) {
			for (int z = plot.minZ(); z <= plot.maxZ(); z++) {
				for (int y = minY; y <= maxY; y++) {
					pos.set(x, y, z);
					if (!world.getBlockState(pos).isAir()) {
						n++;
					}
				}
			}
		}
		return n;
	}

	private static int countBlockType(ServerWorld world, Block block) {
		int minY = Math.max(GuimuMemoryPlot.BASE_Y, world.getBottomY());
		int maxY = world.getBottomY() + world.getHeight() - 1;
		BlockPos.Mutable pos = new BlockPos.Mutable();
		int n = 0;
		for (int x = GuimuBaseLayout.MIN_X; x <= GuimuBaseLayout.MAX_X; x++) {
			for (int z = GuimuBaseLayout.MIN_Z; z <= GuimuBaseLayout.MAX_Z; z++) {
				for (int y = minY; y <= maxY; y++) {
					pos.set(x, y, z);
					if (world.getBlockState(pos).isOf(block)) {
						n++;
					}
				}
			}
		}
		return n;
	}

	/**
	 * A4-04：目标维度不得出现「被复制的旧实体」——猪 / 掉落物 / 经验球 / 玩家。
	 * 迁移代码只做方块与 BE 复制、从不 spawnEntity，故这些类型计数必须为 0。
	 * 整合包其它模组可能在新建维度产生环境实体，因此不把总实体数绝对归零，
	 * 而用 {@link #entityBreakdown} 打印完整分布作为证据。
	 */
	private static boolean noCopiedEntities(ServerWorld world) {
		for (Entity e : world.iterateEntities()) {
			if (e instanceof PigEntity || e instanceof ItemEntity
					|| e instanceof ExperienceOrbEntity || e instanceof ServerPlayerEntity) {
				return false;
			}
		}
		return true;
	}

	/** 迭代器中 {@code e.getWorld()==world} 的实体数（归属校验，排除跨世界迭代噪声）。 */
	private static int genuineEntityCount(ServerWorld world) {
		int n = 0;
		for (Entity e : world.iterateEntities()) {
			if (e.getWorld() == world) {
				n++;
			}
		}
		return n;
	}

	/** 实体类型分布 + 世界归属，供日志取证。 */
	private static String entityBreakdown(ServerWorld world) {
		java.util.Map<String, Integer> byClass = new java.util.LinkedHashMap<>();
		int total = 0;
		int genuine = 0;
		for (Entity e : world.iterateEntities()) {
			total++;
			byClass.merge(e.getClass().getSimpleName(), 1, Integer::sum);
			if (e.getWorld() == world) {
				genuine++;
			}
		}
		return "total=" + total + " genuine=" + genuine + " byClass=" + byClass;
	}

	/** 返回 [猪, 掉落物, 经验球] 数量（地块范围内）。 */
	private static int[] countSourceEntities(ServerWorld world, GuimuMemoryPlot.Plot plot) {
		int pigs = 0;
		int items = 0;
		int orbs = 0;
		int minX = plot.minX() - 2;
		int maxX = plot.maxX() + 2;
		int minZ = plot.minZ() - 2;
		int maxZ = plot.maxZ() + 2;
		for (Entity e : world.iterateEntities()) {
			BlockPos p = e.getBlockPos();
			if (p.getX() < minX || p.getX() > maxX || p.getZ() < minZ || p.getZ() > maxZ) {
				continue;
			}
			if (e instanceof PigEntity) {
				pigs++;
			} else if (e instanceof ItemEntity) {
				items++;
			} else if (e instanceof ExperienceOrbEntity) {
				orbs++;
			}
		}
		return new int[]{pigs, items, orbs};
	}

	private static void check(String name, boolean ok) {
		check(name, ok, null);
	}

	private static void check(String name, boolean ok, String detail) {
		if (ok) {
			pass++;
			LOGGER.info("{} PASS - {}", TAG, name);
		} else {
			fail++;
			LOGGER.error("{} FAIL - {} {}", TAG, name, detail == null ? "" : "| " + detail);
		}
	}

	private static void log(String message, Throwable throwable) {
		LOGGER.error("{} {} : {}", TAG, message, throwable.toString(), throwable);
	}

	/** 夹具坐标集合（旧坐标 + 对应目标坐标）。 */
	private record Fixture(GuimuMemoryPlot.Plot plot,
						  BlockPos sigOld, BlockPos chestOld, BlockPos signOld, BlockPos hopperOld,
						  BlockPos boundaryMinOld, BlockPos boundaryMaxOld, BlockPos highOld,
						  String signLine) {
		BlockPos sigTarget() {
			return GuimuBaseMigration.toTargetPos(plot, sigOld);
		}

		BlockPos chestTarget() {
			return GuimuBaseMigration.toTargetPos(plot, chestOld);
		}

		BlockPos signTarget() {
			return GuimuBaseMigration.toTargetPos(plot, signOld);
		}

		BlockPos hopperTarget() {
			return GuimuBaseMigration.toTargetPos(plot, hopperOld);
		}
	}

	private static final class CompareResult {
		int stateMismatch;
		int beMismatch;
		int extraTarget;
		int blocks;
		int bes;
		String firstMismatch;
		String firstBeMismatch;
		String firstExtra;

		String summary() {
			return "blocks=" + blocks + " bes=" + bes + " stateMismatch=" + stateMismatch
					+ " beMismatch=" + beMismatch + " extra=" + extraTarget
					+ (firstMismatch == null ? "" : " firstState=" + firstMismatch)
					+ (firstBeMismatch == null ? "" : " firstBe=" + firstBeMismatch)
					+ (firstExtra == null ? "" : " firstExtra=" + firstExtra);
		}
	}
}
