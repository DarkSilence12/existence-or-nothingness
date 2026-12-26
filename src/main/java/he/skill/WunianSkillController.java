package he.skill;

import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.entity.WunianGhostEntity;
import he.network.ModNetworking;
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
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 无念鬼的技能逻辑（<b>全部在服务端判定</b>）。
 *
 * <h2>技能表</h2>
 * <pre>
 *   J            袭击       准星方向 150% 灵异攻击倍率的灵异伤害
 *                            <b>只打有念头的生物，厉鬼也算</b>；不需要鬼域
 *   技能一 · 四级  断念     鬼域内单点：目标 8 秒内无法攻击 / 用技能（V）
 *   技能二 · 七级  沉寂     鬼域全域：有念头的生物挂「念头被压住」+ 本体 smfs:silence（G）
 *   技能三 · 十级  ？？？   预留，未觉醒（N）
 *   驾驭副作用    操作失灵   复苏越深越容易失灵；没有无闻 / 无视时用技能还会失控
 * </pre>
 *
 * <h2>为什么鬼域技能要求先有鬼域</h2>
 * 无念鬼自己<b>没有鬼域</b>，断念 / 沉寂是「鬼域技能」，必须借用当前张开的鬼域
 * （无闻 / 无视的黑域，或本体任意鬼域）：
 * <ul>
 *   <li>作用半径 = 当前鬼域半径（沉寂直接覆盖整域）；</li>
 *   <li>没有鬼域时 K / V / G 一律<b>静默返回</b> —— 主包 {@code toggleGhostDomain}
 *       找不到可用鬼域也是直接 return，不给任何提示。</li>
 * </ul>
 *
 * <h2>复苏值</h2>
 * 断念 +100、沉寂 +150（同时驾驭无闻 + 无视时减半），另外驾驭期间每秒自动 +10；
 * 自动部分按 {@code (无闻等级 + 无视等级) / 20} 削减，两只都 10 级则完全停止。
 * 详见 {@link WunianRevival}。
 *
 * <h2>操作失灵</h2>
 * <pre>
 *   失灵率 = clamp(2%×(等级-1) + 30%×复苏比例, 0, 45%) + 失控等级/2 - 双鬼压制
 *   双鬼压制 = min(20, 无闻等级 + 无视等级)
 * </pre>
 * 驾驭无闻 / 无视后，两只的等级合计会直接压低失灵率（最多 -20 点）；
 * 失控等级也只在「既没无闻也没无视」时被技能推高，每秒 -5 自动恢复
 * （见 {@link WunianRunaway}）。同一个百分比每秒下发给客户端吞按键。
 *
 * <h2>性能</h2>
 * 周期逻辑统一挂在 {@code END_WORLD_TICK}，<b>每秒一次</b>，绝不做 0 tick 记录。
 *
 * @author 长河
 * @license MIT
 */
public final class WunianSkillController {

	/** 技能等级要求。 */
	public static final int LV_BREAK = 4;
	public static final int LV_SILENCE = 7;
	public static final int LV_TENTH = 10;

	/** 袭击：150% 灵异攻击倍率（伤害取自玩家面板，不写死）。 */
	private static final float ATTACK_MULTIPLIER = 1.5f;
	private static final int ATTACK_COOLDOWN = SpiritAttack.COOLDOWN_TICKS; // 1 秒

	/** 断念：单点 8 秒，冷却 20 秒。 */
	private static final int BREAK_DURATION = 160;
	private static final int BREAK_COOLDOWN = 400;

	/** 沉寂：覆盖整个鬼域，持续 20 秒，冷却 30 秒。 */
	private static final int SILENCE_DURATION = 400;
	private static final int SILENCE_COOLDOWN = 600;

	/** 准星判定：20° 锥角。 */
	private static final double COS_20_DEG = 0.94;

