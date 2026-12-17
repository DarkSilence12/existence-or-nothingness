package he.bell;

import com.google.gson.JsonObject;
import com.xie.smfs.common.events.PlayerEvents;
import he.ExistenceOrNothingness;
import he.player.DeathCompat;
import he.player.DeathKeep;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1282;
import net.minecraft.class_1293;
import net.minecraft.class_1297;
import net.minecraft.class_1309;
import net.minecraft.class_1542;
import net.minecraft.class_1661;
import net.minecraft.class_1799;
import net.minecraft.class_1934;
import net.minecraft.class_2398;
import net.minecraft.class_2561;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 「身体」—— 用灵魂为锚点，招回巅峰时期的自己。
 *
 * <h2>主动触发</h2>
 * 念头切到「身体」后右键：扣 3 点铃魂，记录「原状」，应用提前记录好的巅峰快照，
 * 持续 5 分钟；5 分钟后回到原状，并进入 4 分钟虚弱
 * （灵异强度上限、当前值、灵异伤害三样 ×0.5）。
 *
 * <h2>死亡触发</h2>
 * 死亡瞬间如果巅峰可用，取消死亡、留 1 点生命并进入 5 分钟巅峰。
 * 效果期间死亡：先把原背包还原，再按正常死亡处理，巅峰物品不会掉落。
 *
 * <h2>旁观救援</h2>
 * 绑定主人处于旁观状态、连续 4 分钟没有任何动作 → 提示「你感觉自己的意识越来越混沌了」；
 * 再 1 分钟仍无动作 → 清掉致幻效果、切回生存、按巅峰面板恢复，并永久打上
 * 「面板七项 ×0.9」的标记。一个存档一个玩家只能触发一次。
 *
 * <h2>冷却</h2>
 * 4:59，从触发开始算；效果结束（5:00）时冷却已经好了，所以结束后可以立刻再用，
 * 这是主人刻意设置的。虚弱期间再触发，虚弱不会消失，新巅峰仍然减半。
 *
 * @author 长河
 * @license MIT
 */
public final class BellBody {

	/** 触发身体消耗的铃魂。 */
	public static final int ENERGY_COST = 3;
	/** 巅峰持续 5 分钟。 */
	public static final long DURATION_MS = 300_000L;
	/** 冷却 4:59，从触发算。 */
	public static final long COOLDOWN_MS = 299_000L;
	/** 效果结束后的虚弱时长。 */
	public static final long WEAK_MS = 240_000L;
	/** 旁观多久无动作给提示。 */
	private static final long SPECTATOR_IDLE_MS = 240_000L;
	/** 提示后再等多久执行救援。 */
	private static final long SPECTATOR_WARN_MS = 60_000L;

	private static final String MSG = "msg.existence_or_nothingness.bell.body";
	private static final String SPECTATOR_MSG = "msg.existence_or_nothingness.bell.spectator";

	/** 旁观玩家的「无动作」计时。 */
	private static final Map<UUID, Idle> IDLE = new HashMap<>();

	/** 正在结束中，防止 ALLOW_DEATH / tick 重入。 */
	private static final Map<UUID, Boolean> ENDING = new HashMap<>();

	/**
	 * 死亡触发救回后的余波窗口。
	 *
	 * <p>本体的秒杀是「{@code setHealth(0)} → {@code onDeath} → 再补一发
	 * {@code damage(MAX)}」，自救发生在 {@code onDeath} 上，后面那发必杀伤害
	 * 还会再来一次；窗口内把这次余波算成同一发伤害，不再判死。
	 */
	private static final long RESCUE_GRACE_MS = 1200L;
	/** 救回时间：uuid -> 毫秒。 */
	private static final Map<UUID, Long> RESCUED_AT = new HashMap<>();
	/** 救回时的血量，余波里被写成 0 时按这个还原。 */
	private static final Map<UUID, Float> RESCUED_HEALTH = new HashMap<>();

	private BellBody() {
	}

