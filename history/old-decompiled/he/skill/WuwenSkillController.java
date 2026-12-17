package he.skill;

import he.ExistenceOrNothingness;
import he.entity.WuwenGhostEntity;
import he.network.ModNetworking;
import he.registry.ModEffects;
import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.MainGhostManager;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1282;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_238;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无闻鬼的技能逻辑（<b>全部在服务端判定</b>）。
 *
 * <h2>技能表</h2>
 * <pre>
 *   被动 · 四级  鬼域透视   张开鬼域后给域内生物挂发光（没有按键）
 *   J            袭击       准星方向 100% 灵异攻击倍率的灵异伤害
 *                            <b>不需要鬼域</b>
 *   技能一 · 七级  断听     切换型叠加：V 开启后域内所有玩家听力逐级关闭，
 *                            <b>不再随开域自动展开</b>
 *   技能二 · 八级  感受     10 秒内短暂恢复听力，冷却 20 秒（G）
 *   技能三 · 十级  ？？？   预留，未觉醒（N）
 *   驾驭副作用    听力渐失   1 级约 90% 音量，10 级完全无声
 * </pre>
 *
 * <h2>袭击规则</h2>
 * <ul>
 *   <li>目标必须听得见：听力损失 10 级 / 主音量 0 / 失聪药水 → 打不到；
 *       1~9 级仍然算听得见；</li>
 *   <li>骷髅 / 流浪者 / 凋灵骷髅 / 骷髅马 → 豁免；</li>
 *   <li>野外的无闻鬼不主动打别的厉鬼，玩家 J 可以打；</li>
 *   <li>驾驭者自己喝失聪药水 / 主音量 0 → 无法驱动袭击；
 *       自身被动听力损失不影响驱动（否则十级不能用 J）。</li>
 * </ul>
 *
 * <h2>性能</h2>
 * 所有周期逻辑统一挂在 {@code END_WORLD_TICK}，并且<b>每 20 tick 才执行一次</b>，
 * 绝不做 0 tick 记录。单个玩家异常用 try/catch 隔离。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwenSkillController {

	/** 鬼域半径（与实体保持一致）。 */
	public static final double RADIUS = WuwenGhostEntity.DOMAIN_RADIUS;

	/** 技能等级要求。 */
	public static final int LV_REVEAL = 4;
	public static final int LV_DEAFEN = 7;
	public static final int LV_PERCEPTION = 8;
	public static final int LV_TENTH = 10;

	/** 断听每 3 秒（60 tick）+1 级，最高 10 级。 */
	private static final int DEAFEN_ESCALATE_TICKS = 60;

	/** 感受冷却（tick）：20 秒。 */
	private static final int PERCEPTION_COOLDOWN = 400;

	/** 感受持续（tick）：10 秒。 */
	private static final int PERCEPTION_DURATION = 200;

	/** 袭击：100% 灵异攻击倍率（伤害取自玩家面板，不写死数值）。 */
	private static final int ATTACK_COOLDOWN = SpiritAttack.COOLDOWN_TICKS; // 1 秒

	/** 断听当前等级（服务端内存态，按 UUID 记；存在 = 技能开启）。 */
	private static final Map<UUID, Integer> DEAFEN_LEVEL = new HashMap<>();

	/** 感受结束时刻（世界时间），只存正在感受的玩家。 */
	private static final Map<UUID, Long> PERCEPTION_END = new HashMap<>();

	private WuwenSkillController() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(WuwenSkillController::onWorldTick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.field_14140 != null) {
				forget(handler.field_14140.method_5667());
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			PERCEPTION_END.clear();
			DEAFEN_LEVEL.clear();
			WuwenFlight.clear();
			DomainExtensionState.clear();
		});
		ExistenceOrNothingness.LOGGER.info("[{}] 无闻鬼技能控制器已挂载（20 tick 周期）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 鬼域开关回调（由 WuwenDomain 调用）
	// ------------------------------------------------------------------

	/** 鬼域收起：断听与感受一起收掉。 */
	public static void onDomainClosed(class_3222 player) {
		resetDeafen(player);
		endPerception(player);
	}

	// ------------------------------------------------------------------
	// 客户端按键 -> 服务端判定
	// ------------------------------------------------------------------

	public static void onClientAction(class_3222 player, byte action) {
		int level = ghostLevel(player);
		if (level <= 0) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwen.no_ghost"), true);
			return;
		}

		switch (action) {
			case ModNetworking.ACTION_ATTACK -> attack(player, level);
			case ModNetworking.ACTION_TOGGLE_DEAFEN -> toggleDeafen(player, level);
			case ModNetworking.ACTION_PERCEPTION -> perception(player, level);
			case ModNetworking.ACTION_TENTH -> tenth(player, level);
			default -> { }
		}
	}

	/** V（鬼域技能一）：断听切换。开启期间域内所有玩家持续叠加断听。 */
	private static void toggleDeafen(class_3222 player, int level) {
		if (level < LV_DEAFEN) {
			needLevel(player, LV_DEAFEN, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		boolean on = !isDeafenOn(player);
		if (on) {
			DEAFEN_LEVEL.put(player.method_5667(), 0);
			// 立刻先叠一级，不用等下一秒
			applyDomainDeafness(player, 0);
		} else {
			DEAFEN_LEVEL.remove(player.method_5667());
			clearDomainDeafness(player);
		}
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID
						+ (on ? ".wuwen.deafen_on" : ".wuwen.deafen_off")), true);
	}

	/** 调试入口：直接触发一次袭击（等价按 J，仍走冷却 / 失聪判定；不需要鬼域）。 */
	public static void triggerAttack(class_3222 player) {
		attack(player, ghostLevel(player));
	}

	/**
	 * J：袭击。
	 *
	 * <p>准星 20° 内、32 格内最近的一个「听得见」的目标，
	 * 造成 <b>100% 灵异攻击倍率</b>的灵异伤害。<b>不需要鬼域。</b>
	 */
	private static void attack(class_3222 player, int level) {
		// 袭击本身不依赖鬼域；只有鬼域技能（G/N 等）需要先张开鬼域
		// 驾驭者失聪药水 / 主音量 0 时无法驱动；自身被动听力损失不影响 J
		if (WuwenHearing.isDeaf(player)) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwen.caster_deaf"), true);
			return;
		}

		class_1309 target = pickTarget(player);
		if (target == null) {
			boolean protectedNearby = hasProtectedNearby(player);
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID
							+ (protectedNearby ? ".wuwen.all_silent" : ".wuwen.no_target")), true);
			return;
		}
		if (!GhostDomainManager.checkAndSetJSkillCooldown(
				player, "eon_wuwen_attack", ATTACK_COOLDOWN, "袭击")) {
			return;
		}

		float damage = SpiritAttack.hundred(player);
		class_1282 source = ModDamageSources.ghost(player.method_37908());
		float dealt = 0f;
		try {
			if (target instanceof GhostEntity ghost) {
				int before = ghost.getSpiritualStrength();
				ghost.handleSkillSpiritDamage(player, damage);
				dealt = Math.max(0, before - ghost.getSpiritualStrength());
			} else if (target instanceof class_1657 victim) {
				dealt = PlayerEvents.handleSpiritDamage(victim, damage, damage, source);
			} else {
				float before = target.method_6032();
				target.method_5643(source, damage);
				dealt = Math.max(0f, before - target.method_6032());
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无闻鬼袭击结算异常: {}",
					ExistenceOrNothingness.MOD_ID, target.method_5477().getString(), t);
		}

		// 统一表现：黑色粒子 + 主包施法音效
		if (player.method_37908() instanceof class_3218 world) {
			AttackFX.play(world, target);
		}
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwen.attack_hit",
				target.method_5477().getString(), String.format("%.1f", dealt)), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无闻鬼袭击命中 {}，造成 {} 点灵异伤害（等级 {}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				target.method_5477().getString(), String.format("%.1f", dealt), level);

		// 本体规则：每次鬼技能都调 PlayerEvents#balanceRevivalDegree —— 主鬼 +20、其它鬼 -8。
		// J 走的是我们注册的处理器，本体不会替我们结算，所以这里补上；
		// 无闻鬼没有被动复苏，不补这条的话只有「开域 +2/3 秒」一条增长路。
		gainRevival(player);
	}

	/** 本体 balanceRevivalDegree：主鬼 +20、其它鬼 -8（满值封顶，超了走本体秒杀判定）。 */
	private static void gainRevival(class_3222 player) {
		try {
			PlayerEvents.balanceRevivalDegree(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无闻鬼袭击后复苏值结算异常: {}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	/** 调试入口：直接触发一次感受（仍走等级 / 鬼域 / 冷却判定）。 */
	public static void triggerPerception(class_3222 player) {
		perception(player, ghostLevel(player));
	}

	/** G（鬼域技能二）：感受。10 秒内短暂恢复听力，冷却 20 秒。 */
	private static void perception(class_3222 player, int level) {
		if (level < LV_PERCEPTION) {
			needLevel(player, LV_PERCEPTION, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wuwen_perception")) {
			long left = GhostDomainManager.getSkillCooldownRemaining(player, "eon_wuwen_perception");
			player.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".cooldown",
					String.format("%.1f", left / 20.0)), true);
			return;
		}
		GhostDomainManager.setSkillCooldown(player, "eon_wuwen_perception", PERCEPTION_COOLDOWN);

		long now = player.method_37908().method_8510();
		PERCEPTION_END.put(player.method_5667(), now + PERCEPTION_DURATION);
		ModNetworking.sendHearing(player, PERCEPTION_DURATION);
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwen.perception",
				String.format("%.0f", PERCEPTION_DURATION / 20.0)), true);
	}

	/** N（鬼域技能三）：十级预留。 */
	private static void tenth(class_3222 player, int level) {
		if (level < LV_TENTH) {
			needLevel(player, LV_TENTH, level);
			return;
		}
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwen.tenth_locked"), true);
	}

	// ------------------------------------------------------------------
	// 每秒（20 tick）一次的持续逻辑
	// ------------------------------------------------------------------

	private static void onWorldTick(class_3218 world) {
		if (world.method_8510() % 20L != 0L) {
			return;
		}
		var players = world.method_18456();
		if (players.isEmpty()) {
			return;
		}
		boolean escalate = world.method_8510() % DEAFEN_ESCALATE_TICKS == 0L;
		for (class_3222 player : players) {
			try {
				tickPlayer(world, player, escalate);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 无闻鬼技能 tick 异常: {}",
						ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
			}
		}
	}

	private static void tickPlayer(class_3218 world, class_3222 player, boolean escalate) {
		int level = ghostLevel(player);

		// 双鬼共鸣飞行：即使鬼等级为 0 也要跑一次，负责收回遗留的飞行
		WuwenFlight.tick(player);

		if (level <= 0) {
			DEAFEN_LEVEL.remove(player.method_5667());
			// 野生无闻鬼的侵蚀还在的话，别把它每秒清掉
			if (WildSenseAura.hearingLevel(player) <= 0) {
				SenseState.clearHearing(player);
			}
			endPerception(player);
			return;
		}

		// 被动副作用：按无闻鬼等级逐渐失去听力（1~10 级），再被无念鬼每 5 级压 1 级
		int passive = WunianSkillController.suppressSensoryLoss(
				player, Math.min(level, SenseState.MAX_LEVEL));
		boolean domain = WuwenDomain.isActive(player);
		if (!domain) {
			if (isDeafenOn(player)) {
				resetDeafen(player);
			}
			endPerception(player);
			applyPassiveHearing(player, passive);
		} else {
			// ---- 技能一 · 七级：断听（V 手动切换，不再随开域自动展开）----
			if (level >= LV_DEAFEN && isDeafenOn(player)) {
				int amp = DEAFEN_LEVEL.getOrDefault(player.method_5667(), 0);
				if (escalate) {
					amp = Math.min(amp + 1, SenseState.MAX_LEVEL - 1);
					DEAFEN_LEVEL.put(player.method_5667(), amp);
				}
				applyDomainDeafness(player, amp);
			} else {
				if (isDeafenOn(player)) {
					// 等级掉到七级以下：技能自动关闭
					resetDeafen(player);
				}
				applyPassiveHearing(player, passive);
			}

			// ---- 被动 · 四级：鬼域透视 ----
			if (level >= LV_REVEAL) {
				highlightDomainCreatures(player);
			}
			// ---- 技能二 · 八级：感受期间每秒补发剩余时长 ----
			if (level >= LV_PERCEPTION) {
				tickPerception(player);
			} else {
				endPerception(player);
			}
		}

		// ---- 兜底：本体技能派发只认主鬼 ----
		ensureMainGhost(player);
	}

	/**
	 * 兜底：把无闻鬼设为玩家主鬼。
	 *
	 * <p>只有「完全没有主鬼」或「主鬼槽指向空槽」时才抢；
	 * 主鬼是别的有效鬼（包括无视鬼）时不抢，尊重玩家选择。
	 */
	private static void ensureMainGhost(class_3222 player) {
		try {
			TameableItemAPI api = ExistenceOrNothingness.tameable();
			if (api == null) {
				return;
			}
			int slot = findGhostSlot(player, api);
			if (slot < 0) {
				return;
			}
			int mainSlot = MainGhostManager.getMainGhostSlot(player);
			String mainType = null;
			if (mainSlot >= 0) {
				try {
					mainType = api.getGhostTypeInSlot(player, mainSlot);
				} catch (Throwable ignored) {
					// 槽位未解锁 / 越界：当作空主鬼处理
				}
			}
			if (ExistenceOrNothingness.WUWEN_GHOST.equals(mainType)) {
				return;
			}
			boolean broken = mainType == null || mainType.isEmpty() || "null".equals(mainType);
			if (!broken && MainGhostManager.hasMainGhost(player)) {
				return;
			}
			MainGhostManager.setMainGhostSlot(player, slot);
			ExistenceOrNothingness.LOGGER.info("[{}] 已把无闻鬼设为 {} 的主鬼(槽{}，原主鬼槽{} 类型{})",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), slot, mainSlot, mainType);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 设置无闻鬼主鬼失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/**
	 * 断听：域内所有玩家（含自己）每秒刷新，每 3 秒 +1 级，最高 10 级。
	 *
	 * <p>只影响玩家 —— 原版生物没有「游戏音量」这回事，给它们挂断听只会让
	 * 无闻鬼的袭击规则平白错过一堆目标。
	 */
	private static void applyDomainDeafness(class_3222 caster, int skillAmp) {
		applyDeafenTick(caster, skillAmp);
		class_238 box = caster.method_5829().method_1014(RADIUS);
		for (class_1657 target : caster.method_37908().method_8390(class_1657.class, box,
				e -> e.method_5805() && e != caster)) {
			applyDeafenTick(target, skillAmp);
		}
	}

	/** 给单个玩家写断听等级：被动副作用、野生侵蚀和技能取更高的一条。 */
	private static void applyDeafenTick(class_1657 target, int skillAmp) {
		int passive = WunianSkillController.suppressSensoryLoss(
				target, Math.min(ghostLevel(target), SenseState.MAX_LEVEL));
		// 野生鬼侵蚀也算一个来源，和被动一起取最高
		passive = Math.max(passive, WildSenseAura.hearingLevel(target));
		int passiveAmp = Math.max(0, passive - 1);
		int level = Math.max(passiveAmp, skillAmp) + 1;
		SenseState.applyHearing(target, level, true);
	}

	private static void clearDomainDeafness(class_3222 caster) {
		resetHearing(caster);
		class_238 box = caster.method_5829().method_1014(RADIUS);
		for (class_1657 target : caster.method_37908().method_8390(class_1657.class, box,
				e -> e != caster && e.method_6059(ModEffects.WUWEN_DEAFNESS))) {
			resetHearing(target);
		}
	}

	/** 把玩家恢复成「只有被动副作用」的听力等级；没驾驭无闻鬼就清掉。 */
	private static void resetHearing(class_1657 player) {
		int level = WunianSkillController.suppressSensoryLoss(
				player, Math.min(ghostLevel(player), SenseState.MAX_LEVEL));
		applyPassiveHearing(player, level);
	}

	/** 写被动听力；0 级表示副作用被完全压掉，直接清效果。 */
	private static void applyPassiveHearing(class_1657 player, int level) {
		// 异类永久 8 级：听得见，但听不清；也不会被被动清零
		if (he.ritual.AnomalyEffects.isAnomaly(player)) {
			SenseState.applyHearing(player, 8, true);
			return;
		}
		// 野生鬼侵蚀 / 异类仪式推进期间不能被被动「0 级」清掉
		int effective = Math.max(level, WildSenseAura.hearingLevel(player));
		effective = Math.max(effective, he.ritual.AnomalyRitual.ritualHearingLevel(player));
		if (effective > 0) {
			SenseState.applyHearing(player, effective, true);
		} else {
			SenseState.clearHearing(player);
		}
	}

	/** 关闭断听并清掉域内残留效果。 */
	private static void resetDeafen(class_3222 player) {
		DEAFEN_LEVEL.remove(player.method_5667());
		clearDomainDeafness(player);
	}

	private static boolean isDeafenOn(class_1657 player) {
		return player != null && DEAFEN_LEVEL.containsKey(player.method_5667());
	}

	/** 鬼域透视：域内生物全部高亮（原版发光效果自带穿墙描边）。 */
	private static void highlightDomainCreatures(class_3222 player) {
		class_238 box = player.method_5829().method_1014(RADIUS);
		for (class_1309 target : player.method_37908().method_8390(class_1309.class, box,
				e -> e.method_5805() && e != player)) {
			target.method_6092(new class_1293(
					class_1294.field_5912, 60, 0, false, false, false));
		}
	}

	/** 感受：每秒把剩余时长发给客户端。 */
	private static void tickPerception(class_3222 player) {
		Long until = PERCEPTION_END.get(player.method_5667());
		if (until == null) {
			return;
		}
		long left = until - player.method_37908().method_8510();
		if (left <= 0) {
			PERCEPTION_END.remove(player.method_5667());
			ModNetworking.stopHearing(player);
			return;
		}
		ModNetworking.sendHearing(player, (int) left);
	}

	/** 提前结束感受（收起鬼域 / 退出时）。 */
	private static void endPerception(class_3222 player) {
		if (PERCEPTION_END.remove(player.method_5667()) != null) {
			ModNetworking.stopHearing(player);
		}
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 玩家当前的无闻鬼等级；没驾驭返回 0。 */
	public static int ghostLevel(class_1657 player) {
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api == null || player == null) {
			return 0;
		}
		try {
			return api.getGhostTypeLevel(player, ExistenceOrNothingness.WUWEN_GHOST);
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 复苏进度 0.0 ~ 1.0。 */
	public static float revivalRatio(class_1657 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return 0f;
		}
		int slot = findGhostSlot(player, api);
		if (slot < 0) {
			return 0f;
		}
		try {
			int cur = api.getGhostSlotRevivalDegree(player, slot);
			int req = api.getGhostSlotRequiredRevivalDegree(player, slot);
			if (req <= 0) {
				return 0f;
			}
			return Math.max(0f, Math.min(1f, (float) cur / (float) req));
		} catch (Throwable t) {
			return 0f;
		}
	}

	/** 找到无闻鬼所在的驾驭槽，没有返回 -1。 */
	private static int findGhostSlot(class_1657 player, TameableItemAPI api) {
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (ExistenceOrNothingness.WUWEN_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					return i;
				}
			} catch (Throwable ignored) {
				// 槽位不可读
			}
		}
		return -1;
	}

	/** 准星方向 20° 内最近的一个「听得见」目标。 */
	private static class_1309 pickTarget(class_3222 player) {
		class_243 eye = player.method_33571();
		class_243 look = player.method_5828(1.0f);
		class_238 box = player.method_5829().method_1014(RADIUS);
		class_1309 best = null;
		double bestDot = 0.94; // cos(20°)
		double bestDist = Double.MAX_VALUE;

		for (class_1309 e : player.method_37908().method_8390(class_1309.class, box,
				e -> e != player && WuwenAttackRules.canPlayerAttack(e))) {
			class_243 to = new class_243(e.method_23317() - eye.field_1352, e.method_23323(0.5) - eye.field_1351, e.method_23321() - eye.field_1350);
			double dist = to.method_1033();
			if (dist < 0.5 || dist > RADIUS) {
				continue;
			}
			double dot = to.method_1029().method_1026(look);
			if (dot > bestDot || (Math.abs(dot - bestDot) < 1.0e-4 && dist < bestDist)) {
				bestDot = dot;
				bestDist = dist;
				best = e;
			}
		}
		return best;
	}

	/** 附近是否有「骷髅 / 无声」目标，用于没有命中时给一句更准确的提示。 */
	private static boolean hasProtectedNearby(class_3222 player) {
		class_238 box = player.method_5829().method_1014(RADIUS);
		for (class_1309 e : player.method_37908().method_8390(class_1309.class, box,
				e -> e != player && WuwenAttackRules.isProtected(e))) {
			return true;
		}
		return false;
	}

	private static boolean requireDomain(class_3222 player) {
		// 无我代打借技：这一段施法不看鬼域（见 SkillCast）
		if (SkillCast.domainFree() || WuwenDomain.isActive(player)) {
			return true;
		}
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".domain_required"), true);
		return false;
	}

	private static void needLevel(class_3222 player, int need, int level) {
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".need_level", need, level), true);
	}

	private static void forget(UUID id) {
		DEAFEN_LEVEL.remove(id);
		PERCEPTION_END.remove(id);
		WuwenFlight.forget(id);
		DomainExtensionState.forget(id);
	}
}