	/** 复苏曲线给出的失灵上限（失控是额外叠加的）。 */
	private static final int MAX_REVIVAL_LOSS = 45;

	/** 驾驭无闻 / 无视合计最多压制多少点失灵率。 */
	private static final int MAX_SUPPRESSION = 20;

	/** 总失灵率硬上限。 */
	private static final int MAX_TOTAL_LOSS = 95;

	private static final Random RANDOM = new Random();

	/** 上次下发给客户端的操作失灵百分比（只在变化时发包）。 */
	private static final Map<UUID, Integer> LAST_CONTROL = new HashMap<>();

	private WunianSkillController() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(WunianSkillController::onWorldTick);
		// 1.20.71：断念 / 沉寂对 MobEntity 真正停 AI（施加即停、解封 / 到期 / 死亡 / 移除即恢复）
		ServerTickEvents.END_WORLD_TICK.register(WunianSeal::tickWorld);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				forget(handler.player.getUuid());
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			LAST_CONTROL.clear();
			WunianRunaway.clear();
		});
		ExistenceOrNothingness.LOGGER.info("[{}] 无念鬼技能控制器已挂载（20 tick 周期）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 客户端按键 -> 服务端判定
	// ------------------------------------------------------------------

	public static void onClientAction(ServerPlayerEntity player, byte action) {
		int level = ghostLevel(player);
		if (level <= 0) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.no_ghost"), true);
			return;
		}

		switch (action) {
			case ModNetworking.ACTION_ATTACK -> attack(player, level);
			case ModNetworking.ACTION_WUNIAN_BREAK -> breakThought(player, level);
			case ModNetworking.ACTION_WUNIAN_SILENCE -> silence(player, level);
			case ModNetworking.ACTION_TENTH -> tenth(player, level);
			default -> { }
		}
	}

	/** 调试入口：直接触发一次袭击（仍走冷却 / 操作失灵判定）。 */
	public static void triggerAttack(ServerPlayerEntity player) {
		attack(player, ghostLevel(player));
	}

	/** 调试入口：直接触发一次断念（仍走等级 / 鬼域 / 冷却 / 操作失灵判定）。 */
	public static void triggerBreak(ServerPlayerEntity player) {
		breakThought(player, ghostLevel(player));
	}

	/** 调试入口：直接触发一次沉寂（仍走等级 / 鬼域 / 冷却 / 操作失灵判定）。 */
	public static void triggerSilence(ServerPlayerEntity player) {
		silence(player, ghostLevel(player));
	}

	// ------------------------------------------------------------------
	// 无我代打借技的入口（目标由代打给，不看准星、也不看鬼域）
	// ------------------------------------------------------------------

	/** 代打借技：对指定目标断念。 */
	public static void castBreakOn(ServerPlayerEntity player, LivingEntity target) {
		if (target == null) {
			return;
		}
		SkillCast.autoCast(() -> breakThought(player, ghostLevel(player), target));
	}

	/** 代打借技：原地放一次沉寂（范围技，不需要目标）。 */
	public static void castSilence(ServerPlayerEntity player) {
		SkillCast.autoCast(() -> silence(player, ghostLevel(player)));
	}

	// ------------------------------------------------------------------
	// J：袭击
	// ------------------------------------------------------------------

	/**
	 * J：袭击。
	 *
	 * <p>准星 20° 内、24 格内最近的一个「有念头」的目标，
	 * 造成 <b>150% 灵异攻击</b>的灵异伤害。<b>不需要鬼域。</b>
	 */
	private static void attack(ServerPlayerEntity player, int level) {
		if (misfire(player)) {
			return;
		}
		LivingEntity target = pickTarget(player, WunianAttackRules::canPlayerAttack,
				WunianGhostEntity.ATTACK_RADIUS);
		if (target == null) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID
							+ (hasThoughtlessNearby(player, WunianGhostEntity.ATTACK_RADIUS)
							? ".wunian.all_thoughtless" : ".wunian.no_target")), true);
			return;
		}
		// 记忆回放体不是可袭击目标：pickTarget 谓词已过滤，这里在伤害前兜底
		if (EchoEntity.isMemoryReplay(target)) {
			return;
		}
		if (!GhostDomainManager.checkAndSetJSkillCooldown(
				player, "eon_wunian_attack", ATTACK_COOLDOWN, "袭击")) {
			return;
		}

		float damage = SpiritAttack.damage(player, ATTACK_MULTIPLIER);
		DamageSource source = ModDamageSources.ghost(player.getWorld());
		float dealt = 0f;
		try {
			if (target instanceof GhostEntity ghost) {
				int before = ghost.getSpiritualStrength();
				ghost.handleSkillSpiritDamage(player, damage);
				dealt = Math.max(0, before - ghost.getSpiritualStrength());
			} else if (target instanceof PlayerEntity victim) {
				dealt = PlayerEvents.handleSpiritDamage(victim, damage, damage, source);
			} else {
				float before = target.getHealth();
				target.damage(source, damage);
				dealt = Math.max(0f, before - target.getHealth());
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无念鬼袭击结算异常: {}",
					ExistenceOrNothingness.MOD_ID, target.getName().getString(), t);
		}

		// 统一表现：黑色粒子 + 主包施法音效
		if (player.getWorld() instanceof ServerWorld world) {
			AttackFX.play(world, target);
		}
		onSkillSucceeded(player);
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.attack_hit",
				target.getName().getString(), String.format("%.1f", dealt)), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无念鬼袭击命中 {}，造成 {} 点灵异伤害（等级 {}，倍率 150%）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), String.format("%.1f", dealt), level);
	}

	// ------------------------------------------------------------------
	// V：断念
	// ------------------------------------------------------------------

	/** V（四级 · 鬼域技能一）：断念 —— 让准星目标在一段时间内「起不了念头」。 */
	private static void breakThought(ServerPlayerEntity player, int level) {
		breakThought(player, level, null);
	}

	/**
	 * 断念（可指定目标）。
	 *
	 * <p>{@code forcedTarget} 不为 null 时不再按准星找目标 ——
	 * 无我代打要封的是「身体正在打的那只」，而不是玩家视角里那只。
	 */
	private static void breakThought(ServerPlayerEntity player, int level, LivingEntity forcedTarget) {
		if (level < LV_BREAK) {
			needLevel(player, LV_BREAK, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		if (misfire(player)) {
			return;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wunian_break")) {
			sendCooldown(player, "eon_wunian_break");
			return;
		}

		double radius = domainRadius(player);
		LivingEntity target = forcedTarget != null ? forcedTarget
				: pickTarget(player, WunianAttackRules::hasThought, radius);
		if (target == null) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID
							+ (hasThoughtlessNearby(player, radius)
							? ".wunian.no_thought" : ".wunian.no_target")), true);
			return;
		}
		// 代打 forcedTarget 也可能是回放体：挂封印前直接跳过（WunianSeal.apply 另有汇聚兜底）
		if (EchoEntity.isMemoryReplay(target)) {
			return;
		}
		GhostDomainManager.setSkillCooldown(player, "eon_wunian_break", BREAK_COOLDOWN);
		WunianSeal.apply(target, BREAK_DURATION, true);
		if (!SkillCast.noRevival()) {
			WunianRevival.addBreak(player);
		}
		onSkillSucceeded(player);

		if (player.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(ParticleTypes.SCULK_SOUL,
					target.getX(), target.getBodyY(0.5), target.getZ(),
					16, 0.3, 0.5, 0.3, 0.02);
			world.spawnParticles(ParticleTypes.ENCHANT,
					target.getX(), target.getBodyY(0.8), target.getZ(),
					24, 0.5, 0.6, 0.5, 0.4);
		}
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.break_on",
				target.getName().getString()), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无念鬼断念：{}（等级 {}，复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), level,
				WunianRevival.skillGain(player, WunianRevival.BREAK_GAIN));
	}

	// ------------------------------------------------------------------
	// G：沉寂
	// ------------------------------------------------------------------

	/**
	 * G（七级 · 鬼域技能二）：沉寂。
	 *
	 * <p>覆盖<b>整个鬼域</b>（半径取当前鬼域半径），所有有念头的生物（自己除外）：
	 * 挂本模组的「念头被压住」20 秒（不能攻击 / 用技能），并挂本体的
	 * {@code smfs:silence} —— 玩家 / 普通生物 3 秒（无法移动、失明、灵异属性归零），
	 * 厉鬼按封印时长 20 秒（压制 + 关鬼域 + 停击杀规则，由 {@link WunianSeal#apply} 负责）。
	 */
	private static void silence(ServerPlayerEntity player, int level) {
		if (level < LV_SILENCE) {
			needLevel(player, LV_SILENCE, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		if (misfire(player)) {
			return;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wunian_silence")) {
			sendCooldown(player, "eon_wunian_silence");
			return;
		}

		double radius = domainRadius(player);
		Box box = player.getBoundingBox().expand(radius);
		int count = 0;
		for (LivingEntity target : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e != player && !e.isSpectator() && !EchoEntity.isMemoryReplay(e)
						&& WunianAttackRules.hasThought(e))) {
			if (target instanceof PlayerEntity other && other.isCreative()) {
				continue;
			}
			WunianSeal.apply(target, SILENCE_DURATION, false);
			count++;
		}

		if (count <= 0) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.silence_none"), true);
			return;
		}
		GhostDomainManager.setSkillCooldown(player, "eon_wunian_silence", SILENCE_COOLDOWN);
		if (!SkillCast.noRevival()) {
			WunianRevival.addSilence(player);
		}
		onSkillSucceeded(player);

		if (player.getWorld() instanceof ServerWorld world) {
			int points = 64;
			for (int i = 0; i < points; i++) {
				double angle = Math.PI * 2.0 * i / points;
				double dx = Math.cos(angle) * radius * 0.55;
				double dz = Math.sin(angle) * radius * 0.55;
				world.spawnParticles(ParticleTypes.SQUID_INK,
						player.getX() + dx, player.getY() + 0.4, player.getZ() + dz,
						1, 0.0, 0.1, 0.0, 0.0);
			}
		}
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.silence_on", count), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无念鬼沉寂：压灭 {} 个念头（半径 {}，等级 {}，复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), count,
				String.format("%.1f", radius), level,
				WunianRevival.skillGain(player, WunianRevival.SILENCE_GAIN));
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
				"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.tenth_locked"), true);
	}

	// ------------------------------------------------------------------
	// 周期逻辑
	// ------------------------------------------------------------------

	private static void onWorldTick(ServerWorld world) {
		if (world.getTime() % 20L != 0L) {
			return;
		}
		var players = world.getPlayers();
		if (players.isEmpty()) {
			return;
		}
		for (ServerPlayerEntity player : players) {
			try {
				tickPlayer(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 无念鬼技能 tick 异常: {}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
		}
	}

	private static void tickPlayer(ServerPlayerEntity player) {
		int level = ghostLevel(player);
		if (level <= 0) {
			// 不再驾驭无念鬼：清掉失控残留，并把客户端失灵率归零
			WunianRunaway.forget(player.getUuid());
			if (LAST_CONTROL.remove(player.getUuid()) != null) {
				ModNetworking.sendControl(player, 0);
			}
			return;
		}

		// 驾驭期间每秒自动复苏；无闻 / 无视按等级削减
		WunianRevival.growAuto(player);
		// 失控每秒恢复 5 点
		WunianRunaway.decay(player);
		syncControl(player);

		// 兜底：本体技能派发只认主鬼
		ensureMainGhost(player);
	}

	/**
	 * 当前操作失灵百分比。
	 *
	 * <p>两段相加：复苏曲线（0~45%）+ 失控等级的一半（0~50%），总上限 95%；
	 * 再减去无闻 / 无视的压制：两只等级合计每 1 级压 1 点，最多压 20 点。
	 * 所以同时驾驭 10 级无闻 + 10 级无视时，同样的复苏 / 失控会低 20 个百分点。
	 */
	public static int controlLossPercent(PlayerEntity player) {
		// 神格免疫 · 五无归一：神的手不会被无念鬼抢走
		if (he.god.GodImmunity.active(player)) {
			return 0;
		}
		int level = ghostLevel(player);
		if (level <= 0) {
			return 0;
		}
		double ratio = Math.max(0f, Math.min(1f, revivalRatio(player)));
		double base = 0.02 * (level - 1) + 0.30 * ratio;
		base = Math.max(0.0, Math.min(MAX_REVIVAL_LOSS / 100.0, base));
		int total = (int) Math.round(base * 100.0) + WunianRunaway.failureBonus(player);
		total -= suppression(player);
		return Math.max(0, Math.min(MAX_TOTAL_LOSS, total));
	}

	/** 无闻 / 无视对无念鬼副作用的压制点数（0~20）。 */
	public static int suppression(PlayerEntity player) {
		int wuwen = Math.max(0, WuwenSkillController.ghostLevel(player));
		int wushi = Math.max(0, WushiSkillController.ghostLevel(player));
		int sum = Math.min(20, wuwen + wushi);
		return (int) Math.round(MAX_SUPPRESSION * sum / 20.0);
	}

	/**
	 * 无念鬼对「无闻 / 无视副作用」的压制级数：每 5 级压 1 级，最多 2 级。
	 *
	 * <p>例：无视鬼 10 级 + 无念鬼 10 级 → 视力损失从 10 级降到 8 级。
	 */
	public static int sensorySuppression(PlayerEntity player) {
		return Math.max(0, Math.min(SenseState.MAX_LEVEL, ghostLevel(player))) / 5;
	}

	/**
	 * 把无闻 / 无视的被动视听损失等级按无念鬼等级压低。
	 *
	 * @param baseLevel 原始被动等级（0~10）
	 * @return 压制后的等级（0~10）；0 表示副作用被完全压掉
	 */
	public static int suppressSensoryLoss(PlayerEntity player, int baseLevel) {
		if (baseLevel <= 0) {
			return 0;
		}
		return Math.max(0, baseLevel - sensorySuppression(player));
	}

	/** 把百分比同步给客户端（只在变化时发包）。 */
	private static void syncControl(ServerPlayerEntity player) {
		int percent = controlLossPercent(player);
		Integer last = LAST_CONTROL.get(player.getUuid());
		if (last == null || last.intValue() != percent) {
			LAST_CONTROL.put(player.getUuid(), percent);
			ModNetworking.sendControl(player, percent);
		}
	}

	/** 技能成功结算后的统一收尾：失控 + 同步失灵率。 */
	private static void onSkillSucceeded(ServerPlayerEntity player) {
		// 代打借技不计失控：鬼替你出手还要涨你自己的失灵率，等于越打越残
		if (!SkillCast.noRevival()) {
			WunianRunaway.onSkillUsed(player);
		}
		syncControl(player);
	}

	/** 掷一次「操作失灵」。失败时给玩家一句提示并返回 true。 */
	private static boolean misfire(ServerPlayerEntity player) {
		int percent = controlLossPercent(player);
		if (percent <= 0 || RANDOM.nextInt(100) >= percent) {
			return false;
		}
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.misfire"), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无念鬼操作失灵（{}%，失控 {}/{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), percent,
				WunianRunaway.level(player), WunianRunaway.MAX);
		return true;
	}

	/**
	 * 兜底：把无念鬼设为玩家主鬼。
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
			if (ExistenceOrNothingness.WUNIAN_GHOST.equals(mainType)) {
				return;
			}
			boolean broken = mainType == null || mainType.isEmpty() || "null".equals(mainType);
			if (!broken && MainGhostManager.hasMainGhost(player)) {
				return;
			}
			MainGhostManager.setMainGhostSlot(player, slot);
			ExistenceOrNothingness.LOGGER.info("[{}] 已把无念鬼设为 {} 的主鬼(槽{}，原主鬼槽{} 类型{})",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), slot, mainSlot, mainType);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 设置无念鬼主鬼失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 玩家当前的无念鬼等级；没驾驭返回 0。 */
	public static int ghostLevel(PlayerEntity player) {
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api == null || player == null) {
			return 0;
		}
		int copied = GuiXiangState.copiedLevel(player, ExistenceOrNothingness.WUNIAN_GHOST);
		if (copied > 0) {
			return copied;
		}
		try {
			return api.getGhostTypeLevel(player, ExistenceOrNothingness.WUNIAN_GHOST);
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 复苏进度 0.0 ~ 1.0。 */
	public static float revivalRatio(PlayerEntity player) {
		int[] progress = WunianRevival.progress(player);
		if (progress == null || progress[1] <= 0) {
			return 0f;
		}
		return Math.max(0f, Math.min(1f, (float) progress[0] / (float) progress[1]));
	}

	/** 找到无念鬼所在的驾驭槽，没有返回 -1。 */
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
				if (ExistenceOrNothingness.WUNIAN_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					return i;
				}
			} catch (Throwable ignored) {
				// 槽位不可读
			}
		}
		return -1;
	}

	/**
	 * 当前是否张开了任何鬼域（无闻 / 无视的黑域或本体任意鬼域）。
	 *
	 * <p>没有鬼域时<b>静默返回</b>：主包 {@code toggleGhostDomain} 找不到可用鬼域
	 * 就是直接 return，这里保持同样的处理方式，不给任何提示。
	 */
	private static boolean requireDomain(ServerPlayerEntity player) {
		// 无我代打借技：这一段施法不看鬼域（见 SkillCast）
		// 断念 / 沉寂是鬼域技能：没有鬼域就必须提示，不能空放
		if (SkillCast.domainFree() || GhostDomainManager.isGhostDomainActive(player)) {
			return true;
		}
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".domain_required"), true);
		return false;
	}

	/** 当前鬼域半径（「整个鬼域」）。 */
	private static double domainRadius(ServerPlayerEntity player) {
		int level = Math.max(1, GhostDomainManager.getCurrentLevel(player));
		return Math.max(1, GhostDomainManager.getDomainRadius(player, level));
	}

	/** 准星方向 20° 内最近的一个满足条件的目标。 */
	private static LivingEntity pickTarget(ServerPlayerEntity player, Predicate<LivingEntity> filter,
										   double range) {
		Vec3d eye = player.getEyePos();
		Vec3d look = player.getRotationVec(1.0f);
		Box box = player.getBoundingBox().expand(range);
		LivingEntity best = null;
		double bestDot = COS_20_DEG;
		double bestDist = Double.MAX_VALUE;

		for (LivingEntity e : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e != player && !EchoEntity.isMemoryReplay(e) && filter.test(e))) {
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

	/** 附近是否有「没有念头」的东西，用于没有命中时给一句更准确的提示。 */
	private static boolean hasThoughtlessNearby(ServerPlayerEntity player, double range) {
		Box box = player.getBoundingBox().expand(range);
		for (LivingEntity e : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> !EchoEntity.isMemoryReplay(e) && WunianAttackRules.isThoughtless(e))) {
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

	private static void forget(UUID id) {
		LAST_CONTROL.remove(id);
		WunianRunaway.forget(id);
	}
}
