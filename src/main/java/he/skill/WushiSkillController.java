package he.skill;

import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.entity.WushiGhostEntity;
import he.network.ModNetworking;
import he.registry.ModEffects;
import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.MainGhostManager;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 无视鬼的技能逻辑（<b>全部在服务端判定</b>）。
 *
 * <h2>技能表（顺序 = 本体键位顺序）</h2>
 * <pre>
 *   被动 · 四级  鬼域透视   张开鬼域后自动给域内生物挂发光（没有按键）
 *   J            袭击       准星目标 100% 灵异攻击倍率的灵异伤害，并报出实际伤害
 *   技能一 · 七级  失明       切换型：V 开启后域内所有生物每秒刷新，
 *                            失明等级每 3 秒 +1，30 秒满 10 级；<b>不再随开域自动展开</b>
 *   技能二 · 八级  感受       一次性：10 秒内看清鬼域内一切事物（客户端黑白后处理）
 *   技能三 · 十级  ？？？     预留，未觉醒
 * </pre>
 *
 * <h2>前提</h2>
 * <ol>
 *   <li>要驾驭了无视鬼（{@link #ghostLevel}）；</li>
 *   <li>V/G/N/J 要处于「主鬼」位置 —— 本体的技能派发只认主鬼；</li>
 *   <li>鬼域本身由本体 {@code GhostDomainExtension} 开关，<b>不要求无视鬼是主鬼</b>；</li>
 *   <li>V/G（鬼域技能）要张开鬼域；<b>J 袭击不依赖鬼域</b>，
 *       鬼域没开也能正常袭击。</li>
 * </ol>
 *
 * <h2>状态为什么不写进本体 NBT</h2>
 * 本体的 {@code PlayerEvents#saveDataToPlayer} 会用它的<b>缓存副本</b>覆盖
 * {@code IPlayerData#getSpiritData()}。附属模组直接往 getSpiritData() 里写键，
 * 下一次本体保存属性时就会被覆盖掉（实测：按 V 后存档里根本没有我们的键，
 * 失明永远开不起来）。所以失明开关改成服务端内存态，按 UUID 记，
 * 不参与本体那套 NBT 同步；退出/重进、鬼域收起时自动清零。
 *
 * <h2>性能</h2>
 * 所有周期逻辑统一挂在 {@code END_WORLD_TICK}，并且
 * <b>每 20 tick（1 秒）才执行一次</b>，绝不做 0 tick 记录。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiSkillController {

	/** 鬼域半径（与实体保持一致）。 */
	public static final double RADIUS = WushiGhostEntity.DOMAIN_RADIUS;

	/** 技能等级要求。 */
	public static final int LV_REVEAL = 4;
	public static final int LV_BLIND = 7;
	public static final int LV_PERCEPTION = 8;
	public static final int LV_TENTH = 10;

	/** 失明每 3 秒（60 tick）+1 级，30 秒正好叠满 10 级。 */
	private static final int BLIND_ESCALATE_TICKS = 60;

	/** 失明启用期间，无视鬼每秒累积的复苏值。 */
	private static final int REVIVAL_GAIN_PER_SECOND = 1;

	/** 感受冷却（tick）：20 秒。 */
	private static final int PERCEPTION_COOLDOWN = 400;

	/** 感受持续（tick）：10 秒。 */
	private static final int PERCEPTION_DURATION = 200;

	/** 袭击：100% 灵异攻击倍率（伤害取自玩家面板，不写死数值）。 */
	private static final int ATTACK_COOLDOWN = SpiritAttack.COOLDOWN_TICKS; // 1 秒

	/**
	 * 失明技能的当前等级（服务端内存态，按 UUID 记；存在 = 技能开启）。
	 *
	 * <p>不用 {@code PlayerDataHelper}：本体保存属性时会用缓存覆盖玩家 NBT，
	 * 附属模组写进去的键会被无声抹掉（这就是之前「按 V 没反应」的根因）。
	 */
	private static final Map<UUID, Integer> BLIND_LEVEL = new HashMap<>();

	/** 感受结束时刻（服务端全局 tick，空 server 回退世界时间），只存正在感受的玩家。 */
	private static final Map<UUID, Long> PERCEPTION_END = new HashMap<>();

	private WushiSkillController() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(WushiSkillController::onWorldTick);
		// 玩家退出时清掉内存态，避免 UUID 越积越多
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				forget(handler.player.getUuid()));
		ExistenceOrNothingness.LOGGER.info("[{}] 技能控制器已挂载（20 tick 周期）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 鬼域开关回调（由 WushiDomain 调用，保证只有一处入口）
	// ------------------------------------------------------------------

	/** 鬼域收起：失明与感受一起收掉。 */
	public static void onDomainClosed(ServerPlayerEntity player) {
		resetBlind(player);
		endPerception(player);
	}

	/**
	 * 别的鬼域（无闻鬼的黑域）收起时的<b>自身</b>清理。
	 *
	 * <p>黑域是混用的：如果玩家之前开着无视鬼域、中途切主鬼再收域，
	 * 失明状态可能还挂在他身上。这里只清玩家自己，<b>不清周围生物</b>，
	 * 避免把别的无视鬼玩家正在维持的失明一起抹掉。
	 */
	public static void onForeignDomainClosed(ServerPlayerEntity player) {
		BLIND_LEVEL.remove(player.getUuid());
		resetSelfVision(player);
		endPerception(player);
	}

	// ------------------------------------------------------------------
	// 客户端按键 -> 服务端判定
	// ------------------------------------------------------------------

	public static void onClientAction(ServerPlayerEntity player, byte action) {
		int level = ghostLevel(player);
		if (level <= 0) {
			player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".no_ghost"), true);
			return;
		}

		switch (action) {
			case ModNetworking.ACTION_ATTACK -> attack(player, level);
			case ModNetworking.ACTION_TOGGLE_BLIND -> toggleBlind(player, level);
			case ModNetworking.ACTION_PERCEPTION -> perception(player, level);
			case ModNetworking.ACTION_TENTH -> tenth(player, level);
			default -> { }
		}
	}

	/**
	 * J：袭击。
	 *
	 * <p>对准星方向约 20° 内、32 格内最近的一个「有视力」生物，
	 * 造成 <b>100% 灵异攻击倍率</b>的灵异伤害，并把<b>实际造成的伤害</b>报到 actionbar。
	 *
	 * <p><b>袭击本身不依赖鬼域</b>；只有鬼域技能（V/G 等）需要先张开鬼域。
	 *
	 * <p>视力损失到 10 级的生物不再「有视力」，<b>无法被袭击</b>。
	 */
	private static void attack(ServerPlayerEntity player, int level) {
		LivingEntity target = pickTarget(player);
		if (target == null) {
			player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".no_target"), true);
			return;
		}
		// 记忆回放体（本体影子 / 记忆影子）不是可袭击目标：pickTarget 谓词已过滤，这里在伤害前兜底
		if (EchoEntity.isMemoryReplay(target)) {
			return;
		}
		// F6：冷却检查并设置移到索敌与目标合法性之后，空目标 / Echo 兜底不再吞冷却（与其余四鬼同序）
		if (!GhostDomainManager.checkAndSetJSkillCooldown(player, "eon_attack", ATTACK_COOLDOWN, "袭击")) {
			return;
		}

		// 主包的规矩：袭击伤害 = 玩家面板灵异攻击 × 倍率，不写死
		float damage = SpiritAttack.hundred(player);
		DamageSource source = ModDamageSources.ghost(player.getWorld());
		float dealt = 0f;
		try {
			if (target instanceof GhostEntity ghost) {
				// 厉鬼没有「血量」，打的是灵异强度；必须走本体的技能灵异伤害入口，
				// 直接 damage() 对鬼无效（这就是之前「无法袭击厉鬼」的原因）。
				int before = ghost.getSpiritualStrength();
				ghost.handleSkillSpiritDamage(player, damage);
				dealt = Math.max(0, before - ghost.getSpiritualStrength());
			} else if (target instanceof PlayerEntity victim) {
				// 玩家走本体的灵异伤害入口，返回的是扣完灵异防御后的实际伤害
				dealt = PlayerEvents.handleSpiritDamage(victim, damage, damage, source);
			} else {
				float before = target.getHealth();
				target.damage(source, damage);
				dealt = Math.max(0f, before - target.getHealth());
			}
		} catch (Throwable t) {
			// 本体伤害链异常不能拖垮服务端
			ExistenceOrNothingness.LOGGER.warn("[{}] 袭击结算异常: {}",
					ExistenceOrNothingness.MOD_ID, target.getName().getString(), t);
		}

		// 统一表现：黑色粒子 + 主包施法音效
		if (player.getWorld() instanceof ServerWorld world) {
			AttackFX.play(world, target);
		}
		player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".attack_hit",
				target.getName().getString(), String.format("%.1f", dealt)), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的袭击命中 {}，造成 {} 点灵异伤害（等级 {}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), String.format("%.1f", dealt), level);

		// 本体规则：每次鬼技能都调 PlayerEvents#balanceRevivalDegree —— 主鬼 +20、其它鬼 -8。
		// J 是我们自己注册的处理器（GhostSkillSystem#registerJSkillHandler），
		// 本体那条通用结算不会替我们跑，所以这里必须补，否则无视鬼只有
		// 「开域 +2/3 秒」和「失明期间 +1/秒」两条增长路，袭击永远不涨复苏。
		gainRevival(player);
	}

	/** 本体 balanceRevivalDegree：主鬼 +20、其它鬼 -8（满值封顶，超了走本体秒杀判定）。 */
	private static void gainRevival(ServerPlayerEntity player) {
		try {
			PlayerEvents.balanceRevivalDegree(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 袭击后复苏值结算异常: {}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	/** V（鬼域技能一）：失明切换。开启期间域内所有生物持续叠加失明。 */
	private static void toggleBlind(ServerPlayerEntity player, int level) {
		if (level < LV_BLIND) {
			needLevel(player, LV_BLIND, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		boolean on = !isBlindOn(player);
		if (on) {
			BLIND_LEVEL.put(player.getUuid(), 0);
			// 立刻先叠一级，不用等下一秒
			applyDomainBlindness(player, 0);
		} else {
			BLIND_LEVEL.remove(player.getUuid());
			clearDomainBlindness(player);
		}
		player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID
				+ (on ? ".blind_on" : ".blind_off")), true);
	}

	/** 调试入口：直接触发一次感受（等价于按 G，仍走等级 / 鬼域 / 冷却判定）。 */
	public static void triggerPerception(ServerPlayerEntity player) {
		perception(player, ghostLevel(player));
	}

	/** G（鬼域技能二）：感受。10 秒黑白视野，冷却 20 秒。 */
	private static void perception(ServerPlayerEntity player, int level) {
		if (level < LV_PERCEPTION) {
			needLevel(player, LV_PERCEPTION, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		// 冷却用本体的技能冷却系统，不另外维护计时器
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_perception")) {
			long left = GhostDomainManager.getSkillCooldownRemaining(player, "eon_perception");
			player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".cooldown",
					String.format("%.1f", left / 20.0)), true);
			return;
		}
		GhostDomainManager.setSkillCooldown(player, "eon_perception", PERCEPTION_COOLDOWN);

		// F8：统一服务端全局 tick，跨维度不漂移；空 server 回退世界时间
		long now = player.getServer() == null ? player.getWorld().getTime() : player.getServer().getTicks();
		PERCEPTION_END.put(player.getUuid(), now + PERCEPTION_DURATION);
		int[] ids = collectVisible(player);
		ModNetworking.sendVision(player, ids, PERCEPTION_DURATION);
		player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".perception",
				ids.length), true);
	}

	/** N（鬼域技能三）：十级预留。 */
	private static void tenth(ServerPlayerEntity player, int level) {
		if (level < LV_TENTH) {
			needLevel(player, LV_TENTH, level);
			return;
		}
		player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".tenth_locked"), true);
	}

	// ------------------------------------------------------------------
	// 每秒（20 tick）一次的持续逻辑
	// ------------------------------------------------------------------

	private static void onWorldTick(ServerWorld world) {
		// 只要 1 秒一次，避免每 tick 遍历玩家
		if (world.getTime() % 20L != 0L) {
			return;
		}
		List<ServerPlayerEntity> players = world.getPlayers();
		if (players.isEmpty()) {
			return;
		}
		boolean escalate = world.getTime() % BLIND_ESCALATE_TICKS == 0L;
		for (ServerPlayerEntity player : players) {
			try {
				tickPlayer(world, player, escalate);
			} catch (Throwable t) {
				// 单个玩家出错不能影响其他人
				ExistenceOrNothingness.LOGGER.warn("[{}] 技能 tick 异常: {}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
		}
	}

	private static void tickPlayer(ServerWorld world, ServerPlayerEntity player, boolean escalate) {
		int level = ghostLevel(player);

		// 双鬼共鸣飞行：即使鬼等级为 0 也要跑一次，负责收回遗留的飞行
		WuwenFlight.tick(player);

		if (level <= 0) {
			BLIND_LEVEL.remove(player.getUuid());
			// 野生无视鬼的侵蚀还在的话，别把它每秒清掉；
			// 神域正在供应满级失明时也别清，否则神域效果会每秒被摘掉一次再补一次。
			if (WildSenseAura.visionLevel(player) <= 0
					&& !he.god.domain.DomainServer.suppliesDebuff(player, 0)) {
				SenseState.clearVision(player);
			}
			endPerception(player);
			return;
		}

		// 被动副作用：按复苏等级渐进变瞎（1~10 级），再被无念鬼每 5 级压 1 级
		int passive = WunianSkillController.suppressSensoryLoss(
				player, Math.min(level, SenseState.MAX_LEVEL));
		boolean domain = WushiDomain.isActive(player);

		// 鬼域收起后，失明 / 感受自动关闭
		if (!domain) {
			if (isBlindOn(player)) {
				resetBlind(player);
			}
			endPerception(player);
			if (!he.god.domain.DomainServer.suppliesDebuff(player, 0)) {
				applyPassiveVision(player, passive);
			}
		} else {
			// 感受期间每秒补发一次视野，玩家移动 / 新生物进入也能被扫到
			tickPerception(player);

			// ---- 鬼域技能一 · 七级：失明（V 手动切换，不再随开域自动展开）----
			if (level >= LV_BLIND && isBlindOn(player)) {
				int amp = BLIND_LEVEL.getOrDefault(player.getUuid(), 0);
				if (escalate) {
					amp = Math.min(amp + 1, SenseState.MAX_LEVEL - 1);
					BLIND_LEVEL.put(player.getUuid(), amp);
				}
				applyDomainBlindness(player, amp);
				growRevival(player);
			} else {
				if (isBlindOn(player)) {
					// 等级掉到七级以下：技能自动关闭
					resetBlind(player);
				}
				if (!he.god.domain.DomainServer.suppliesDebuff(player, 0)) {
					applyPassiveVision(player, passive);
				}
			}

			// ---- 被动 · 四级：鬼域透视（没有按键，张开鬼域就生效）----
			if (level >= LV_REVEAL) {
				highlightDomainCreatures(player);
			}
		}

		// ---- 夜视免疫：视力已经坏掉，夜视不该再把亮度拉满（兜底清掉已有的）----
		if (player.hasStatusEffect(StatusEffects.NIGHT_VISION)) {
			player.removeStatusEffect(StatusEffects.NIGHT_VISION);
		}

		// ---- 兜底：本体技能派发只认主鬼 ----
		ensureMainGhost(player);
	}

	/**
	 * 兜底：把无视鬼设为玩家主鬼。
	 *
	 * <p>本体的技能派发只认主鬼。这里除了「完全没有主鬼」的情况，
	 * 还要处理一种实测会遇到的状态：<b>主鬼槽指向空槽</b>（服务端 hasMainGhost 为真、
	 * 但槽里 type 是 null）—— 此时所有技能都会被静默吞掉，表现就是「按 G 没反应」。
	 * 主鬼是别的<b>有效</b>鬼时不抢，尊重玩家选择。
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
			if (ExistenceOrNothingness.WUSHI_GHOST.equals(mainType)) {
				return;
			}
			boolean broken = mainType == null || mainType.isEmpty() || "null".equals(mainType);
			if (!broken && MainGhostManager.hasMainGhost(player)) {
				// 玩家主动选了别的有效鬼，不抢
				return;
			}
			MainGhostManager.setMainGhostSlot(player, slot);
			ExistenceOrNothingness.LOGGER.info("[{}] 已把无视鬼设为 {} 的主鬼(槽{}，原主鬼槽{} 类型{})",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), slot, mainSlot, mainType);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 设置主鬼失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 鬼域透视：域内生物全部高亮（原版发光效果自带穿墙描边）。 */
	private static void highlightDomainCreatures(ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(RADIUS);
		for (LivingEntity target : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e.isAlive() && e != player && !EchoEntity.isMemoryReplay(e))) {
			target.addStatusEffect(new StatusEffectInstance(
					StatusEffects.GLOWING, 60, 0, false, false, false));
		}
	}

	/**
	 * 失明技能：域内<b>所有</b>生物（含自己、含白名单外的玩家）每秒刷新，
	 * 每 3 秒升 1 级，最高 10 级。
	 *
	 * <p>白名单里的玩家整条跳过，不挂自定义效果也不挂原版失明。
	 */
	private static void applyDomainBlindness(ServerPlayerEntity caster, int skillAmp) {
		Box box = caster.getBoundingBox().expand(RADIUS);
		int count = 0;
		int maxLevel = 0;

		// 自己单独处理：从实体查询里排除后不会重复叠加
		if (!BlindWhitelist.isImmune(caster)) {
			maxLevel = Math.max(maxLevel, applyBlindTick(caster, skillAmp));
			count++;
		}
		for (LivingEntity target : caster.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e.isAlive() && e != caster && !(e instanceof GhostEntity)
						&& !EchoEntity.isMemoryReplay(e))) {
			if (target instanceof PlayerEntity p && BlindWhitelist.isImmune(p)) {
				continue;
			}
			maxLevel = Math.max(maxLevel, applyBlindTick(target, skillAmp));
			count++;
		}

		if (skillAmp >= SenseState.MAX_LEVEL - 1) {
			// 叠满时打一行，确认 10 级真的到了
			ExistenceOrNothingness.LOGGER.info("[{}] 失明叠满：{} 个目标，最高 {} 级",
					ExistenceOrNothingness.MOD_ID, count, maxLevel);
		}
	}

	/** 给单个生物写失明等级：被动副作用和技能取更高的一条。返回当前等级（1~10）。 */
	private static int applyBlindTick(LivingEntity target, int skillAmp) {
		// 神域白名单庇护：身处神域内的白名单玩家不吃无视鬼任何来源的失明
		if (target instanceof PlayerEntity sanctuary
				&& he.god.domain.DomainServer.isSanctuaryPlayer(sanctuary)) {
			return 0;
		}
		int passive = 0;
		if (target instanceof PlayerEntity player) {
			passive = WunianSkillController.suppressSensoryLoss(
					player, Math.min(ghostLevel(player), SenseState.MAX_LEVEL));
			// 野生鬼侵蚀也算一个来源，和被动一起取最高
			passive = Math.max(passive, WildSenseAura.visionLevel(player));
		}
		int passiveAmp = Math.max(0, passive - 1);
		int level = Math.max(passiveAmp, skillAmp) + 1;
		SenseState.applyVision(target, level, true);
		return level;
	}

	private static void clearDomainBlindness(ServerPlayerEntity caster) {
		resetSelfVision(caster);
		Box box = caster.getBoundingBox().expand(RADIUS);
		for (LivingEntity target : caster.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e != caster && !EchoEntity.isMemoryReplay(e)
						&& (e.hasStatusEffect(ModEffects.WUSHI_BLINDNESS)
						|| (!(e instanceof PlayerEntity) && e.hasStatusEffect(StatusEffects.BLINDNESS))))) {
			resetTargetVision(target);
		}
	}

	/** 把玩家自己恢复成「只有被动副作用」的视力等级。 */
	private static void resetSelfVision(ServerPlayerEntity player) {
		int level = WunianSkillController.suppressSensoryLoss(
				player, Math.min(ghostLevel(player), SenseState.MAX_LEVEL));
		applyPassiveVision(player, level);
	}

	/** 把目标恢复成「只有被动副作用」的视力等级；没驾驭无视鬼就清掉。 */
	private static void resetTargetVision(LivingEntity target) {
		if (target instanceof PlayerEntity player) {
			int level = WunianSkillController.suppressSensoryLoss(
					player, Math.min(ghostLevel(player), SenseState.MAX_LEVEL));
			applyPassiveVision(player, level);
		} else {
			SenseState.clearVision(target);
		}
	}

	/** 写被动视力；0 级表示副作用被完全压掉，直接清效果。 */
	private static void applyPassiveVision(PlayerEntity player, int level) {
		// 神域白名单庇护：白名单玩家在域内不受自身无视鬼驾驭物的失明副作用影响
		if (he.god.domain.DomainServer.isSanctuaryPlayer(player)) {
			return;
		}
		// 异类的「视」已经是黑白视觉，不再是失明：清掉，别让被动又糊回去
		if (he.ritual.AnomalyEffects.isAnomaly(player)) {
			SenseState.clearVision(player);
			return;
		}
		// 野生鬼侵蚀 / 异类仪式推进期间不能被被动「0 级」清掉
		int effective = Math.max(level, WildSenseAura.visionLevel(player));
		effective = Math.max(effective, he.ritual.AnomalyRitual.ritualVisionLevel(player));
		if (effective > 0) {
			SenseState.applyVision(player, effective, true);
		} else {
			SenseState.clearVision(player);
		}
	}

	/** 关闭失明并清掉域内残留效果。 */
	private static void resetBlind(ServerPlayerEntity player) {
		BLIND_LEVEL.remove(player.getUuid());
		clearDomainBlindness(player);
	}

	/** 感受：每秒把剩余时长和最新实体列表发给客户端。 */
	private static void tickPerception(ServerPlayerEntity player) {
		Long until = PERCEPTION_END.get(player.getUuid());
		if (until == null) {
			return;
		}
		long left = until - (player.getServer() == null ? player.getWorld().getTime() : player.getServer().getTicks());
		if (left <= 0) {
			PERCEPTION_END.remove(player.getUuid());
			return;
		}
		ModNetworking.sendVision(player, collectVisible(player), (int) left);
	}

	/** 提前结束感受（收起鬼域 / 退出时）。 */
	private static void endPerception(ServerPlayerEntity player) {
		if (PERCEPTION_END.remove(player.getUuid()) != null) {
			ModNetworking.stopVision(player);
		}
	}

	/** 启用失明期间，无视鬼的复苏值缓慢上升。 */
	private static void growRevival(ServerPlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		int slot = findGhostSlot(player, api);
		if (slot < 0) {
			return;
		}
		try {
			int current = api.getGhostSlotRevivalDegree(player, slot);
			int required = api.getGhostSlotRequiredRevivalDegree(player, slot);
			if (required > 0 && current >= required) {
				return; // 已满，不再增长
			}
			api.setGhostSlotRevivalDegree(player, slot, current + REVIVAL_GAIN_PER_SECOND);
		} catch (Throwable ignored) {
			// 槽位不可读时跳过
		}
	}

	// ------------------------------------------------------------------
	// 失明开关（内存态）
	// ------------------------------------------------------------------

	private static boolean isBlindOn(PlayerEntity player) {
		return player != null && BLIND_LEVEL.containsKey(player.getUuid());
	}

	private static void forget(UUID id) {
		BLIND_LEVEL.remove(id);
		PERCEPTION_END.remove(id);
	}

	/** 复苏进度 0.0 ~ 1.0。 */
	public static float revivalRatio(PlayerEntity player) {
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

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 玩家当前的无视鬼等级；没驾驭返回 0。 */
	public static int ghostLevel(PlayerEntity player) {
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api == null || player == null) {
			return 0;
		}
		int copied = GuiXiangState.copiedLevel(player, ExistenceOrNothingness.WUSHI_GHOST);
		if (copied > 0) {
			return copied;
		}
		try {
			return api.getGhostTypeLevel(player, ExistenceOrNothingness.WUSHI_GHOST);
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 找到无视鬼所在的驾驭槽，没有返回 -1。 */
	private static int findGhostSlot(PlayerEntity player, TameableItemAPI api) {
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (ExistenceOrNothingness.WUSHI_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					return i;
				}
			} catch (Throwable ignored) {
				// 槽位不可读
			}
		}
		return -1;
	}

	/** 收集半径内需要描边的实体 id。 */
	private static int[] collectVisible(ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(RADIUS);
		List<LivingEntity> list = player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e.isAlive() && e != player && !EchoEntity.isMemoryReplay(e));
		List<Integer> ids = new ArrayList<>(list.size());
		for (LivingEntity e : list) {
			ids.add(e.getId());
		}
		int[] out = new int[ids.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = ids.get(i);
		}
		return out;
	}

	/** 准星方向 20° 内最近的一个「有视力」生物（失明目标不可袭击）。 */
	private static LivingEntity pickTarget(ServerPlayerEntity player) {
		Vec3d eye = player.getEyePos();
		Vec3d look = player.getRotationVec(1.0f);
		Box box = player.getBoundingBox().expand(RADIUS);
		LivingEntity best = null;
		double bestDot = 0.94; // cos(20°)
		double bestDist = Double.MAX_VALUE;

		for (LivingEntity e : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e != player && !EchoEntity.isMemoryReplay(e)
						&& WushiGhostEntity.canBeAttackedByPlayer(e))) {
			Vec3d to = new Vec3d(e.getX() - eye.x, e.getBodyY(0.5) - eye.y, e.getZ() - eye.z);
			double dist = to.length();
			if (dist < 0.5 || dist > RADIUS) {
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

	private static boolean requireDomain(ServerPlayerEntity player) {
		// 无我代打借技：这一段施法不看鬼域（见 SkillCast）
		if (SkillCast.domainFree() || WushiDomain.isActive(player)) {
			return true;
		}
		player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".domain_required"), true);
		return false;
	}

	private static void needLevel(ServerPlayerEntity player, int need, int level) {
		player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".need_level",
				need, level), true);
	}
}
