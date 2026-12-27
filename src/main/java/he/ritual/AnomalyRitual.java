package he.ritual;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.block.GhostCoffinBlock;
import com.xie.smfs.block.entity.GhostCoffinBlockEntity;
import com.xie.smfs.manager.AdvancementManager;
import com.xie.smfs.manager.CoffinEffectManager;
import com.xie.smfs.network.packets.ui.s2c.AberrationPopupS2CPacket;
import com.xie.smfs.network.packets.ui.s2c.ScreenEffectS2CPacket;
import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellEnergy;
import he.bell.BellSnapshot;
import he.bell.SoulBellState;
import he.entity.EchoEntity;
import he.item.SoulBellItem;
import he.omen.FourGhostOmen;
import he.player.FormCarrier;
import he.registry.ModEffects;
import he.registry.ModEntities;
import he.skill.SenseState;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.World;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 异类仪式 —— 四无归零。
 *
 * <p>躺进任意空黑棺 → 180 秒四阶段（视 / 听 / 念 / 形）→ 存在归零 →
 * 5 秒逆转窗口 → 右键铃掷骰。设计见 {@code docs/异类仪式.md}。
 *
 * <h2>状态机</h2>
 * <pre>
 *   IDLE ──躺进空棺──> ARMED(60t) ──> STRIPPING(3600t) ──> WINDOW(100t)
 *                          │                  │                  │
 *                          └── 起身            ├── 出棺/换维度/下线 → INTERRUPTED
 *                                             └── 死亡             → ZERO
 *   WINDOW ── 右键铃 ──> CINEMATIC(110t) ──> DONE      （掷骰成功）
 *          └── 超时 / 没铃 / 掷骰失败 ──> ZERO
 * </pre>
 *
 * <h2>四声铃与四次消失</h2>
 * 仪式开场和三个阶段的末尾各响一声铃、熄一盏灵魂灯笼
 * （{@code 0s / 45s / 90s / 135s}，都能在 45 秒全盲之前那一声看见），
 * 第五声由玩家自己在窗口里摇。没有灯笼时四声铃照打，改成黑雾的节拍。
 *
 * <h2>为什么不用自己写躺棺</h2>
 * 主包 {@code GhostCoffinBlock} 已经有完整的躺棺机制（SLEEPING 姿势 + 内框判定），
 * 并用 {@link CoffinEffectManager} 记录「玩家在哪口棺材里」。这里只读那个状态。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyRitual {

	/** 躺进棺材到正式开始的等待。 */
	private static final int ARM_TICKS = 60;
	/** 四阶段总时长：180 秒。 */
	private static final int STRIP_TICKS = 3600;
	/** 单阶段：45 秒。 */
	private static final int STAGE_TICKS = STRIP_TICKS / 4;
	/** 逆转窗口：5 秒。 */
	private static final int WINDOW_TICKS = 100;
	/** 成功演出总长：110 tick（5.5 秒）。 */
	private static final int CINEMATIC_TICKS = 110;
	/** 演出里棺盖被撞开的时刻。 */
	private static final int CINEMATIC_BURST = 30;
	/** 演出里开始往外爬的时刻。 */
	private static final int CINEMATIC_CRAWL = 88;
	/** 演出里爬完、正式成为异类的时刻。 */
	private static final int CINEMATIC_DONE = 104;
	/** 四声铃的音高：一声比一声沉。 */
	private static final float[] RING_PITCH = {1.25f, 1.0f, 0.78f, 0.58f};
	/** 中断 / 归零后的存在不稳：3 天。 */
	private static final long UNSTABLE_MS = 3L * 24L * 60L * 60L * 1000L;
	/** 灵魂灯笼判定半径（水平）。 */
	private static final int LAMP_RADIUS = 8;
	/**
	 * 灵魂灯笼判定的垂直容差。
	 *
	 * <p>四相堂的灯在柱顶：黑棺在 y=2，灯笼在 y=5，比棺材高 3 格。
	 * 只按棺材那一层扫的话，结构里那四盏灯永远扫不到，成功率会一直卡在 30%。
	 */
	private static final int LAMP_VERTICAL = 4;

	private static final String MSG = "msg.existence_or_nothingness.ritual";

	/** 正在进行的仪式；key = 玩家 uuid。 */
	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	/**
	 * 崩溃残留会话的世界级存档文件名。
	 *
	 * <p>独立新文件，不往 {@code RitualStore} 的 {@code eon_ritual.json} 里塞键：
	 * {@code RitualStore.save()} 每次都用内存三表重建整个 JSON，额外键会在下次
	 * lockBell/setUnstable 时被抹掉；且本次只允许改 AnomalyRitual 一个文件，不能改 RitualStore。
	 */
	private static final String SESSION_FILE_NAME = "eon_ritual_sessions.json";
	/** 启动时从存档载入、尚未完成上线结算的残留会话；key = 玩家 uuid。 */
	private static final Map<UUID, Snapshot> RECOVERY = new HashMap<>();
	/** 残留会话存档路径，SERVER_STARTED 时初始化。 */
	private static Path sessionFile;
	/** 方块级恢复的 tick 节流计数（启动立即做一次，之后每 20 tick 兜底重试）。 */
	private static int recoveryTick;

	private AnomalyRitual() {
	}

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(AnomalyRitual::onWorldTick);
		ServerTickEvents.END_SERVER_TICK.register(AnomalyEffects::tick);
		UseEntityCallback.EVENT.register(AnomalyRitual::onUseEntity);
		UseBlockCallback.EVENT.register(AnomalyRitual::onUseBlock);
		ServerLifecycleEvents.SERVER_STARTED.register(AnomalyRitual::onServerStarted);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			try {
				onPlayerJoin(handler.player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 仪式上线恢复异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register(
				(handler, server) -> {
					try {
						AnomalyEffects.forget(handler.player.getUuid());
					} catch (Throwable ignored) {
					}
					try {
						onDisconnect(handler.player);
					} catch (Throwable t) {
						ExistenceOrNothingness.LOGGER.warn("[{}] 仪式下线处理异常",
								ExistenceOrNothingness.MOD_ID, t);
					}
				});
		ExistenceOrNothingness.LOGGER.info("[{}] 异类仪式已挂载（四相堂 / 四声铃 / 成功演出）",
				ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 棺内右键的拦截。
	 *
	 * <p>主包 {@code GhostCoffinBlock.onUse} 在「玩家躺在棺里」时会开关棺盖并 {@code return SUCCESS}，
	 * 方块交互永远排在物品交互前面，所以窗口里那一下右键根本到不了铃，仪式必然超时归零。
	 * 这里在方块 {@code onUse} 之前把它截下来：
	 * <ul>
	 *   <li>手持铃 → 交给 {@link BellActions#onUse}（窗口里掷骰，其他阶段只提示「忙」）；</li>
	 *   <li>空手 / 别的物品 → 什么都不做，棺盖不动；</li>
	 *   <li>潜行 → 放行，保留主包原生的「爬出来」，出来＝中断，代价和以前一样。</li>
	 * </ul>
	 */
	private static ActionResult onUseBlock(PlayerEntity player, World world, Hand hand,
										   BlockHitResult hit) {
		if (world.isClient || !(player instanceof ServerPlayerEntity serverPlayer)) {
			// 客户端一律放行：C2S 包必须先发出去，服务端才有机会拦。
			// 客户端本地那次 onUse 本来就会因为 world.isClient 直接 return SUCCESS，
			// 不会自己把棺盖开了，所以不需要客户端预测。
			return ActionResult.PASS;
		}
		Session session = SESSIONS.get(serverPlayer.getUuid());
		if (session == null || !session.coffin.equals(hit.getBlockPos())) {
			return ActionResult.PASS;
		}
		if (session.phase == Phase.CINEMATIC) {
			// 演出期间人还在棺里，右键一律吞掉
			return ActionResult.SUCCESS;
		}
		if (serverPlayer.isSneaking()) {
			// 潜行右键＝主包的「爬出来」，放行 → 下一 tick 判中断
			return ActionResult.PASS;
		}
		ItemStack main = serverPlayer.getStackInHand(hand);
		ItemStack bell = main.getItem() instanceof SoulBellItem ? main
				: BellActions.findBell(serverPlayer);
		if (!bell.isEmpty() && bell.getItem() instanceof SoulBellItem) {
			BellActions.onUse(serverPlayer, bell);
		}
		return ActionResult.SUCCESS;
	}

	// ------------------------------------------------------------------
	// tick
	// ------------------------------------------------------------------

	private static void onWorldTick(ServerWorld world) {
		// 崩溃残留会话的方块级收尾兜底：SERVER_STARTED 时维度若未就绪，每 20 tick 重试一次，
		// 直到残留会话被玩家上线结算清掉（RECOVERY 为空即停）。
		if (!RECOVERY.isEmpty() && ++recoveryTick % 20 == 0 && world.getServer() != null) {
			recoverPendingBlocks(world.getServer());
		}
		// 第五声压着的鬼到点恢复（每 tick，不分维度）
		he.bell.FifthBell.tick(world);
		for (ServerPlayerEntity player : world.getPlayers()) {
			try {
				tickPlayer(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 仪式 tick 异常：{}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
		}
	}

	private static void tickPlayer(ServerPlayerEntity player) {
		Session session = SESSIONS.get(player.getUuid());
		if (session == null) {
			if (player.age % 10 == 0) {
				tryArm(player);
			}
			return;
		}
		switch (session.phase) {
			case ARMED -> tickArmed(player, session);
			case STRIPPING -> tickStripping(player, session);
			case WINDOW -> tickWindow(player, session);
			case CINEMATIC -> tickCinematic(player, session);
		}
	}

	// ------------------------------------------------------------------
	// 就位
	// ------------------------------------------------------------------

	private static void tryArm(ServerPlayerEntity player) {
		UUID id = player.getUuid();
		if (RitualStore.isAnomaly(id) || !player.isAlive() || player.isSpectator()) {
			return;
		}
		if (!CoffinEffectManager.isPlayerInGhostCoffin(player)) {
			return;
		}
		BlockPos coffin = CoffinEffectManager.getPlayerCoffinPosition(player);
		if (coffin == null || !isEmptyCoffin(player, coffin)) {
			return;
		}
		if (!FourGhostOmen.hasAllFour(player)) {
			return;
		}
		if (!fourGhostsReady(player)) {
			return;
		}
		long now = System.currentTimeMillis();
		if (RitualStore.isUnstable(id, now)) {
			return;
		}

		Session session = new Session();
		session.uuid = id;
		session.coffin = coffin;
		session.dim = player.getWorld().getRegistryKey().getValue().toString();
		session.phase = Phase.ARMED;
		findFourLamps(player, coffin, session);
		SESSIONS.put(id, session);
		player.sendMessage(Text.translatable(MSG + ".armed").formatted(Formatting.DARK_PURPLE), false);
	}

	private static void tickArmed(ServerPlayerEntity player, Session session) {
		if (!CoffinEffectManager.isPlayerInGhostCoffin(player)
				|| !player.isAlive() || player.isSpectator()) {
			removeSession(player.getUuid());
			return;
		}
		session.ticks++;
		if (session.ticks < ARM_TICKS) {
			return;
		}
		session.phase = Phase.STRIPPING;
		session.ticks = 0;
		// 关棺盖之前先落最小快照：之后任何崩溃/强杀都能按「上线判中断」恢复灯笼与棺盖。
		persistSession(session);
		player.sendMessage(Text.translatable(MSG + ".start").formatted(Formatting.DARK_PURPLE), false);
		if (player.getWorld() instanceof ServerWorld world) {
			// 盖合上：接下来三分钟人被关在棺里，只剩四声铃和缝隙里渗进来的黑烟
			setLid(world, session.coffin, false);
			player.sendMessage(Text.translatable(MSG + ".armed.hint")
					.formatted(Formatting.GRAY), false);
		}
		// 第一声铃：仪式开场，第一盏灯灭
		ringOnce(player, session);
	}

	// ------------------------------------------------------------------
	// 180 秒
	// ------------------------------------------------------------------

	private static void tickStripping(ServerPlayerEntity player, Session session) {
		UUID id = player.getUuid();
		if (!player.isAlive()) {
			zero(player, session);
			return;
		}
		// 换维度守卫：与 windowStillValid 的维度检查同构，避免玩家被带到别的维度后，
		// 后续 ringOnce / applyStage / setLid / restoreLamps 在新维度的旧坐标误写方块。
		if (session.dim == null || !(player.getWorld() instanceof ServerWorld world)
				|| !session.dim.equals(world.getRegistryKey().getValue().toString())) {
			interrupt(player, session);
			return;
		}
		// 出棺 / 下线（下线走 onDisconnect）
		if (!CoffinEffectManager.isPlayerInGhostCoffin(player)
				|| !session.coffin.equals(CoffinEffectManager.getPlayerCoffinPosition(player))) {
			interrupt(player, session);
			return;
		}
		session.ticks++;
		// 三个阶段的末尾各响一声、各灭一盏：45s / 90s / 135s
		if (session.ticks % STAGE_TICKS == 0) {
			ringOnce(player, session);
		}
		if (session.ticks % 20 == 0) {
			applyStage(player, session);
		}
		if (session.ticks >= STRIP_TICKS) {
			enterWindow(player, session);
		}
	}

	/**
	 * 一声铃 + 一次消失。
	 *
	 * <p>四声铃在 {@code 0s / 45s / 90s / 135s} 各响一次，每响一次熄一盏灵魂灯笼；
	 * 没有灯笼时改成棺材周围一圈黑雾，节拍照旧。
	 * 第五声不在这里 —— 那是玩家自己在窗口里摇的。
	 */
	private static void ringOnce(ServerPlayerEntity player, Session session) {
		if (session.rings >= RING_PITCH.length) {
			return;
		}
		if (!(player.getWorld() instanceof ServerWorld world)) {
			return;
		}
		RitualFx.ring(world, session.coffin, RING_PITCH[session.rings]);
		int index = session.rings;
		session.rings++;
		if (index < session.lampPos.size()) {
			BlockPos lamp = session.lampPos.get(index);
			session.lampState.add(world.getBlockState(lamp));
			world.setBlockState(lamp, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
			RitualFx.lanternOut(world, lamp, session.coffin);
		} else {
			RitualFx.voidPulse(world, session.coffin);
		}
		player.sendMessage(Text.translatable(MSG + ".ring", index + 1)
				.formatted(Formatting.DARK_GRAY), true);
		// 每灭一盏灯就更新快照，保证崩溃后能按熄灭前的原方块状态复原。
		persistSession(session);
	}

	/** 四阶段的 buff；每 20 tick 刷一次。 */
	private static void applyStage(ServerPlayerEntity player, Session session) {
		int elapsed = Math.min(session.ticks, STRIP_TICKS - 1);
		int stage = elapsed / STAGE_TICKS;
		int local = elapsed % STAGE_TICKS;
		int level = stageLevel(local);

		switch (stage) {
			case 0 -> {
				SenseState.applyVisionSource(player, SenseState.SOURCE_WUSHI_RITUAL, level, true);
				SenseState.clearHearingSource(player, SenseState.SOURCE_WUWEN_RITUAL);
			}
			case 1 -> {
				SenseState.applyVisionSource(player, SenseState.SOURCE_WUSHI_RITUAL, 10, true);
				SenseState.applyHearingSource(player, SenseState.SOURCE_WUWEN_RITUAL, level, true);
			}
			case 2 -> {
				SenseState.applyVisionSource(player, SenseState.SOURCE_WUSHI_RITUAL, 10, true);
				SenseState.applyHearingSource(player, SenseState.SOURCE_WUWEN_RITUAL, 10, true);
				player.addStatusEffect(new StatusEffectInstance(
						ModEffects.WUNIAN_THOUGHT_SEVERED, 60, 0, false, false, true));
			}
			default -> {
				SenseState.applyVisionSource(player, SenseState.SOURCE_WUSHI_RITUAL, 10, true);
				SenseState.applyHearingSource(player, SenseState.SOURCE_WUWEN_RITUAL, 10, true);
				player.addStatusEffect(new StatusEffectInstance(
						ModEffects.WUNIAN_THOUGHT_SEVERED, 60, 0, false, false, true));
				if (player instanceof FormCarrier carrier) {
					carrier.eon$setWuxingForm(Math.min(100, level * 10));
				}
			}
		}
		if (session.ticks % 40 == 0) {
			player.sendMessage(Text.translatable(MSG + ".stage." + (stage + 1))
					.formatted(Formatting.DARK_GRAY), true);
		}
	}

	private static void enterWindow(ServerPlayerEntity player, Session session) {
		session.phase = Phase.WINDOW;
		session.ticks = 0;
		// 进入 5 秒逆转窗口也落快照：窗口内崩溃/离棺/死亡同样按中断收尾。
		persistSession(session);
		if (session.lamps) {
			RitualStore.lockBell(player.getUuid());
		}
		boolean bell = BellActions.hasBell(player);
		player.sendMessage(Text.translatable(MSG + ".zero").formatted(Formatting.DARK_GRAY), false);
		if (bell) {
			player.sendMessage(Text.translatable(MSG + ".window").formatted(Formatting.LIGHT_PURPLE), false);
		} else {
			player.sendMessage(Text.translatable(MSG + ".no_bell").formatted(Formatting.DARK_RED), false);
		}
	}

	private static void tickWindow(ServerPlayerEntity player, Session session) {
		// 归零前守卫：死亡 / 离线 / 离棺 / 换维度任一不满足，都不能再走 zero()——
		// 否则会对尸体改旁观、在棺位生成残影。改走与崩溃恢复同一套中断收尾。
		if (!windowStillValid(player, session)) {
			abortInterrupted(player, session, "window-guard");
			return;
		}
		session.ticks++;
		player.sendMessage(Text.translatable(MSG + ".window.actionbar")
				.formatted(Formatting.LIGHT_PURPLE), true);
		if (session.ticks >= WINDOW_TICKS) {
			zero(player, session);
		}
	}

	/**
	 * WINDOW 阶段仍可安全归零的三项前提：玩家在线且存活、仍在同一口棺内、维度未变。
	 *
	 * <p>「在棺」判定直接复用 {@link CoffinEffectManager} 既有的两个方法，
	 * 与 {@link #tickStripping} 的守卫完全同构，不新造几何。
	 */
	private static boolean windowStillValid(ServerPlayerEntity player, Session session) {
		if (player == null || player.isRemoved() || !player.isAlive()) {
			return false;
		}
		if (!CoffinEffectManager.isPlayerInGhostCoffin(player)) {
			return false;
		}
		BlockPos coffin = CoffinEffectManager.getPlayerCoffinPosition(player);
		if (coffin == null || !session.coffin.equals(coffin)) {
			return false;
		}
		if (session.dim == null || !(player.getWorld() instanceof ServerWorld world)
				|| !session.dim.equals(world.getRegistryKey().getValue().toString())) {
			return false;
		}
		return true;
	}

	// ------------------------------------------------------------------
	// 窗口里右键铃
	// ------------------------------------------------------------------

	/**
	 * 由 {@link BellActions#onUse} 调用。
	 *
	 * @return {@code true} 表示这次右键已经被仪式处理，不要再走铃的正常念头
	 */
	public static boolean onBellUse(ServerPlayerEntity player, ItemStack stack) {
		Session session = SESSIONS.get(player.getUuid());
		if (session == null) {
			return false;
		}
		if (session.phase != Phase.WINDOW) {
			player.sendMessage(Text.translatable(MSG + ".busy").formatted(Formatting.DARK_GRAY), true);
			return true;
		}
		// 一次性烧掉全部铃魂（本体的铃魂上限就是 10）
		BellEnergy.set(stack, 0);
		if (player.getWorld() instanceof ServerWorld world) {
			RitualFx.playerRing(world, player.getX(), player.getY() + 1.0, player.getZ());
		}
		boolean success = player.getRandom().nextFloat() < (session.lamps ? 0.9F : 0.3F);
		if (success) {
			beginCinematic(player, session);
		} else {
			zero(player, session);
		}
		return true;
	}

	/** 仪式进行中（含窗口）时，铃的其他功能不可用。 */
	public static boolean isBusy(ServerPlayerEntity player) {
		return player != null && SESSIONS.containsKey(player.getUuid());
	}

	/**
	 * 仪式当前要求的最低视力损失等级。
	 *
	 * <p>给 {@code WushiSkillController} 用：技能结束时的「恢复成只有被动」
	 * 不能把仪式推进的失明压回去。不在仪式里返回 0。
	 */
	public static int ritualVisionLevel(net.minecraft.entity.player.PlayerEntity player) {
		Session session = sessionOf(player);
		if (session == null) {
			return 0;
		}
		int stage = session.ticks / STAGE_TICKS;
		return stage == 0 ? stageLevel(session.ticks % STAGE_TICKS) : 10;
	}

	/** 仪式当前要求的最低听力损失等级；不在仪式里返回 0。 */
	public static int ritualHearingLevel(net.minecraft.entity.player.PlayerEntity player) {
		Session session = sessionOf(player);
		if (session == null) {
			return 0;
		}
		int stage = session.ticks / STAGE_TICKS;
		if (stage == 0) {
			return 0;
		}
		return stage == 1 ? stageLevel(session.ticks % STAGE_TICKS) : 10;
	}

	private static int stageLevel(int local) {
		return 1 + Math.min(local, STAGE_TICKS - 1) * 9 / (STAGE_TICKS - 1);
	}

	private static Session sessionOf(net.minecraft.entity.player.PlayerEntity player) {
		if (player == null) {
			return null;
		}
		Session session = SESSIONS.get(player.getUuid());
		if (session == null || session.phase != Phase.STRIPPING) {
			return null;
		}
		return session;
	}

	// ------------------------------------------------------------------
	// 三种结局
	// ------------------------------------------------------------------

	/**
	 * 掷骰成功 → 进入演出。
	 *
	 * <p>先把感官状态清掉（不然 10 级失明，演出全看不见），人仍然躺在棺里；
	 * 随后 {@link #tickCinematic} 按 tick 推：棺盖合上 → 撞开 → 四道光柱 + 黑色漩涡 → 爬出来。
	 */
	private static void beginCinematic(ServerPlayerEntity player, Session session) {
		session.phase = Phase.CINEMATIC;
		session.cineTicks = 0;
		// 已掷骰成功、进入成功演出：等待期快照作废，后续由演出/下线成功路径接管。
		clearSnapshot(session.uuid);
		RitualStore.unlockBell(player.getUuid());
		clearRitualEffects(player);
		player.sendMessage(Text.translatable(MSG + ".fifth").formatted(Formatting.LIGHT_PURPLE), false);
		ScreenEffectS2CPacket.sendGlitch(player);
		if (player.getWorld() instanceof ServerWorld world) {
			// 第五声的余韵还在，棺盖先合上：接下来那一下会把它从里面撞开
			setLid(world, session.coffin, false);
		}
	}

	private static void tickCinematic(ServerPlayerEntity player, Session session) {
		if (!(player.getWorld() instanceof ServerWorld world)) {
			removeSession(player.getUuid());
			return;
		}
		if (!player.isAlive()) {
			// 演出里死了就当归零处理
			restoreLamps(world, session);
			zero(player, session);
			return;
		}
		int t = ++session.cineTicks;

		// 1）棺盖合着的那 1.5 秒：低频心跳 + 棺缝渗黑烟
		if (t <= CINEMATIC_BURST) {
			RitualFx.seam(world, session.coffin, t);
			if (t % 10 == 1) {
				world.playSound(null, session.coffin.getX() + 0.5, session.coffin.getY() + 0.5,
						session.coffin.getZ() + 0.5, SoundEvents.ENTITY_WARDEN_HEARTBEAT,
						SoundCategory.HOSTILE, 1.2f, 0.7f);
			}
		}

		// 2）撞开棺盖：四道光柱 + 黑色漩涡开始
		if (t == CINEMATIC_BURST) {
			setLid(world, session.coffin, true);
			RitualFx.burst(world, session.coffin);
			ScreenEffectS2CPacket.sendGlitch(player);
		}
		if (t >= CINEMATIC_BURST && t <= CINEMATIC_DONE) {
			RitualFx.beams(world, session.lampPos, t - CINEMATIC_BURST);
			RitualFx.vortex(world, session.coffin, t - CINEMATIC_BURST);
		}

		// 3）爬出来
		if (t == CINEMATIC_CRAWL) {
			ejectFromCoffin(world, player, session);
		}
		if (t > CINEMATIC_CRAWL && t <= CINEMATIC_DONE) {
			player.setPose(EntityPose.SWIMMING);
		}
		if (t == CINEMATIC_DONE) {
			player.setPose(EntityPose.STANDING);
			restoreLamps(world, session);
			finishSuccess(player, session);
		}
		if (t > CINEMATIC_TICKS) {
			removeSession(player.getUuid());
		}
	}

	/** 演出收尾：真正成为异类。 */
	private static void finishSuccess(ServerPlayerEntity player, Session session) {
		removeSession(player.getUuid());
		RitualStore.unlockBell(player.getUuid());
		clearRitualEffects(player);

		unlockGhostSlots(player);
		if (!AdvancementManager.hasAdvancement(player, "smfs:become_aberration")) {
			AdvancementManager.unlockAdvancement(player, "smfs:become_aberration");
		}
		AberrationPopupS2CPacket.send(player);

		// 异类感官：黑白视觉（NBT 标签）+ 永久 8 级失聪
		SenseState.applyHearingSource(player, SenseState.SOURCE_WUWEN_ANOMALY, 8, true);
		SenseState.clearVision(player);
		AnomalyFlag.set(player, true);
		RitualStore.markAnomaly(player.getUuid());

		player.sendMessage(Text.translatable(MSG + ".done").formatted(Formatting.DARK_PURPLE), false);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 通过四无仪式成为异类（灯笼={}，灯灭 {} 盏）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				session.lamps, session.rings);
	}

	/**
	 * 把玩家从棺里放出来，复用主包自己的「潜行右键＝爬出来」。
	 *
	 * <p>不自己写传送：主包那条路径会一并清掉 lying 标记、OCCUPIED 和
	 * {@code CoffinEffectManager} 里的记录，少清一个后面右键棺材就会错乱。
	 */
	private static void ejectFromCoffin(ServerWorld world, ServerPlayerEntity player, Session session) {
		BlockState state = world.getBlockState(session.coffin);
		if (!(state.getBlock() instanceof GhostCoffinBlock)) {
			// 棺被拆了：至少把人从躺姿里放出来
			CoffinEffectManager.removePlayerFromCoffin(player);
			player.setPose(EntityPose.STANDING);
			return;
		}
		boolean sneaking = player.isSneaking();
		player.setSneaking(true);
		try {
			state.onUse(world, player, Hand.MAIN_HAND,
					new BlockHitResult(Vec3d.ofCenter(session.coffin), Direction.UP,
							session.coffin, false));
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 从黑棺里出来失败，手动传送",
					ExistenceOrNothingness.MOD_ID, t);
			CoffinEffectManager.removePlayerFromCoffin(player);
			player.teleport(world, session.coffin.getX() + 0.5, session.coffin.getY() + 1.0,
					session.coffin.getZ() + 2.5, player.getYaw(), 0.0f);
		} finally {
			player.setSneaking(sneaking);
		}
	}

	private static void interrupt(ServerPlayerEntity player, Session session) {
		removeSession(player.getUuid());
		// 用快照记录的维度定位世界：玩家跨维度后 player.getWorld() 已是新维度，
		// 在旧坐标上新维度写方块会误放灯笼、且旧维度的棺与灯再也没人收尾。
		ServerWorld world = resolveSessionWorld(player, session);
		if (world != null) {
			restoreLamps(world, session);
			// 人已经自己爬出来了，把盖留开，仪式被打断的棺材看起来是开着的
			setLid(world, session.coffin, true);
		}
		clearRitualEffects(player);
		RitualStore.unlockBell(player.getUuid());

		ItemStack bell = BellActions.findBell(player);
		if (!bell.isEmpty()) {
			BellEnergy.set(bell, Math.max(0, BellEnergy.get(bell) - 5));
		}
		zeroRevival(player);
		RitualStore.setUnstable(player.getUuid(), System.currentTimeMillis() + UNSTABLE_MS);
		player.sendMessage(Text.translatable(MSG + ".interrupted").formatted(Formatting.RED), false);
	}

	private static void zero(ServerPlayerEntity player, Session session) {
		removeSession(player.getUuid());
		clearRitualEffects(player);
		RitualStore.setUnstable(player.getUuid(), System.currentTimeMillis() + UNSTABLE_MS);
		RitualStore.lockBell(player.getUuid());

		if (player.getWorld() instanceof ServerWorld world) {
			// 先把人从棺材里挪出来：旁观状态卡在方块内部会看不见也听不见
			BlockPos coffin = session.coffin;
			restoreLamps(world, session);
			// 归零前最后一口黑烟：连着棺材一起吞掉
			RitualFx.voidPulse(world, coffin);
			RitualFx.vortex(world, coffin, 0);
			world.playSound(null, coffin.getX() + 0.5, coffin.getY() + 0.5, coffin.getZ() + 0.5,
					SoundEvents.ENTITY_ENDERMAN_DEATH, SoundCategory.HOSTILE, 0.9f, 0.5f);
			if (player.isSleeping()) {
				player.wakeUp();
			}
			// 走主包原生 eject：一并清掉 OCCUPIED / lying / CoffinEffectManager
			ejectFromCoffin(world, player, session);
			player.setPose(EntityPose.STANDING);
			// 失败后把盖留开，别把棺材锁死在「关着 + 占用」的状态
			setLid(world, coffin, true);
			spawnEcho(player, world);
		}
		player.sendMessage(Text.translatable(MSG + ".zero.permanent").formatted(Formatting.DARK_GRAY), false);
		player.changeGameMode(GameMode.SPECTATOR);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的存在归零（灯笼={}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), session.lamps);
	}

	/** 归零后留下的残影：一比一复刻本尊，站在原地。 */
	private static void spawnEcho(ServerPlayerEntity player, ServerWorld world) {
		EchoEntity echo = ModEntities.ECHO.create(world);
		if (echo == null) {
			return;
		}
		echo.setTargetPlayer(player.getUuid(), player.getGameProfile().getName());
		echo.copyEquipmentFrom(player);
		echo.setSneaking(player.isSneaking());
		echo.setPose(player.getPose());
		echo.setYaw(player.getYaw());
		echo.setHeadYaw(player.getHeadYaw());
		echo.bodyYaw = player.bodyYaw;
		echo.setPitch(player.getPitch());
		echo.setNoGravity(true);
		echo.setPersistent();
		echo.setCustomName(Text.literal("§d" + player.getGameProfile().getName()
				+ " §7的存在残影"));
		echo.setCustomNameVisible(true);
		echo.refreshPositionAndAngles(player.getX(), player.getY(), player.getZ(),
				player.getYaw(), player.getPitch());
		echo.setHealth(echo.getMaxHealth());
		if (!world.spawnEntity(echo)) {
			echo.discard();
		}
	}

	// ------------------------------------------------------------------
	// 救援
	// ------------------------------------------------------------------

	/**
	 * 别人拿铃右键残影 → 把归零的玩家拉回来。
	 *
	 * <p>只认「本体是旁观」的残影：普通铃召唤出来的残响不是归零者，不能被这样拉回。
	 */
	private static ActionResult onUseEntity(net.minecraft.entity.player.PlayerEntity player,
										   net.minecraft.world.World world,
										   net.minecraft.util.Hand hand,
										   net.minecraft.entity.Entity entity,
										   net.minecraft.util.hit.EntityHitResult hit) {
		if (world.isClient || !(entity instanceof EchoEntity echo)) {
			return ActionResult.PASS;
		}
		if (!(player.getStackInHand(hand).getItem() instanceof SoulBellItem)) {
			return ActionResult.PASS;
		}
		UUID target = echo.getTargetUuid();
		if (target == null || player.getServer() == null) {
			return ActionResult.PASS;
		}
		ServerPlayerEntity spectator = player.getServer().getPlayerManager().getPlayer(target);
		if (spectator == null || !spectator.isSpectator()) {
			return ActionResult.PASS;
		}
		rescue(spectator, echo);
		return ActionResult.SUCCESS;
	}

	private static void rescue(ServerPlayerEntity player, EchoEntity echo) {
		player.changeGameMode(GameMode.SURVIVAL);
		if (echo.getWorld() instanceof ServerWorld world) {
			player.teleport(world, echo.getX(), echo.getY(), echo.getZ(),
					echo.getYaw(), echo.getPitch());
		}
		BellSnapshot.applyRescuePenalty(player);
		echo.discard();
		RitualStore.unlockBell(player.getUuid());
		player.sendMessage(Text.translatable(MSG + ".rescue").formatted(Formatting.LIGHT_PURPLE), false);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 被铃从残影拉回，面板 ×0.8",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	private static void clearRitualEffects(ServerPlayerEntity player) {
		// 只清仪式自己的来源键，不顺手抹掉神域 / 驾驭物 / 野生鬼 / 其他施法者的效果
		SenseState.clearVisionSource(player, SenseState.SOURCE_WUSHI_RITUAL);
		SenseState.clearHearingSource(player, SenseState.SOURCE_WUWEN_RITUAL);
		player.removeStatusEffect(ModEffects.WUNIAN_THOUGHT_SEVERED);
		if (player instanceof FormCarrier carrier) {
			carrier.eon$setWuxingForm(0);
		}
	}

	/** 四鬼各到「等级 10」或「复苏满」。 */
	private static boolean fourGhostsReady(ServerPlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		String[] types = {
				ExistenceOrNothingness.WUSHI_GHOST,
				ExistenceOrNothingness.WUWEN_GHOST,
				ExistenceOrNothingness.WUNIAN_GHOST,
				ExistenceOrNothingness.WUXING_GHOST
		};
		for (String type : types) {
			if (!readyInAnySlot(api, player, type)) {
				return false;
			}
		}
		return true;
	}

	private static boolean readyInAnySlot(TameableItemAPI api, ServerPlayerEntity player,
										  String type) {
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (!type.equals(api.getGhostTypeInSlot(player, i))) {
					continue;
				}
				if (api.getGhostSlotLevel(player, i) >= 10) {
					return true;
				}
				int revival = api.getGhostSlotRevivalDegree(player, i);
				int required = api.getGhostSlotRequiredRevivalDegree(player, i);
				return required > 0 && revival >= required;
			} catch (Throwable ignored) {
				// 未解锁槽位
			}
		}
		return false;
	}

	/** 四鬼复苏清零。 */
	private static void zeroRevival(ServerPlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				String type = api.getGhostTypeInSlot(player, i);
				if (ExistenceOrNothingness.WUSHI_GHOST.equals(type)
						|| ExistenceOrNothingness.WUWEN_GHOST.equals(type)
						|| ExistenceOrNothingness.WUNIAN_GHOST.equals(type)
						|| ExistenceOrNothingness.WUXING_GHOST.equals(type)) {
					api.setGhostSlotRevivalDegree(player, i, 0);
				}
			} catch (Throwable ignored) {
				// 未解锁槽位
			}
		}
	}

	/** 解锁 0 号和 3 号槽，和本体鬼湖路径完全一致。 */
	private static void unlockGhostSlots(ServerPlayerEntity player) {
		try {
			net.minecraft.nbt.NbtCompound data =
					com.xie.smfs.common.events.PlayerEvents.getCachedData(player);
			net.minecraft.nbt.NbtCompound slots = data.getCompound("GhostSlots");
			for (String key : new String[]{"Slot0", "Slot3"}) {
				if (!slots.contains(key)) {
					continue;
				}
				net.minecraft.nbt.NbtCompound slot = slots.getCompound(key);
				slot.putBoolean("unlocked", true);
				slots.put(key, slot);
			}
			data.put("GhostSlots", slots);
			com.xie.smfs.common.events.PlayerEvents.setSpiritAttributes(player, data);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 解锁 0/3 号鬼槽失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 棺材必须是空的：没有存鬼、没有被标过鬼类型。 */
	private static boolean isEmptyCoffin(ServerPlayerEntity player, BlockPos pos) {
		if (!(player.getWorld().getBlockEntity(pos) instanceof GhostCoffinBlockEntity coffin)) {
			return false;
		}
		return !coffin.hasStoredGhost() && !coffin.hasMarkedGhostType();
	}

	/**
	 * 黑棺水平 {@value #LAMP_RADIUS} 格内、上下 {@value #LAMP_VERTICAL} 格，
	 * 四个象限各找一盏灵魂灯笼，记进 session。
	 *
	 * <p>就是「四相堂」四角柱顶那四盏；玩家自己摆同样的阵也认。
	 * 四盏齐才算「有灯笼」（90%），差一盏就按没有算（30%）。
	 * 记下来的位置既用来依次熄灭，也用来在成功时立光柱。
	 */
	private static void findFourLamps(ServerPlayerEntity player, BlockPos center, Session session) {
		var world = player.getWorld();
		session.lampPos.clear();
		session.lampState.clear();
		// 按象限 0..3 的顺序找，熄灭和光柱就按这个顺序走
		for (int quadrant = 0; quadrant < 4; quadrant++) {
			BlockPos found = null;
			for (int dx = -LAMP_RADIUS; dx <= LAMP_RADIUS && found == null; dx++) {
				for (int dz = -LAMP_RADIUS; dz <= LAMP_RADIUS && found == null; dz++) {
					if (dx == 0 && dz == 0) {
						continue;
					}
					if ((dx > 0 ? 1 : 0) + (dz > 0 ? 2 : 0) != quadrant) {
						continue;
					}
					for (int dy = -LAMP_VERTICAL; dy <= LAMP_VERTICAL; dy++) {
						BlockPos pos = center.add(dx, dy, dz);
						if (world.getBlockState(pos).isOf(Blocks.SOUL_LANTERN)) {
							found = pos.toImmutable();
							break;
						}
					}
				}
			}
			if (found != null) {
				session.lampPos.add(found);
			}
		}
		session.lamps = session.lampPos.size() >= 4;
	}

	/** 把仪式里熄灭的灯笼放回去（失败 / 中断 / 演出收尾）。 */
	private static void restoreLamps(ServerWorld world, Session session) {
		for (int i = 0; i < session.lampState.size() && i < session.lampPos.size(); i++) {
			BlockPos pos = session.lampPos.get(i);
			BlockState saved = session.lampState.get(i);
			if (pos == null || saved == null) {
				continue;
			}
			// 只复原「还是空的」那一格，别人后来放了东西就不动它
			if (world.getBlockState(pos).isAir()) {
				world.setBlockState(pos, saved, Block.NOTIFY_ALL);
			}
		}
		session.lampState.clear();
	}

	/** 开 / 关棺盖；不是黑棺就静默返回。 */
	private static void setLid(ServerWorld world, BlockPos pos, boolean open) {
		BlockState state = world.getBlockState(pos);
		if (!(state.getBlock() instanceof GhostCoffinBlock)) {
			return;
		}
		if (state.get(GhostCoffinBlock.OPEN) == open) {
			return;
		}
		world.setBlockState(pos, state.with(GhostCoffinBlock.OPEN, open), Block.NOTIFY_ALL);
		world.playSound(null, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
				open ? SoundEvents.BLOCK_IRON_DOOR_OPEN : SoundEvents.BLOCK_IRON_DOOR_CLOSE,
				SoundCategory.BLOCKS, 1.2f, 0.5f);
	}

	/**
	 * 把棺材「解锁」：盖子打开、占用标记清掉。
	 *
	 * <p>玩家下线时人不在服务器里，主包那条 eject 走不了；不清掉的话再上线会看到
	 * 一口「关着 + 占用」的棺材——按主包的逻辑，关着就不能躺，占用也不能躺。
	 */
	private static void releaseCoffin(ServerWorld world, BlockPos pos) {
		BlockState state = world.getBlockState(pos);
		if (!(state.getBlock() instanceof GhostCoffinBlock)) {
			return;
		}
		world.setBlockState(pos, state.with(GhostCoffinBlock.OPEN, true)
				.with(GhostCoffinBlock.OCCUPIED, false), Block.NOTIFY_ALL);
	}

	/** 调试用的一行状态。 */
	public static String describe(ServerPlayerEntity player) {
		UUID id = player.getUuid();
		Session session = SESSIONS.get(id);
		String phase;
		if (session == null) {
			phase = "空闲";
		} else {
			phase = switch (session.phase) {
				case ARMED -> "就位 " + Math.max(0, ARM_TICKS - session.ticks) / 20 + "s";
				case STRIPPING -> String.format("%.1fs / 180s", session.ticks / 20.0);
				case WINDOW -> String.format("窗口剩余 %.1fs",
						Math.max(0, WINDOW_TICKS - session.ticks) / 20.0);
				case CINEMATIC -> "演出 " + session.cineTicks + "t";
			};
		}
		long unstable = RitualStore.unstableUntil(id) - System.currentTimeMillis();
		return "四无异类=" + RitualStore.isAnomaly(id)
				+ " 阶段=" + phase
				+ " 灯笼=" + (session != null && session.lamps)
				+ " 铃=" + (session != null ? session.rings : 0)
				+ " 铃锁定=" + RitualStore.bellLocked(id)
				+ " 存在不稳=" + (unstable > 0
				? String.format("%.1f 小时", unstable / 3_600_000.0) : "无");
	}

	/** 调试：把仪式相关的所有标记清干净。 */
	public static void reset(ServerPlayerEntity player) {
		Session session = removeSession(player.getUuid());
		if (session != null && player.getWorld() instanceof ServerWorld world) {
			restoreLamps(world, session);
			// 仪式中途被 reset：盖子是被我们关上的，这里开回去
			setLid(world, session.coffin, true);
			CoffinEffectManager.removePlayerFromCoffin(player);
			player.setPose(EntityPose.STANDING);
		}
		RitualStore.clearAnomaly(player.getUuid());
		RitualStore.clearUnstable(player.getUuid());
		RitualStore.unlockBell(player.getUuid());
		clearRitualEffects(player);
		AnomalyFlag.set(player, false);
		player.removeStatusEffect(ModEffects.ANOMALY_VISION);
	}

	/** 调试：把 180 秒直接跳到最后 1 tick，下一 tick 进窗口。 */
	public static boolean skipToWindow(ServerPlayerEntity player) {
		Session session = SESSIONS.get(player.getUuid());
		if (session == null || session.phase != Phase.STRIPPING) {
			return false;
		}
		session.ticks = STRIP_TICKS - 1;
		return true;
	}

	/** 调试：不管掷骰，直接进成功演出。 */
	public static boolean forceCinematic(ServerPlayerEntity player) {
		Session session = SESSIONS.get(player.getUuid());
		if (session == null || session.phase == Phase.CINEMATIC) {
			return false;
		}
		beginCinematic(player, session);
		return true;
	}

	/** 管理员用：把旁观中的归零者直接拉回。 */
	public static boolean forceRescue(ServerPlayerEntity player) {
		if (!player.isSpectator()) {
			return false;
		}
		player.changeGameMode(GameMode.SURVIVAL);
		BellSnapshot.applyRescuePenalty(player);
		RitualStore.unlockBell(player.getUuid());
		return true;
	}

	/** 玩家下线时清场。 */
	public static void onDisconnect(ServerPlayerEntity player) {
		Session session = removeSession(player.getUuid());
		if (session == null) {
			return;
		}
		if (session.phase == Phase.CINEMATIC) {
			// 演出中途掉线：按成功算，至少别把已经掷赢的人打回归零
			if (player.getWorld() instanceof ServerWorld world) {
				restoreLamps(world, session);
				releaseCoffin(world, session.coffin);
			}
			try {
				finishSuccess(player, session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 演出中下线收尾失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
			ExistenceOrNothingness.LOGGER.info("[{}] {} 在成功演出里下线，按成功结算",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
			return;
		}
		// 人已经断开：不能改游戏模式、不能生成残影、也不用发消息，
		// 只把代价写进存档，等上线自己看到「存在不稳」。
		if (player.getWorld() instanceof ServerWorld world) {
			restoreLamps(world, session);
			releaseCoffin(world, session.coffin);
		}
		RitualStore.setUnstable(player.getUuid(), System.currentTimeMillis() + UNSTABLE_MS);
		RitualStore.unlockBell(player.getUuid());
		clearRitualEffects(player);
		if (session.phase != Phase.WINDOW) {
			ItemStack bell = BellActions.findBell(player);
			if (!bell.isEmpty()) {
				BellEnergy.set(bell, Math.max(0, BellEnergy.get(bell) - 5));
			}
			zeroRevival(player);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 仪式中下线，按中断处理",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	// ------------------------------------------------------------------
	// 崩溃残留会话：世界级存档 + 上线判中断（docs/异类仪式.md:133）
	// ------------------------------------------------------------------

	/** 摘除内存会话并同步清掉崩溃恢复快照（幂等；快照不存在时不写盘）。 */
	private static Session removeSession(UUID id) {
		Session removed = SESSIONS.remove(id);
		if (id != null) {
			clearSnapshot(id);
		}
		return removed;
	}

	/** 服务器启动：载入残留快照，先做不依赖玩家的方块级收尾（灯笼 / 棺盖）。 */
	private static void onServerStarted(MinecraftServer server) {
		try {
			sessionFile = server.getSavePath(WorldSavePath.ROOT).resolve(SESSION_FILE_NAME);
			loadSnapshots();
			recoverPendingBlocks(server);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式残留会话载入异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 玩家上线：若有该玩家的残留快照，走统一中断收尾并清掉快照。 */
	private static void onPlayerJoin(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		Snapshot snapshot = RECOVERY.get(player.getUuid());
		if (snapshot == null) {
			return;
		}
		Session recovered = snapshot.toSession();
		abortInterrupted(player, recovered, "crash-recovery-join");
	}

	/**
	 * 统一异常中断收尾：WINDOW 守卫与崩溃恢复共用同一套逻辑。
	 *
	 * <p>复用既有清理件 {@link #restoreLamps} / {@link #releaseCoffin} /
	 * {@link #clearRitualEffects} / {@link #zeroRevival}，不另写一套；
	 * <b>不调用 {@link #zero}</b>，因此不会对尸体改旁观、不会在棺位生成残影。
	 * 重复执行幂等：灯笼只回填仍是空气的格、棺盖/占用标记重复设置无副作用、
	 * 不稳时间是覆盖写。
	 */
	private static void abortInterrupted(ServerPlayerEntity player, Session session, String reason) {
		UUID id = player.getUuid();
		boolean settled = false;
		try {
			ServerWorld world = resolveSessionWorld(player, session);
			if (world != null) {
				try {
					restoreLamps(world, session);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 中断收尾恢复灯笼失败",
							ExistenceOrNothingness.MOD_ID, t);
				}
				try {
					// 离线安全版开棺：开盖并清 OCCUPIED，避免「关着 + 占用」把棺永久锁死。
					releaseCoffin(world, session.coffin);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 中断收尾开棺失败",
							ExistenceOrNothingness.MOD_ID, t);
				}
			}
			clearRitualEffects(player);
			RitualStore.unlockBell(id);
			// 按既有中断规则结算：铃魂 -5、四鬼复苏清零、存在不稳 3 天（该扣的照扣）。
			ItemStack bell = BellActions.findBell(player);
			if (!bell.isEmpty()) {
				BellEnergy.set(bell, Math.max(0, BellEnergy.get(bell) - 5));
			}
			zeroRevival(player);
			RitualStore.setUnstable(id, System.currentTimeMillis() + UNSTABLE_MS);
			player.sendMessage(Text.translatable(MSG + ".interrupted").formatted(Formatting.RED), false);
			settled = true;
			ExistenceOrNothingness.LOGGER.info("[{}] {} 仪式异常中断收尾（{}）",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), reason);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式中断收尾异常，保留快照待下次上线重试: {}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
		} finally {
			// 内存会话总是摘除；持久快照仅在结算成功后清除，失败则保留以便幂等重试。
			SESSIONS.remove(id);
			if (settled) {
				clearSnapshot(id);
			}
		}
	}

	/** 优先用快照记录的维度定位世界，找不到再退回玩家当前世界。 */
	private static ServerWorld resolveSessionWorld(ServerPlayerEntity player, Session session) {
		if (session != null && session.dim != null && player.getServer() != null) {
			ServerWorld world = findWorld(player.getServer(), session.dim);
			if (world != null) {
				return world;
			}
		}
		return player.getWorld() instanceof ServerWorld serverWorld ? serverWorld : null;
	}

	private static ServerWorld findWorld(MinecraftServer server, String dim) {
		if (server == null || dim == null) {
			return null;
		}
		for (ServerWorld world : server.getWorlds()) {
			if (dim.equals(world.getRegistryKey().getValue().toString())) {
				return world;
			}
		}
		return null;
	}

	/** 棺位与所有已熄灭灯笼所在区块是否都已加载（避免开服阶段强制加载远处区块）。 */
	private static boolean chunksReady(ServerWorld world, Snapshot snapshot) {
		if (!world.isChunkLoaded(snapshot.coffin.getX() >> 4, snapshot.coffin.getZ() >> 4)) {
			return false;
		}
		for (Snapshot.Lamp lamp : snapshot.lampStates) {
			if (!world.isChunkLoaded(lamp.pos.getX() >> 4, lamp.pos.getZ() >> 4)) {
				return false;
			}
		}
		return true;
	}

	/** 启动 / tick 兜底：对尚未完成方块收尾的残留快照做灯笼复原 + 开棺。 */
	private static void recoverPendingBlocks(MinecraftServer server) {
		if (server == null || RECOVERY.isEmpty()) {
			return;
		}
		for (Snapshot snapshot : RECOVERY.values()) {
			if (snapshot.blocksDone) {
				continue;
			}
			ServerWorld world = findWorld(server, snapshot.dim);
			if (world == null) {
				// 维度世界尚未就绪，等下一次 tick 兜底重试。
				continue;
			}
			if (!chunksReady(world, snapshot)) {
				// 棺位 / 灯笼所在区块未加载：开服阶段不强制加载远处区块，等 tick 或玩家上线加载后再试。
				continue;
			}
			try {
				Session recovered = snapshot.toSession();
				restoreLamps(world, recovered);
				releaseCoffin(world, snapshot.coffin);
				snapshot.blocksDone = true;
				ExistenceOrNothingness.LOGGER.info("[{}] 残留仪式方块收尾完成：{} @ {}",
						ExistenceOrNothingness.MOD_ID, snapshot.uuid, snapshot.coffin);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 残留仪式方块收尾失败，稍后重试：{}",
						ExistenceOrNothingness.MOD_ID, snapshot.uuid, t);
			}
		}
	}

	/** 从世界级 JSON 载入残留快照；坏档隔离、单条坏数据跳过，老档无此键视为无会话。 */
	private static void loadSnapshots() {
		RECOVERY.clear();
		if (sessionFile == null) {
			return;
		}
		JsonObject root;
		try {
			root = JsonFiles.readOrNull(sessionFile);
		} catch (Throwable t) {
			JsonFiles.quarantine(sessionFile);
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式残留会话存档损坏，已隔离：{}",
					ExistenceOrNothingness.MOD_ID, sessionFile, t);
			return;
		}
		if (root == null || !root.has("sessions") || !root.get("sessions").isJsonArray()) {
			return;
		}
		for (JsonElement element : root.getAsJsonArray("sessions")) {
			if (element == null || !element.isJsonObject()) {
				continue;
			}
			try {
				Snapshot snapshot = Snapshot.fromJson(element.getAsJsonObject());
				if (snapshot != null && snapshot.uuid != null && snapshot.coffin != null) {
					RECOVERY.put(snapshot.uuid, snapshot);
				}
			} catch (Throwable ignored) {
				// 单条坏快照跳过，不影响其他玩家
			}
		}
		if (!RECOVERY.isEmpty()) {
			ExistenceOrNothingness.LOGGER.info("[{}] 读到 {} 个未结算的仪式残留会话，上线时按中断收尾",
					ExistenceOrNothingness.MOD_ID, RECOVERY.size());
		}
	}

	/** 把进行中的会话最小快照写入世界级存档（原子写）。 */
	private static void persistSession(Session session) {
		if (session == null || session.uuid == null || session.coffin == null || sessionFile == null) {
			return;
		}
		try {
			RECOVERY.put(session.uuid, Snapshot.fromSession(session));
			saveSnapshots();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式会话快照写入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void saveSnapshots() {
		if (sessionFile == null) {
			return;
		}
		try {
			JsonObject root = new JsonObject();
			JsonArray array = new JsonArray();
			for (Snapshot snapshot : RECOVERY.values()) {
				array.add(snapshot.toJson());
			}
			root.add("sessions", array);
			JsonFiles.writeAtomic(sessionFile, root);
		} catch (Throwable t) {
			// 持久化失败不能反向打断仪式主流程 / 命令调用；下一次状态变更会再试。
			ExistenceOrNothingness.LOGGER.warn("[{}] 仪式会话快照落盘失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 清除某玩家的残留快照并落盘；本就没有时不触发写盘。 */
	private static void clearSnapshot(UUID id) {
		if (id == null) {
			return;
		}
		if (RECOVERY.remove(id) != null) {
			saveSnapshots();
		}
	}

	// ------------------------------------------------------------------
	// 状态
	// ------------------------------------------------------------------

	public enum Phase {
		ARMED, STRIPPING, WINDOW, CINEMATIC
	}

	private static final class Session {
		/** 玩家 uuid，持久化快照与摘除会话用。 */
		UUID uuid;
		Phase phase = Phase.ARMED;
		int ticks;
		BlockPos coffin;
		/** 仪式所在维度 key（如 minecraft:overworld），WINDOW 守卫与崩溃恢复定位世界用。 */
		String dim;
		/** 四盏灵魂灯笼的实际位置（按象限顺序，可能不足四盏）。 */
		final List<BlockPos> lampPos = new ArrayList<>();
		/** 熄灭前的原方块状态，按熄灭顺序追加，用于失败 / 中断时复原。 */
		final List<BlockState> lampState = new ArrayList<>();
		/** 四盏齐 = 90%，否则 30%。 */
		boolean lamps;
		/** 已经响过几声铃 / 灭过几盏灯。 */
		int rings;
		/** 成功演出的 tick。 */
		int cineTicks;
	}

	/**
	 * 崩溃恢复用的最小会话快照：只存中断收尾必需的数据（维度、棺位、已熄灭灯笼的原方块状态、阶段）。
	 *
	 * <p>不存仪式计时——崩溃 / 强杀后一律按文档「上线判中断」收尾，不恢复仪式进度。
	 * 老档没有本文件或没有 {@code sessions} 键时视为无残留会话，天然兼容。
	 */
	private static final class Snapshot {
		UUID uuid;
		String dim = "";
		BlockPos coffin;
		String phase = Phase.STRIPPING.name();
		int rings;
		boolean fourLamps;
		int ticks;
		long ts;
		final List<Lamp> lampStates = new ArrayList<>();
		/** 方块级收尾是否已在启动 / tick 阶段完成（仅本次运行去重，不持久化）。 */
		boolean blocksDone;

		static final class Lamp {
			final BlockPos pos;
			final int raw;

			Lamp(BlockPos pos, int raw) {
				this.pos = pos;
				this.raw = raw;
			}
		}

		static Snapshot fromSession(Session session) {
			Snapshot snapshot = new Snapshot();
			snapshot.uuid = session.uuid;
			snapshot.dim = session.dim == null ? "" : session.dim;
			snapshot.coffin = session.coffin.toImmutable();
			snapshot.phase = session.phase.name();
			snapshot.rings = session.rings;
			snapshot.fourLamps = session.lamps;
			snapshot.ticks = session.ticks;
			snapshot.ts = System.currentTimeMillis();
			int count = Math.min(session.lampPos.size(), session.lampState.size());
			for (int i = 0; i < count; i++) {
				BlockState state = session.lampState.get(i);
				int raw = state == null ? 0 : Block.getRawIdFromState(state);
				snapshot.lampStates.add(new Lamp(session.lampPos.get(i).toImmutable(), raw));
			}
			// 活会话镜像：棺盖 / 灯笼由仪式自身在各退出路径管理，这里标记方块收尾已完成，
			// 让 recoverPendingBlocks 的周期兜底跳过活会话，避免把进行中的仪式当崩溃残留
			// 执行 releaseCoffin（强制开盖 + 清 OCCUPIED）与 restoreLamps（把刚熄灭的灯点亮）。
			// blocksDone 不参与序列化：崩溃重启后 fromJson 得到的残留快照恒为 false，崩溃恢复语义不变。
			snapshot.blocksDone = true;
			return snapshot;
		}

		Session toSession() {
			Session session = new Session();
			session.uuid = this.uuid;
			session.dim = this.dim;
			session.coffin = this.coffin;
			session.phase = parsePhase(this.phase);
			session.rings = this.rings;
			session.lamps = this.fourLamps;
			session.ticks = this.ticks;
			for (Lamp lamp : this.lampStates) {
				session.lampPos.add(lamp.pos);
				BlockState state;
				try {
					state = Block.getStateFromRawId(lamp.raw);
				} catch (Throwable t) {
					state = null;
				}
				if (state == null || state.isAir()) {
					// raw id 失效（版本差异 / 坏数据）时退化为普通灵魂灯笼，至少把灯位填回去。
					state = Blocks.SOUL_LANTERN.getDefaultState();
				}
				session.lampState.add(state);
			}
			return session;
		}

		private static Phase parsePhase(String name) {
			try {
				return Phase.valueOf(name);
			} catch (Throwable t) {
				return Phase.STRIPPING;
			}
		}

		JsonObject toJson() {
			JsonObject obj = new JsonObject();
			obj.addProperty("uuid", uuid.toString());
			obj.addProperty("dim", dim);
			obj.addProperty("coffinX", coffin.getX());
			obj.addProperty("coffinY", coffin.getY());
			obj.addProperty("coffinZ", coffin.getZ());
			obj.addProperty("phase", phase);
			obj.addProperty("rings", rings);
			obj.addProperty("lamps", fourLamps);
			obj.addProperty("ticks", ticks);
			obj.addProperty("ts", ts);
			JsonArray array = new JsonArray();
			for (Lamp lamp : lampStates) {
				JsonObject lampObj = new JsonObject();
				lampObj.addProperty("x", lamp.pos.getX());
				lampObj.addProperty("y", lamp.pos.getY());
				lampObj.addProperty("z", lamp.pos.getZ());
				lampObj.addProperty("raw", lamp.raw);
				array.add(lampObj);
			}
			obj.add("lampStates", array);
			return obj;
		}

		static Snapshot fromJson(JsonObject obj) {
			Snapshot snapshot = new Snapshot();
			snapshot.uuid = UUID.fromString(obj.get("uuid").getAsString());
			snapshot.dim = obj.has("dim") && obj.get("dim").isJsonPrimitive()
					? obj.get("dim").getAsString() : "";
			snapshot.coffin = new BlockPos(
					obj.get("coffinX").getAsInt(),
					obj.get("coffinY").getAsInt(),
					obj.get("coffinZ").getAsInt());
			snapshot.phase = obj.has("phase") ? obj.get("phase").getAsString() : Phase.STRIPPING.name();
			snapshot.rings = obj.has("rings") ? obj.get("rings").getAsInt() : 0;
			snapshot.fourLamps = obj.has("lamps") && obj.get("lamps").getAsBoolean();
			snapshot.ticks = obj.has("ticks") ? obj.get("ticks").getAsInt() : 0;
			snapshot.ts = obj.has("ts") ? obj.get("ts").getAsLong() : 0L;
			if (obj.has("lampStates") && obj.get("lampStates").isJsonArray()) {
				for (JsonElement element : obj.getAsJsonArray("lampStates")) {
					if (element == null || !element.isJsonObject()) {
						continue;
					}
					JsonObject lampObj = element.getAsJsonObject();
					if (!lampObj.has("x") || !lampObj.has("y") || !lampObj.has("z") || !lampObj.has("raw")) {
						continue;
					}
					snapshot.lampStates.add(new Lamp(
							new BlockPos(lampObj.get("x").getAsInt(),
									lampObj.get("y").getAsInt(),
									lampObj.get("z").getAsInt()),
							lampObj.get("raw").getAsInt()));
				}
			}
			return snapshot;
		}
	}
}
