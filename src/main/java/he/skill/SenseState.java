package he.skill;

import he.entity.EchoEntity;
import he.registry.ModEffects;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * 视力 / 听力的统一状态与判定。
 *
 * <p>本模组只保留两条「感官损失」效果，被动副作用、鬼域技能、野生鬼侵蚀、
 * 仪式和神域五无共用同一条：
 * <ul>
 *   <li>{@link ModEffects#WUSHI_BLINDNESS}：视力损失（玩家 1~10 级）；</li>
 *   <li>{@link ModEffects#WUWEN_DEAFNESS}：听力损失（玩家 1~10 级）。</li>
 * </ul>
 *
 * <h2>十级才算「失去」</h2>
 * 所有判定（无视鬼能不能袭击、无闻鬼能不能打、铃能不能召回）都只认
 * <b>10 级</b>（amplifier 9）。1~9 级只是逐渐变差，仍然算「有视力 / 有听力」。
 * 原版失明、本体失聪药水也在这里归一化：
 * <ul>
 *   <li>原版 {@code blindness} amplifier ≥ 9 → 失去视力；</li>
 *   <li>本体 {@code smfs:deafness} 是二元失聪 → 直接视为失去听力。</li>
 * </ul>
 *
 * <h2>玩家效果统一按来源仲裁（1.20.108）</h2>
 * 玩家身上的失明 / 失聪由多个来源共同决定：驾驭物被动、各玩家鬼域技能、
 * 野生 / 继承鬼实体光环、异类仪式、虚无异类体质、神域五无。每个来源按
 * 「来源键 → 等级」记录在案，有效等级取所有未过期来源的最大值：
 * <ul>
 *   <li><b>10 秒持续</b>：每次写入 {@value #EFFECT_DURATION} tick；</li>
 *   <li><b>5 秒补一次</b>：剩余 ≤ {@value #REFRESH_BELOW} tick 时原地延长，绝不反复先清后加；</li>
 *   <li><b>缺失立即补</b>：每个服务器 tick 轻量巡检，激活来源对应效果被清掉（牛奶 / 死亡 / 外模组）
 *       下一 tick 立刻补回；</li>
 *   <li><b>互不清理</b>：来源停止调用后不会顺手清掉别人的效果，而是等效果按 10 秒自然过期；
 *       只有显式清源（技能关闭 / 移出白名单 / 来源降级）才立即降级或清除。</li>
 * </ul>
 *
 * <h2>玩家 / 生物分开写</h2>
 * 玩家用本模组效果（客户端按等级渲染画面和音量）；
 * 普通生物用原版失明（AI 会真的看不见），不额外挂本模组效果，
 * 避免同一件事在 HUD 上出现两条 buff。
 *
 * @author 长河
 * @license MIT
 */
public final class SenseState {

	/** 感官等级上限。 */
	public static final int MAX_LEVEL = 10;

	/** 判定「失去」的等级；1~9 级仍然算拥有。 */
	public static final int LOST_LEVEL = 10;

	/** 每条效果给 10 秒持续时长。 */
	private static final int EFFECT_DURATION = 200;

	/** 剩余 ≤5 秒时补满（即每 5 秒续一次，不空档、不高频重写）。 */
	private static final int REFRESH_BELOW = 100;

	/** 来源在这些 tick 内刷新过视为「仍在供应」（调用方都是每秒结算）。 */
	private static final int SOURCE_ACTIVE_TICKS = 30;

	/**
	 * 来源过期后条目再保留这么久：用来压住同槽位里更高一级的残留效果，
	 * 避免它被较低的新来源提前降级；超过效果时长 10 秒后条目自然移除。
	 */
	private static final int SOURCE_STALE_TICKS = 240;

	// 来源键（玩家效果按来源仲裁，互不清理）
	public static final String SOURCE_WUSHI_PASSIVE = "wushi_passive";
	public static final String SOURCE_WUSHI_WILD = "wushi_wild";
	public static final String SOURCE_WUSHI_RITUAL = "wushi_ritual";
	public static final String SOURCE_WUSHI_GOD = "wushi_god";
	public static final String SOURCE_WUSHI_SKILL_PREFIX = "wushi_skill:";
	public static final String SOURCE_WUWEN_PASSIVE = "wuwen_passive";
	public static final String SOURCE_WUWEN_WILD = "wuwen_wild";
	public static final String SOURCE_WUWEN_RITUAL = "wuwen_ritual";
	public static final String SOURCE_WUWEN_GOD = "wuwen_god";
	public static final String SOURCE_WUWEN_ANOMALY = "wuwen_anomaly";
	public static final String SOURCE_WUWEN_SKILL_PREFIX = "wuwen_skill:";
	private static final String SOURCE_LEGACY_VISION = "legacy_vision";
	private static final String SOURCE_LEGACY_HEARING = "legacy_hearing";

	private static final Map<UUID, PlayerSenses> STATES = new HashMap<>();

	private SenseState() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(SenseState::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				STATES.remove(handler.player.getUuid());
			}
		});
		ServerLifecycleEvents.SERVER_STARTED.register(server -> STATES.clear());
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> STATES.clear());
	}

	// ------------------------------------------------------------------
	// 判定
	// ------------------------------------------------------------------

	/** 当前视力损失等级（1~10）；0 = 没有损失。 */
	public static int visionLevel(LivingEntity entity) {
		if (entity == null) {
			return 0;
		}
		int level = Math.max(
				effectLevel(entity, ModEffects.WUSHI_BLINDNESS),
				effectLevel(entity, StatusEffects.BLINDNESS));
		return Math.min(MAX_LEVEL, level);
	}

	/** 是否还拥有视力：只有 10 级损失才算失去。 */
	public static boolean hasVision(LivingEntity entity) {
		return entity != null && entity.isAlive() && visionLevel(entity) < LOST_LEVEL;
	}

	/** 当前听力损失等级（1~10）；0 = 没有损失。本体失聪药水按 10 级算。 */
	public static int hearingLevel(LivingEntity entity) {
		if (entity == null) {
			return 0;
		}
		int level = effectLevel(entity, ModEffects.WUWEN_DEAFNESS);
		if (entity.hasStatusEffect(com.xie.smfs.registry.ModEffects.DEAFNESS)) {
			level = Math.max(level, LOST_LEVEL);
		}
		return Math.min(MAX_LEVEL, level);
	}

	/** 是否还拥有听力：只有 10 级损失（或本体失聪 / 主音量 0）才算失去。 */
	public static boolean hasHearing(LivingEntity entity) {
		if (entity == null || !entity.isAlive()) {
			return false;
		}
		if (hearingLevel(entity) >= LOST_LEVEL) {
			return false;
		}
		return !(entity instanceof PlayerEntity player) || !WuwenHearing.isSoundOff(player);
	}

	// ------------------------------------------------------------------
	// 来源写入 / 清除（玩家）
	// ------------------------------------------------------------------

	/** 登记 / 续期一条玩家视力来源，并立刻按所有来源的最大值同步效果。 */
	public static void applyVisionSource(PlayerEntity entity, String source, int level, boolean showIcon) {
		if (!(entity instanceof ServerPlayerEntity player) || source == null) {
			return;
		}
		if (EchoEntity.isMemoryReplay(player) || he.compat.YangJianGuard.isProtected(player)) {
			return;
		}
		if (level <= 0 || he.god.domain.DomainServer.isSanctuaryPlayer(player)
				|| he.ritual.AnomalyEffects.isAnomaly(player)) {
			clearVisionSource(player, source);
			return;
		}
		long now = nowTicks(player);
		PlayerSenses state = STATES.computeIfAbsent(player.getUuid(), k -> new PlayerSenses());
		SourceEntry entry = state.vision.get(source);
		int lv = clampLevel(level);
		boolean changed = entry == null || entry.level != lv || entry.showIcon != showIcon;
		if (entry == null) {
			state.vision.put(source, new SourceEntry(lv, showIcon, now));
		} else {
			entry.level = lv;
			entry.showIcon = showIcon;
			entry.lastSeen = now;
		}
		syncVision(player, state, changed, now,
				he.god.domain.DomainServer.isSanctuaryPlayer(player));
	}

	/** 移除一条玩家视力来源；只剩更低来源时立刻降级，没有来源时立刻清除。 */
	public static void clearVisionSource(PlayerEntity entity, String source) {
		if (!(entity instanceof ServerPlayerEntity player) || source == null) {
			return;
		}
		PlayerSenses state = STATES.get(player.getUuid());
		if (state == null || state.vision.remove(source) == null) {
			return;
		}
		long now = nowTicks(player);
		boolean sanctuary = he.god.domain.DomainServer.isSanctuaryPlayer(player);
		syncVision(player, state, true, now, sanctuary);
		if (state.isEmpty()) {
			STATES.remove(player.getUuid());
		}
	}

	/** 登记 / 续期一条玩家听力来源，并立刻按所有来源的最大值同步效果。 */
	public static void applyHearingSource(PlayerEntity entity, String source, int level, boolean showIcon) {
		if (!(entity instanceof ServerPlayerEntity player) || source == null) {
			return;
		}
		if (EchoEntity.isMemoryReplay(player) || he.compat.YangJianGuard.isProtected(player)) {
			return;
		}
		boolean anomaly = he.ritual.AnomalyEffects.isAnomaly(player);
		boolean sanctuary = he.god.domain.DomainServer.isSanctuaryPlayer(player);
		if (level <= 0
				|| (sanctuary && !SOURCE_WUWEN_ANOMALY.equals(source))
				|| (anomaly && !SOURCE_WUWEN_ANOMALY.equals(source))) {
			clearHearingSource(player, source);
			return;
		}
		long now = nowTicks(player);
		PlayerSenses state = STATES.computeIfAbsent(player.getUuid(), k -> new PlayerSenses());
		SourceEntry entry = state.hearing.get(source);
		int lv = SOURCE_WUWEN_ANOMALY.equals(source) ? 8 : clampLevel(level);
		boolean changed = entry == null || entry.level != lv || entry.showIcon != showIcon;
		if (entry == null) {
			state.hearing.put(source, new SourceEntry(lv, showIcon, now));
		} else {
			entry.level = lv;
			entry.showIcon = showIcon;
			entry.lastSeen = now;
		}
		syncHearing(player, state, changed, now, sanctuary);
	}

	/** 移除一条玩家听力来源；只剩更低来源时立刻降级，没有来源时立刻清除。 */
	public static void clearHearingSource(PlayerEntity entity, String source) {
		if (!(entity instanceof ServerPlayerEntity player) || source == null) {
			return;
		}
		PlayerSenses state = STATES.get(player.getUuid());
		if (state == null || state.hearing.remove(source) == null) {
			return;
		}
		long now = nowTicks(player);
		boolean sanctuary = he.god.domain.DomainServer.isSanctuaryPlayer(player);
		syncHearing(player, state, true, now, sanctuary);
		if (state.isEmpty()) {
			STATES.remove(player.getUuid());
		}
	}

	// ------------------------------------------------------------------
	// 写入（旧接口 / 非玩家 / 显式整体清除）
	// ------------------------------------------------------------------

	/** 写视力损失：玩家走来源仲裁，普通生物写原版失明。 */
	public static void applyVision(LivingEntity entity, int level, boolean showIcon) {
		if (entity == null) {
			return;
		}
		int lv = clampLevel(level);
		if (entity instanceof PlayerEntity player) {
			applyVisionSource(player, SOURCE_LEGACY_VISION, lv, showIcon);
			return;
		}
		if (EchoEntity.isMemoryReplay(entity) || he.compat.YangJianGuard.isProtected(entity)) {
			return;
		}
		// 普通生物没有 HUD，原版失明才会让 AI 真的看不见
		writeEffect(entity, StatusEffects.BLINDNESS, lv, false);
	}

	/** 清掉本模组写入的视力损失；玩家会同时清掉全部视力来源。 */
	public static void clearVision(LivingEntity entity) {
		if (entity == null) {
			return;
		}
		if (entity instanceof ServerPlayerEntity player) {
			PlayerSenses state = STATES.get(player.getUuid());
			if (state != null) {
				state.vision.clear();
				if (state.isEmpty()) {
					STATES.remove(player.getUuid());
				}
			}
			player.removeStatusEffect(ModEffects.WUSHI_BLINDNESS);
			return;
		}
		entity.removeStatusEffect(ModEffects.WUSHI_BLINDNESS);
		if (!(entity instanceof PlayerEntity)) {
			// 普通生物的失明是本模组写的（玩家侧只写自定义效果）
			entity.removeStatusEffect(StatusEffects.BLINDNESS);
		}
	}

	/** 写听力损失（玩家走来源仲裁，生物只当标记）。 */
	public static void applyHearing(LivingEntity entity, int level, boolean showIcon) {
		if (entity == null) {
			return;
		}
		int lv = clampLevel(level);
		if (entity instanceof PlayerEntity player) {
			applyHearingSource(player, SOURCE_LEGACY_HEARING, lv, showIcon);
			return;
		}
		if (EchoEntity.isMemoryReplay(entity) || he.compat.YangJianGuard.isProtected(entity)) {
			return;
		}
		writeEffect(entity, ModEffects.WUWEN_DEAFNESS, lv, showIcon);
	}

	/** 清掉听力损失；玩家会同时清掉全部听力来源。 */
	public static void clearHearing(LivingEntity entity) {
		if (entity == null) {
			return;
		}
		if (entity instanceof ServerPlayerEntity player) {
			PlayerSenses state = STATES.get(player.getUuid());
			if (state != null) {
				state.hearing.clear();
				if (state.isEmpty()) {
					STATES.remove(player.getUuid());
				}
			}
			player.removeStatusEffect(ModEffects.WUWEN_DEAFNESS);
			return;
		}
		entity.removeStatusEffect(ModEffects.WUWEN_DEAFNESS);
	}

	// ------------------------------------------------------------------
	// 神域白名单庇护 / 异类体质特判
	// ------------------------------------------------------------------

	/**
	 * 神域白名单庇护清理：清掉该玩家全部失明来源与失聪来源，
	 * 虚无异类只保留固定 8 级听力体质（不整条清空）。
	 *
	 * <p>白名单期间持续调用也不会闪：异类 8 级按常规 10 秒 / 5 秒节奏维持。
	 */
	public static void sanitizeForSanctuary(PlayerEntity entity) {
		if (!(entity instanceof ServerPlayerEntity player)) {
			return;
		}
		boolean anomaly = he.ritual.AnomalyEffects.isAnomaly(player);
		PlayerSenses state = STATES.get(player.getUuid());
		long now = nowTicks(player);
		if (anomaly) {
			if (state == null) {
				state = new PlayerSenses();
				STATES.put(player.getUuid(), state);
			}
			state.vision.clear();
			state.hearing.keySet().removeIf(k -> !SOURCE_WUWEN_ANOMALY.equals(k));
			SourceEntry entry = state.hearing.get(SOURCE_WUWEN_ANOMALY);
			if (entry == null) {
				state.hearing.put(SOURCE_WUWEN_ANOMALY, new SourceEntry(8, true, now));
			} else {
				entry.level = 8;
				entry.showIcon = true;
				entry.lastSeen = now;
			}
			syncVision(player, state, true, now, true);
			syncHearing(player, state, true, now, true);
			return;
		}
		if (state != null) {
			state.vision.clear();
			state.hearing.clear();
			syncVision(player, state, true, now, true);
			syncHearing(player, state, true, now, true);
			if (state.isEmpty()) {
				STATES.remove(player.getUuid());
			}
		}
		// 即使没有来源记录，也清掉旧版本或外部路径直接挂上的 sensory 负面
		if (player.hasStatusEffect(ModEffects.WUSHI_BLINDNESS)) {
			player.removeStatusEffect(ModEffects.WUSHI_BLINDNESS);
		}
		if (player.hasStatusEffect(ModEffects.WUWEN_DEAFNESS)) {
			player.removeStatusEffect(ModEffects.WUWEN_DEAFNESS);
		}
	}

	// ------------------------------------------------------------------
	// 每 tick 轻量巡检：效果缺失立即补、剩余 ≤5 秒续满、过期降级
	// ------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (server == null || STATES.isEmpty()) {
			return;
		}
		long now = server.getTicks();
		Iterator<Map.Entry<UUID, PlayerSenses>> iterator = STATES.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, PlayerSenses> mapEntry = iterator.next();
			PlayerSenses state = mapEntry.getValue();
			prune(state.vision, now);
			prune(state.hearing, now);
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(mapEntry.getKey());
			if (player == null) {
				iterator.remove();
				continue;
			}
			if (!player.isAlive()) {
				if (state.isEmpty()) {
					iterator.remove();
				}
				continue;
			}
			if (state.isEmpty()) {
				iterator.remove();
				continue;
			}
			boolean sanctuary = he.god.domain.DomainServer.isSanctuaryPlayer(player);
			syncVision(player, state, false, now, sanctuary);
			syncHearing(player, state, false, now, sanctuary);
			if (state.isEmpty()) {
				iterator.remove();
			}
		}
	}

	private static void prune(Map<String, SourceEntry> sources, long now) {
		sources.entrySet().removeIf(e -> now - e.getValue().lastSeen > SOURCE_STALE_TICKS);
	}

	private static void syncVision(ServerPlayerEntity player, PlayerSenses state,
								   boolean force, long now, boolean sanctuary) {
		if (!player.isAlive()) {
			return;
		}
		if (EchoEntity.isMemoryReplay(player) || he.compat.YangJianGuard.isProtected(player)) {
			return;
		}
		// 神域白名单庇护 / 虚无异类黑白视觉：本体不挂失明效果
		if (sanctuary || he.ritual.AnomalyEffects.isAnomaly(player)) {
			if (player.hasStatusEffect(ModEffects.WUSHI_BLINDNESS)) {
				player.removeStatusEffect(ModEffects.WUSHI_BLINDNESS);
			}
			return;
		}
		MaxInfo all = maxInfo(state.vision, now, false);
		MaxInfo active = maxInfo(state.vision, now, true);
		if (force) {
			if (all.level <= 0) {
				if (player.hasStatusEffect(ModEffects.WUSHI_BLINDNESS)) {
					player.removeStatusEffect(ModEffects.WUSHI_BLINDNESS);
				}
				return;
			}
			writeEffect(player, ModEffects.WUSHI_BLINDNESS, all.level, all.showIcon);
			return;
		}
		if (active.level <= 0) {
			return;
		}
		StatusEffectInstance current = player.getStatusEffect(ModEffects.WUSHI_BLINDNESS);
		if (current == null) {
			writeEffect(player, ModEffects.WUSHI_BLINDNESS, active.level, active.showIcon);
			return;
		}
		int curAmp = current.getAmplifier();
		int activeAmp = active.level - 1;
		if (curAmp < activeAmp) {
			writeEffect(player, ModEffects.WUSHI_BLINDNESS, active.level, active.showIcon);
		} else if (curAmp == activeAmp && current.getDuration() <= REFRESH_BELOW) {
			writeEffect(player, ModEffects.WUSHI_BLINDNESS, active.level, active.showIcon);
		}
	}

	private static void syncHearing(ServerPlayerEntity player, PlayerSenses state,
									boolean force, long now, boolean sanctuary) {
		if (!player.isAlive()) {
			return;
		}
		if (EchoEntity.isMemoryReplay(player) || he.compat.YangJianGuard.isProtected(player)) {
			return;
		}
		boolean anomaly = he.ritual.AnomalyEffects.isAnomaly(player);
		// 神域白名单庇护 / 虚无异类固定 8 级听力体质：只维持 8 级，不叠到 9~10 级
		if (sanctuary || anomaly) {
			if (anomaly) {
				writeEffect(player, ModEffects.WUWEN_DEAFNESS, 8, true);
			} else if (player.hasStatusEffect(ModEffects.WUWEN_DEAFNESS)) {
				player.removeStatusEffect(ModEffects.WUWEN_DEAFNESS);
			}
			return;
		}
		MaxInfo all = maxInfo(state.hearing, now, false);
		MaxInfo active = maxInfo(state.hearing, now, true);
		if (force) {
			if (all.level <= 0) {
				if (player.hasStatusEffect(ModEffects.WUWEN_DEAFNESS)) {
					player.removeStatusEffect(ModEffects.WUWEN_DEAFNESS);
				}
				return;
			}
			writeEffect(player, ModEffects.WUWEN_DEAFNESS, all.level, all.showIcon);
			return;
		}
		if (active.level <= 0) {
			return;
		}
		StatusEffectInstance current = player.getStatusEffect(ModEffects.WUWEN_DEAFNESS);
		if (current == null) {
			writeEffect(player, ModEffects.WUWEN_DEAFNESS, active.level, active.showIcon);
			return;
		}
		int curAmp = current.getAmplifier();
		int activeAmp = active.level - 1;
		if (curAmp < activeAmp) {
			writeEffect(player, ModEffects.WUWEN_DEAFNESS, active.level, active.showIcon);
		} else if (curAmp == activeAmp && current.getDuration() <= REFRESH_BELOW) {
			writeEffect(player, ModEffects.WUWEN_DEAFNESS, active.level, active.showIcon);
		}
	}

	private static MaxInfo maxInfo(Map<String, SourceEntry> sources, long now, boolean onlyActive) {
		int level = 0;
		boolean showIcon = true;
		for (SourceEntry entry : sources.values()) {
			if (onlyActive && now - entry.lastSeen > SOURCE_ACTIVE_TICKS) {
				continue;
			}
			if (entry.level > level) {
				level = entry.level;
				showIcon = entry.showIcon;
			} else if (entry.level == level && level > 0) {
				showIcon = showIcon || entry.showIcon;
			}
		}
		return new MaxInfo(level, showIcon);
	}

	// ------------------------------------------------------------------
	// 底层写入
	// ------------------------------------------------------------------

	private static int clampLevel(int level) {
		return Math.max(1, Math.min(MAX_LEVEL, level));
	}

	private static int effectLevel(LivingEntity entity, StatusEffect effect) {
		StatusEffectInstance instance = entity.getStatusEffect(effect);
		return instance == null ? 0 : instance.getAmplifier() + 1;
	}

	private static long nowTicks(ServerPlayerEntity player) {
		MinecraftServer server = player.getServer();
		return server == null ? player.getWorld().getTime() : server.getTicks();
	}

	/**
	 * 写一条带等级的效果：10 秒持续、剩余 ≤5 秒原地延长、缺失立即写；
	 * 同级 / 升级不先清后加，只有等级下降才同 tick 移除再补。
	 */
	private static void writeEffect(LivingEntity entity, StatusEffect effect, int level, boolean showIcon) {
		// 记忆回放体（本体影子 / 记忆影子）不挂感官负面效果；半径扫谓词已过滤，这里是汇聚兜底
		if (EchoEntity.isMemoryReplay(entity)) {
			return;
		}
		// 杨戬豁免：失明 / 失聪 / 断念都不挂。
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return;
		}
		int amp = Math.max(0, Math.min(MAX_LEVEL - 1, level - 1));
		StatusEffectInstance current = entity.getStatusEffect(effect);
		if (current == null) {
			entity.addStatusEffect(new StatusEffectInstance(
					effect, EFFECT_DURATION, amp, false, false, showIcon));
			return;
		}
		if (current.getAmplifier() == amp) {
			if (current.getDuration() <= REFRESH_BELOW) {
				entity.addStatusEffect(new StatusEffectInstance(
						effect, EFFECT_DURATION, amp, false, false, showIcon));
			}
			return;
		}
		if (current.getAmplifier() < amp) {
			entity.addStatusEffect(new StatusEffectInstance(
					effect, EFFECT_DURATION, amp, false, false, showIcon));
			return;
		}
		entity.removeStatusEffect(effect);
		entity.addStatusEffect(new StatusEffectInstance(
				effect, EFFECT_DURATION, amp, false, false, showIcon));
	}

	private static final class SourceEntry {
		int level;
		boolean showIcon;
		long lastSeen;

		SourceEntry(int level, boolean showIcon, long lastSeen) {
			this.level = level;
			this.showIcon = showIcon;
			this.lastSeen = lastSeen;
		}
	}

	private static final class PlayerSenses {
		final Map<String, SourceEntry> vision = new HashMap<>();
		final Map<String, SourceEntry> hearing = new HashMap<>();

		boolean isEmpty() {
			return vision.isEmpty() && hearing.isEmpty();
		}
	}

	private static final class MaxInfo {
		final int level;
		final boolean showIcon;

		MaxInfo(int level, boolean showIcon) {
			this.level = level;
			this.showIcon = showIcon;
		}
	}
}