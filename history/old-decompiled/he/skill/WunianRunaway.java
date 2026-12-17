package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.class_1657;
import net.minecraft.class_2561;
import net.minecraft.class_3222;

/**
 * 无念鬼的「失控等级」—— <b>没有无闻 / 无视压着时，用技能会短暂失控</b>。
 *
 * <h2>规则</h2>
 * <ul>
 *   <li>只有在<b>既没驾驭无闻、也没驾驭无视</b>时，使用无念鬼技能才涨；</li>
 *   <li>每次 +20，上限 100；</li>
 *   <li>每秒自然恢复 5 点，清空后操作失灵回到基础值；</li>
 *   <li>操作失灵率 = 复苏基础值 + 失控 / 2（最多再叠 50%）。</li>
 * </ul>
 *
 * <h2>无形鬼的反向压制</h2>
 * <p>无形鬼和无念鬼是<b>平级</b>的两只鬼（都无鬼域、互相压制）：
 * 无念压无形的复苏（每级 3%），无形就压无念的失控 —— 同样是<b>每级 3%、最多 30%</b>，
 * 作用在失控的「涨」和「掉」两头：
 * <pre>
 *   每次技能 +20 → +round(20 × (100 - 压制) / 100)   （10 级：+14）
 *   每秒恢复  -5 → -round(5 × (100 + 压制) / 100)    （10 级：-7）
 * </pre>
 *
 * <p>这是<b>短暂</b>状态：用完技能会明显「手不听使唤」，等十几秒就恢复。
 * 无闻 / 无视的作用就是压住它 —— 所以两者都在时根本不涨。
 *
 * @author 长河
 * @license MIT
 */
public final class WunianRunaway {

	/** 失控等级上限。 */
	public static final int MAX = 100;

	/** 每次使用技能的增量。 */
	public static final int PER_SKILL = 20;

	/** 每秒自然恢复。 */
	public static final int DECAY_PER_SECOND = 5;

	/** 无形鬼每级压制失控的百分比（和无念压无形对称）。 */
	public static final int WUXING_PER_LEVEL = 3;

	/** 无形鬼压制失控的上限百分比。 */
	public static final int WUXING_MAX = 30;

	private static final Map<UUID, Integer> LEVELS = new HashMap<>();

	private WunianRunaway() {
	}

	// ------------------------------------------------------------------
	// 读写
	// ------------------------------------------------------------------

	/** 当前失控等级（0~100）。 */
	public static int level(class_1657 player) {
		if (player == null) {
			return 0;
		}
		return LEVELS.getOrDefault(player.method_5667(), 0);
	}

	/**
	 * 使用了一次无念鬼技能。
	 *
	 * <p>只要驾驭了无闻或无视中的任意一只，就不涨 —— 它们在替你压着。
	 * 驾驭无形鬼则按等级<b>少涨</b>（每级 -3%），见 {@link #skillGain}。
	 */
	public static void onSkillUsed(class_3222 player) {
		if (player == null) {
			return;
		}
		if (hasSuppressor(player)) {
			return;
		}
		int cur = level(player);
		if (cur >= MAX) {
			return;
		}
		int next = Math.min(MAX, cur + skillGain(player));
		LEVELS.put(player.method_5667(), next);
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.runaway", next, MAX), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无念鬼失控等级 {}/{}",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), next, MAX);
	}

	/** 一次技能实际涨的失控等级（无形鬼压着时更少）。 */
	public static int skillGain(class_1657 player) {
		int suppression = wuxingSuppression(player);
		return Math.max(1, (int) Math.round(PER_SKILL * (100 - suppression) / 100.0));
	}

	/** 每秒自然恢复。 */
	public static void decay(class_1657 player) {
		if (player == null) {
			return;
		}
		int cur = level(player);
		if (cur <= 0) {
			return;
		}
		int next = Math.max(0, cur - decayPerSecond(player));
		if (next == 0) {
			LEVELS.remove(player.method_5667());
		} else {
			LEVELS.put(player.method_5667(), next);
		}
	}

	/** 每秒实际恢复的失控等级（无形鬼压着时更快）。 */
	public static int decayPerSecond(class_1657 player) {
		int suppression = wuxingSuppression(player);
		return Math.max(1, (int) Math.round(DECAY_PER_SECOND * (100 + suppression) / 100.0));
	}

	/**
	 * 无形鬼对失控的压制百分比（0~30）。
	 *
	 * <p>和「无念压无形复苏」完全对称：无形每级 -3%，10 级 -30%。
	 */
	public static int wuxingSuppression(class_1657 player) {
		int level = Math.max(0, Math.min(10, WuxingSkillController.ghostLevel(player)));
		return Math.min(WUXING_MAX, level * WUXING_PER_LEVEL);
	}

	/** 失控折算到操作失灵上的百分点（最多 50）。 */
	public static int failureBonus(class_1657 player) {
		return level(player) / 2;
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			LEVELS.remove(uuid);
		}
	}

	public static void clear() {
		LEVELS.clear();
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 是否驾驭了无闻或无视（任意一只即可压制失控）。 */
	private static boolean hasSuppressor(class_1657 player) {
		return hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST)
				|| hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST);
	}

	private static boolean hasTamed(class_1657 player, String ghostType) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ghostType);
		} catch (Throwable t) {
			return false;
		}
	}
}
