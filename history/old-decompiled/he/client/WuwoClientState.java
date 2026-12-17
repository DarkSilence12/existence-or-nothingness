package he.client;

import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.class_304;
import net.minecraft.class_310;
import net.minecraft.class_315;

/**
 * 无我鬼的客户端操控压制。
 *
 * <h2>三种来源</h2>
 * <ul>
 *   <li><b>失我 / 丢失自我爆发</b>：所有游戏操作全吞，只剩视角；</li>
 *   <li><b>丢失自我</b>：除了「使用」键（摇铃）以外全吞；</li>
 *   <li><b>失我结束后的 3 秒操控不稳</b>：50% 概率吞键。</li>
 * </ul>
 *
 * <p>和无念鬼的失灵一样：每个键每 tick 只掷一次骰子，
 * 只影响移动 / 跳 / 攻击 / 使用，不碰背包、聊天、技能键。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoClientState {

	/** 0~100。 */
	private static volatile int percent;
	/** 是否放行「使用」键。 */
	private static volatile boolean allowUse;
	/** 12 秒爆发中。 */
	private static volatile boolean bursting;
	/** 操控不稳的截止时间（毫秒）。 */
	private static volatile long unstableUntil;

	private static final Map<class_304, Roll> ROLLS = new ConcurrentHashMap<>();
	private static final Random RANDOM = new Random();

	private WuwoClientState() {
	}

	public static void setControl(int value, boolean allowUseKey) {
		int clamped = Math.max(0, Math.min(100, value));
		if (clamped != percent || allowUseKey != allowUse) {
			percent = clamped;
			allowUse = allowUseKey;
			ROLLS.clear();
		}
	}

	public static void setBursting(boolean value) {
		if (bursting != value) {
			bursting = value;
			ROLLS.clear();
		}
	}

	public static void setUnstable(int ticks) {
		unstableUntil = System.currentTimeMillis() + Math.max(0, ticks) * 50L;
		ROLLS.clear();
	}

	public static int percent() {
		return percent;
	}

	public static boolean isBursting() {
		return bursting;
	}

	public static boolean isUnstable() {
		return unstableUntil > System.currentTimeMillis();
	}

	public static void reset() {
		percent = 0;
		allowUse = false;
		bursting = false;
		unstableUntil = 0L;
		ROLLS.clear();
	}

	/** 这一次读取该键时是否应该假装「没按」。 */
	public static boolean shouldFail(class_304 binding) {
		if (binding == null) {
			return false;
		}
		class_310 client = class_310.method_1551();
		if (client.field_1724 == null || client.field_1755 != null || !client.field_1724.method_5805()) {
			return false;
		}
		if (!isGameplayKey(client.field_1690, binding)) {
			return false;
		}
		if (bursting) {
			return true;
		}
		boolean unstable = isUnstable();
		int p = percent;
		if (p <= 0 && !unstable) {
			return false;
		}
		if (allowUse && binding == client.field_1690.field_1904) {
			return false;
		}
		int tick = client.field_1724.field_6012;
		Roll roll = ROLLS.get(binding);
		if (roll == null || roll.tick != tick) {
			boolean fail = (p > 0 && RANDOM.nextInt(100) < p)
					|| (unstable && RANDOM.nextInt(100) < 50);
			roll = new Roll(tick, fail);
			ROLLS.put(binding, roll);
		}
		return roll.fail;
	}

	private static boolean isGameplayKey(class_315 options, class_304 binding) {
		return binding == options.field_1894
				|| binding == options.field_1881
				|| binding == options.field_1913
				|| binding == options.field_1849
				|| binding == options.field_1903
				|| binding == options.field_1886
				|| binding == options.field_1904;
	}

	private static final class Roll {
		final int tick;
		final boolean fail;

		Roll(int tick, boolean fail) {
			this.tick = tick;
			this.fail = fail;
		}
	}
}