	public static void init() {
		ServerLivingEntityEvents.ALLOW_DEATH.register(BellBody::onAllowDeath);
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			MinecraftServer server = newPlayer == null ? null : newPlayer.method_5682();
			if (server != null) {
				// 等重生数据复制完再重算，避免被本体的 COPY_FROM 覆盖
				server.execute(() -> reapplyWeakness(newPlayer));
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.field_14140));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				onDisconnect(handler.field_14140));
		ServerLifecycleEvents.SERVER_STOPPING.register(BellBody::onStopping);
		ServerTickEvents.END_SERVER_TICK.register(BellBody::tick);
	}

	// ------------------------------------------------------------------
	// 记录巅峰
	// ------------------------------------------------------------------

	public static boolean recordPeak(class_3222 player) {
		if (player == null) {
			return false;
		}
		if (!SoulBellState.isOwner(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.not_owner"), true);
			return false;
		}
		if (player.method_7325() || !player.method_5805()) {
			player.method_7353(class_2561.method_43471(MSG + ".cannot_record"), true);
			return false;
		}
		class_1799 bell = BellActions.findBell(player);
		if (bell.method_7960()) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.hold_in_main_hand"), true);
			return false;
		}
		if (SoulBellState.bodyActive(player.method_5667()) != null) {
			player.method_7353(class_2561.method_43471(MSG + ".record_active"), true);
			return false;
		}
		String data = BellSnapshot.encode(player);
		if (data == null) {
			player.method_7353(class_2561.method_43471(MSG + ".failed"), true);
			return false;
		}
		boolean ten = SoulBellState.tenPercent(player.method_5667());
		SoulBellState.putPeak(player.method_5667(), data, ten, player.method_5477().getString());
		mirror(player, bell);
		float spirit = BellEnergy.currentSpirit(player);
		player.method_7353(class_2561.method_43469(MSG + ".recorded",
				Math.round(player.method_6032()), Math.round(spirit)), true);
		List<String> recordedEffects = BellSnapshot.effectNames(data);
		List<String> recordedCurses = BellSnapshot.curseNames(data);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 记录巅峰：效果 {} 条 {}；诅咒 {} 条 {}",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				recordedEffects.size(), recordedEffects,
				recordedCurses.size(), recordedCurses);
		ring(player, 1.45F);
		return true;
	}

	// ------------------------------------------------------------------
	// 触发
	// ------------------------------------------------------------------

	/** 普通右键触发。 */
	public static boolean trigger(class_3222 player, class_1799 stack) {
		return triggerInternal(player, stack, false, false);
	}

	/**
	 * @param death     死亡触发（先留 1 血再快照原状）
	 * @param quietFail 死亡触发失败时不刷屏
	 */
	private static boolean triggerInternal(class_3222 player, class_1799 stack,
										   boolean death, boolean quietFail) {
		if (player == null || stack == null || stack.method_7960()) {
			return false;
		}
		if (player.method_7325()) {
			if (!quietFail) {
				player.method_7353(class_2561.method_43471(MSG + ".spectator"), true);
			}
			return false;
		}
		UUID id = player.method_5667();
		if (!SoulBellState.isOwner(player)) {
			if (!quietFail) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.bell.not_owner"), true);
			}
			return false;
		}
		if (SoulBellState.bodyActive(id) != null) {
			if (!quietFail) {
				player.method_7353(class_2561.method_43471(MSG + ".already"), true);
			}
			return false;
		}
		String peak = SoulBellState.peakData(id);
		if (peak == null) {
			if (!quietFail) {
				player.method_7353(class_2561.method_43471(MSG + ".no_peak"), true);
			}
			return false;
		}
		long cooldown = BellCooldowns.remaining(player, BellCooldowns.BODY);
		if (cooldown > 0L) {
			if (!quietFail) {
				player.method_7353(class_2561.method_43469(MSG + ".cooldown",
						BellCooldowns.format(cooldown)), true);
			}
			return false;
		}
		if (BellEnergy.get(stack) < ENERGY_COST) {
			if (!quietFail) {
				player.method_7353(class_2561.method_43469(MSG + ".no_energy",
						ENERGY_COST), true);
			}
			return false;
		}
		if (!BellSnapshot.canDecode(peak)) {
			SoulBellState.removePeak(id);
			if (!quietFail) {
				player.method_7353(class_2561.method_43471(MSG + ".failed"), true);
			}
			return false;
		}

		// 死亡触发：先留 1 血，这样「原状」在 5 分钟后是活着的 1 血
		if (death) {
			player.method_6033(1.0F);
		}
		String original = BellSnapshot.encode(player);
		if (original == null) {
			if (!quietFail) {
				player.method_7353(class_2561.method_43471(MSG + ".failed"), true);
			}
			return false;
		}
		int bellSlot = BellSnapshot.findBellSlot(player);
		if (bellSlot < 0) {
			bellSlot = player.method_31548().field_7545;
		}
		class_1799 liveBell = stack.method_7972();
		BellEnergy.consume(liveBell, ENERGY_COST);
		BellCooldowns.set(player, liveBell, BellCooldowns.BODY, COOLDOWN_MS);

		JsonObject weak = SoulBellState.weak(id);
		boolean weakAtStart = weak != null && weak.has("end")
				&& weak.get("end").getAsLong() > System.currentTimeMillis();
		String weakBase = weak != null && weak.has("base")
				? weak.get("base").getAsString() : null;

		// 先把「原状」落盘，再换背包：换完到写盘之间只要抛一次异常，
		// 真背包已经被巅峰虚影盖掉、又没有记录能还原 —— 那就永久丢了。
		JsonObject record = new JsonObject();
		record.addProperty("original", original);
		record.addProperty("peak", peak);
		record.addProperty("end", System.currentTimeMillis() + DURATION_MS);
		record.addProperty("weakAtStart", weakAtStart);
		if (weakBase != null) {
			record.addProperty("weakBase", weakBase);
		}
		record.addProperty("bellSlot", bellSlot);
		record.addProperty("death", death);
		SoulBellState.putBodyActive(id, record);

		if (!BellSnapshot.apply(player, peak, true)) {
			// 背包没换成（快照不完整 / 应用失败）：把刚写的记录撤回，别让下一次重登去还原一份没生效的原状
			SoulBellState.removeBodyActive(id);
			if (!quietFail) {
				player.method_7353(class_2561.method_43471(MSG + ".failed"), true);
			}
			return false;
		}
		placeBell(player, liveBell, bellSlot);
		if (weakAtStart) {
			BellSnapshot.halveSpirit(player);
		}
		mirror(player, liveBell);

		player.method_7353(class_2561.method_43471(death ? MSG + ".death_start" : MSG + ".start"), true);
		ring(player, death ? 0.55F : 0.8F);
		if (death) {
			markRescued(player);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} {} 进入身体召回（巅峰={} 铃魂={}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				death ? "死亡触发" : "主动触发",
				peak.length(), BellEnergy.get(liveBell));
		return true;
	}

	// ------------------------------------------------------------------
	// 结束 / 虚弱
	// ------------------------------------------------------------------

	/**
	 * 结束身体效果：还原原状、保留 5 分钟里新捡的东西、把铃放回原槽，
	 * 然后进入 4 分钟虚弱。
	 */
	public static void endBody(class_3222 player, String messageKey, boolean silent) {
		if (player == null) {
			return;
		}
		UUID id = player.method_5667();
		if (ENDING.put(id, Boolean.TRUE) != null) {
			return;
		}
		try {
			JsonObject record = SoulBellState.bodyActive(id);
			if (record == null) {
				return;
			}
			String original = str(record, "original");
			int bellSlot = (int) longOf(record, "bellSlot", -1L);

			// 崩溃恢复：如果上次已经在还原途中，就不要再把「当前背包」当新物品收集，
			// 否则原背包物品会被当成新捡的再塞一遍。
			boolean resuming = bool(record, "restoring");
			record.addProperty("restoring", true);
			SoulBellState.putBodyActive(id, record);

			class_1799 liveBell = BellActions.findBell(player).method_7972();
			List<class_1799> extras = resuming
					? new ArrayList<>()
					: BellSnapshot.collectExtras(player);
			if (original == null || !BellSnapshot.apply(player, original, false)) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 身体结束时还原原状失败（{}），保留状态等待重试",
						ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
				return;
			}
			if (!liveBell.method_7960()) {
				placeBell(player, liveBell, bellSlot);
			}
			BellSnapshot.insertExtras(player, extras);
			SoulBellState.removeBodyActive(id);
			cleanupPeakEntities(player.method_5682());
			if (!silent && messageKey != null && !messageKey.isEmpty()) {
				player.method_7353(class_2561.method_43471(messageKey), true);
			}
			startWeakness(player, record, silent);
			mirror(player, liveBell);
			if (!silent) {
				ring(player, 0.65F);
			}
			ExistenceOrNothingness.LOGGER.info("[{}] {} 的身体召回结束",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 结束身体召回时抛出异常",
					ExistenceOrNothingness.MOD_ID, t);
		} finally {
			ENDING.remove(id);
		}
	}

	private static void startWeakness(class_3222 player, JsonObject active, boolean silent) {
		UUID id = player.method_5667();
		long now = System.currentTimeMillis();
		JsonObject weak = SoulBellState.weak(id);
		boolean weakActive = weak != null && weak.has("end")
				&& weak.get("end").getAsLong() > now;
		boolean weakAtStart = bool(active, "weakAtStart");

		if (weakActive) {
			// 虚弱还在：如果身体是在虚弱之后开始的，触发时已经把巅峰减半；
			// 如果身体是在虚弱之前开始的，结束时要补一次减半。
			if (!weakAtStart) {
				BellSnapshot.halveSpirit(player);
			}
			if (!silent) {
				player.method_7353(class_2561.method_43469(MSG + ".weak_start",
						BellCooldowns.format(weak.get("end").getAsLong() - now)), true);
			}
			return;
		}

		// 虚弱已经过期，或这是第一次：先得到「未虚弱」的面板，再存底并减半。
		if (weakAtStart) {
			String weakBase = str(active, "weakBase");
			if (weakBase != null) {
				BellSnapshot.applyPanelData(player, weakBase);
			}
		}
		String base = BellSnapshot.encodePanel(player);
		if (base == null) {
			return;
		}
		JsonObject record = new JsonObject();
		record.addProperty("end", now + WEAK_MS);
		record.addProperty("base", base);
		record.addProperty("ten", SoulBellState.tenPercent(id));
		SoulBellState.putWeak(id, record);
		BellSnapshot.halveSpirit(player);
		if (!silent) {
			player.method_7353(class_2561.method_43469(MSG + ".weak_start",
					BellCooldowns.format(WEAK_MS)), true);
		}
	}

	private static void endWeakness(class_3222 player) {
		UUID id = player.method_5667();
		JsonObject record = SoulBellState.weak(id);
		if (record == null) {
			return;
		}
		long end = longOf(record, "end", 0L);
		if (System.currentTimeMillis() < end) {
			return;
		}
		JsonObject active = SoulBellState.bodyActive(id);
		if (active != null) {
			// 虚弱结束但身体还在：把巅峰面板恢复成完整值
			String peak = str(active, "peak");
			if (peak != null) {
				BellSnapshot.applyPanelOnly(player, peak);
			}
		} else {
			String base = str(record, "base");
			if (base != null) {
				BellSnapshot.applyPanelData(player, base);
			}
			// 虚弱期间吃到了永久 10% 标记：底值还没被削过，这里补一次
			if (SoulBellState.tenPercent(id) && !bool(record, "ten")) {
				BellSnapshot.applyTenPercent(player);
			}
		}
		SoulBellState.removeWeak(id);
		player.method_7353(class_2561.method_43471(MSG + ".weak_end"), true);
		mirror(player, BellActions.findBell(player));
	}

	// ------------------------------------------------------------------
	// 死亡
	// ------------------------------------------------------------------

	private static boolean onAllowDeath(class_1309 entity, class_1282 source, float amount) {
		if (!(entity instanceof class_3222 player)) {
			return true;
		}
		// 事件只要触发过，这次死亡就由铃按自己的规则裁决；onDeath 不再兜底重来一次
		DeathCompat.markBellAsked(player);
		if (BellEcho.isInside(player)) {
			// 意识残响里的死亡由 BellEcho 送回，身体不抢这个判定
			return true;
		}
		if (keepRescued(player)) {
			// 刚被铃救回来的那一发（秒杀会在 onDeath 之后再补一发必杀伤害）
			return false;
		}
		UUID id = player.method_5667();
		JsonObject active = SoulBellState.bodyActive(id);
		if (active != null) {
			// 身体效果期间死亡：先把原状（背包/面板/效果）还原，巅峰物品不掉落，
			// 再允许正常死亡。生命保持 0，不要在这里把玩家救回来。
			active.addProperty("restoring", true);
			SoulBellState.putBodyActive(id, active);
			restoreOriginalState(player, active);
			SoulBellState.removeBodyActive(id);
			cleanupPeakEntities(player.method_5682());
			ExistenceOrNothingness.LOGGER.info("[{}] {} 在身体召回期间死亡，已还原原状",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
			return true;
		}
		class_1799 bell = BellActions.findBell(player);
		if (!bell.method_7960() && triggerInternal(player, bell, true, true)) {
			return false;
		}
		// 正常死亡：主人的铃不掉落，进暂存区等重生归还
		if (SoulBellState.isOwner(player)) {
			class_1799 kept = BellActions.takeBell(player);
			if (!kept.method_7960()) {
				SoulBellState.storePending(kept);
			}
		}
		return true;
	}

	/**
	 * 绕过 {@code ALLOW_DEATH} 的死亡兜底。
	 *
	 * <p>本体 26.10.24 的灵异伤害是「取消原版伤害 + 直接写血量」实现的
	 * （{@code PlayerEvents.applySpiritDamageWithPenetration}），秒杀、强制击杀
	 * 更是直接 {@code setHealth(0)} 后调 {@code onDeath}；这些路都不经过
	 * {@code LivingEntity#damage}，Fabric 的 {@code ALLOW_DEATH} 根本不会触发，
	 * 铃的死亡触发也就没机会跑。
	 *
	 * <p>由 {@code ServerPlayerDeathCompatMixin} 在 {@code ServerPlayerEntity#onDeath}
	 * 的 HEAD 调用：只有这次死亡在 {@code ALLOW_DEATH} 里没问过铃时才接手，
	 * 救回来就由调用方取消死亡。规则与正常死亡触发完全一致
	 * （有巅峰 + 冷却好了 + 铃魂 ≥ 3）。
	 *
	 * @return true 表示铃已经救回（调用方必须取消 onDeath）
	 */
	public static boolean guardDeath(class_3222 player) {
		if (player == null) {
			return false;
		}
		if (BellEcho.isInside(player)) {
			return false;
		}
		if (keepRescued(player)) {
			// 同一发秒杀的余波：血量还原，死亡照旧取消
			return true;
		}
		if (DeathCompat.bellAsked(player)) {
			return false;
		}
		DeathCompat.markBellAsked(player);
		if (!SoulBellState.isOwner(player) || player.method_7325()) {
			return false;
		}
		if (SoulBellState.bodyActive(player.method_5667()) != null) {
			// 身体效果期间死亡：按正常死亡处理，巅峰物品不掉落
			return false;
		}
		class_1799 bell = BellActions.findBell(player);
		if (bell.method_7960() || !triggerInternal(player, bell, true, true)) {
			return false;
		}
		// 秒杀编队是「标记 → setHealth(0) → onDeath → 再补一发 damage(MAX)」，
		// 标记不清掉的话后面那发还会走秒杀分支，等于白救
		clearInstantKillMark(player);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 的死亡绕过了 ALLOW_DEATH（秒杀 / 灵异复苏 / 灵异穿透），已在 onDeath 兜底取消",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
		return true;
	}

	/**
	 * 血量被直接写成 0 时的兜底（由 {@code ZeroHealthBellMixin} 在
	 * {@code LivingEntity#setHealth} 返回后调用）。
	 *
	 * <p>本体的灵异伤害穿透最后一步是 {@code setHealth(max(0, 血 - 穿透))}，
	 * 既不触发 {@code ALLOW_DEATH} 也不调 {@code onDeath}，玩家就停在 0 血，
	 * 之后被鬼域附属的「幻觉复活」接手、灵异属性全部清空——铃原先两套钩子
	 * 都摸不到这条。这里在血量落成 0 的那一刻按死亡触发的规则接管。
	 */
	public static void onHealthZero(class_3222 player) {
		try {
			if (player == null || player.method_31481()
					|| player.method_5682() == null
					|| player.method_6032() > 0.0F
					|| player.method_7325()) {
				return;
			}
			if (BellEcho.isInside(player)) {
				return;
			}
			if (keepRescued(player)) {
				// 刚救回来的余波：血量还回去就完事
				return;
			}
			if (DeathKeep.isDying(player) || DeathCompat.wasHandled(player)) {
				// 已经在死亡流程里：交给 onDeath 那套兜底，别重复判定
				return;
			}
			if (SoulBellState.bodyActive(player.method_5667()) != null) {
				// 身体效果期间死亡：按正常死亡处理
				return;
			}
			if (!SoulBellState.isOwner(player)) {
				return;
			}
			class_1799 bell = BellActions.findBell(player);
			if (bell.method_7960() || !triggerInternal(player, bell, true, true)) {
				return;
			}
			ExistenceOrNothingness.LOGGER.info(
					"[{}] {} 的血量被直接写成 0（灵异穿透 / 强制死亡），已在 setHealth 兜底救回",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 0 血兜底异常（{}）",
					ExistenceOrNothingness.MOD_ID,
					player == null ? "?" : player.method_5477().getString(), t);
		}
	}

	/** 记下这次是「铃救回来的」，接下来 1.2 秒内的致命伤害算同一发。 */
	private static void markRescued(class_3222 player) {
		if (player == null) {
			return;
		}
		UUID id = player.method_5667();
		RESCUED_AT.put(id, System.currentTimeMillis());
		RESCUED_HEALTH.put(id, Math.max(1.0F, player.method_6032()));
	}

	/** 这次死亡是不是刚刚被铃救回来（余波窗口内）。 */
	public static boolean wasJustRescued(class_3222 player) {
		if (player == null) {
			return false;
		}
		Long at = RESCUED_AT.get(player.method_5667());
		return at != null && System.currentTimeMillis() - at <= RESCUE_GRACE_MS;
	}

	/** 救回余波窗口里被再次判死：把血还回去，这次不算死亡。 */
	private static boolean keepRescued(class_3222 player) {
		Long at = RESCUED_AT.get(player.method_5667());
		if (at == null || System.currentTimeMillis() - at > RESCUE_GRACE_MS) {
			return false;
		}
		float target = RESCUED_HEALTH.getOrDefault(player.method_5667(), 1.0F);
		if (player.method_6032() < target) {
			player.method_6033(Math.max(1.0F, target));
		}
		return true;
	}

	private static void clearInstantKillMark(class_3222 player) {
		try {
			com.xie.smfs.util.InstantKillUtil.clearKillMark(player);
		} catch (Throwable ignored) {
			// 本体版本没有这个工具类：只靠 onDeath 兜底也已经救回来了
		}
	}

	private static void restoreOriginalState(class_3222 player, JsonObject active) {
		String original = str(active, "original");
		// 先把铃从背包/光标取下来，避免死亡掉落；背包/面板随后整体还原
		class_1799 liveBell = BellActions.takeBell(player);
		if (original != null) {
			BellSnapshot.apply(player, original, false);
		}
		// apply() 会把生命拉回原状（至少 1）；死亡流程里必须保持 0
		player.method_6033(0.0F);
		if (!liveBell.method_7960()) {
			// 铃死亡不掉落：先进暂存区，重生后由 BellActions.tick 归还
			SoulBellState.storePending(liveBell);
		}
	}

	// ------------------------------------------------------------------
	// 旁观救援
	// ------------------------------------------------------------------

	private static void tickSpectator(class_3222 player, long now) {
		UUID id = player.method_5667();
		if (!player.method_7325()
				|| !SoulBellState.isOwner(player)
				|| SoulBellState.spectatorUsed(id)
				|| SoulBellState.peakData(id) == null
				|| !BellActions.hasBell(player)) {
			IDLE.remove(id);
			return;
		}
		Idle idle = IDLE.computeIfAbsent(id, key -> new Idle(player, now));
		if (idle.moved(player)) {
			idle.reset(player, now);
			return;
		}
		if (!idle.warned && now - idle.lastAction >= SPECTATOR_IDLE_MS) {
			idle.warned = true;
			idle.warnAt = now;
			player.method_7353(class_2561.method_43471(SPECTATOR_MSG + ".warn"), false);
		} else if (idle.warned && now - idle.warnAt >= SPECTATOR_WARN_MS) {
			rescue(player);
			IDLE.remove(id);
		}
	}

	private static void rescue(class_3222 player) {
		UUID id = player.method_5667();
		String peak = SoulBellState.peakData(id);
		if (peak == null) {
			return;
		}
		// 先清掉会导致旁观的幻觉类效果，再切回生存
		clearSpectatorEffects(player);
		player.method_7336(class_1934.field_9215);
		if (!BellSnapshot.applyRescue(player, peak)) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 旁观救援恢复巅峰失败（{}）",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
		}
		SoulBellState.markSpectatorUsed(id);
		SoulBellState.markTenPercent(id);
		// 永久标记：当前面板 ×0.9；已经记录过的巅峰也同步 ×0.9
		BellSnapshot.applyTenPercent(player);
		JsonObject peakRecord = SoulBellState.peak(id);
		if (peakRecord != null && peakRecord.has("data")) {
			boolean ten = peakRecord.has("ten") && peakRecord.get("ten").getAsBoolean();
			if (!ten) {
				String scaled = BellSnapshot.scaleSnapshotPanel(
						peakRecord.get("data").getAsString(), 0.9D);
				if (scaled != null) {
					SoulBellState.putPeak(id, scaled, true, SoulBellState.ownerName());
				}
			}
		}
		mirror(player, BellActions.findBell(player));
		player.method_7353(class_2561.method_43471(SPECTATOR_MSG + ".rescue"), false);
		ring(player, 0.5F);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 触发旁观救援，面板永久 ×0.9",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
	}

	private static void clearSpectatorEffects(class_3222 player) {
		for (class_1293 instance : new ArrayList<>(player.method_6026())) {
			class_2960 effectId = class_7923.field_41174.method_10221(instance.method_5579());
			if (effectId == null || !"smfs".equals(effectId.method_12836())) {
				continue;
			}
			String path = effectId.method_12832();
			if (path.contains("illusion") || path.contains("spectator") || path.contains("dream")) {
				player.method_6016(instance.method_5579());
			}
		}
	}

	// ------------------------------------------------------------------
	// tick / 上下线
	// ------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (server.method_3780() % 20 != 0) {
			return;
		}
		long now = System.currentTimeMillis();
		if (!RESCUED_AT.isEmpty()) {
			RESCUED_AT.entrySet().removeIf(entry -> now - entry.getValue() > RESCUE_GRACE_MS);
		}
		if (!RESCUED_HEALTH.isEmpty()) {
			RESCUED_HEALTH.keySet().removeIf(id -> !RESCUED_AT.containsKey(id));
		}
		for (class_3222 player : server.method_3760().method_14571()) {
			try {
				JsonObject active = SoulBellState.bodyActive(player.method_5667());
				if (active != null && now >= longOf(active, "end", Long.MAX_VALUE)) {
					endBody(player, MSG + ".end", false);
				}
				JsonObject weak = SoulBellState.weak(player.method_5667());
				if (weak != null && now >= longOf(weak, "end", Long.MAX_VALUE)) {
					endWeakness(player);
				}
				tickSpectator(player, now);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 身体 tick 异常（{}）",
						ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
			}
		}
	}

	private static void onJoin(class_3222 player) {
		if (player == null) {
			return;
		}
		UUID id = player.method_5667();
		IDLE.remove(id);
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return;
		}
		// 登录数据 / 本体面板同步完成后再处理，避免被 JOIN 事件里的重算覆盖
		server.execute(() -> {
			if (player.method_31481()) {
				return;
			}
			if (SoulBellState.bodyActive(id) != null) {
				// 服务器崩溃/强退后留下的巅峰状态：登录下一 tick 还原
				endBody(player, MSG + ".returned", false);
			} else {
				// 下线时处于虚弱：本体登录重算会把面板拉满，这里重新压回去
				reapplyWeakness(player);
			}
		});
	}

	/** 登录 / 重生后把仍在生效的虚弱重新压回面板。 */
	private static void reapplyWeakness(class_3222 player) {
		if (player == null || player.method_31481()) {
			return;
		}
		JsonObject weak = SoulBellState.weak(player.method_5667());
		if (weak == null || System.currentTimeMillis() >= longOf(weak, "end", Long.MAX_VALUE)) {
			return;
		}
		try {
			// 重算后由 PlayerEventsTenPercentMixin 统一处理 10% 和虚弱
			PlayerEvents.recalculateAllSpiritAttributesFromSlots(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 重新施加虚弱失败（{}）",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
		}
	}

	/** 本体每次重算面板后由 mixin 调用：虚弱期间重新压半。 */
	public static void applyWeaknessIfActive(class_3222 player) {
		if (player == null) {
			return;
		}
		JsonObject weak = SoulBellState.weak(player.method_5667());
		if (weak == null) {
			return;
		}
		if (System.currentTimeMillis() < longOf(weak, "end", 0L)) {
			BellSnapshot.halveSpirit(player);
		}
	}

	private static void onDisconnect(class_3222 player) {
		if (player == null) {
			return;
		}
		IDLE.remove(player.method_5667());
		if (SoulBellState.bodyActive(player.method_5667()) != null) {
			// 下线立即结束并还原，防止离线挂机/复制
			endBody(player, MSG + ".logout", true);
		}
	}

	private static void onStopping(MinecraftServer server) {
		for (class_3222 player : server.method_3760().method_14571()) {
			if (SoulBellState.bodyActive(player.method_5667()) != null) {
				endBody(player, MSG + ".logout", true);
			}
		}
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 玩家当前是否处于身体召回中。 */
	public static boolean isActive(class_3222 player) {
		return player != null && SoulBellState.bodyActive(player.method_5667()) != null;
	}

	/** 调试用：清掉这个玩家的巅峰/身体/虚弱/一次性/10% 状态。 */
	public static void reset(class_3222 player) {
		if (player == null) {
			return;
		}
		UUID id = player.method_5667();
		IDLE.remove(id);
		if (SoulBellState.bodyActive(id) != null) {
			endBody(player, MSG + ".reset", true);
			// 调试兜底：就算还原快照坏了，也要能把这个玩家从「身体」状态里放出来
			SoulBellState.removeBodyActive(id);
		}
		JsonObject weak = SoulBellState.weak(id);
		if (weak != null && weak.has("base")) {
			BellSnapshot.applyPanelData(player, weak.get("base").getAsString());
		}
		SoulBellState.removePeak(id);
		SoulBellState.removeWeak(id);
		SoulBellState.clearSpectatorUsed(id);
		SoulBellState.clearTenPercent(id);
		mirror(player, BellActions.findBell(player));
	}

	/** 把巅峰/身体/虚弱状态镜像到物品 NBT，客户端 tooltip 用。 */
	public static void mirror(class_3222 player, class_1799 stack) {
		if (player == null || stack == null || stack.method_7960()) {
			return;
		}
		var nbt = stack.method_7948();
		JsonObject active = SoulBellState.bodyActive(player.method_5667());
		if (active != null && active.has("end")) {
			nbt.method_10544("BodyEnd", active.get("end").getAsLong());
		} else {
			nbt.method_10551("BodyEnd");
		}
		JsonObject weak = SoulBellState.weak(player.method_5667());
		if (weak != null && weak.has("end")) {
			nbt.method_10544("WeakEnd", weak.get("end").getAsLong());
		} else {
			nbt.method_10551("WeakEnd");
		}
		if (SoulBellState.peakData(player.method_5667()) != null) {
			nbt.method_10556("PeakRecorded", true);
		} else {
			nbt.method_10551("PeakRecorded");
		}
	}

	private static void placeBell(class_3222 player, class_1799 bell, int slot) {
		if (player == null || bell == null || bell.method_7960()) {
			return;
		}
		class_1661 inventory = player.method_31548();
		if (slot < 0 || slot >= inventory.method_5439()) {
			slot = inventory.field_7545;
		}
		inventory.method_5447(slot, bell);
		if (slot < 9) {
			inventory.field_7545 = slot;
		}
	}

	private static void cleanupPeakEntities(MinecraftServer server) {
		if (server == null) {
			return;
		}
		for (class_3218 world : server.method_3738()) {
			for (class_1297 entity : world.method_27909()) {
				if (entity instanceof class_1542 item && BellSnapshot.isPeak(item.method_6983())) {
					item.method_31472();
				}
			}
		}
	}

	private static void ring(class_3222 player, float pitch) {
		if (player == null) {
			return;
		}
		player.method_37908().method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
				class_3417.field_19167, class_3419.field_15248, 0.9F, pitch);
		if (player.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_23114,
					player.method_23317(), player.method_23318() + 1.0, player.method_23321(),
					20, 0.4, 0.7, 0.4, 0.02);
		}
	}

	private static String str(JsonObject object, String key) {
		try {
			return object != null && object.has(key) ? object.get(key).getAsString() : null;
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static boolean bool(JsonObject object, String key) {
		try {
			return object != null && object.has(key) && object.get(key).getAsBoolean();
		} catch (Throwable ignored) {
			return false;
		}
	}

	private static long longOf(JsonObject object, String key, long def) {
		try {
			return object != null && object.has(key) ? object.get(key).getAsLong() : def;
		} catch (Throwable ignored) {
			return def;
		}
	}

	/** 旁观玩家上一次有动作时的位置/视角。 */
	private static final class Idle {
		private double x;
		private double y;
		private double z;
		private float yaw;
		private float pitch;
		private boolean sneaking;
		private long lastAction;
		private boolean warned;
		private long warnAt;

		private Idle(class_3222 player, long now) {
			reset(player, now);
		}

		private void reset(class_3222 player, long now) {
			this.x = player.method_23317();
			this.y = player.method_23318();
			this.z = player.method_23321();
			this.yaw = player.method_36454();
			this.pitch = player.method_36455();
			this.sneaking = player.method_5715();
			this.lastAction = now;
			this.warned = false;
			this.warnAt = 0L;
		}

		private boolean moved(class_3222 player) {
			double dx = player.method_23317() - x;
			double dy = player.method_23318() - y;
			double dz = player.method_23321() - z;
			if (dx * dx + dy * dy + dz * dz > 0.0004D) {
				return true;
			}
			if (Math.abs(player.method_36454() - yaw) > 0.5F
					|| Math.abs(player.method_36455() - pitch) > 0.5F) {
				return true;
			}
			return player.method_5715() != sneaking || player.field_6252;
		}
	}
}
