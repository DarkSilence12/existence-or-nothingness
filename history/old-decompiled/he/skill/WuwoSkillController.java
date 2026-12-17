package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import he.entity.WuwoGhostEntity;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_238;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 无我鬼的技能逻辑（全部在服务端判定）。
 *
 * <h2>技能表</h2>
 * <pre>
 *   J            抹除意识    0 伤害；按强度对撞挂「意识空白」；+20 复苏值
 *   四级 · V     失我        6 秒把操控权交给鬼（自动打、操作全吞）；自我值 -5；+150
 *   七级 · G     丢失自我    自我值清零 → 12 秒爆发 → 60 秒丢失自我；+250
 *   十级 · N     ？？？      预留
 *   没有鬼域      K 静默返回；V/G/N 都不要求鬼域
 * </pre>
 *
 * <h2>自我值</h2>
 * 驾驭期间每秒结算一次（见 {@link WuwoSelf}）：
 * 归零就走 {@link WuwoCollapse}；异类归零走 {@link WuwoRealm}。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoSkillController {

	/** 技能等级要求。 */
	public static final int LV_BORROW = 4;
	public static final int LV_SELFLESS = 7;
	public static final int LV_TENTH = 10;

	/** 袭击冷却 1 秒。 */
	private static final int ERASE_COOLDOWN = 20;

	/** 准星判定：20° 锥角。 */
	private static final double COS_20_DEG = 0.94;

	/** 技能索敌距离。 */
	private static final double SKILL_RANGE = 24.0;

	private WuwoSkillController() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(WuwoSkillController::onWorldTick);
		// 兜底：流放中的人只要不在无我之境里，立刻拽回来（防绕过 teleport）
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			for (class_3222 player : server.method_3760().method_14571()) {
				try {
					// 神格免疫：无我之境关不住神，先捞人再谈围栏
					he.god.GodImmunity.releaseFromRealm(player);
					WuwoRealm.contain(player);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 无我之境围栏异常: {}",
							ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
				}
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.field_14140 != null) {
				WuwoCollapse.onJoin(handler.field_14140);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.field_14140 == null) {
				return;
			}
			UUID id = handler.field_14140.method_5667();
			WuwoSelf.forget(id);
			WuwoBorrow.forget(id);
			WuwoSelfless.forget(id);
			WuwoCollapse.forget(id);
			WuwoBorrowedSkills.forget(id);
			WuwoBlank.forget(handler.field_14140);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			WuwoSelf.clear();
			WuwoBorrow.clear();
			WuwoSelfless.clear();
			WuwoCollapse.clear();
			WuwoBorrowedSkills.clear();
			WuwoBlank.clear();
			WuwoRealm.clear();
		});
		WuwoCollapse.init();
		ExistenceOrNothingness.LOGGER.info("[{}] 无我鬼技能控制器已挂载（20 tick 周期）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 客户端按键 -> 服务端判定
	// ------------------------------------------------------------------

	public static void onClientAction(class_3222 player, byte action) {
		int level = ghostLevel(player);
		if (level <= 0) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.no_ghost"), true);
			return;
		}
		if (WuwoCollapse.isCollapsed(player)) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.collapsed_self"), true);
			return;
		}
		switch (action) {
			case ModNetworking.ACTION_WUWO_ERASE -> erase(player, level);
			case ModNetworking.ACTION_WUWO_BORROW -> borrow(player, level);
			case ModNetworking.ACTION_WUWO_SELFLESS -> selfless(player, level);
			case ModNetworking.ACTION_TENTH -> tenth(player, level);
			default -> { }
		}
	}

	/** 调试入口：直接触发一次抹除意识。 */
	public static void triggerErase(class_3222 player) {
		erase(player, ghostLevel(player));
	}

	/** 调试入口：直接触发一次失我。 */
	public static void triggerBorrow(class_3222 player) {
		borrow(player, ghostLevel(player));
	}

	/** 调试入口：直接触发一次丢失自我。 */
	public static void triggerSelfless(class_3222 player) {
		selfless(player, ghostLevel(player));
	}

	// ------------------------------------------------------------------
	// J：抹除意识
	// ------------------------------------------------------------------

	private static void erase(class_3222 player, int level) {
		class_1309 target = pickTarget(player, WuwoAttackRules::canPlayerAttack, SKILL_RANGE);
		if (target == null) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID
							+ (hasUnconsciousNearby(player, SKILL_RANGE)
							? ".wuwo.all_unconscious" : ".wuwo.no_target")), true);
			return;
		}
		if (!GhostDomainManager.checkAndSetJSkillCooldown(
				player, "eon_wuwo_erase", ERASE_COOLDOWN, "抹除意识")) {
			return;
		}
		int ticks = WuwoBlank.erase(player, target);
		if (ticks <= 0) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.all_unconscious"), true);
			return;
		}
		if (player.method_37908() instanceof class_3218 world) {
			AttackFX.play(world, target);
		}
		int gain = WuwoRevival.addErase(player);
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.erase_on",
				target.method_5477().getString(), String.format("%.1f", ticks / 20.0)), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无我鬼抹除了 {} 的意识（{} tick，等级 {}，复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				target.method_5477().getString(), ticks, level, gain);
	}

	// ------------------------------------------------------------------
	// V：失我
	// ------------------------------------------------------------------

	private static void borrow(class_3222 player, int level) {
		if (level < LV_BORROW) {
			needLevel(player, LV_BORROW, level);
			return;
		}
		if (!WuwoBorrow.start(player, level, 0)) {
			return;
		}
		int gain = WuwoRevival.addBorrow(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 发动失我（等级 {}，复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), level, gain);
	}

	// ------------------------------------------------------------------
	// G：丢失自我
	// ------------------------------------------------------------------

	private static void selfless(class_3222 player, int level) {
		if (level < LV_SELFLESS) {
			needLevel(player, LV_SELFLESS, level);
			return;
		}
		// 爆发中再按一次 G：手动结束，不算一次发动，也不加复苏值
		if (WuwoSelfless.isBursting(player)) {
			WuwoSelfless.stop(player);
			return;
		}
		if (!WuwoSelfless.start(player, level)) {
			return;
		}
		int gain = WuwoRevival.addSelfless(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 发动丢失自我（等级 {}，复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), level, gain);
	}

	// ------------------------------------------------------------------
	// N：十级预留
	// ------------------------------------------------------------------

	public static void tenth(class_3222 player, int level) {
		if (level < LV_TENTH) {
			needLevel(player, LV_TENTH, level);
			return;
		}
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.tenth_locked"), true);
	}

	// ------------------------------------------------------------------
	// 周期逻辑
	// ------------------------------------------------------------------

	private static void onWorldTick(class_3218 world) {
		try {
			WuwoBorrow.tick(world);
			WuwoSelfless.tick(world);
			WuwoCollapse.tick(world);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无我鬼 tick 异常",
					ExistenceOrNothingness.MOD_ID, t);
		}

		if (world.method_8510() % 20L != 0L) {
			return;
		}
		// 拷贝一份再遍历：tickPlayer 里的消息 / 传送 / 玩家掉线都会改这个列表，
		// 直接 for-each 活列表会在「刚好有人离开」的那一 tick 抛 ConcurrentModificationException。
		for (class_3222 player : new java.util.ArrayList<>(world.method_18456())) {
			try {
				tickPlayer(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 无我鬼技能 tick 异常: {}",
						ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), t);
			}
		}
	}

	private static void tickPlayer(class_3222 player) {
		// 先对账：丢失自我里被外部救活的，先把操控压制解掉
		WuwoCollapse.reconcile(player);
		// 无我之境：掉下去 / 掉血 / 饿，每秒硬兜回安全状态
		WuwoRealm.ensureSafe(player);
		// 自我值每秒结算：没驾驭时也会缓慢恢复（异类不恢复）
		WuwoSelf.tickPlayer(player);

		// 无我鬼只认虚无异类：非异类身上多出来的那只直接剥离
		stripWuwoFromNonAnomaly(player);

		int level = ghostLevel(player);
		if (level <= 0) {
			return;
		}
		// 复苏比例变化后把「消失的自我」提示给玩家：每 20 秒报一次
		if (player.field_6012 % 400 == 0 && !WuwoCollapse.isCollapsed(player)) {
			player.method_7353(WuwoSelf.label(player), true);
		}
		ensureMainGhost(player);
	}

	/**
	 * 非虚无异类不准驾驭无我鬼。
	 *
	 * <p>驾驭动作本身在 {@code WuwoGhostItem#use} 里拦了；这里处理老存档 /
	 * 命令 / 其它模组塞进来的漏网之鱼：每秒检查一次，发现非异类身上挂着无我鬼
	 * 就清掉槽位并终止正在进行的代打。
	 */
	private static void stripWuwoFromNonAnomaly(class_3222 player) {
		if (he.ritual.AnomalyEffects.isAnomaly(player)) {
			return;
		}
		if (ghostLevel(player) <= 0) {
			return;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		boolean stripped = false;
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (!ExistenceOrNothingness.WUWO_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					continue;
				}
				api.clearGhostSlot(player, i);
				stripped = true;
			} catch (Throwable ignored) {
				// 未解锁槽位
			}
		}
		if (!stripped) {
			return;
		}
		WuwoSelfless.forget(player.method_5667());
		WuwoBorrow.forget(player.method_5667());
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.not_anomaly_strip"), true);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 不是虚无异类，已剥离无我鬼",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
	}

	/** 兜底：把无我鬼设为玩家主鬼（只在主鬼为空 / 坏掉时抢）。 */
	private static void ensureMainGhost(class_3222 player) {
		try {
			TameableItemAPI api = ExistenceOrNothingness.tameable();
			if (api == null) {
				return;
			}
			int slot = ghostSlot(player);
			if (slot < 0) {
				return;
			}
			int mainSlot = MainGhostManager.getMainGhostSlot(player);
			String mainType = null;
			if (mainSlot >= 0) {
				try {
					mainType = api.getGhostTypeInSlot(player, mainSlot);
				} catch (Throwable ignored) {
					// 空槽
				}
			}
			if (ExistenceOrNothingness.WUWO_GHOST.equals(mainType)) {
				return;
			}
			boolean broken = mainType == null || mainType.isEmpty() || "null".equals(mainType);
			if (!broken && MainGhostManager.hasMainGhost(player)) {
				return;
			}
			MainGhostManager.setMainGhostSlot(player, slot);
			ExistenceOrNothingness.LOGGER.info("[{}] 已把无我鬼设为 {} 的主鬼(槽{})",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), slot);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 设置无我鬼主鬼失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 玩家当前的无我鬼等级；没驾驭返回 0。 */
	public static int ghostLevel(class_1657 player) {
		var api = ExistenceOrNothingness.ghost();
		if (api == null || player == null) {
			return 0;
		}
		try {
			return api.getGhostTypeLevel(player, ExistenceOrNothingness.WUWO_GHOST);
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 找到无我鬼所在的驾驭槽，没有返回 -1。 */
	public static int ghostSlot(class_1657 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return -1;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (ExistenceOrNothingness.WUWO_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					return i;
				}
			} catch (Throwable ignored) {
				// 槽位不可读
			}
		}
		return -1;
	}

	/** 准星方向 20° 内最近的一个满足条件的目标。 */
	private static class_1309 pickTarget(class_3222 player, Predicate<class_1309> filter,
										   double range) {
		class_243 eye = player.method_33571();
		class_243 look = player.method_5828(1.0f);
		class_238 box = player.method_5829().method_1014(range);
		class_1309 best = null;
		double bestDot = COS_20_DEG;
		double bestDist = Double.MAX_VALUE;

		for (class_1309 e : player.method_37908().method_8390(class_1309.class, box,
				e -> e != player && filter.test(e))) {
			class_243 to = new class_243(e.method_23317() - eye.field_1352, e.method_23323(0.5) - eye.field_1351, e.method_23321() - eye.field_1350);
			double dist = to.method_1033();
			if (dist < 0.5 || dist > range) {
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

	/** 附近是否有「没有意识」的东西，用于没有命中时给一句更准确的提示。 */
	private static boolean hasUnconsciousNearby(class_3222 player, double range) {
		class_238 box = player.method_5829().method_1014(range);
		for (class_1309 e : player.method_37908().method_8390(class_1309.class, box,
				WuwoAttackRules::isUnconscious)) {
			return true;
		}
		return false;
	}

	private static void needLevel(class_3222 player, int need, int level) {
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".need_level", need, level), true);
	}

	/** 当前主鬼是不是无我鬼（技能派发用）。 */
	public static boolean isWuwoMain(class_1657 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return false;
		}
		try {
			int slot = MainGhostManager.getMainGhostSlot(player);
			if (slot < 0) {
				return false;
			}
			return ExistenceOrNothingness.WUWO_GHOST.equals(api.getGhostTypeInSlot(player, slot));
		} catch (Throwable t) {
			return false;
		}
	}

	/** 调试用一行。 */
	public static String describe(class_1657 player) {
		return "等级=" + ghostLevel(player)
				+ " 自我=" + WuwoSelf.get(player)
				+ " 槽=" + ghostSlot(player)
				+ " 丢失自我=" + WuwoCollapse.isCollapsed(player);
	}

	/** 让野外鬼也能被识别成「无我鬼」（给调试命令用）。 */
	public static boolean isWuwoGhost(class_1309 entity) {
		return entity instanceof WuwoGhostEntity;
	}
}
