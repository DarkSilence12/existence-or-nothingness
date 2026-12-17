package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.UUID;
import java.util.function.Predicate;

/**
 * 无形鬼的技能逻辑（<b>全部在服务端判定</b>）。
 *
 * <h2>技能表</h2>
 * <pre>
 *   J            抹去身形   位移 3 格 + 隐形 / 免伤 1 秒；不造成伤害、可以空放、<b>没有冷却</b>；+20 复苏值
 *   技能一 · 四级  放逐     把目标关进虚无 8 秒（不能动、不能被攻击）；+150 复苏值
 *   技能二 · 七级  抹除     按双方灵异强度差决定次数，叠满这一目标就被抹掉；+200 复苏值
 *   技能三 · 十级  ？？？   预留，未觉醒
 *   驾驭副作用    身形消失 每 20 秒 +1 点，生命 / 物攻 / 灵异面板一起掉
 * </pre>
 *
 * <h2>复苏的压制</h2>
 * <p>玩家同时驾驭无视鬼 / 无闻鬼 / 无念鬼时，它们的等级会压无形鬼的复苏增长
 * （三只分开算再相加，最多 -50%，见 {@link WuxingRevivalSuppression}）。
 * 上面三个来源和本体每日 +50 都按压制后的值结算。
 *
 * <h2>没有鬼域</h2>
 * 无形鬼自己<b>没有鬼域</b>，所以 K 直接静默返回；两个技能也<b>不要求鬼域</b>，
 * 在任何地方都能放。它被沉寂（本体 {@code smfs:silence}）以后技能依旧可用 ——
 * 面板被清零也不影响 J（本来就不吃面板），抹除的强度判定改用鬼的强度 3800 兜底。
 *
 * <h2>性能</h2>
 * 周期逻辑统一挂在 {@code END_WORLD_TICK}：<b>每秒一次</b>做复苏 / 副作用结算，
 * 放逐 / 隐形的倒计时只在有记录时逐 tick 推进。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingSkillController {

	/** 技能等级要求。 */
	public static final int LV_BANISH = 4;
	public static final int LV_ERASE = 7;
	public static final int LV_TENTH = 10;

	/** 放逐：15 秒冷却。 */
	private static final int BANISH_COOLDOWN = 300;
	/** 抹除：15 秒冷却。 */
	private static final int ERASE_COOLDOWN = 300;

	/** 准星判定：20° 锥角。 */
	private static final double COS_20_DEG = 0.94;

	/** 技能索敌距离。 */
	private static final double SKILL_RANGE = 32.0;

	private WuxingSkillController() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(WuxingSkillController::onWorldTick);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.player != null) {
				WuxingForm.onJoin(handler.player);
				WuxingBanish.onJoin(handler.player);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player == null) {
				return;
			}
			UUID id = handler.player.getUuid();
			WuxingForm.forget(id);
			WuxingVanish.forget(handler.player);
			WuxingBanish.forget(handler.player);
		});
		ServerLifecycleEvents.SERVER_STARTED.register(WuxingBanish::onServerStarted);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			WuxingForm.clear();
			WuxingVanish.clear();
			WuxingBanish.clear();
		});
		ExistenceOrNothingness.LOGGER.info("[{}] 无形鬼技能控制器已挂载（20 tick 周期）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 客户端按键 -> 服务端判定
	// ------------------------------------------------------------------

	public static void onClientAction(ServerPlayerEntity player, byte action) {
		int level = ghostLevel(player);
		if (level <= 0) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.no_ghost"), true);
			return;
		}
		if (WuxingBanish.isBanished(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.banished_self"), true);
			return;
		}

		switch (action) {
			case ModNetworking.ACTION_WUXING_BANISH -> banish(player, level);
			case ModNetworking.ACTION_WUXING_ERASE -> erase(player, level);
			case ModNetworking.ACTION_TENTH -> tenth(player, level);
			default -> { }
		}
	}

	/** 调试入口：直接触发一次「抹去身形」（仍走冷却判定）。 */
	public static void triggerVanish(ServerPlayerEntity player) {
		vanish(player, 0.0f, 0.0f);
	}

	/** 调试入口：直接触发一次放逐（仍走等级 / 冷却判定）。 */
	public static void triggerBanish(ServerPlayerEntity player) {
		banish(player, ghostLevel(player));
	}

	/** 调试入口：直接触发一次抹除（仍走等级 / 冷却判定）。 */
	public static void triggerErase(ServerPlayerEntity player) {
		erase(player, ghostLevel(player));
	}

	// ------------------------------------------------------------------
	// 无我代打借技的入口（目标由代打给，不看准星）
	// ------------------------------------------------------------------

	/** 代打借技：对指定目标放逐。 */
	public static void castBanishOn(ServerPlayerEntity player, LivingEntity target) {
		if (target == null) {
			return;
		}
		SkillCast.autoCast(() -> banish(player, ghostLevel(player), target));
	}

	/** 代打借技：对指定目标抹除。 */
	public static void castEraseOn(ServerPlayerEntity player, LivingEntity target) {
		if (target == null) {
			return;
		}
		SkillCast.autoCast(() -> erase(player, ghostLevel(player), target));
	}

	// ------------------------------------------------------------------
	// J：抹去身形（不造成伤害、可空放、没有冷却）
	// ------------------------------------------------------------------

	/**
	 * J：抹去自我身形 —— 位移 3 格 + 隐形 / 免伤 1 秒，<b>不造成任何伤害</b>。
	 *
	 * <p>可以空放：没有目标、准星前什么都没有也照常触发，
	 * 它就是一个「位移 + 短暂免伤」的小技能。
	 * 位移方向取出手瞬间的移动键；不按方向键就原地消失 1 秒。
	 *
	 * <p><b>没有冷却</b>：连按就能连续抹去身形，每次 +20 复苏值（吃三鬼压制）。
	 *
	 * @param forward  出手瞬间的移动键前后（-1 ~ 1）
	 * @param sideways 出手瞬间的移动键左右（-1 ~ 1，左为正）
	 */
	public static void vanish(ServerPlayerEntity player, float forward, float sideways) {
		if (ghostLevel(player) <= 0) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.no_ghost"), true);
			return;
		}
		if (WuxingBanish.isBanished(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.banished_self"), true);
			return;
		}
		// 无形鬼的 J 没有冷却（其他鬼仍是 1 秒）：连按就能连续抹去身形
		if (!WuxingVanish.trigger(player, forward, sideways)) {
			return;
		}
		// 袭击也算一次动用无形鬼的力量：+20 复苏值（同样吃压制）
		WuxingRevival.addVanish(player);
	}

	// ------------------------------------------------------------------
	// V：放逐
	// ------------------------------------------------------------------

	/** V（四级）：把准星目标关进虚无 8 秒。 */
	private static void banish(ServerPlayerEntity player, int level) {
		banish(player, level, null);
	}

	/**
	 * 放逐（可指定目标）。
	 *
	 * <p>{@code forcedTarget} 不为 null 时不再按准星找目标 ——
	 * 无我代打要放逐的是「身体正在打的那只」。
	 */
	private static void banish(ServerPlayerEntity player, int level, LivingEntity forcedTarget) {
		if (level < LV_BANISH) {
			needLevel(player, LV_BANISH, level);
			return;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wuxing_banish")) {
			sendCooldown(player, "eon_wuxing_banish");
			return;
		}
		LivingEntity target = forcedTarget != null ? forcedTarget
				: pickTarget(player, WuxingAttackRules::canPlayerAttack, SKILL_RANGE);
		if (target == null) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID
							+ (hasFormlessNearby(player, SKILL_RANGE)
							? ".wuxing.all_formless" : ".wuxing.no_target")), true);
			return;
		}
		// 记忆回放体不能被放逐进虚空：pickTarget 谓词已过滤，forcedTarget 代打路径在这里兜底
		if (EchoEntity.isMemoryReplay(target)) {
			return;
		}
		if (!WuxingBanish.start(target)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.banish_already",
					target.getName().getString()), true);
			return;
		}
		GhostDomainManager.setSkillCooldown(player, "eon_wuxing_banish", BANISH_COOLDOWN);
		int gain = SkillCast.noRevival() ? 0 : WuxingRevival.add(player, WuxingRevival.BANISH_GAIN);

		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.banish_on",
				target.getName().getString()), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无形鬼放逐了 {}（等级 {}，复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), level, gain);
	}

	// ------------------------------------------------------------------
	// G：抹除
	// ------------------------------------------------------------------

	/** G（七级）：按灵异强度差决定次数，叠满彻底抹除。 */
	private static void erase(ServerPlayerEntity player, int level) {
		erase(player, level, null);
	}

	/**
	 * 抹除（可指定目标）。
	 *
	 * <p>{@code forcedTarget} 不为 null 时不再按准星找目标。
	 */
	private static void erase(ServerPlayerEntity player, int level, LivingEntity forcedTarget) {
		if (level < LV_ERASE) {
			needLevel(player, LV_ERASE, level);
			return;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wuxing_erase")) {
			sendCooldown(player, "eon_wuxing_erase");
			return;
		}
		LivingEntity target = forcedTarget != null ? forcedTarget
				: pickTarget(player, WuxingAttackRules::canPlayerAttack, SKILL_RANGE);
		if (target == null) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID
							+ (hasFormlessNearby(player, SKILL_RANGE)
							? ".wuxing.all_formless" : ".wuxing.no_target")), true);
			return;
		}

		// 记忆回放体不能被抹除：pickTarget 谓词已过滤，forcedTarget 代打路径在这里兜底
		if (EchoEntity.isMemoryReplay(target)) {
			return;
		}
		// F7：目标合法性（有形体 + 排除创造/旁观玩家）前置到扣冷却之前，与 WuxingErasure.cast
		// 的安全拒绝同口径；避免未来新增调用方绕过谓词时「施法被拒仍吞冷却、白给复苏」。
		if (!WuxingAttackRules.canPlayerAttack(target)) {
			return;
		}
		GhostDomainManager.setSkillCooldown(player, "eon_wuxing_erase", ERASE_COOLDOWN);
		boolean erased = WuxingErasure.cast(player, target);
		int gain = SkillCast.noRevival() ? 0 : WuxingRevival.add(player, WuxingRevival.ERASE_GAIN);

		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无形鬼抹除 {}（等级 {}，{}，复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), level,
				erased ? "已彻底抹除" : "叠了一层", gain);
	}

	// ------------------------------------------------------------------
	// N：十级预留
	// ------------------------------------------------------------------

	private static void tenth(ServerPlayerEntity player, int level) {
		if (level < LV_TENTH) {
			needLevel(player, LV_TENTH, level);
			return;
		}
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.tenth_locked"), true);
	}

	// ------------------------------------------------------------------
	// 周期逻辑
	// ------------------------------------------------------------------

	private static void onWorldTick(ServerWorld world) {
		// 放逐 / 隐形的倒计时必须逐 tick 走；没有记录时是空循环
		try {
			WuxingBanish.tick(world);
			WuxingVanish.tick(world);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无形鬼放逐 / 隐形 tick 异常",
					ExistenceOrNothingness.MOD_ID, t);
		}

		if (world.getTime() % 20L != 0L) {
			return;
		}
		for (ServerPlayerEntity player : world.getPlayers()) {
			try {
				tickPlayer(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 无形鬼技能 tick 异常: {}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
		}
	}

	private static void tickPlayer(ServerPlayerEntity player) {
		int level = ghostLevel(player);
		// 每秒结算一次驾驭副作用（涨点 / 属性削减 / 同步）；没驾驭时只做清零
		WuxingForm.tick(player);
		if (level <= 0) {
			return;
		}
		// 兜底：本体技能派发只认主鬼
		ensureMainGhost(player);
	}

	/**
	 * 兜底：把无形鬼设为玩家主鬼。
	 *
	 * <p>只有「完全没有主鬼」或「主鬼槽指向空槽」时才抢；
	 * 主鬼是别的有效鬼时不抢，尊重玩家选择。
	 */
	private static void ensureMainGhost(ServerPlayerEntity player) {
		// 化相期间主鬼必须保持鬼相，不能让兜底逻辑把主鬼切回被化的鬼
		if (GuiXiangState.isActive(player)) {
			return;
		}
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
					// 槽位未解锁 / 越界：当作空主鬼处理
				}
			}
			if (ExistenceOrNothingness.WUXING_GHOST.equals(mainType)) {
				return;
			}
			boolean broken = mainType == null || mainType.isEmpty() || "null".equals(mainType);
			if (!broken && MainGhostManager.hasMainGhost(player)) {
				return;
			}
			MainGhostManager.setMainGhostSlot(player, slot);
			ExistenceOrNothingness.LOGGER.info("[{}] 已把无形鬼设为 {} 的主鬼(槽{}，原主鬼槽{} 类型{})",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), slot, mainSlot, mainType);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 设置无形鬼主鬼失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 玩家当前的无形鬼等级；没驾驭返回 0。 */
	public static int ghostLevel(PlayerEntity player) {
		var api = ExistenceOrNothingness.ghost();
		if (api == null || player == null) {
			return 0;
		}
		int copied = GuiXiangState.copiedLevel(player, ExistenceOrNothingness.WUXING_GHOST);
		if (copied > 0) {
			return copied;
		}
		try {
			return api.getGhostTypeLevel(player, ExistenceOrNothingness.WUXING_GHOST);
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 复苏进度 0.0 ~ 1.0。 */
	public static float revivalRatio(PlayerEntity player) {
		int[] progress = WuxingRevival.progress(player);
		if (progress == null || progress[1] <= 0) {
			return 0f;
		}
		return Math.max(0f, Math.min(1f, (float) progress[0] / (float) progress[1]));
	}

	/** 找到无形鬼所在的驾驭槽，没有返回 -1。 */
	public static int ghostSlot(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return -1;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (ExistenceOrNothingness.WUXING_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					return i;
				}
			} catch (Throwable ignored) {
				// 槽位不可读
			}
		}
		return -1;
	}

	/** 准星方向 20° 内最近的一个满足条件的目标（虚无里的目标不可选）。 */
	private static LivingEntity pickTarget(ServerPlayerEntity player, Predicate<LivingEntity> filter,
										   double range) {
		Vec3d eye = player.getEyePos();
		Vec3d look = player.getRotationVec(1.0f);
		Box box = player.getBoundingBox().expand(range);
		LivingEntity best = null;
		double bestDot = COS_20_DEG;
		double bestDist = Double.MAX_VALUE;

		for (LivingEntity e : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e != player && !EchoEntity.isMemoryReplay(e) && filter.test(e)
						&& WuxingBanish.isTargetable(e))) {
			Vec3d to = new Vec3d(e.getX() - eye.x, e.getBodyY(0.5) - eye.y, e.getZ() - eye.z);
			double dist = to.length();
			if (dist < 0.5 || dist > range) {
				continue;
			}
			double dot = to.normalize().dotProduct(look);
			if (dot > bestDot || (Math.abs(dot - bestDot) < 1.0e-4 && dist < bestDist)) {
				bestDot = dot;
				bestDist = dist;
				best = e;
			}
		}
		return best;
	}

	/** 附近是否有「无形」的东西，用于没有命中时给一句更准确的提示。 */
	private static boolean hasFormlessNearby(ServerPlayerEntity player, double range) {
		Box box = player.getBoundingBox().expand(range);
		for (LivingEntity e : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> !EchoEntity.isMemoryReplay(e) && WuxingAttackRules.isFormless(e))) {
			return true;
		}
		return false;
	}

	private static void sendCooldown(ServerPlayerEntity player, String key) {
		long left = GhostDomainManager.getSkillCooldownRemaining(player, key);
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".cooldown",
				String.format("%.1f", left / 20.0)), true);
	}

	private static void needLevel(ServerPlayerEntity player, int need, int level) {
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".need_level", need, level), true);
	}
}
