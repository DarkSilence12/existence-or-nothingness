package he.skill;

import he.registry.ModEffects;
import net.minecraft.class_1293;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_3222;

/**
 * 无我鬼的「抹除意识」结算。
 *
 * <h2>它不造成伤害</h2>
 * 无我鬼的袭击不碰生命值，只挂一条「意识空白」：
 * 目标会站住、丢掉目标、不能用技能；玩家会丢失操作。
 *
 * <h2>时长按强度对撞</h2>
 * <pre>
 *   我的强度 = 面板最大灵异强度（为 0 时用鬼的 3200 兜底）
 *   对方强度 = 厉鬼当前强度 / 玩家最大强度 / 生物最大生命 × 10
 *   时长 = 基础秒数 × clamp(我的 / 对方, 0.3, 1.5)
 * </pre>
 * 基础秒数 = {@code 4 + 0.5 × 等级}（10 级 9 秒）。
 *
 * <h2>重复命中</h2>
 * 只刷新时长；每次命中让下一次的基础时长 -1 秒（最低 2 秒），
 * 60 秒后重置 —— 防止把目标永久控住。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoBlank {

	/** 鬼的强度兜底（面板被沉寂清零时用）。 */
	public static final int GHOST_STRENGTH = 3200;

	/** 最短 / 最长持续时间（tick）。 */
	public static final int MIN_TICKS = 40;
	public static final int MAX_TICKS = 300;

	private static final java.util.Map<java.util.UUID, StackRecord> STACKS = new java.util.HashMap<>();

	private WuwoBlank() {
	}

	/** 给目标挂一次意识空白（tick 数由调用方决定）。 */
	public static void apply(class_1309 target, int ticks) {
		if (target == null || !target.method_5805()) {
			return;
		}
		int duration = Math.max(MIN_TICKS, Math.min(MAX_TICKS, ticks));
		target.method_6092(new class_1293(
				ModEffects.WUWO_BLANK, duration, 0, false, false, true));
	}

	/**
	 * 按强度对撞结算一次抹除意识。
	 *
	 * @return 实际挂上的 tick 数；目标没有意识 / 不可被抹时返回 0
	 */
	public static int erase(class_1657 caster, class_1309 target) {
		if (caster == null || target == null || !target.method_5805()) {
			return 0;
		}
		if (!WuwoAttackRules.canPlayerAttack(target)) {
			return 0;
		}
		int level = WuwoSkillController.ghostLevel(caster);
		double baseSeconds = 4.0 + 0.5 * Math.max(0, level);
		// 重复命中衰减：每叠一次 -1 秒，最低 2 秒
		int stacked = stackCount(target);
		double seconds = Math.max(2.0, baseSeconds - stacked);
		double ratio = clamp(myStrength(caster) / targetStrength(target), 0.3, 1.5);
		int ticks = (int) Math.round(seconds * ratio * 20.0);
		apply(target, ticks);
		recordStack(target);
		return ticks;
	}

	/** 目标身上是否还有意识空白。 */
	public static boolean isBlank(class_1657 player) {
		return player != null && player.method_6059(ModEffects.WUWO_BLANK);
	}

	/** 当前剩余 tick（调试 / 提示用）。 */
	public static int remaining(class_1309 target) {
		if (target == null) {
			return 0;
		}
		class_1293 instance = target.method_6112(ModEffects.WUWO_BLANK);
		return instance == null ? 0 : instance.method_5584();
	}

	/** 我的灵异强度：面板为空时用鬼的强度兜底。 */
	public static double myStrength(class_1657 caster) {
		try {
			com.xie.smfs.api.GhostAPI api = he.ExistenceOrNothingness.ghost();
			if (api != null) {
				double panel = com.xie.smfs.common.events.PlayerEvents.getMaxSpirit(caster);
				if (panel > 0) {
					return panel;
				}
			}
		} catch (Throwable ignored) {
			// 面板读不到就走兜底
		}
		return GHOST_STRENGTH;
	}

	/** 对方强度。 */
	public static double targetStrength(class_1309 target) {
		if (target instanceof com.xie.smfs.entity.GhostEntity ghost) {
			try {
				return Math.max(1, ghost.getSpiritualStrength());
			} catch (Throwable ignored) {
				return Math.max(1, ghost.method_6063() * 10.0);
			}
		}
		if (target instanceof class_1657 player) {
			try {
				return Math.max(1, com.xie.smfs.common.events.PlayerEvents.getMaxSpirit(player));
			} catch (Throwable ignored) {
				return Math.max(1, player.method_6063() * 10.0);
			}
		}
		return Math.max(1, target.method_6063() * 10.0);
	}

	private static int stackCount(class_1309 target) {
		StackRecord record = STACKS.get(target.method_5667());
		if (record == null) {
			return 0;
		}
		if (System.currentTimeMillis() - record.at > 60_000L) {
			STACKS.remove(target.method_5667());
			return 0;
		}
		return record.count;
	}

	private static void recordStack(class_1309 target) {
		long now = System.currentTimeMillis();
		StackRecord record = STACKS.get(target.method_5667());
		if (record == null || now - record.at > 60_000L) {
			STACKS.put(target.method_5667(), new StackRecord(now, 1));
			return;
		}
		record.at = now;
		record.count = Math.min(60, record.count + 1);
	}

	/** 下线 / 换世界清理。 */
	public static void forget(class_3222 player) {
		if (player != null) {
			STACKS.remove(player.method_5667());
		}
	}

	public static void clear() {
		STACKS.clear();
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}

	private static final class StackRecord {
		long at;
		int count;

		StackRecord(long at, int count) {
			this.at = at;
			this.count = count;
		}
	}
}
