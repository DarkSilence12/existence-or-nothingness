package he.bell;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.registry.ModSounds;
import he.ritual.AnomalyEffects;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.class_1799;
import net.minecraft.class_238;
import net.minecraft.class_2398;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3419;

/**
 * 异类的第四个念头：<b>第五声</b>。
 *
 * <p>16 格内所有鬼（含别人的）硬直 3 秒，代价 3 点铃魂，冷却 5 分钟。
 *
 * <h2>硬直怎么实现</h2>
 * 本体 {@code GhostEntity} 没有现成的「眩晕」API，但它有
 * {@code setGhostBehaviorsEnabled(boolean)}：关掉之后鬼的整套行为（索敌、追击、
 * 攻击、鬼域动作）都会停。这里关掉它并清空所有目标，3 秒后再恢复成原来的状态。
 *
 * <p>被压住的鬼同时清掉 chase / attack / faction 三种目标，否则行为关了、
 * 目标还挂着，恢复的瞬间会立刻扑上来。
 *
 * @author 长河
 * @license MIT
 */
public final class FifthBell {

	/** 生效半径。 */
	public static final int RANGE = 16;

	/** 硬直时长：3 秒。 */
	public static final int STUN_TICKS = 60;

	/** 消耗铃魂。 */
	public static final int ENERGY_COST = 3;

	/** 冷却：5 分钟。 */
	public static final long COOLDOWN_MS = 300_000L;

	/** 冷却键。 */
	public static final String COOLDOWN_KEY = "fifth";

	/** 正在硬直中的鬼。 */
	private static final class Stun {
		int ticks;
		boolean previousBehaviors;
		class_3218 world;

		Stun(int ticks, boolean previousBehaviors, class_3218 world) {
			this.ticks = ticks;
			this.previousBehaviors = previousBehaviors;
			this.world = world;
		}
	}

	private static final Map<UUID, Stun> STUNNED = new HashMap<>();

	private FifthBell() {
	}

	/**
	 * 摇第五声。
	 *
	 * @return {@code true} 表示真的发动了（范围里没有鬼时不扣魂、不进冷却）
	 */
	public static boolean trigger(class_3222 player, class_1799 stack) {
		if (player == null || stack == null || stack.method_7960()) {
			return false;
		}
		if (!AnomalyEffects.isAnomaly(player)) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.not"), true);
			return false;
		}
		if (!(player.method_37908() instanceof class_3218 world)) {
			return false;
		}
		long cooldown = BellCooldowns.remaining(player, COOLDOWN_KEY);
		if (cooldown > 0L) {
			player.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.cooldown",
					BellCooldowns.format(cooldown)), true);
			return false;
		}
		if (BellEnergy.get(stack) < ENERGY_COST) {
			player.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.no_energy",
					ENERGY_COST), true);
			return false;
		}
		class_238 box = player.method_5829().method_1014(RANGE);
		List<GhostEntity> ghosts = world.method_8390(GhostEntity.class, box,
				GhostEntity::method_5805);
		if (ghosts.isEmpty()) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.no_ghost"), true);
			return false;
		}
		BellEnergy.set(stack, Math.max(0, BellEnergy.get(stack) - ENERGY_COST));
		BellCooldowns.set(player, stack, COOLDOWN_KEY, COOLDOWN_MS);
		for (GhostEntity ghost : ghosts) {
			stun(ghost);
		}
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.done",
				ghosts.size()), true);
		world.method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
				ModSounds.RITUAL_BELL, class_3419.field_15248, 3.0f, 0.42f);
		world.method_14199(class_2398.field_23114, player.method_23317(), player.method_23323(0.8),
				player.method_23321(), 80, RANGE / 2.0, 1.2, RANGE / 2.0, 0.02);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 摇了第五声：{} 只鬼硬直 {} tick",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				ghosts.size(), STUN_TICKS);
		return true;
	}

	private static void stun(GhostEntity ghost) {
		stunQuietly(ghost, true);
		Stun previous = STUNNED.get(ghost.method_5667());
		boolean wasEnabled = previous == null ? true : previous.previousBehaviors;
		STUNNED.put(ghost.method_5667(),
				new Stun(STUN_TICKS, wasEnabled, (class_3218) ghost.method_37908()));
	}

	private static void stunQuietly(GhostEntity ghost, boolean stopNow) {
		try {
			if (stopNow) {
				ghost.setGhostBehaviorsEnabled(false);
			}
			ghost.setChaseTarget(null);
			ghost.setAttackTarget(null);
			ghost.setGhostFactionTarget(null);
			ghost.method_5980(null);
			ghost.method_5942().method_6340();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 第五声压鬼失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 每 tick 推进：到点的鬼恢复行为。 */
	public static void tick(class_3218 world) {
		if (STUNNED.isEmpty()) {
			return;
		}
		var iterator = STUNNED.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Stun> entry = iterator.next();
			Stun state = entry.getValue();
			if (state.world != world) {
				continue;
			}
			var entity = world.method_14190(entry.getKey());
			if (entity == null) {
				iterator.remove();
				continue;
			}
			if (!(entity instanceof GhostEntity ghost) || !ghost.method_5805()) {
				iterator.remove();
				continue;
			}
			if (state.ticks-- <= 0) {
				try {
					ghost.setGhostBehaviorsEnabled(state.previousBehaviors);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 第五声恢复鬼行为失败",
							ExistenceOrNothingness.MOD_ID, t);
				}
				iterator.remove();
			}
		}
	}

	public static void clear() {
		STUNNED.clear();
	}

	public static String describe() {
		return STUNNED.size() + " 只";
	}
}
