package he.skill;

import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.entity.EchoEntity;
import he.network.ModNetworking;
import he.registry.ModEffects;
import he.skill.memory.MemoryAccess;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 鬼母的技能逻辑（全部服务端判定）。
 *
 * <pre>
 *   K            灰白域 5.5 级（只开域，域内不加数值）
 *   J            腐朽之拥：8% 最大灵异强度 / 8% 最大生命（下限 70），
 *                上限 = 施法者灵异力量面板 ×1；成灰 15%（下限 150），
 *                每次 +5 复苏，连打 7 次停 3 秒
 *   V · 四级     记忆抹除：对人封「某一只鬼的某一个技能」10 秒；对鬼封杀人规律 10 秒
 *   G · 七级     回忆杀：对鬼需记忆标记，僵直 2 秒 + 封规律 5 秒 + 20% 真实伤害，
 *                强度 &lt;30% 永久死机（6 级以上 / Boss 只封 3 秒 + 重创）；对人拉进战斗副本
 *   N · 十级     记忆重启：只有存在异类可用，按 N 对 8 格内目标强行植入记忆线
 * </pre>
 *
 * <p>V / G / J 有 2 秒 / 1.5 秒 / 0.4 秒的引导；引导期间再次按键会被拒绝，
 * 引导结束后重新校验主鬼、等级、鬼域、目标距离，避免引导途中换鬼 / 跑出范围。
 *
 * <p>数值口径见设计基线 {@code 鬼母技能_驾驭物版_v1.7.md} §三–§六。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuSkillController {

	public static final int LV_MOLT = 4;
	public static final int LV_RECALL = 7;
	public static final int LV_RESTART = 10;

	/** J：8% 最大灵异强度 / 最大生命，下限 70；上限 = 施法者灵异力量面板 ×1。 */
	private static final float EMBRACE_PCT = 0.08f;
	private static final float EMBRACE_FLOOR = 70f;

	/** J 成灰：15% 最大灵异强度 / 最大生命，下限 150；上限同样 = 施法者灵异力量面板 ×1。 */
	private static final float ASH_PCT = 0.15f;
	private static final float ASH_FLOOR = 150f;

	/** 成灰门槛：3 层腐朽且目标当前灵异强度低于最大值的 20%。 */
	private static final float ASH_STRENGTH_RATIO = 0.20f;

	/** J 连击节流：连打 7 次后停 3 秒（设计 §四：连续 7–8 次停 3 秒）。 */
	private static final int EMBRACE_BURST_LIMIT = 7;
	private static final int EMBRACE_BURST_REST = 60;

	/** J 起手 0.4 秒 = 8 tick。 */
	private static final int EMBRACE_CHANNEL = 8;

	/** J 判定距离 3 格；二次校验留 0.75 格余量（1.2 秒拥抱里目标会轻微位移）。 */
	private static final float EMBRACE_RANGE = 3f;
	private static final float EMBRACE_RANGE_SLACK = 0.75f;

	/** V：16 格单点，2 秒引导，30 秒冷却，10 秒封禁。 */
	private static final int MOLT_COOLDOWN = 600;
	private static final int MOLT_CHANNEL = 40;
	private static final int MOLT_DURATION = GuimuSkillLock.LOCK_DURATION_SECONDS * 20;
	private static final float MOLT_RANGE = 16f;

	/** G：24 格单点，1.5 秒引导，45 秒冷却。 */
	private static final int RECALL_COOLDOWN = 900;
	private static final int RECALL_CHANNEL = 30;
	private static final float RECALL_RANGE = 24f;

	/** G 对鬼：僵直 2 秒。 */
	private static final int RECALL_STUN_TICKS = 40;

	/** G 对鬼：封一条杀人规律 5 秒；6 级以上 / Boss 只封 3 秒。 */
	private static final int RECALL_SEAL_TICKS = 100;
	private static final int RECALL_SEAL_TICKS_ELITE = 60;

	/** G 对鬼：20% 最大灵异强度真实伤害，总上限 = 施法者灵异力量 × 3。 */
	private static final float RECALL_DAMAGE_RATIO = 0.20f;
	private static final float RECALL_DAMAGE_CAP_MULTIPLIER = 3f;

	/** G 对鬼：强度低于 30% 永久死机；6 级以上或 Boss 不打死机。 */
	private static final float RECALL_DEADLOCK_RATIO = 0.30f;
	private static final int RECALL_ELITE_LEVEL = 6;

	/** 灰白域里落记忆标记的扫描半径（G 的标记前置：域内连待 3 秒）。 */
	private static final float DOMAIN_MARK_RADIUS = 16f;

	/** 准星判定：20° 锥角。 */
	private static final double COS_20_DEG = 0.94;

	private static final String CD_MOLT = "eon_guimu_molt";
	private static final String CD_RECALL = "eon_guimu_recall";
	private static final String CD_EMBRACE = "eon_guimu_embrace";

	private static final Map<UUID, Pending> PENDING = new HashMap<>();
	private static final Map<UUID, RuleSeal> RULE_SEALS = new HashMap<>();
	private static final Map<UUID, Stun> STUNS = new HashMap<>();

	/** J 的连击计数：连续命中 7 次后停 3 秒（设计 §四）。 */
	private static final Map<UUID, Integer> EMBRACE_BURST = new HashMap<>();

	private GuimuSkillController() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		GuimuDeadlockState.init();
		// 腐朽层的「削下去要还原」需要跨重启补账，所以自己挂生命周期
		GuimuRot.init();
		ServerTickEvents.END_SERVER_TICK.register(GuimuSkillController::onServerTick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				PENDING.remove(handler.player.getUuid());
				EMBRACE_BURST.remove(handler.player.getUuid());
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			releaseAllSeals();
			PENDING.clear();
			EMBRACE_BURST.clear();
			MemoryMark.clearAll();
			GuimuRot.clearAll();
			GuimuSkillLock.clearAll();
		});
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 鬼母技能控制器已挂载（J 腐朽层 / V 记忆抹除 / G 回忆杀 / N 记忆重启）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 客户端按键 -> 服务端判定
	// ------------------------------------------------------------------

	public static void onClientAction(ServerPlayerEntity player, byte action) {
		int level = ghostLevel(player);
		if (level <= 0) {
			player.sendMessage(Text.literal("你还没有驾驭鬼母").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		switch (action) {
			case ModNetworking.ACTION_ATTACK -> startEmbrace(player);
			case ModNetworking.ACTION_GUIMU_V -> startMolt(player, level);
			case ModNetworking.ACTION_GUIMU_G -> startRecall(player, level);
			case ModNetworking.ACTION_GUIMU_N -> restart(player, level);
			default -> { }
		}
	}

	// ------------------------------------------------------------------
	// V：记忆抹除
	// ------------------------------------------------------------------

	private static void startMolt(ServerPlayerEntity player, int level) {
		if (level < LV_MOLT) {
			needLevel(player, LV_MOLT, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		if (busy(player) || onCooldown(player, CD_MOLT)) {
			return;
		}
		LivingEntity target = pickTarget(player, GuimuSkillController::canAffect, MOLT_RANGE);
		if (target == null) {
			player.sendMessage(Text.literal("记忆抹除：准星 20° 内 16 格没有目标").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		begin(player, ModNetworking.ACTION_GUIMU_V, target, MOLT_CHANNEL, "记忆抹除");
	}

	private static void applyMolt(ServerPlayerEntity player, LivingEntity target) {
		if (ghostLevel(player) < LV_MOLT || !requireDomain(player)) {
			return;
		}
		if (target == null || player.squaredDistanceTo(target) > MOLT_RANGE * MOLT_RANGE) {
			player.sendMessage(Text.literal("记忆抹除：目标已经离开范围").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		if (!(target instanceof GhostEntity) && !(target instanceof PlayerEntity)) {
			player.sendMessage(Text.literal("记忆抹除：目标没有可抹的记忆").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		// 玩家侧要先确认「身上真的有鬼技能可封」，封不到就不该吃冷却
		if (target instanceof PlayerEntity victimCheck && !GuimuSkillLock.hasTamedGhost(victimCheck)) {
			player.sendMessage(Text.literal("记忆抹除：目标身上没有可抹的鬼技能").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}

		GhostDomainManager.setSkillCooldown(player, CD_MOLT, MOLT_COOLDOWN);
		GuimuRevival.addMolt(player);

		if (target instanceof GhostEntity ghost) {
			// 对鬼只封杀人规律 10 秒；「强度 < 30% 永久死机」是 G 的口径，V 不带（设计 §五 / §六）
			sealRules(ghost, MOLT_DURATION);
			// 「被 V 读取」是 G 记忆标记的三个来源之一
			MemoryMark.mark(ghost);
			player.sendMessage(Text.literal("记忆抹除：" + ghost.getName().getString()
					+ " 的杀人规律被封 10 秒").formatted(net.minecraft.util.Formatting.LIGHT_PURPLE), true);
		} else if (target instanceof PlayerEntity victim) {
			// 对玩家：从目标所有鬼槽随机选一只鬼，再随机封它的一个技能 10 秒；
			// 目标切到别的鬼用同名键位不受影响（GuimuSkillLock 内部按鬼类型判定）
			int skill = GuimuSkillLock.lockRandom(victim);
			GuimuSkillLock.notifyLocked(victim, skill);
			player.sendMessage(Text.literal("记忆抹除：封住了 "
					+ victim.getName().getString() + " 的 "
					+ GuimuSkillLock.lockedGhostType(victim) + " "
					+ GuimuSkillLock.skillLabel(skill) + "（10 秒）")
					.formatted(net.minecraft.util.Formatting.LIGHT_PURPLE), true);
		}

		fx(player, target, ParticleTypes.SCULK_SOUL, 20);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的鬼母记忆抹除命中 {}（复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), GuimuRevival.MOLT_GAIN);
	}

	// ------------------------------------------------------------------
	// G：回忆杀
	// ------------------------------------------------------------------

	private static void startRecall(ServerPlayerEntity player, int level) {
		if (level < LV_RECALL) {
			needLevel(player, LV_RECALL, level);
			return;
		}
		if (!requireDomain(player)) {
			return;
		}
		if (busy(player) || onCooldown(player, CD_RECALL)) {
			return;
		}
		LivingEntity target = pickTarget(player, GuimuSkillController::canAffect, RECALL_RANGE);
		if (target == null) {
			player.sendMessage(Text.literal("回忆杀：准星 20° 内 24 格没有目标").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		begin(player, ModNetworking.ACTION_GUIMU_G, target, RECALL_CHANNEL, "回忆杀");
	}

	private static void applyRecall(ServerPlayerEntity player, LivingEntity target) {
		if (ghostLevel(player) < LV_RECALL || !requireDomain(player)) {
			return;
		}
		if (target == null || player.squaredDistanceTo(target) > RECALL_RANGE * RECALL_RANGE) {
			player.sendMessage(Text.literal("回忆杀：目标已经离开范围").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		if (!(target instanceof GhostEntity) && !(target instanceof PlayerEntity)) {
			player.sendMessage(Text.literal("回忆杀：目标没有可回放的记忆").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		// 对鬼必须先挂上记忆标记（域内待 3 秒 / 被 J 抱中 / 被 V 读取），对人不要求
		if (target instanceof GhostEntity ghostCheck && !MemoryMark.isMarked(ghostCheck)) {
			player.sendMessage(Text.literal("回忆杀：" + ghostCheck.getName().getString()
					+ " 还没被记忆标记（灰白域里待 3 秒、或被腐朽之拥抱住）")
					.formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}

		GhostDomainManager.setSkillCooldown(player, CD_RECALL, RECALL_COOLDOWN);
		GuimuRevival.addRecall(player);

		if (target instanceof GhostEntity ghost) {
			applyRecallOnGhost(player, ghost);
		} else if (target instanceof PlayerEntity victim) {
			// 对人不是意识空白，而是把双方拉进对方记忆基地的战斗副本：
			// 现实里留 20% 的壳，死斗结算完再各自回现实。
			// 失败原因（目标已在战斗中 / 副本建不出来）由战斗模块自己提示，这里不重复发。
			he.skill.memory.GuimuMemoryCombat.start(player, victim);
		}

		fx(player, target, ParticleTypes.ENCHANT, 28);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的鬼母回忆杀命中 {}（复苏 +{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), GuimuRevival.RECALL_GAIN);
	}

	/**
	 * G 对鬼的完整结算（设计 §六「对鬼」）。
	 *
	 * <p>僵直 2 秒 → 封一条杀人规律（5 秒，6 级以上 / Boss 只 3 秒）
	 * → 20% 最大灵异强度真实伤害（上限 = 施法者灵异力量 × 3）
	 * → 结算后强度低于 30% 时永久死机（6 级以上 / Boss 只重创，不打死机）。
	 *
	 * <p>伤害直接改 {@code setSpiritualStrength}，不走 {@code handleSkillSpiritDamage}，
	 * 所以目标的灵异抗性不参与减免，这就是设计里说的「真实伤害」。
	 */
	private static void applyRecallOnGhost(ServerPlayerEntity player, GhostEntity ghost) {
		boolean elite = isEliteTarget(ghost);
		int sealTicks = elite ? RECALL_SEAL_TICKS_ELITE : RECALL_SEAL_TICKS;

		// 标记是一次性的：命中即消耗，避免按住 G 连点白嫖
		MemoryMark.consume(ghost);
		stunGhost(ghost, RECALL_STUN_TICKS);
		sealRules(ghost, sealTicks);

		int max = Math.max(1, ghost.getMaxSpiritualStrength());
		float cap = Math.max(1f, spiritDamageOf(player) * RECALL_DAMAGE_CAP_MULTIPLIER);
		int raw = Math.max(1, Math.round(max * RECALL_DAMAGE_RATIO));
		int damage = Math.min(raw, Math.round(cap));
		int before = ghost.getSpiritualStrength();
		int after = Math.max(0, before - damage);
		try {
			ghost.setSpiritualStrength(after);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 回忆杀真实伤害写入失败：{}",
					ExistenceOrNothingness.MOD_ID, ghost.getName().getString(), t);
		}

		String name = ghost.getName().getString();
		if (elite) {
			player.sendMessage(Text.literal("回忆杀：" + name + " 等级过高，只被重创（-"
					+ (before - after) + " 强度，规律封 3 秒）")
					.formatted(net.minecraft.util.Formatting.GOLD), true);
			return;
		}
		if (after < max * RECALL_DEADLOCK_RATIO) {
			GuimuDeadlockState.apply(ghost);
			player.sendMessage(Text.literal("回忆杀：" + name
					+ " 的回忆被抽空，永久死机（- " + (before - after) + " 强度）")
					.formatted(net.minecraft.util.Formatting.DARK_PURPLE), true);
			return;
		}
		player.sendMessage(Text.literal("回忆杀：" + name + " 受到 " + (before - after)
				+ " 点真实伤害，规律封 5 秒、僵直 2 秒")
				.formatted(net.minecraft.util.Formatting.LIGHT_PURPLE), true);
	}

	/**
	 * 目标是否属于「6 级以上或 Boss」——这类只重创、不永久死机。
	 *
	 * <p>Boss 判定沿用本模组 {@link he.entity.LegendEntity}（传说鬼），
	 * 本体侧没有 {@code isBoss()} 接口，等级够高同样按精英处理。
	 */
	private static boolean isEliteTarget(GhostEntity ghost) {
		if (ghost instanceof he.entity.LegendEntity) {
			return true;
		}
		try {
			return ghost.getGhostLevel() >= RECALL_ELITE_LEVEL;
		} catch (Throwable t) {
			return false;
		}
	}

	/** 施法者的灵异力量（面板 spiritDamage，已含临时加成）。 */
	private static float spiritDamageOf(ServerPlayerEntity player) {
		// 与 v1.7 §一 口径一致：spiritDamage × tempSpiritDamageMultiplier + tempSpiritDamage。
		// 这样临时增幅也计入 J 的上限和 G 的 ×3 上限，避免只看裸面板。
		return SpiritAttack.panel(player);
	}

	// ------------------------------------------------------------------
	// J：腐朽之拥
	// ------------------------------------------------------------------

	private static void startEmbrace(ServerPlayerEntity player) {
		if (busy(player) || onCooldown(player, CD_EMBRACE)) {
			return;
		}
		LivingEntity target = pickTarget(player, GuimuSkillController::canAttack, EMBRACE_RANGE);
		if (target == null) {
			player.sendMessage(Text.literal("腐朽之拥：准星 20° 内 3 格没有目标").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		begin(player, ModNetworking.ACTION_ATTACK, target, EMBRACE_CHANNEL, "腐朽之拥");
	}

	private static void applyEmbrace(ServerPlayerEntity player, LivingEntity target) {
		float limit = EMBRACE_RANGE + EMBRACE_RANGE_SLACK;
		if (target == null || player.squaredDistanceTo(target) > limit * limit) {
			player.sendMessage(Text.literal("腐朽之拥：目标已经离开范围").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		if (!target.isAlive() || target.isSpectator()) {
			return;
		}

		// 成灰判定：3 层腐朽 + 目标当前灵异强度低于最大值的 20%（设计 §四）
		boolean ash = GuimuRot.stacks(target) >= GuimuRot.MAX_STACKS
				&& GuimuRot.belowRatio(target, ASH_STRENGTH_RATIO);
		// 上限 = 施法者灵异力量面板 ×1；下限仍按 70 / 150 兜底，
		// 面板低于下限时取下限，避免 8% 小伤害被压到 0。
		float panel = Math.max(0f, spiritDamageOf(player));
		float amount = ash
				? clampDamage(baseValueOf(target) * ASH_PCT, ASH_FLOOR, Math.max(ASH_FLOOR, panel))
				: clampDamage(baseValueOf(target) * EMBRACE_PCT, EMBRACE_FLOOR, Math.max(EMBRACE_FLOOR, panel));

		float dealt = 0f;
		try {
			if (target instanceof GhostEntity ghost) {
				int before = ghost.getSpiritualStrength();
				ghost.handleSkillSpiritDamage(player, amount);
				dealt = Math.max(0, before - ghost.getSpiritualStrength());
			} else if (target instanceof PlayerEntity victim) {
				DamageSource source = ModDamageSources.ghost(player.getWorld());
				dealt = PlayerEvents.handleSpiritDamage(victim, amount, amount, source);
			} else {
				DamageSource source = ModDamageSources.ghost(player.getWorld());
				float before = target.getHealth();
				target.damage(source, amount);
				dealt = Math.max(0f, before - target.getHealth());
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母腐朽之拥结算异常：{}",
					ExistenceOrNothingness.MOD_ID, target.getName().getString(), t);
		}

		// 腐朽层：每击一层，最多 3 层，10 秒脱落
		int stacks = GuimuRot.apply(target);
		// 每次 +5 复苏（设计 §四）
		GuimuRevival.addEmbrace(player);
		// 连打节流：连续 7 次后停 3 秒，不是每击都吃 20 秒 CD
		int burst = EMBRACE_BURST.merge(player.getUuid(), 1, Integer::sum);
		if (burst >= EMBRACE_BURST_LIMIT) {
			EMBRACE_BURST.put(player.getUuid(), 0);
			GhostDomainManager.setSkillCooldown(player, CD_EMBRACE, EMBRACE_BURST_REST);
			player.sendMessage(Text.literal("腐朽之拥：手臂腐朽到极限，需要停手 3 秒")
					.formatted(net.minecraft.util.Formatting.GRAY), true);
		}

		fx(player, target, ParticleTypes.SQUID_INK, 18);
		player.sendMessage(Text.literal("腐朽之拥：" + target.getName().getString()
				+ " 受到 " + String.format("%.1f", dealt) + " 点灵异伤害"
				+ "（腐朽 " + stacks + " 层" + (ash ? "，成灰" : "") + "）")
				.formatted(ash ? net.minecraft.util.Formatting.DARK_PURPLE : net.minecraft.util.Formatting.LIGHT_PURPLE),
				true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的鬼母腐朽之拥命中 {}，造成 {} 点灵异伤害（腐朽 {} 层{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				target.getName().getString(), String.format("%.1f", dealt), stacks, ash ? "，成灰" : "");
	}

	/** 百分比伤害的基准：鬼取最大灵异强度，其余取最大生命。 */
	private static float baseValueOf(LivingEntity target) {
		if (target instanceof GhostEntity ghost) {
			return Math.max(1, ghost.getMaxSpiritualStrength());
		}
		return Math.max(1f, target.getMaxHealth());
	}

	/** 按设计夹到 [下限, 上限]。 */
	private static float clampDamage(float raw, float floor, float cap) {
		return Math.max(floor, Math.min(cap, raw));
	}

	// ------------------------------------------------------------------
	// N：记忆重启（强行植入记忆线）
	// ------------------------------------------------------------------

	private static void restart(ServerPlayerEntity player, int level) {
		if (level < LV_RESTART) {
			needLevel(player, LV_RESTART, level);
			return;
		}
		if (!MemoryAccess.isExistenceAnomaly(player)) {
			player.sendMessage(Text.literal("记忆重启只有存在异类才能用").formatted(net.minecraft.util.Formatting.GRAY), true);
			return;
		}
		// 门禁（异类 / 冷却 / 8 格目标 / +40 复苏）统一在记忆线管理器里，
		// 这样「相处」和「强行植入」两条路走同一份线表，不会各写一套条件。
		he.skill.memory.MemoryLineManager.implant(player, null);
	}

	// ------------------------------------------------------------------
	// 引导
	// ------------------------------------------------------------------

	private static void begin(ServerPlayerEntity player, byte action, LivingEntity target,
							  int duration, String name) {
		PENDING.put(player.getUuid(), new Pending(action, target.getUuid(),
				player.getWorld().getTime(), duration));
		player.sendMessage(Text.literal(name + " · 引导中").formatted(net.minecraft.util.Formatting.GRAY), true);
	}

	private static boolean busy(ServerPlayerEntity player) {
		if (PENDING.containsKey(player.getUuid())) {
			player.sendMessage(Text.literal("正在引导上一个记忆技能").formatted(net.minecraft.util.Formatting.GRAY), true);
			return true;
		}
		return false;
	}

	/** 潜行袭击打开记忆基地时，取消正在读条的 V/G/J，避免界面打开后还结算一次。 */
	public static void cancelPending(ServerPlayerEntity player) {
		if (player != null) {
			PENDING.remove(player.getUuid());
		}
	}

	private static void tickPending(MinecraftServer server) {
		if (PENDING.isEmpty()) {
			return;
		}
		List<Map.Entry<UUID, Pending>> snapshot = new ArrayList<>(PENDING.entrySet());
		for (Map.Entry<UUID, Pending> entry : snapshot) {
			UUID id = entry.getKey();
			Pending pending = entry.getValue();
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(id);
			if (player == null || !player.isAlive()) {
				PENDING.remove(id);
				continue;
			}
			if (player.getWorld().getTime() - pending.start() < pending.duration()) {
				continue;
			}
			PENDING.remove(id);
			LivingEntity target = resolveTarget(player, pending.target());
			switch (pending.action()) {
				case ModNetworking.ACTION_GUIMU_V -> applyMolt(player, target);
				case ModNetworking.ACTION_GUIMU_G -> applyRecall(player, target);
				case ModNetworking.ACTION_ATTACK -> applyEmbrace(player, target);
				default -> { }
			}
		}
	}

	private static LivingEntity resolveTarget(ServerPlayerEntity player, UUID targetId) {
		if (targetId == null || !(player.getWorld() instanceof ServerWorld world)) {
			return null;
		}
		Entity entity = world.getEntity(targetId);
		return entity instanceof LivingEntity living ? living : null;
	}

	// ------------------------------------------------------------------
	// 周期逻辑
	// ------------------------------------------------------------------

	private static void onServerTick(MinecraftServer server) {
		tickPending(server);
		tickRuleSeals();
		tickStuns();

		if (server.getTicks() % 20 != 0) {
			return;
		}
		GuimuSkillLock.cleanup(server);
		GuimuDeadlockState.tick(server);
		MemoryMark.tick(server);
		GuimuRot.tick(server);
		// 域内标记的进度表是全局的：一轮扫描要覆盖所有鬼母，不能按人各扫一轮
		MemoryMark.beginDomainScan();
		try {
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				try {
					tickPlayer(player);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母技能 tick 异常：{}",
							ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
				}
			}
		} finally {
			MemoryMark.endDomainScan();
		}
	}

	private static void tickPlayer(ServerPlayerEntity player) {
		int level = ghostLevel(player);
		if (level <= 0) {
			return;
		}
		// 1.20.52：鬼母复苏值不再随驾驭时间每秒自动增长，只在实际进出记忆基地时各结算一次。
		GuimuDomain.refresh(player);
		ensureMainGhost(player);
		scanDomainMarks(player);
	}

	/**
	 * 灰白域里的「记忆标记」扫描（每秒一次，只在本人的域开着时做）。
	 *
	 * <p>域内连续待满 3 秒的目标落标记，离开域即重新计时；
	 * 进度的开始 / 结束由 {@link #onServerTick} 统一包住，
	 * 这样多个鬼母同屏时不会互相清掉对方的进度。
	 */
	private static void scanDomainMarks(ServerPlayerEntity player) {
		if (!GuimuDomain.isActive(player) && !GhostDomainManager.isGhostDomainActive(player)) {
			return;
		}
		Box box = player.getBoundingBox().expand(DOMAIN_MARK_RADIUS);
		for (LivingEntity entity : player.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e != player && canAffect(e))) {
			if (entity.squaredDistanceTo(player) > DOMAIN_MARK_RADIUS * DOMAIN_MARK_RADIUS) {
				continue;
			}
			MemoryMark.touchDomain(entity);
		}
	}

	// ------------------------------------------------------------------
	// 封杀人规律 / 僵直
	// ------------------------------------------------------------------

	private static void sealRules(GhostEntity ghost, int duration) {
		// 封规律必须同时断追杀：只关规则的话，鬼仍会用普通攻击追着人打。
		// 先清仇恨，再关规则；即使关规则抛错，也不会留下一个仍在追人的鬼。
		dropAggro(ghost);
		try {
			ghost.disableKillingRules();
			if (ghost.getWorld() instanceof ServerWorld world) {
				RULE_SEALS.put(ghost.getUuid(), new RuleSeal(world, ghost.getUuid(),
						world.getTime() + duration));
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 封杀人规律失败：{}",
					ExistenceOrNothingness.MOD_ID, ghost.getName().getString(), t);
		}
	}

	private static void tickRuleSeals() {
		if (RULE_SEALS.isEmpty()) {
			return;
		}
		Iterator<Map.Entry<UUID, RuleSeal>> iterator = RULE_SEALS.entrySet().iterator();
		while (iterator.hasNext()) {
			RuleSeal seal = iterator.next().getValue();
			Entity entity = seal.world().getEntity(seal.id());
			if (entity instanceof GhostEntity ghost) {
				if (seal.world().getTime() >= seal.until()) {
					if (!GuimuDeadlockState.isDeadlocked(ghost.getUuid())) {
						try {
							ghost.enableKillingRules();
						} catch (Throwable ignored) {
							// 鬼已经不支持杀人规律开关，跳过
						}
					}
					iterator.remove();
				}
			} else if (seal.world().getTime() >= seal.until() + 200L) {
				// 鬼被卸载 / 死亡：多等 10 秒后清掉记录，避免表无限增长
				iterator.remove();
			}
		}
	}

	/** 把鬼的仇恨、攻击、追击目标全部清空，防止它被封规律后还用普通攻击追人（设计 §五）。 */
	private static void dropAggro(GhostEntity ghost) {
		try {
			ghost.setTarget(null);
			ghost.setAttackTarget(null);
			ghost.setChaseTarget(null);
			ghost.setChasing(false);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 清空鬼的攻击目标失败：{}",
					ExistenceOrNothingness.MOD_ID, ghost.getName().getString(), t);
		}
	}

	private static void stunGhost(GhostEntity ghost, int duration) {
		try {
			ghost.setMovementDisabled(true);
			ghost.setGhostBehaviorsEnabled(false);
			dropAggro(ghost);
			if (ghost.getWorld() instanceof ServerWorld world) {
				STUNS.put(ghost.getUuid(), new Stun(world, ghost.getUuid(),
						world.getTime() + duration));
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母僵直失败：{}",
					ExistenceOrNothingness.MOD_ID, ghost.getName().getString(), t);
		}
	}

	private static void tickStuns() {
		if (STUNS.isEmpty()) {
			return;
		}
		Iterator<Map.Entry<UUID, Stun>> iterator = STUNS.entrySet().iterator();
		while (iterator.hasNext()) {
			Stun stun = iterator.next().getValue();
			Entity entity = stun.world().getEntity(stun.id());
			if (entity instanceof GhostEntity ghost) {
				if (stun.world().getTime() >= stun.until()) {
					if (!GuimuDeadlockState.isDeadlocked(ghost.getUuid())) {
						try {
							ghost.setMovementDisabled(false);
							ghost.setGhostBehaviorsEnabled(true);
						} catch (Throwable ignored) {
							// 同上
						}
					}
					iterator.remove();
				}
			} else if (stun.world().getTime() >= stun.until() + 200L) {
				iterator.remove();
			}
		}
	}

	/** 服务器停 / 换档前把杀人规律和移动恢复，避免 NBT 留下永久封禁。 */
	private static void releaseAllSeals() {
		for (RuleSeal seal : RULE_SEALS.values()) {
			Entity entity = seal.world().getEntity(seal.id());
			if (entity instanceof GhostEntity ghost && !GuimuDeadlockState.isDeadlocked(ghost.getUuid())) {
				try {
					ghost.enableKillingRules();
				} catch (Throwable ignored) {
					// 同上
				}
			}
		}
		for (Stun stun : STUNS.values()) {
			Entity entity = stun.world().getEntity(stun.id());
			if (entity instanceof GhostEntity ghost && !GuimuDeadlockState.isDeadlocked(ghost.getUuid())) {
				try {
					ghost.setMovementDisabled(false);
					ghost.setGhostBehaviorsEnabled(true);
				} catch (Throwable ignored) {
					// 同上
				}
			}
		}
		RULE_SEALS.clear();
		STUNS.clear();
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 玩家当前的鬼母等级；没驾驭返回 0。 */
	public static int ghostLevel(PlayerEntity player) {
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api == null || player == null) {
			return 0;
		}
		try {
			return api.getGhostTypeLevel(player, ExistenceOrNothingness.GUIMU_GHOST);
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 找到鬼母所在的驾驭槽，没有返回 -1。 */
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
				if (ExistenceOrNothingness.GUIMU_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					return i;
				}
			} catch (Throwable ignored) {
				// 槽位不可读
			}
		}
		return -1;
	}

	/** 这个玩家现在的主鬼是不是鬼母。 */
	public static boolean isMainGuimu(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return false;
		}
		try {
			int slot = MainGhostManager.getMainGhostSlot(player);
			if (slot < 0) {
				return false;
			}
			return ExistenceOrNothingness.GUIMU_GHOST.equals(api.getGhostTypeInSlot(player, slot));
		} catch (Throwable t) {
			return false;
		}
	}

	private static boolean requireDomain(ServerPlayerEntity player) {
		if (GhostDomainManager.isGhostDomainActive(player) || GuimuDomain.isActive(player)) {
			return true;
		}
		player.sendMessage(Text.literal("先按 K 张开鬼母灰白域").formatted(net.minecraft.util.Formatting.GRAY), true);
		return false;
	}

	private static boolean onCooldown(ServerPlayerEntity player, String key) {
		if (!GhostDomainManager.isSkillOnCooldown(player, key)) {
			return false;
		}
		long left = GhostDomainManager.getSkillCooldownRemaining(player, key);
		player.sendMessage(Text.literal("冷却中：" + String.format("%.1f", left / 20.0) + " 秒")
				.formatted(net.minecraft.util.Formatting.GRAY), true);
		return true;
	}

	private static void needLevel(ServerPlayerEntity player, int need, int level) {
		player.sendMessage(Text.literal("鬼母等级不够：需要 " + need + " 级，当前 " + level + " 级")
				.formatted(net.minecraft.util.Formatting.GRAY), true);
	}

	private static boolean canAffect(LivingEntity entity) {
		if (entity == null || entity.isSpectator() || EchoEntity.isMemoryReplay(entity)) {
			return false;
		}
		if (entity instanceof PlayerEntity player) {
			return !player.isCreative();
		}
		// 鬼母的技能只对有记忆的东西生效：玩家 / 厉鬼；动物、村民不走这一套
		return entity instanceof GhostEntity;
	}

	/** J 是纯袭击：普通生物也能打；只排掉旁观、回放体和创造玩家。 */
	private static boolean canAttack(LivingEntity entity) {
		if (entity == null || entity.isSpectator() || EchoEntity.isMemoryReplay(entity)) {
			return false;
		}
		return !(entity instanceof PlayerEntity player && player.isCreative());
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
				e -> e != player && filter.test(e))) {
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

	private static float domainLevel(GhostEntity ghost) {
		float level = GuiyuDomainCompat.ghostLevel(ghost);
		if (level >= 0f) {
			return level;
		}
		return Math.max(ghost.getGhostDomainLevel(), ghost.getGhostDomainActualLevel());
	}

	/** 调试输出用：某只鬼的鬼域等级（日志 / 排查面板）。 */
	static float debugDomainLevel(GhostEntity ghost) {
		return domainLevel(ghost);
	}

	private static void fx(ServerPlayerEntity player, LivingEntity target,
						   net.minecraft.particle.ParticleEffect particle, int count) {
		if (player.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(particle,
					target.getX(), target.getBodyY(0.6), target.getZ(),
					count, 0.35, 0.5, 0.35, 0.02);
		}
	}

	/**
	 * 兜底：把鬼母设为玩家主鬼。
	 *
	 * <p>只有「完全没有主鬼」或「主鬼槽指向空槽」时才抢；
	 * 主鬼是别的有效鬼时不抢，尊重玩家选择。
	 */
	private static void ensureMainGhost(ServerPlayerEntity player) {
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
			if (ExistenceOrNothingness.GUIMU_GHOST.equals(mainType)) {
				return;
			}
			boolean broken = mainType == null || mainType.isEmpty() || "null".equals(mainType);
			if (!broken && MainGhostManager.hasMainGhost(player)) {
				return;
			}
			MainGhostManager.setMainGhostSlot(player, slot);
			ExistenceOrNothingness.LOGGER.info("[{}] 已把鬼母设为 {} 的主鬼(槽{}，原主鬼槽{} 类型{})",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), slot, mainSlot, mainType);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 设置鬼母主鬼失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private record Pending(byte action, UUID target, long start, int duration) {
	}

	private record RuleSeal(ServerWorld world, UUID id, long until) {
	}

	private record Stun(ServerWorld world, UUID id, long until) {
	}
}