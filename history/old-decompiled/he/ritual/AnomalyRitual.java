package he.ritual;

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
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.class_124;
import net.minecraft.class_1268;
import net.minecraft.class_1269;
import net.minecraft.class_1293;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1934;
import net.minecraft.class_1937;
import net.minecraft.class_2246;
import net.minecraft.class_2248;
import net.minecraft.class_2338;
import net.minecraft.class_2350;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_2680;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_3965;
import net.minecraft.class_4050;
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

	private AnomalyRitual() {
	}

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(AnomalyRitual::onWorldTick);
		ServerTickEvents.END_SERVER_TICK.register(AnomalyEffects::tick);
		UseEntityCallback.EVENT.register(AnomalyRitual::onUseEntity);
		UseBlockCallback.EVENT.register(AnomalyRitual::onUseBlock);
		net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT.register(
				(handler, server) -> {
					try {
						onDisconnect(handler.field_14140);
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
	private static class_1269 onUseBlock(class_1657 player, class_1937 world, class_1268 hand,
										   class_3965 hit) {
		if (world.field_9236 || !(player instanceof class_3222 serverPlayer)) {
			// 客户端一律放行：C2S 包必须先发出去，服务端才有机会拦。
			// 客户端本地那次 onUse 本来就会因为 world.isClient 直接 return SUCCESS，
			// 不会自己把棺盖开了，所以不需要客户端预测。
			return class_1269.field_5811;
		}
		Session session = SESSIONS.get(serverPlayer.method_5667());
		if (session == null || !session.coffin.equals(hit.method_17777())) {
			return class_1269.field_5811;
		}
		if (session.phase == Phase.CINEMATIC) {
			// 演出期间人还在棺里，右键一律吞掉
			return class_1269.field_5812;
		}
		if (serverPlayer.method_5715()) {
			// 潜行右键＝主包的「爬出来」，放行 → 下一 tick 判中断
			return class_1269.field_5811;
		}
		class_1799 main = serverPlayer.method_5998(hand);
		class_1799 bell = main.method_7909() instanceof SoulBellItem ? main
				: BellActions.findBell(serverPlayer);
		if (!bell.method_7960() && bell.method_7909() instanceof SoulBellItem) {
			BellActions.onUse(serverPlayer, bell);
		}
		return class_1269.field_5812;
	}

	// ------------------------------------------------------------------
	// tick
	// ------------------------------------------------------------------

	private static void onWorldTick(class_3218 world) {
		// 第五声压着的鬼到点恢复（每 tick，不分维度）
		he.bell.FifthBell.tick(world);
		for (class_3222 player : world.method_18456()) {
			try {
				tickPlayer(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 仪式 tick 异常：{}",
						ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
			}
		}
	}

	private static void tickPlayer(class_3222 player) {
		Session session = SESSIONS.get(player.method_5667());
		if (session == null) {
			if (player.field_6012 % 10 == 0) {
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

	private static void tryArm(class_3222 player) {
		UUID id = player.method_5667();
		if (RitualStore.isAnomaly(id) || !player.method_5805() || player.method_7325()) {
			return;
		}
		if (!CoffinEffectManager.isPlayerInGhostCoffin(player)) {
			return;
		}
		class_2338 coffin = CoffinEffectManager.getPlayerCoffinPosition(player);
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
		session.coffin = coffin;
		session.phase = Phase.ARMED;
		findFourLamps(player, coffin, session);
		SESSIONS.put(id, session);
		player.method_7353(class_2561.method_43471(MSG + ".armed").method_27692(class_124.field_1064), false);
	}

	private static void tickArmed(class_3222 player, Session session) {
		if (!CoffinEffectManager.isPlayerInGhostCoffin(player)
				|| !player.method_5805() || player.method_7325()) {
			SESSIONS.remove(player.method_5667());
			return;
		}
		session.ticks++;
		if (session.ticks < ARM_TICKS) {
			return;
		}
		session.phase = Phase.STRIPPING;
		session.ticks = 0;
		player.method_7353(class_2561.method_43471(MSG + ".start").method_27692(class_124.field_1064), false);
		if (player.method_37908() instanceof class_3218 world) {
			// 盖合上：接下来三分钟人被关在棺里，只剩四声铃和缝隙里渗进来的黑烟
			setLid(world, session.coffin, false);
			player.method_7353(class_2561.method_43471(MSG + ".armed.hint")
					.method_27692(class_124.field_1080), false);
		}
		// 第一声铃：仪式开场，第一盏灯灭
		ringOnce(player, session);
	}

	// ------------------------------------------------------------------
	// 180 秒
	// ------------------------------------------------------------------

	private static void tickStripping(class_3222 player, Session session) {
		UUID id = player.method_5667();
		if (!player.method_5805()) {
			zero(player, session);
			return;
		}
		// 出棺 / 换维度 / 下线（下线走 onDisconnect）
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
	private static void ringOnce(class_3222 player, Session session) {
		if (session.rings >= RING_PITCH.length) {
			return;
		}
		if (!(player.method_37908() instanceof class_3218 world)) {
			return;
		}
		RitualFx.ring(world, session.coffin, RING_PITCH[session.rings]);
		int index = session.rings;
		session.rings++;
		if (index < session.lampPos.size()) {
			class_2338 lamp = session.lampPos.get(index);
			session.lampState.add(world.method_8320(lamp));
			world.method_8652(lamp, class_2246.field_10124.method_9564(), class_2248.field_31036);
			RitualFx.lanternOut(world, lamp, session.coffin);
		} else {
			RitualFx.voidPulse(world, session.coffin);
		}
		player.method_7353(class_2561.method_43469(MSG + ".ring", index + 1)
				.method_27692(class_124.field_1063), true);
	}

	/** 四阶段的 buff；每 20 tick 刷一次。 */
	private static void applyStage(class_3222 player, Session session) {
		int elapsed = Math.min(session.ticks, STRIP_TICKS - 1);
		int stage = elapsed / STAGE_TICKS;
		int local = elapsed % STAGE_TICKS;
		int level = stageLevel(local);

		switch (stage) {
			case 0 -> SenseState.applyVision(player, level, true);
			case 1 -> {
				SenseState.applyVision(player, 10, true);
				SenseState.applyHearing(player, level, true);
			}
			case 2 -> {
				SenseState.applyVision(player, 10, true);
				SenseState.applyHearing(player, 10, true);
				player.method_6092(new class_1293(
						ModEffects.WUNIAN_THOUGHT_SEVERED, 60, 0, false, false, true));
			}
			default -> {
				SenseState.applyVision(player, 10, true);
				SenseState.applyHearing(player, 10, true);
				player.method_6092(new class_1293(
						ModEffects.WUNIAN_THOUGHT_SEVERED, 60, 0, false, false, true));
				if (player instanceof FormCarrier carrier) {
					carrier.eon$setWuxingForm(Math.min(100, level * 10));
				}
			}
		}
		if (session.ticks % 40 == 0) {
			player.method_7353(class_2561.method_43471(MSG + ".stage." + (stage + 1))
					.method_27692(class_124.field_1063), true);
		}
	}

	private static void enterWindow(class_3222 player, Session session) {
		session.phase = Phase.WINDOW;
		session.ticks = 0;
		if (session.lamps) {
			RitualStore.lockBell(player.method_5667());
		}
		boolean bell = BellActions.hasBell(player);
		player.method_7353(class_2561.method_43471(MSG + ".zero").method_27692(class_124.field_1063), false);
		if (bell) {
			player.method_7353(class_2561.method_43471(MSG + ".window").method_27692(class_124.field_1076), false);
		} else {
			player.method_7353(class_2561.method_43471(MSG + ".no_bell").method_27692(class_124.field_1079), false);
		}
	}

	private static void tickWindow(class_3222 player, Session session) {
		session.ticks++;
		player.method_7353(class_2561.method_43471(MSG + ".window.actionbar")
				.method_27692(class_124.field_1076), true);
		if (session.ticks >= WINDOW_TICKS) {
			zero(player, session);
		}
	}

	// ------------------------------------------------------------------
	// 窗口里右键铃
	// ------------------------------------------------------------------

	/**
	 * 由 {@link BellActions#onUse} 调用。
	 *
	 * @return {@code true} 表示这次右键已经被仪式处理，不要再走铃的正常念头
	 */
	public static boolean onBellUse(class_3222 player, class_1799 stack) {
		Session session = SESSIONS.get(player.method_5667());
		if (session == null) {
			return false;
		}
		if (session.phase != Phase.WINDOW) {
			player.method_7353(class_2561.method_43471(MSG + ".busy").method_27692(class_124.field_1063), true);
			return true;
		}
		// 一次性烧掉全部铃魂（本体的铃魂上限就是 10）
		BellEnergy.set(stack, 0);
		if (player.method_37908() instanceof class_3218 world) {
			RitualFx.playerRing(world, player.method_23317(), player.method_23318() + 1.0, player.method_23321());
		}
		boolean success = player.method_6051().method_43057() < (session.lamps ? 0.9F : 0.3F);
		if (success) {
			beginCinematic(player, session);
		} else {
			zero(player, session);
		}
		return true;
	}

	/** 仪式进行中（含窗口）时，铃的其他功能不可用。 */
	public static boolean isBusy(class_3222 player) {
		return player != null && SESSIONS.containsKey(player.method_5667());
	}

	/**
	 * 仪式当前要求的最低视力损失等级。
	 *
	 * <p>给 {@code WushiSkillController} 用：技能结束时的「恢复成只有被动」
	 * 不能把仪式推进的失明压回去。不在仪式里返回 0。
	 */
	public static int ritualVisionLevel(net.minecraft.class_1657 player) {
		Session session = sessionOf(player);
		if (session == null) {
			return 0;
		}
		int stage = session.ticks / STAGE_TICKS;
		return stage == 0 ? stageLevel(session.ticks % STAGE_TICKS) : 10;
	}

	/** 仪式当前要求的最低听力损失等级；不在仪式里返回 0。 */
	public static int ritualHearingLevel(net.minecraft.class_1657 player) {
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

	private static Session sessionOf(net.minecraft.class_1657 player) {
		if (player == null) {
			return null;
		}
		Session session = SESSIONS.get(player.method_5667());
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
	private static void beginCinematic(class_3222 player, Session session) {
		session.phase = Phase.CINEMATIC;
		session.cineTicks = 0;
		RitualStore.unlockBell(player.method_5667());
		clearRitualEffects(player);
		player.method_7353(class_2561.method_43471(MSG + ".fifth").method_27692(class_124.field_1076), false);
		ScreenEffectS2CPacket.sendGlitch(player);
		if (player.method_37908() instanceof class_3218 world) {
			// 第五声的余韵还在，棺盖先合上：接下来那一下会把它从里面撞开
			setLid(world, session.coffin, false);
		}
	}

	private static void tickCinematic(class_3222 player, Session session) {
		if (!(player.method_37908() instanceof class_3218 world)) {
			SESSIONS.remove(player.method_5667());
			return;
		}
		if (!player.method_5805()) {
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
				world.method_43128(null, session.coffin.method_10263() + 0.5, session.coffin.method_10264() + 0.5,
						session.coffin.method_10260() + 0.5, class_3417.field_38068,
						class_3419.field_15251, 1.2f, 0.7f);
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
			player.method_18380(class_4050.field_18079);
		}
		if (t == CINEMATIC_DONE) {
			player.method_18380(class_4050.field_18076);
			restoreLamps(world, session);
			finishSuccess(player, session);
		}
		if (t > CINEMATIC_TICKS) {
			SESSIONS.remove(player.method_5667());
		}
	}

	/** 演出收尾：真正成为异类。 */
	private static void finishSuccess(class_3222 player, Session session) {
		SESSIONS.remove(player.method_5667());
		RitualStore.unlockBell(player.method_5667());
		clearRitualEffects(player);

		unlockGhostSlots(player);
		if (!AdvancementManager.hasAdvancement(player, "smfs:become_aberration")) {
			AdvancementManager.unlockAdvancement(player, "smfs:become_aberration");
		}
		AberrationPopupS2CPacket.send(player);

		// 异类感官：黑白视觉（NBT 标签）+ 永久 8 级失聪
		SenseState.applyHearing(player, 8, true);
		AnomalyFlag.set(player, true);
		RitualStore.markAnomaly(player.method_5667());

		player.method_7353(class_2561.method_43471(MSG + ".done").method_27692(class_124.field_1064), false);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 通过四无仪式成为异类（灯笼={}，灯灭 {} 盏）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				session.lamps, session.rings);
	}

	/**
	 * 把玩家从棺里放出来，复用主包自己的「潜行右键＝爬出来」。
	 *
	 * <p>不自己写传送：主包那条路径会一并清掉 lying 标记、OCCUPIED 和
	 * {@code CoffinEffectManager} 里的记录，少清一个后面右键棺材就会错乱。
	 */
	private static void ejectFromCoffin(class_3218 world, class_3222 player, Session session) {
		class_2680 state = world.method_8320(session.coffin);
		if (!(state.method_26204() instanceof GhostCoffinBlock)) {
			// 棺被拆了：至少把人从躺姿里放出来
			CoffinEffectManager.removePlayerFromCoffin(player);
			player.method_18380(class_4050.field_18076);
			return;
		}
		boolean sneaking = player.method_5715();
		player.method_5660(true);
		try {
			state.method_26174(world, player, class_1268.field_5808,
					new class_3965(class_243.method_24953(session.coffin), class_2350.field_11036,
							session.coffin, false));
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 从黑棺里出来失败，手动传送",
					ExistenceOrNothingness.MOD_ID, t);
			CoffinEffectManager.removePlayerFromCoffin(player);
			player.method_14251(world, session.coffin.method_10263() + 0.5, session.coffin.method_10264() + 1.0,
					session.coffin.method_10260() + 2.5, player.method_36454(), 0.0f);
		} finally {
			player.method_5660(sneaking);
		}
	}

	private static void interrupt(class_3222 player, Session session) {
		SESSIONS.remove(player.method_5667());
		if (player.method_37908() instanceof class_3218 world) {
			restoreLamps(world, session);
			// 人已经自己爬出来了，把盖留开，仪式被打断的棺材看起来是开着的
			setLid(world, session.coffin, true);
		}
		clearRitualEffects(player);
		RitualStore.unlockBell(player.method_5667());

		class_1799 bell = BellActions.findBell(player);
		if (!bell.method_7960()) {
			BellEnergy.set(bell, Math.max(0, BellEnergy.get(bell) - 5));
		}
		zeroRevival(player);
		RitualStore.setUnstable(player.method_5667(), System.currentTimeMillis() + UNSTABLE_MS);
		player.method_7353(class_2561.method_43471(MSG + ".interrupted").method_27692(class_124.field_1061), false);
	}

	private static void zero(class_3222 player, Session session) {
		SESSIONS.remove(player.method_5667());
		clearRitualEffects(player);
		RitualStore.setUnstable(player.method_5667(), System.currentTimeMillis() + UNSTABLE_MS);
		RitualStore.lockBell(player.method_5667());

		if (player.method_37908() instanceof class_3218 world) {
			// 先把人从棺材里挪出来：旁观状态卡在方块内部会看不见也听不见
			class_2338 coffin = session.coffin;
			restoreLamps(world, session);
			// 归零前最后一口黑烟：连着棺材一起吞掉
			RitualFx.voidPulse(world, coffin);
			RitualFx.vortex(world, coffin, 0);
			world.method_43128(null, coffin.method_10263() + 0.5, coffin.method_10264() + 0.5, coffin.method_10260() + 0.5,
					class_3417.field_14608, class_3419.field_15251, 0.9f, 0.5f);
			if (player.method_6113()) {
				player.method_18400();
			}
			// 走主包原生 eject：一并清掉 OCCUPIED / lying / CoffinEffectManager
			ejectFromCoffin(world, player, session);
			player.method_18380(class_4050.field_18076);
			// 失败后把盖留开，别把棺材锁死在「关着 + 占用」的状态
			setLid(world, coffin, true);
			spawnEcho(player, world);
		}
		player.method_7353(class_2561.method_43471(MSG + ".zero.permanent").method_27692(class_124.field_1063), false);
		player.method_7336(class_1934.field_9219);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的存在归零（灯笼={}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), session.lamps);
	}

	/** 归零后留下的残影：一比一复刻本尊，站在原地。 */
	private static void spawnEcho(class_3222 player, class_3218 world) {
		EchoEntity echo = ModEntities.ECHO.method_5883(world);
		if (echo == null) {
			return;
		}
		echo.setTargetPlayer(player.method_5667(), player.method_7334().getName());
		echo.copyEquipmentFrom(player);
		echo.method_5660(player.method_5715());
		echo.method_18380(player.method_18376());
		echo.method_36456(player.method_36454());
		echo.method_5847(player.method_5791());
		echo.field_6283 = player.field_6283;
		echo.method_36457(player.method_36455());
		echo.method_5875(true);
		echo.method_5971();
		echo.method_5665(class_2561.method_43470("§d" + player.method_7334().getName()
				+ " §7的存在残影"));
		echo.method_5880(true);
		echo.method_5808(player.method_23317(), player.method_23318(), player.method_23321(),
				player.method_36454(), player.method_36455());
		echo.method_6033(echo.method_6063());
		if (!world.method_8649(echo)) {
			echo.method_31472();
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
	private static class_1269 onUseEntity(net.minecraft.class_1657 player,
										   net.minecraft.class_1937 world,
										   net.minecraft.class_1268 hand,
										   net.minecraft.class_1297 entity,
										   net.minecraft.class_3966 hit) {
		if (world.field_9236 || !(entity instanceof EchoEntity echo)) {
			return class_1269.field_5811;
		}
		if (!(player.method_5998(hand).method_7909() instanceof SoulBellItem)) {
			return class_1269.field_5811;
		}
		UUID target = echo.getTargetUuid();
		if (target == null || player.method_5682() == null) {
			return class_1269.field_5811;
		}
		class_3222 spectator = player.method_5682().method_3760().method_14602(target);
		if (spectator == null || !spectator.method_7325()) {
			return class_1269.field_5811;
		}
		rescue(spectator, echo);
		return class_1269.field_5812;
	}

	private static void rescue(class_3222 player, EchoEntity echo) {
		player.method_7336(class_1934.field_9215);
		if (echo.method_37908() instanceof class_3218 world) {
			player.method_14251(world, echo.method_23317(), echo.method_23318(), echo.method_23321(),
					echo.method_36454(), echo.method_36455());
		}
		BellSnapshot.applyRescuePenalty(player);
		echo.method_31472();
		RitualStore.unlockBell(player.method_5667());
		player.method_7353(class_2561.method_43471(MSG + ".rescue").method_27692(class_124.field_1076), false);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 被铃从残影拉回，面板 ×0.8",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	private static void clearRitualEffects(class_3222 player) {
		SenseState.clearVision(player);
		SenseState.clearHearing(player);
		player.method_6016(ModEffects.WUNIAN_THOUGHT_SEVERED);
		if (player instanceof FormCarrier carrier) {
			carrier.eon$setWuxingForm(0);
		}
	}

	/** 四鬼各到「等级 10」或「复苏满」。 */
	private static boolean fourGhostsReady(class_3222 player) {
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

	private static boolean readyInAnySlot(TameableItemAPI api, class_3222 player,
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
	private static void zeroRevival(class_3222 player) {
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
	private static void unlockGhostSlots(class_3222 player) {
		try {
			net.minecraft.class_2487 data =
					com.xie.smfs.common.events.PlayerEvents.getCachedData(player);
			net.minecraft.class_2487 slots = data.method_10562("GhostSlots");
			for (String key : new String[]{"Slot0", "Slot3"}) {
				if (!slots.method_10545(key)) {
					continue;
				}
				net.minecraft.class_2487 slot = slots.method_10562(key);
				slot.method_10556("unlocked", true);
				slots.method_10566(key, slot);
			}
			data.method_10566("GhostSlots", slots);
			com.xie.smfs.common.events.PlayerEvents.setSpiritAttributes(player, data);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 解锁 0/3 号鬼槽失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 棺材必须是空的：没有存鬼、没有被标过鬼类型。 */
	private static boolean isEmptyCoffin(class_3222 player, class_2338 pos) {
		if (!(player.method_37908().method_8321(pos) instanceof GhostCoffinBlockEntity coffin)) {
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
	private static void findFourLamps(class_3222 player, class_2338 center, Session session) {
		var world = player.method_37908();
		session.lampPos.clear();
		session.lampState.clear();
		// 按象限 0..3 的顺序找，熄灭和光柱就按这个顺序走
		for (int quadrant = 0; quadrant < 4; quadrant++) {
			class_2338 found = null;
			for (int dx = -LAMP_RADIUS; dx <= LAMP_RADIUS && found == null; dx++) {
				for (int dz = -LAMP_RADIUS; dz <= LAMP_RADIUS && found == null; dz++) {
					if (dx == 0 && dz == 0) {
						continue;
					}
					if ((dx > 0 ? 1 : 0) + (dz > 0 ? 2 : 0) != quadrant) {
						continue;
					}
					for (int dy = -LAMP_VERTICAL; dy <= LAMP_VERTICAL; dy++) {
						class_2338 pos = center.method_10069(dx, dy, dz);
						if (world.method_8320(pos).method_27852(class_2246.field_22110)) {
							found = pos.method_10062();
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
	private static void restoreLamps(class_3218 world, Session session) {
		for (int i = 0; i < session.lampState.size() && i < session.lampPos.size(); i++) {
			class_2338 pos = session.lampPos.get(i);
			class_2680 saved = session.lampState.get(i);
			if (pos == null || saved == null) {
				continue;
			}
			// 只复原「还是空的」那一格，别人后来放了东西就不动它
			if (world.method_8320(pos).method_26215()) {
				world.method_8652(pos, saved, class_2248.field_31036);
			}
		}
		session.lampState.clear();
	}

	/** 开 / 关棺盖；不是黑棺就静默返回。 */
	private static void setLid(class_3218 world, class_2338 pos, boolean open) {
		class_2680 state = world.method_8320(pos);
		if (!(state.method_26204() instanceof GhostCoffinBlock)) {
			return;
		}
		if (state.method_11654(GhostCoffinBlock.OPEN) == open) {
			return;
		}
		world.method_8652(pos, state.method_11657(GhostCoffinBlock.OPEN, open), class_2248.field_31036);
		world.method_43128(null, pos.method_10263() + 0.5, pos.method_10264() + 0.5, pos.method_10260() + 0.5,
				open ? class_3417.field_14567 : class_3417.field_14819,
				class_3419.field_15245, 1.2f, 0.5f);
	}

	/**
	 * 把棺材「解锁」：盖子打开、占用标记清掉。
	 *
	 * <p>玩家下线时人不在服务器里，主包那条 eject 走不了；不清掉的话再上线会看到
	 * 一口「关着 + 占用」的棺材——按主包的逻辑，关着就不能躺，占用也不能躺。
	 */
	private static void releaseCoffin(class_3218 world, class_2338 pos) {
		class_2680 state = world.method_8320(pos);
		if (!(state.method_26204() instanceof GhostCoffinBlock)) {
			return;
		}
		world.method_8652(pos, state.method_11657(GhostCoffinBlock.OPEN, true)
				.method_11657(GhostCoffinBlock.OCCUPIED, false), class_2248.field_31036);
	}

	/** 调试用的一行状态。 */
	public static String describe(class_3222 player) {
		UUID id = player.method_5667();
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
				? String.format("%.1f 小时", unstable / 3_600_000.0) : "无")
				+ (AnomalyEffects.isAnomaly(player)
				? " | " + AnomalyPhase.describe(player
				) : "");
	}

	/** 调试：把仪式相关的所有标记清干净。 */
	public static void reset(class_3222 player) {
		Session session = SESSIONS.remove(player.method_5667());
		if (session != null && player.method_37908() instanceof class_3218 world) {
			restoreLamps(world, session);
			// 仪式中途被 reset：盖子是被我们关上的，这里开回去
			setLid(world, session.coffin, true);
			CoffinEffectManager.removePlayerFromCoffin(player);
			player.method_18380(class_4050.field_18076);
		}
		RitualStore.clearAnomaly(player.method_5667());
		RitualStore.clearUnstable(player.method_5667());
		RitualStore.unlockBell(player.method_5667());
		clearRitualEffects(player);
		AnomalyFlag.set(player, false);
		player.method_6016(ModEffects.ANOMALY_VISION);
	}

	/** 调试：把 180 秒直接跳到最后 1 tick，下一 tick 进窗口。 */
	public static boolean skipToWindow(class_3222 player) {
		Session session = SESSIONS.get(player.method_5667());
		if (session == null || session.phase != Phase.STRIPPING) {
			return false;
		}
		session.ticks = STRIP_TICKS - 1;
		return true;
	}

	/** 调试：不管掷骰，直接进成功演出。 */
	public static boolean forceCinematic(class_3222 player) {
		Session session = SESSIONS.get(player.method_5667());
		if (session == null || session.phase == Phase.CINEMATIC) {
			return false;
		}
		beginCinematic(player, session);
		return true;
	}

	/** 管理员用：把旁观中的归零者直接拉回。 */
	public static boolean forceRescue(class_3222 player) {
		if (!player.method_7325()) {
			return false;
		}
		player.method_7336(class_1934.field_9215);
		BellSnapshot.applyRescuePenalty(player);
		RitualStore.unlockBell(player.method_5667());
		return true;
	}

	/** 玩家下线时清场。 */
	public static void onDisconnect(class_3222 player) {
		Session session = SESSIONS.remove(player.method_5667());
		if (session == null) {
			return;
		}
		if (session.phase == Phase.CINEMATIC) {
			// 演出中途掉线：按成功算，至少别把已经掷赢的人打回归零
			if (player.method_37908() instanceof class_3218 world) {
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
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
			return;
		}
		// 人已经断开：不能改游戏模式、不能生成残影、也不用发消息，
		// 只把代价写进存档，等上线自己看到「存在不稳」。
		if (player.method_37908() instanceof class_3218 world) {
			restoreLamps(world, session);
			releaseCoffin(world, session.coffin);
		}
		RitualStore.setUnstable(player.method_5667(), System.currentTimeMillis() + UNSTABLE_MS);
		RitualStore.unlockBell(player.method_5667());
		clearRitualEffects(player);
		if (session.phase != Phase.WINDOW) {
			class_1799 bell = BellActions.findBell(player);
			if (!bell.method_7960()) {
				BellEnergy.set(bell, Math.max(0, BellEnergy.get(bell) - 5));
			}
			zeroRevival(player);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 仪式中下线，按中断处理",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
	}

	// ------------------------------------------------------------------
	// 状态
	// ------------------------------------------------------------------

	public enum Phase {
		ARMED, STRIPPING, WINDOW, CINEMATIC
	}

	private static final class Session {
		Phase phase = Phase.ARMED;
		int ticks;
		class_2338 coffin;
		/** 四盏灵魂灯笼的实际位置（按象限顺序，可能不足四盏）。 */
		final List<class_2338> lampPos = new ArrayList<>();
		/** 熄灭前的原方块状态，按熄灭顺序追加，用于失败 / 中断时复原。 */
		final List<class_2680> lampState = new ArrayList<>();
		/** 四盏齐 = 90%，否则 30%。 */
		boolean lamps;
		/** 已经响过几声铃 / 灭过几盏灯。 */
		int rings;
		/** 成功演出的 tick。 */
		int cineTicks;
	}
}
