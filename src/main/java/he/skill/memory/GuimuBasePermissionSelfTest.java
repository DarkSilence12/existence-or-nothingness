package he.skill.memory;

import com.mojang.authlib.GameProfile;
import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import he.anomaly.ExistenceAnomaly;
import he.diag.SelfTestWatchdog;
import he.registry.ModItems;
import he.player.ExistenceAnomalyCarrier;
import he.watch.WatchApi;
import he.watch.api.MemoryContext;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.ChunkStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * A3 卡点自检（{@code -Pa3selftest=grant|verify|chain}）。
 *
 * <h2>三种模式</h2>
 * <ul>
 *   <li>{@code grant}：SERVER_STARTED 无头写入固定授权 {@code P_OWNER→P_VISITOR} 并落盘，随后停服；</li>
 *   <li>{@code verify}：<b>新 JVM</b> 启动后读回授权表断言（A3-10 跨 JVM 持久化），
 *       再用 FakePlayer 验证真实基地维度的上下文 / canEdit / 四项事件拦截；</li>
 *   <li>{@code chain}：等真实客户端玩家 {@code ChangHe} 加入并稳定后，在真实
 *       {@link ServerPlayerEntity} 上跑 R-A2-2 全链路（enter→维度/上下文断言→权限→exit），
 *       以及 A3-02/03/04/05/06/07/08/09 的访客 / 撤销 / 副本复制 / 只读拦截验证。</li>
 * </ul>
 *
 * <p>所有断言统一打 {@code [A3SELFTEST] PASS/FAIL} 行；收尾先 {@link SelfTestWatchdog#done}
 * 再 {@code server.stop(false)}，由看门狗保证 gradle 进程自行退出。无 {@code -Pa3selftest}
 * 属性时本类只注册一个 SERVER_STARTED 监听并立即返回，零行为影响。
 *
 * <p>chain 用 tick 状态机分阶段执行：跨维度传送后留若干 tick 让服务端世界切换 / 区块加载稳定，
 * 避免在同一 tick 内对异步维度切换做断言。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuBasePermissionSelfTest {

	private static final String PROP = "eon.a3selftest";

	/** 真实客户端玩家（runClient 固定 --username ChangHe，离线 UUID v3 稳定）。 */
	private static final UUID CHANGHE = UUID.fromString("95b962b6-f244-3827-8e47-99f5465b4495");

	/** 跨 JVM 持久化用固定 UUID（grant 写、verify 读）。 */
	private static final UUID P_OWNER = UUID.fromString("33333333-3333-3333-3333-333333333333");
	private static final UUID P_VISITOR = UUID.fromString("44444444-4444-4444-4444-444444444444");
	private static final UUID P_STRANGER = UUID.fromString("55555555-5555-5555-5555-555555555555");

	/** chain 模式内临时用 UUID（跑完即撤销，不污染持久化证据）。 */
	private static final UUID C_OWNER = UUID.fromString("66666666-6666-6666-6666-666666666666");
	private static final UUID C_VISITOR = UUID.fromString("77777777-7777-7777-7777-777777777777");

	/** 真实玩家加入后再等多少 tick 才开始（等玩家数据 / 区块稳定）。 */
	private static final long SETTLE_TICKS = 50L;
	/** 等不到真实玩家的硬超时（tick，约 200 秒），看门狗 240s 是最后兜底。 */
	private static final long WAIT_PLAYER_TIMEOUT_TICKS = 200L * 20L;

	private static boolean initialized;

	/** 0=未启动 1=等真实玩家 2=跑阶段 3=结束。 */
	private static int state;
	private static long stateSinceTick;
	private static long joinTick = -1L;
	private static ServerPlayerEntity player;
	/** 1.20.54：自检临时授予存在异类身份，清理时原样还原。 */
	private static NbtCompound preAnomalyData;

	/** chain 开始时真实存档的 GodStore 神格阶段（只读记录；全程不调用 setStage，收尾比对）。 */
	private static int godStageAtStart = Integer.MIN_VALUE;

	private static final List<Phase> PHASES = new ArrayList<>();
	private static int phaseIndex;
	private static long nextPhaseTick;

	private static int pass;
	private static int fail;

	private static EquipHandle equip;
	private static ServerWorld preWorld;
	private static double preX;
	private static double preY;
	private static double preZ;

	private GuimuBasePermissionSelfTest() {
	}

	/** 由 {@link GuimuMemoryBase#init()} 末尾调用；幂等。 */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		ServerLifecycleEvents.SERVER_STARTED.register(GuimuBasePermissionSelfTest::onStarted);
	}

	// ------------------------------------------------------------------
	// 启动 / 模式分发
	// ------------------------------------------------------------------

	private static void onStarted(MinecraftServer server) {
		String spec = System.getProperty(PROP);
		if (server == null || spec == null || spec.isBlank()) {
			return;
		}
		String mode = spec.trim().toLowerCase(Locale.ROOT);
		SelfTestWatchdog.arm("a3:" + mode);
		log("收到 a3selftest 模式 mode=" + mode);
		switch (mode) {
			case "grant", "verify" -> server.execute(() -> runHeadless(server, mode));
			case "chain" -> {
				state = 1;
				stateSinceTick = server.getTicks();
				// A3 收尾：P0 已由总控修复（DomainNet.MAX_DIM_LEN=256、writeString 用常量、
				// send 外包 try/catch；客户端 DomainClientState 同步 readString(MAX_DIM_LEN)）。
				// 自检不再做任何 GodStore 隔离/改写，保持真实存档 stage（神格=2）全程不动，
				// 直接让真实神格玩家进入 68 字符基地维度，验证神域同步帧不再 EncoderException。
				ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> {
					if (handler.player != null) {
						joinTick = s.getTicks();
						log("检测到玩家加入：" + handler.player.getName().getString()
								+ " uuid=" + handler.player.getUuid());
					}
				});
				ServerTickEvents.END_SERVER_TICK.register(GuimuBasePermissionSelfTest::onTick);
			}
			default -> {
				log("未知 a3selftest 模式：" + mode + "（支持 grant / verify / chain）");
				finish(server);
			}
		}
	}

	// ------------------------------------------------------------------
	// 无头模式：grant / verify
	// ------------------------------------------------------------------

	private static void runHeadless(MinecraftServer server, String mode) {
		try {
			if ("grant".equals(mode)) {
				GuimuMemoryAccess.setAllowed(P_OWNER, P_VISITOR, true);
				check("grant-1 写入后 isAllowed(P_OWNER,P_VISITOR)=true",
						GuimuMemoryAccess.isAllowed(P_OWNER, P_VISITOR));
				check("grant-2 未授权 P_STRANGER=false",
						!GuimuMemoryAccess.isAllowed(P_OWNER, P_STRANGER));
				Path file = server.getSavePath(WorldSavePath.ROOT)
						.resolve("eon_guimu_memory_access.json");
				String content = Files.exists(file)
						? Files.readString(file, StandardCharsets.UTF_8).replace("\r", "").replace("\n", " ")
						: "<missing>";
				log("grant 授权文件内容：" + content);
				check("grant-3 落盘文件含 P_OWNER 与 P_VISITOR",
						content.contains(P_OWNER.toString()) && content.contains(P_VISITOR.toString()));
			} else if ("verify".equals(mode)) {
				// 新 JVM：GuimuMemoryAccess.load 已在 SERVER_STARTING 完成
				check("verify-1 跨 JVM 读回 isAllowed(P_OWNER,P_VISITOR)=true",
						GuimuMemoryAccess.isAllowed(P_OWNER, P_VISITOR));
				check("verify-2 跨 JVM 读回未授权 P_STRANGER=false",
						!GuimuMemoryAccess.isAllowed(P_OWNER, P_STRANGER));
				runFakePermissionChecks(server, P_OWNER, P_VISITOR, P_STRANGER);
			}
		} catch (Throwable throwable) {
			log("headless 模式异常", throwable);
			fail++;
		} finally {
			finish(server);
		}
	}

	/**
	 * 用 FakePlayer 在 owner 真实基地维度里验证上下文 / canEdit / 四项 Fabric 事件拦截。
	 * 不做跨维度传送（FakePlayer 不进 PlayerManager），只做判定与事件 invoker 直调。
	 */
	private static void runFakePermissionChecks(MinecraftServer server, UUID owner,
												 UUID grantedVisitor, UUID stranger) {
		ServerWorld base = GuimuBaseDimensions.get(server, owner);
		check("verify-3 owner 真实基地维度可建/可取", base != null);
		if (base == null) {
			return;
		}
		GuimuBaseLayout.ensure(base, owner);
		forceChunk(base, 0, 0);
		BlockPos pos = new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0);

		FakePlayer granted = FakePlayer.get(base, new GameProfile(grantedVisitor, "A3Granted"));
		FakePlayer strangerPlayer = FakePlayer.get(base, new GameProfile(stranger, "A3Stranger"));
		FakePlayer ownerPlayer = FakePlayer.get(base, new GameProfile(owner, "A3Owner"));

		check("verify-4 授权访客 canEdit=true", GuimuMemoryAccess.canEdit(granted, base));
		check("verify-5 授权访客 context(owner=false,canEdit=true)",
				contextMatches(granted, owner, false, true));
		check("verify-6 授权访客 BEFORE 放行", invokeBreak(base, granted, pos));
		check("verify-7 授权访客 UseBlock=PASS", invokeUseBlock(base, granted, pos) == ActionResult.PASS);

		check("verify-8 未授权 canEdit=false", !GuimuMemoryAccess.canEdit(strangerPlayer, base));
		check("verify-9 未授权 context(owner=false,canEdit=false)",
				contextMatches(strangerPlayer, owner, false, false));
		check("verify-10 未授权 BEFORE 被取消", !invokeBreak(base, strangerPlayer, pos));
		check("verify-11 未授权 UseBlock=FAIL", invokeUseBlock(base, strangerPlayer, pos) == ActionResult.FAIL);
		check("verify-12 未授权 AttackBlock=FAIL",
				invokeAttackBlock(base, strangerPlayer, pos) == ActionResult.FAIL);

		check("verify-13 主人 canEdit=true（无需授权）", GuimuMemoryAccess.canEdit(ownerPlayer, base));
		check("verify-14 主人 context(owner=true,canEdit=true)",
				contextMatches(ownerPlayer, owner, true, true));
	}

	// ------------------------------------------------------------------
	// chain：真实玩家 tick 状态机
	// ------------------------------------------------------------------

	private static void onTick(MinecraftServer server) {
		if (state == 1) {
			ServerPlayerEntity p = server.getPlayerManager().getPlayer(CHANGHE);
			if (p == null) {
				List<ServerPlayerEntity> list = server.getPlayerManager().getPlayerList();
				if (!list.isEmpty()) {
					p = list.get(0);
				}
			}
			if (p == null || p.getWorld() == null) {
				if (server.getTicks() - stateSinceTick > WAIT_PLAYER_TIMEOUT_TICKS) {
					check("等待真实玩家 ChangHe 加入（超时）", false);
					cleanupAndFinish(server);
				}
				return;
			}
			if (joinTick < 0L) {
				joinTick = server.getTicks();
			}
			if (server.getTicks() - joinTick < SETTLE_TICKS) {
				return;
			}
			try {
				prepareChain(server, p);
			} catch (Throwable throwable) {
				log("prepareChain 异常", throwable);
				fail++;
				cleanupAndFinish(server);
				return;
			}
			state = 2;
			phaseIndex = 0;
			nextPhaseTick = server.getTicks() + 5L;
			return;
		}
		if (state == 2) {
			if (phaseIndex >= PHASES.size()) {
				state = 3;
				cleanupAndFinish(server);
				return;
			}
			if (server.getTicks() < nextPhaseTick) {
				return;
			}
			Phase phase = PHASES.get(phaseIndex);
			int waitTicks = 2;
			try {
				waitTicks = phase.run(server, player);
			} catch (Throwable throwable) {
				log("phase#" + phaseIndex + " 抛出异常", throwable);
				fail++;
			}
			phaseIndex++;
			nextPhaseTick = server.getTicks() + Math.max(1, waitTicks);
		}
	}

	private static void prepareChain(MinecraftServer server, ServerPlayerEntity p) {
		player = p;
		ServerWorld over = server.getOverworld();
		// 统一先回主世界出生点，保证进入前状态确定（覆盖上次残留 / 异常坐标）
		if (p.getWorld() != over) {
			p.teleport(over, over.getSpawnPos().getX() + 0.5D, over.getSpawnPos().getY(),
					over.getSpawnPos().getZ() + 0.5D, p.getYaw(), p.getPitch());
		}
		preWorld = over;
		preX = over.getSpawnPos().getX() + 0.5D;
		preY = over.getSpawnPos().getY();
		preZ = over.getSpawnPos().getZ() + 0.5D;
		// 只读记录真实存档神格阶段：P0 修复后全程不调用 setStage，首尾比对，直接覆盖长名维度广播路径
		try {
			godStageAtStart = he.god.GodStore.stage();
			log("真实存档 GodStore.stage=" + godStageAtStart
					+ "（自检全程只读、不调用 setStage；P0 已修，直接验证 68 字符维度名神域广播）");
			check("A3-GOD-0 真实玩家为神格 stage=STAGE_GOD(2)，覆盖长名基地维度广播路径",
					godStageAtStart == he.god.GodStore.STAGE_GOD);
		} catch (Throwable throwable) {
			log("读取 GodStore.stage 失败（不影响记忆自检）", throwable);
		}
		equip = equipGuimuIfNeeded(p);
		// 1.20.54：鬼母潜行袭击 / 基地进出仅限存在异类，自检临时授予并记录原值以便还原。
		if (p instanceof ExistenceAnomalyCarrier carrier) {
			preAnomalyData = carrier.eon$getExistenceAnomalyData().copy();
			ExistenceAnomaly.markPlaceholder(p);
			log("自检临时授予存在异类身份 isExistenceAnomaly=" + MemoryAccess.isExistenceAnomaly(p));
		}
		PHASES.clear();
		buildPhases();
		log("chain 准备完成：真实玩家 " + p.getName().getString() + "，共 " + PHASES.size() + " 个阶段");
	}

	private static void buildPhases() {
		// ---- Phase A：主人真实基地 enter / 上下文 / 权限 / exit（R-A2-2） ----
		PHASES.add((s, p) -> {
			boolean entered = GuimuMemoryBase.enter(p);
			check("R-A2-2-1 GuimuMemoryBase.enter(ChangHe)=true", entered);
			return 12;
		});
		PHASES.add((s, p) -> {
			ServerWorld base = p.getWorld() instanceof ServerWorld sw ? sw : null;
			String expectedKey = "existence_or_nothingness:guimu_base_"
					+ CHANGHE.toString().replace("-", "");
			check("R-A2-2-2 进入 guimu_base_<uuid32> 维度",
					base != null && expectedKey.equals(base.getRegistryKey().getValue().toString()));
			check("R-A2-2-3 进入的不是 MemoryProjection 副本",
					base != null && !MemoryProjection.isProjection(base));
			check("R-A2-2-4 GuimuMemoryBase.isInside=true", GuimuMemoryBase.isInside(p));
			check("R-A2-2-5 坐标在落点附近（x/z≈0.5，y∈[66,72]）",
					base != null && Math.abs(p.getX() - 0.5D) < 0.8D
							&& Math.abs(p.getZ() - 0.5D) < 0.8D
							&& p.getY() >= 66.0D && p.getY() <= 72.0D);
			Optional<MemoryContext> ctx = WatchApi.context(p);
			check("R-A2-2-6 WatchApi.context 非空", ctx.isPresent());
			if (ctx.isPresent()) {
				MemoryContext c = ctx.get();
				check("R-A2-2-7 context.ownerUuid=ChangHe", CHANGHE.equals(c.ownerUuid()));
				check("R-A2-2-8 context.owner=true", c.owner());
				check("R-A2-2-9 context.canEdit=true（主人）", c.canEdit());
			}
			Optional<MemoryContext> direct = new GuimuMemoryContext().current(p);
			check("R-A2-2-10 GuimuMemoryContext.current 与 WatchApi 一致",
					direct.isPresent() && CHANGHE.equals(direct.get().ownerUuid())
							&& direct.get().owner() && direct.get().canEdit());
			check("R-A2-2-11 canEdit(主人,base)=true",
					base != null && GuimuMemoryAccess.canEdit(p, base));
			if (base != null) {
				forceChunk(base, 0, 0);
				BlockPos pos = new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0);
				check("R-A2-2-12 主人 BEFORE 破坏事件不取消", invokeBreak(base, p, pos));
				check("R-A2-2-13 主人 UseBlock=PASS", invokeUseBlock(base, p, pos) == ActionResult.PASS);
				check("R-A2-2-14 主人 AttackBlock=PASS", invokeAttackBlock(base, p, pos) == ActionResult.PASS);
				BlockPos place = new BlockPos(10, 69, 10);
				forceChunk(base, 0, 0);
				base.setBlockState(place, Blocks.STONE.getDefaultState());
				check("R-A2-2-15 主人真实放置方块可写可读",
						base.getBlockState(place).isOf(Blocks.STONE));
				base.setBlockState(place, Blocks.AIR.getDefaultState());
			}
			// A3-GOD：玩家已在 68 字符基地维度停留约 12 tick（神域每 5 tick 广播一次）。
			// 若 DomainNet 仍抛 EncoderException 会打断 END_SERVER_TICK，本阶段根本执行不到；
			// 能走到这里且服务端存活、玩家仍在该维度、stage 仍为 2，即证明 P0 修复后同步帧不再炸服。
			check("A3-GOD-1 神格玩家跨神域广播周期后服务端仍存活且仍在长名基地维度",
					s.isRunning() && base != null && p.getWorld() == base);
			check("A3-GOD-2 停留期间 GodStore.stage 仍为 STAGE_GOD(2)（自检未改写）",
					he.god.GodStore.stage() == he.god.GodStore.STAGE_GOD);
			// A3-GOD-5/6：显式直调真实神域广播 DomainNet.broadcast（正是 P0 崩溃调用链
			// DomainServer.tick→broadcast→DomainNet.send→writeString(dim,64)）。此刻神格玩家
			// 正身处 68 字符基地维度，centers 会带上该长名维度；旧代码必抛 EncoderException。
			// broadcast 为 public，无需反射、不改 he.god；同时把同步帧发给真实客户端验证接收端。
			boolean longCenterPresent = false;
			boolean broadcastOk = false;
			String broadcastErr = null;
			try {
				List<he.god.domain.DomainCenter> centers = he.god.domain.DomainServer.centers(s);
				for (he.god.domain.DomainCenter center : centers) {
					if (center.dim() != null && center.dim().length() > 64) {
						longCenterPresent = true;
					}
				}
				he.god.domain.DomainNet.broadcast(s);
				broadcastOk = true;
			} catch (Throwable broadcastT) {
				broadcastErr = broadcastT.toString();
				log("A3-GOD broadcast 探针异常", broadcastT);
			}
			check("A3-GOD-5 广播中心实际载荷含 68 字符长名维度（centers 含长 key）",
					longCenterPresent);
			check("A3-GOD-6 神格玩家在长名维度直调 DomainNet.broadcast 不抛 EncoderException"
							+ (broadcastOk ? "" : "：" + broadcastErr),
					broadcastOk);
			return 2;
		});
		PHASES.add((s, p) -> {
			GuimuMemoryBase.exit(p);
			return 12;
		});
		PHASES.add((s, p) -> {
			check("R-A2-2-16 exit 后回到进入前维度", p.getWorld() == preWorld);
			check("R-A2-2-17 exit 后坐标回到进入前附近",
					Math.abs(p.getX() - preX) < 2.0D && Math.abs(p.getZ() - preZ) < 2.0D);
			check("R-A2-2-18 exit 后 isInside=false", !GuimuMemoryBase.isInside(p));
			check("R-A2-2-19 exit 后 WatchApi.context 为空", WatchApi.context(p).isEmpty());
			return 2;
		});

		// ---- Phase B：访客未授权拒绝 / 授权进入 / 权限 / 撤销即时踢出 / 退出 ----
		PHASES.add((s, p) -> {
			GuimuMemoryAccess.setAllowed(C_OWNER, p.getUuid(), false);
			boolean loadedBefore = GuimuBaseDimensions.isLoaded(s, C_OWNER);
			boolean ok = GuimuMemoryAccess.enterOther(p, C_OWNER);
			check("A3-03-1 未授权 enterOther 返回 false", !ok);
			check("A3-03-2 未授权不传送（仍在主世界）", p.getWorld() == s.getOverworld());
			check("A3-03-3 未授权不建维度",
					GuimuBaseDimensions.isLoaded(s, C_OWNER) == loadedBefore);
			return 2;
		});
		PHASES.add((s, p) -> {
			GuimuMemoryAccess.setAllowed(C_OWNER, p.getUuid(), true);
			check("A3-02-0 授权后 isAllowed=true",
					GuimuMemoryAccess.isAllowed(C_OWNER, p.getUuid()));
			return 2;
		});
		PHASES.add((s, p) -> {
			boolean ok = GuimuMemoryAccess.enterOther(p, C_OWNER);
			check("A3-02-1 授权访客 enterOther=true", ok);
			return 12;
		});
		PHASES.add((s, p) -> {
			ServerWorld base = p.getWorld() instanceof ServerWorld sw ? sw : null;
			String expectedKey = "existence_or_nothingness:guimu_base_"
					+ C_OWNER.toString().replace("-", "");
			check("A3-02-2 访客进入 C_OWNER 真实基地维度",
					base != null && expectedKey.equals(base.getRegistryKey().getValue().toString()));
			check("A3-02-3 访客维度不是 MemoryProjection 副本",
					base != null && !MemoryProjection.isProjection(base));
			check("A3-02-4 ownerOf=C_OWNER",
					base != null && C_OWNER.equals(GuimuBaseDimensions.ownerOf(base)));
			check("A3-02-5 isInOtherMemory=true", GuimuMemoryAccess.isInOtherMemory(p));
			Optional<MemoryContext> ctx = WatchApi.context(p);
			check("A3-02-6 访客 context 非空", ctx.isPresent());
			if (ctx.isPresent()) {
				MemoryContext c = ctx.get();
				check("A3-02-7 context.ownerUuid=C_OWNER", C_OWNER.equals(c.ownerUuid()));
				check("A3-02-8 context.owner=false（访客）", !c.owner());
				check("A3-02-9 context.canEdit=true（授权访客完全权限）", c.canEdit());
			}
			check("A3-04-1 授权访客 canEdit=true",
					base != null && GuimuMemoryAccess.canEdit(p, base));
			if (base != null) {
				forceChunk(base, 0, 0);
				BlockPos pos = new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0);
				check("A3-04-2 授权访客 BEFORE 放行", invokeBreak(base, p, pos));
				check("A3-04-3 授权访客 UseBlock=PASS", invokeUseBlock(base, p, pos) == ActionResult.PASS);
				check("A3-04-4 授权访客 AttackBlock=PASS",
						invokeAttackBlock(base, p, pos) == ActionResult.PASS);
				check("A3-04-4b 授权访客 UseItem=PASS（放置/物品使用纵深入口）",
						invokeUseItem(base, p) == ActionResult.PASS);
				// A3-05 开箱取物实证：在访客身旁放一个含钻石的箱子。UseBlock 是 vanilla 开箱前的统一门，
				// 放行即代表开箱不被后备保护拦截；再直读箱子方块实体库存，证明容器与物品在真实基地可访问。
				// （客户端点击格子取物属屏幕交互，无头自检不模拟，仅验证服务端门 + 库存可达。）
				BlockPos chestPos = new BlockPos(3, 69, 3);
				try {
					base.setBlockState(chestPos,
							Blocks.CHEST.getDefaultState().with(ChestBlock.FACING, Direction.NORTH));
					ChestBlockEntity visitorChest = (ChestBlockEntity) base.getBlockEntity(chestPos);
					boolean chestCreated = visitorChest != null;
					if (visitorChest != null) {
						visitorChest.setStack(0, new ItemStack(Items.DIAMOND));
						visitorChest.markDirty();
					}
					check("A3-05-5 授权访客开箱 UseBlock=PASS（箱子门放行）",
							chestCreated && invokeUseBlock(base, p, chestPos) == ActionResult.PASS);
					check("A3-05-6 授权访客可读到箱内钻石（取物前置）",
							visitorChest != null && visitorChest.getStack(0).isOf(Items.DIAMOND));
					base.setBlockState(chestPos, Blocks.AIR.getDefaultState());
				} catch (Throwable chestError) {
					log("访客开箱实证异常", chestError);
					check("A3-05 访客开箱实证（异常）", false);
				}
				check("A3-02-10 访客与主人同世界可见（base.getPlayers 含访客）",
						base.getPlayers().contains(p));
			}
			return 2;
		});
		PHASES.add((s, p) -> {
			// A3-07：访客正在基地内时撤销 → 同 tick 踢回
			GuimuMemoryAccess.setAllowed(C_OWNER, p.getUuid(), false);
			check("A3-07-1 撤销后 isAllowed=false",
					!GuimuMemoryAccess.isAllowed(C_OWNER, p.getUuid()));
			return 12;
		});
		PHASES.add((s, p) -> {
			check("A3-07-2 撤销即时踢回主世界", p.getWorld() == s.getOverworld());
			check("A3-07-3 踢回后 isInOtherMemory=false", !GuimuMemoryAccess.isInOtherMemory(p));
			boolean ok = GuimuMemoryAccess.enterOther(p, C_OWNER);
			check("A3-07-4 撤销后再进入被拒", !ok);
			check("A3-07-5 被拒后仍在主世界", p.getWorld() == s.getOverworld());
			return 2;
		});
		PHASES.add((s, p) -> {
			GuimuMemoryAccess.setAllowed(C_OWNER, p.getUuid(), true);
			boolean ok = GuimuMemoryAccess.enterOther(p, C_OWNER);
			check("A3-05-1 重新授权后 enterOther=true", ok);
			return 12;
		});
		PHASES.add((s, p) -> {
			ServerWorld base = p.getWorld() instanceof ServerWorld sw ? sw : null;
			check("A3-05-2 重新进入 C_OWNER 基地",
					base != null && C_OWNER.equals(GuimuBaseDimensions.ownerOf(base)));
			GuimuMemoryAccess.exitOther(p);
			return 12;
		});
		PHASES.add((s, p) -> {
			check("A3-05-3 exitOther 送回主世界", p.getWorld() == s.getOverworld());
			check("A3-05-4 exitOther 后 isInOtherMemory=false",
					!GuimuMemoryAccess.isInOtherMemory(p));
			return 2;
		});

		// ---- Phase C：onJoin 真实私有方法（授权访客 / 未授权重连兜底） ----
		PHASES.add((s, p) -> {
			GuimuMemoryAccess.setAllowed(C_OWNER, p.getUuid(), true);
			GuimuMemoryAccess.enterOther(p, C_OWNER);
			return 12;
		});
		PHASES.add((s, p) -> {
			ServerWorld base = p.getWorld() instanceof ServerWorld sw ? sw : null;
			check("R-A2-2-20 onJoin 前置：访客在 C_OWNER 基地",
					base != null && C_OWNER.equals(GuimuBaseDimensions.ownerOf(base)));
			boolean noThrow = invokeOnJoin(p);
			check("R-A2-2-21 授权访客 onJoin 不抛异常且留在基地",
					noThrow && p.getWorld() == base);
			GuimuMemoryAccess.setAllowed(C_OWNER, p.getUuid(), false);
			return 12;
		});
		PHASES.add((s, p) -> {
			check("R-A2-2-22 撤销后踢回主世界", p.getWorld() == s.getOverworld());
			// 模拟「撤销后离线、存档坐标仍在基地」：绕过 enterOther 直接把真实玩家放进基地（无返回点）
			ServerWorld base = GuimuBaseDimensions.get(s, C_OWNER);
			if (base != null) {
				GuimuBaseLayout.ensure(base, C_OWNER);
				int y = GuimuBaseLayout.arrivalY(base);
				p.teleport(base, GuimuBaseLayout.ARRIVAL_X, y > 0 ? y : 70,
						GuimuBaseLayout.ARRIVAL_Z, p.getYaw(), p.getPitch());
			}
			return 12;
		});
		PHASES.add((s, p) -> {
			ServerWorld base = p.getWorld() instanceof ServerWorld sw ? sw : null;
			check("R-A2-2-23 模拟未授权重连：玩家已在 C_OWNER 基地",
					base != null && C_OWNER.equals(GuimuBaseDimensions.ownerOf(base)));
			boolean joined = invokeOnJoin(p);
			boolean kicked = joined && p.getWorld() == s.getOverworld();
			check("R-A2-2-24 未授权重连 onJoin 立即踢回主世界", kicked);
			return 2;
		});

		// ---- Phase D：FakePlayer 权限矩阵（A3-04/05/06） ----
		PHASES.add((s, p) -> {
			ServerWorld base = GuimuBaseDimensions.get(s, C_OWNER);
			check("A3-06-0 C_OWNER 真实基地已加载", base != null);
			if (base == null) {
				return 2;
			}
			GuimuBaseLayout.ensure(base, C_OWNER);
			forceChunk(base, 0, 0);
			BlockPos pos = new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0);

			FakePlayer stranger = FakePlayer.get(base, new GameProfile(C_VISITOR, "A3Visitor"));
			check("A3-06-1 未授权 fake canEdit=false", !GuimuMemoryAccess.canEdit(stranger, base));
			check("A3-06-2 未授权 fake BEFORE 被取消", !invokeBreak(base, stranger, pos));
			check("A3-06-3 未授权 fake UseBlock=FAIL",
					invokeUseBlock(base, stranger, pos) == ActionResult.FAIL);
			check("A3-06-4 未授权 fake AttackBlock=FAIL",
					invokeAttackBlock(base, stranger, pos) == ActionResult.FAIL);
			check("A3-06-6 未授权 fake UseItem=FAIL（放置/物品使用纵深）",
					invokeUseItem(base, stranger) == ActionResult.FAIL);
			check("A3-06-5 未授权 fake context(owner=false,canEdit=false)",
					contextMatches(stranger, C_OWNER, false, false));

			GuimuMemoryAccess.setAllowed(C_OWNER, C_VISITOR, true);
			check("A3-04-5 授权 fake canEdit=true", GuimuMemoryAccess.canEdit(stranger, base));
			check("A3-04-6 授权 fake BEFORE 放行", invokeBreak(base, stranger, pos));
			check("A3-04-7 授权 fake UseBlock=PASS",
					invokeUseBlock(base, stranger, pos) == ActionResult.PASS);
			check("A3-04-8 授权 fake AttackBlock=PASS",
					invokeAttackBlock(base, stranger, pos) == ActionResult.PASS);
			check("A3-04-12 授权 fake UseItem=PASS",
					invokeUseItem(base, stranger) == ActionResult.PASS);
			check("A3-04-9 授权 fake context(owner=false,canEdit=true)",
					contextMatches(stranger, C_OWNER, false, true));

			FakePlayer ownerFake = FakePlayer.get(base, new GameProfile(C_OWNER, "A3Owner"));
			check("A3-04-10 主人 fake canEdit=true（无需授权）",
					GuimuMemoryAccess.canEdit(ownerFake, base));
			check("A3-04-11 主人 fake context(owner=true,canEdit=true)",
					contextMatches(ownerFake, C_OWNER, true, true));
			check("A3-04-13 主人 fake UseItem=PASS",
					invokeUseItem(base, ownerFake) == ActionResult.PASS);

			GuimuMemoryAccess.setAllowed(C_OWNER, C_VISITOR, false);
			check("A3-07-6 撤销后 fake canEdit=false", !GuimuMemoryAccess.canEdit(stranger, base));
			return 2;
		});

		// ---- Phase E：A3-08 COMBAT 从真实基地复制（含方块实体）+ A3-09 READ_ONLY 保留 ----
		PHASES.add((s, p) -> {
			ServerWorld base = GuimuBaseDimensions.get(s, C_OWNER);
			if (base == null) {
				check("A3-08-0 源真实基地存在", false);
				return 2;
			}
			GuimuBaseLayout.ensure(base, C_OWNER);
			BlockPos chestPos = new BlockPos(50, 69, 50);
			forceChunk(base, 3, 3);
			// 放一个装钻石的箱子作为「方块实体复制」探针
			base.setBlockState(chestPos,
					Blocks.CHEST.getDefaultState().with(ChestBlock.FACING, Direction.NORTH),
					Block.NOTIFY_LISTENERS);
			ChestBlockEntity sourceChest = (ChestBlockEntity) base.getBlockEntity(chestPos);
			check("A3-08-1 源箱子方块实体创建", sourceChest != null);
			if (sourceChest != null) {
				sourceChest.setStack(0, new ItemStack(Items.DIAMOND));
				sourceChest.markDirty();
			}

			ServerWorld combat = MemoryProjection.create(s, C_OWNER, MemoryProjection.Mode.COMBAT);
			check("A3-08-2 COMBAT 副本创建成功（源=真实基地）", combat != null);
			if (combat != null) {
				forceChunk(combat, 3, 3);
				check("A3-08-3 COMBAT 副本含平台基岩 (0,64,0)",
						combat.getBlockState(new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0)).isOf(Blocks.BEDROCK));
				ChestBlockEntity copiedChest = (ChestBlockEntity) combat.getBlockEntity(chestPos);
				check("A3-08-4 COMBAT 副本复制了箱子方块实体", copiedChest != null);
				check("A3-08-5 COMBAT 副本箱子内钻石被复制（方块实体 NBT）",
						copiedChest != null && copiedChest.getStack(0).isOf(Items.DIAMOND));
				check("A3-08-6 副本 modeOf=COMBAT",
						MemoryProjection.modeOf(combat) == MemoryProjection.Mode.COMBAT);
				// A3 收尾副本语义裁定：COMBAT 副本 context 与真实服务端权限一致——主人可编辑、进入者不可
				FakePlayer combatOwner = FakePlayer.get(combat, new GameProfile(C_OWNER, "A3CombatOwner"));
				FakePlayer combatVisitor = FakePlayer.get(combat, new GameProfile(C_VISITOR, "A3CombatVisitor"));
				check("A3-08-7 COMBAT 主人 context(owner=true,canEdit=true)",
						contextMatches(combatOwner, C_OWNER, true, true));
				check("A3-08-8 COMBAT 进入者 context(owner=false,canEdit=false)",
						contextMatches(combatVisitor, C_OWNER, false, false));
				MemoryProjection.destroy(s, combat);
			}

			ServerWorld readOnly = MemoryProjection.create(s, C_OWNER, MemoryProjection.Mode.READ_ONLY);
			check("A3-09-1 READ_ONLY 预览副本路径保留且创建成功", readOnly != null);
			if (readOnly != null) {
				forceChunk(readOnly, 0, 0);
				check("A3-09-2 READ_ONLY 副本含平台基岩",
						readOnly.getBlockState(new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0)).isOf(Blocks.BEDROCK));
				FakePlayer roFake = FakePlayer.get(readOnly, new GameProfile(C_VISITOR, "A3RO"));
				BlockPos pos = new BlockPos(0, GuimuMemoryPlot.BASE_Y, 0);
				check("A3-09-3 READ_ONLY BEFORE 拦截", !invokeBreak(readOnly, roFake, pos));
				check("A3-09-4 READ_ONLY UseBlock=FAIL",
						invokeUseBlock(readOnly, roFake, pos) == ActionResult.FAIL);
				check("A3-09-5 READ_ONLY AttackBlock=FAIL",
						invokeAttackBlock(readOnly, roFake, pos) == ActionResult.FAIL);
				check("A3-09-6 READ_ONLY 非主人 context(owner=false,canEdit=false)",
						contextMatches(roFake, C_OWNER, false, false));
				// A3 收尾裁定：READ_ONLY 预览副本即便主人本人也只读（owner=true 但 canEdit=false）
				FakePlayer roOwner = FakePlayer.get(readOnly, new GameProfile(C_OWNER, "A3ROOwner"));
				check("A3-09-7 READ_ONLY 主人 context(owner=true,canEdit=false)（预览一律只读）",
						contextMatches(roOwner, C_OWNER, true, false));
				MemoryProjection.destroy(s, readOnly);
			}
			// 清理源探针箱子
			base.setBlockState(chestPos, Blocks.AIR.getDefaultState());
			return 4;
		});
	}

	// ------------------------------------------------------------------
	// 收尾
	// ------------------------------------------------------------------

	private static void cleanupAndFinish(MinecraftServer server) {
		try {
			// A3 收尾：自检全程未改写 GodStore.stage，这里只读比对首尾一致（P0 已修，无需恢复）
			try {
				int stageNow = he.god.GodStore.stage();
				check("A3-GOD-3 收尾 GodStore.stage 与开始一致（全程未调用 setStage）",
						godStageAtStart != Integer.MIN_VALUE && stageNow == godStageAtStart);
				check("A3-GOD-4 收尾真实存档仍为 STAGE_GOD(2)",
						stageNow == he.god.GodStore.STAGE_GOD);
			} catch (Throwable throwable) {
				log("收尾读取 GodStore.stage 失败", throwable);
			}
			if (preAnomalyData != null && player instanceof ExistenceAnomalyCarrier carrier) {
				carrier.eon$setExistenceAnomalyData(preAnomalyData);
				preAnomalyData = null;
			}
			if (equip != null && player != null) {
				equip.restore(player);
				equip = null;
			}
			// 撤销 chain 内全部临时授权（撤销动作本身也会触发踢回，玩家此时应在主世界）
			if (player != null) {
				GuimuMemoryAccess.setAllowed(C_OWNER, player.getUuid(), false);
			}
			GuimuMemoryAccess.setAllowed(C_OWNER, C_VISITOR, false);
			if (player != null && server != null && player.getWorld() != server.getOverworld()) {
				ServerWorld over = server.getOverworld();
				player.teleport(over, over.getSpawnPos().getX() + 0.5D, over.getSpawnPos().getY(),
						over.getSpawnPos().getZ() + 0.5D, player.getYaw(), player.getPitch());
			}
			log("chain 清理完成，pass=" + pass + " fail=" + fail);
		} catch (Throwable throwable) {
			log("cleanup 异常", throwable);
			fail++;
		} finally {
			finish(server);
		}
	}

	private static void finish(MinecraftServer server) {
		log("A3 自检汇总 pass=" + pass + " fail=" + fail);
		try {
			SelfTestWatchdog.done("a3 自检完成 pass=" + pass + " fail=" + fail);
		} catch (Throwable ignored) {
			// 看门狗未 arm 时 done 内部已判空，这里再兜底
		}
		if (server != null) {
			server.stop(false);
		}
	}

	// ------------------------------------------------------------------
	// 小工具
	// ------------------------------------------------------------------

	private static void check(String name, boolean ok) {
		if (ok) {
			pass++;
			ExistenceOrNothingness.LOGGER.info("[A3SELFTEST] PASS - {}", name);
		} else {
			fail++;
			ExistenceOrNothingness.LOGGER.error("[A3SELFTEST] FAIL - {}", name);
		}
	}

	private static void log(String message) {
		ExistenceOrNothingness.LOGGER.info("[A3SELFTEST] {}", message);
	}

	private static void log(String message, Throwable throwable) {
		ExistenceOrNothingness.LOGGER.warn("[A3SELFTEST] {}: {}", message, throwable.toString());
	}

	/**
	 * 反射调用 {@code GuimuMemoryBase.onJoin(ServerPlayerEntity)}（private 静态）。
	 * dev 运行时方法名即源码名；先精确名，再按「单 ServerPlayerEntity 参数 + 名字含 join」兜底。
	 */
	private static boolean invokeOnJoin(ServerPlayerEntity player) {
		try {
			try {
				java.lang.reflect.Method exact = GuimuMemoryBase.class
						.getDeclaredMethod("onJoin", ServerPlayerEntity.class);
				exact.setAccessible(true);
				exact.invoke(null, player);
				return true;
			} catch (NoSuchMethodException ignored) {
				// 落到按签名扫描
			}
			for (java.lang.reflect.Method method : GuimuMemoryBase.class.getDeclaredMethods()) {
				if (method.getParameterCount() == 1
						&& method.getParameterTypes()[0] == ServerPlayerEntity.class
						&& method.getName().toLowerCase(Locale.ROOT).contains("join")) {
					method.setAccessible(true);
					method.invoke(null, player);
					return true;
				}
			}
			log("未找到 GuimuMemoryBase.onJoin 方法");
			return false;
		} catch (Throwable throwable) {
			log("invokeOnJoin 异常", throwable);
			return false;
		}
	}

	private static boolean contextMatches(ServerPlayerEntity player, UUID owner,
										 boolean isOwner, boolean canEdit) {
		try {
			Optional<MemoryContext> context = new GuimuMemoryContext().current(player);
			return context.isPresent()
					&& owner.equals(context.get().ownerUuid())
					&& context.get().owner() == isOwner
					&& context.get().canEdit() == canEdit;
		} catch (Throwable throwable) {
			log("contextMatches 异常", throwable);
			return false;
		}
	}

	private static void forceChunk(ServerWorld world, int chunkX, int chunkZ) {
		try {
			world.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
		} catch (Throwable ignored) {
			// 区块加载失败不阻断断言（事件 invoker 仍可直调）
		}
	}

	private static boolean invokeBreak(ServerWorld world, ServerPlayerEntity player, BlockPos pos) {
		try {
			return PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(
					world, player, pos, world.getBlockState(pos), world.getBlockEntity(pos));
		} catch (Throwable throwable) {
			log("invokeBreak 异常", throwable);
			return false;
		}
	}

	private static ActionResult invokeUseBlock(ServerWorld world, ServerPlayerEntity player, BlockPos pos) {
		try {
			BlockHitResult hit = new BlockHitResult(
					new Vec3d(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D),
					Direction.UP, pos, false);
			return UseBlockCallback.EVENT.invoker().interact(player, world, Hand.MAIN_HAND, hit);
		} catch (Throwable throwable) {
			log("invokeUseBlock 异常", throwable);
			return ActionResult.FAIL;
		}
	}

	private static ActionResult invokeAttackBlock(ServerWorld world, ServerPlayerEntity player, BlockPos pos) {
		try {
			return AttackBlockCallback.EVENT.invoker()
					.interact(player, world, Hand.MAIN_HAND, pos, Direction.UP);
		} catch (Throwable throwable) {
			log("invokeAttackBlock 异常", throwable);
			return ActionResult.FAIL;
		}
	}

	/** 直调 UseItemCallback（物品使用 / 放置纵深入口），返回事件结果。 */
	private static ActionResult invokeUseItem(ServerWorld world, ServerPlayerEntity player) {
		try {
			TypedActionResult<ItemStack> result =
					UseItemCallback.EVENT.invoker().interact(player, world, Hand.MAIN_HAND);
			return result == null ? ActionResult.FAIL : result.getResult();
		} catch (Throwable throwable) {
			log("invokeUseItem 异常", throwable);
			return ActionResult.FAIL;
		}
	}

	/** 若真实玩家未驾驭 guimu_ghost，临时往空槽位放一个，跑完恢复原槽位。 */
	private static EquipHandle equipGuimuIfNeeded(ServerPlayerEntity player) {
		try {
			if (MemoryAccess.hasGuimu(player)) {
				log("ChangHe 已驾驭 guimu_ghost，无需临时装备");
				return null;
			}
			TameableItemAPI api = ExistenceOrNothingness.tameable();
			if (api == null) {
				log("WARN tameable API 为 null，无法临时装备鬼母；owner enter 可能被门禁拒绝");
				return null;
			}
			for (int slot = 0; slot < 10; slot++) {
				if (api.isGhostSlotOccupied(player, slot)) {
					continue;
				}
				ItemStack before = api.getGhostSlotItem(player, slot);
				boolean wasEmpty = before == null || before.isEmpty();
				ItemStack beforeCopy = wasEmpty ? ItemStack.EMPTY : before.copy();
				api.setGhostSlotItem(player, slot, new ItemStack(ModItems.GUIMU_GHOST));
				boolean nowHas = MemoryAccess.hasGuimu(player);
				String typeInSlot = null;
				try {
					typeInSlot = api.getGhostTypeInSlot(player, slot);
				} catch (Throwable ignored) {
					// 类型读取仅作日志
				}
				log("临时装备 guimu_ghost 到槽位 " + slot + "，装备后 hasGuimu=" + nowHas
						+ "，槽内类型=" + typeInSlot);
				if (nowHas) {
					return new EquipHandle(slot, beforeCopy, wasEmpty);
				}
				// 未生效：恢复后继续找下一个空槽
				restoreSlot(api, player, slot, beforeCopy, wasEmpty);
			}
			log("WARN 没有可用空槽，或装备后 hasGuimu 仍为 false");
			return null;
		} catch (Throwable throwable) {
			log("equipGuimuIfNeeded 异常", throwable);
			return null;
		}
	}

	/** 恢复单个鬼槽：原本为空则清空，否则写回原物品。 */
	private static void restoreSlot(TameableItemAPI api, ServerPlayerEntity player,
									int slot, ItemStack before, boolean wasEmpty) {
		try {
			if (wasEmpty) {
				api.clearGhostSlot(player, slot);
			} else {
				api.setGhostSlotItem(player, slot, before);
			}
		} catch (Throwable throwable) {
			log("恢复鬼母槽位 " + slot + " 失败", throwable);
		}
	}

	/** 临时鬼母槽位句柄：记录槽位与原物品，结束时恢复。 */
	private static final class EquipHandle {
		private final int slot;
		private final ItemStack before;
		private final boolean wasEmpty;

		private EquipHandle(int slot, ItemStack before, boolean wasEmpty) {
			this.slot = slot;
			this.before = before;
			this.wasEmpty = wasEmpty;
		}

		private void restore(ServerPlayerEntity player) {
			try {
				TameableItemAPI api = ExistenceOrNothingness.tameable();
				if (api != null) {
					restoreSlot(api, player, slot, before, wasEmpty);
					log("已恢复鬼母槽位 " + slot + "（wasEmpty=" + wasEmpty + "）");
				}
			} catch (Throwable throwable) {
				log("恢复鬼母槽位失败", throwable);
			}
		}
	}

	/** 一个跨 tick 执行的自检阶段；返回值为该阶段后等待的 tick 数。 */
	@FunctionalInterface
	private interface Phase {
		int run(MinecraftServer server, ServerPlayerEntity player) throws Throwable;
	}
}
