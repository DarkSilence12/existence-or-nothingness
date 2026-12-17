package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;

/**
 * 无视鬼 / 无闻鬼 / 无念鬼对<b>无形鬼复苏</b>的压制。
 *
 * <h2>三只分开算</h2>
 * <p>每只鬼按自己的等级单独折算，先各自算完再相加，互不冲抵：
 * <pre>
 *   无视鬼   每级 -2%   → 10 级 -20%
 *   无闻鬼   每级 -2%   → 10 级 -20%
 *   无念鬼   每级 -3%   → 10 级 -30%
 *   合计上限 -50%
 * </pre>
 *
 * <p>各自封顶后相加，总和超过 <b>50%</b> 时按 50% 算（三只全满就是 50%）：
 * 复苏不会停，速度减半
 * （放逐 150 → 75、抹除 200 → 100、袭击 20 → 10、每日 50 → 25）。
 *
 * <h2>压在哪儿</h2>
 * <p>所有会写进无形鬼槽位的复苏值增长都过这里：
 * <ul>
 *   <li>放逐 / 抹除 / 袭击：{@link WuxingRevival#add} 先折算再写；</li>
 *   <li>本体每日 +50：{@code WuxingRevivalDailyMixin} 在
 *       {@code PlayerEvents#increaseRevivalDegreeDaily} 写入前折算，
 *       所以连<b>升级判定</b>都按压制后的值来，不会先升级再扣点。</li>
 * </ul>
 *
 * <p>只认玩家自己的三只鬼，别的玩家的鬼不参与；没驾驭无形鬼时这些计算不会被调用。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingRevivalSuppression {

	/** 等级最多算到 10 级。 */
	public static final int MAX_LEVEL = 10;

	/** 无视鬼每级压制百分比。 */
	public static final int WUSHI_PER_LEVEL = 2;

	/** 无闻鬼每级压制百分比。 */
	public static final int WUWEN_PER_LEVEL = 2;

	/** 无念鬼每级压制百分比。 */
	public static final int WUNIAN_PER_LEVEL = 3;

	/** 总压制上限（百分比）。 */
	public static final int MAX_PERCENT = 50;

	private WuxingRevivalSuppression() {
	}

	// ------------------------------------------------------------------
	// 三只分开算
	// ------------------------------------------------------------------

	/** 无视鬼贡献的压制百分比（0~20）。 */
	public static int wushi(PlayerEntity player) {
		return percent(WushiSkillController.ghostLevel(player), WUSHI_PER_LEVEL);
	}

	/** 无闻鬼贡献的压制百分比（0~20）。 */
	public static int wuwen(PlayerEntity player) {
		return percent(WuwenSkillController.ghostLevel(player), WUWEN_PER_LEVEL);
	}

	/** 无念鬼贡献的压制百分比（0~30）。 */
	public static int wunian(PlayerEntity player) {
		return percent(WunianSkillController.ghostLevel(player), WUNIAN_PER_LEVEL);
	}

	/** 三只相加后的总压制百分比（0~50）。 */
	public static int total(PlayerEntity player) {
		int sum = wushi(player) + wuwen(player) + wunian(player);
		return Math.max(0, Math.min(MAX_PERCENT, sum));
	}

	private static int percent(int level, int perLevel) {
		int clamped = Math.max(0, Math.min(MAX_LEVEL, level));
		return clamped * perLevel;
	}

	// ------------------------------------------------------------------
	// 折算
	// ------------------------------------------------------------------

	/**
	 * 一次复苏增长实际能进多少。
	 *
	 * <p>向下取整：没被压制时原样返回，避免出现「压制 0% 还少 1 点」。
	 *
	 * @param gain 原始增长点数
	 * @return 压制后的增长点数（可能为 0）
	 */
	public static int apply(PlayerEntity player, int gain) {
		if (gain <= 0) {
			return 0;
		}
		int total = total(player);
		if (total <= 0) {
			return gain;
		}
		return (int) Math.floor(gain * (100 - total) / 100.0);
	}

	/**
	 * 本体每日 +50 的折算：只压「这次要涨的那一段」。
	 *
	 * <p>本体传进来的 {@code newValue} 已经是 {@code min(当前 + 50, 所需)}，
	 * 这里按当前值反推出增量再折算，写回去以后本体才据此判等级，
	 * 所以压制会真实拖慢升级。
	 *
	 * @return 折算后应写入的值；不是无形鬼 / 不是增长时原样返回
	 */
	public static int applyToDaily(PlayerEntity player, int slotIndex, int newValue) {
		if (player == null || !isWuxingSlot(player, slotIndex)) {
			return newValue;
		}
		int total = total(player);
		if (total <= 0) {
			return newValue;
		}
		int current = currentDegree(player, slotIndex);
		if (current < 0) {
			return newValue;
		}
		int delta = newValue - current;
		if (delta <= 0) {
			// 不是增长（本体别的逻辑写同一个键）就不动
			return newValue;
		}
		return current + (int) Math.floor(delta * (100 - total) / 100.0);
	}

	/** 该槽位是不是玩家的无形鬼。 */
	public static boolean isWuxingSlot(PlayerEntity player, int slotIndex) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null || slotIndex < 0) {
			return false;
		}
		try {
			return ExistenceOrNothingness.WUXING_GHOST.equals(api.getGhostTypeInSlot(player, slotIndex));
		} catch (Throwable t) {
			return false;
		}
	}

	private static int currentDegree(PlayerEntity player, int slotIndex) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return -1;
		}
		try {
			return api.getGhostSlotRevivalDegree(player, slotIndex);
		} catch (Throwable t) {
			return -1;
		}
	}

	// ------------------------------------------------------------------
	// 展示
	// ------------------------------------------------------------------

	/** 一行说明：三只各自多少、相加多少、封顶后多少。 */
	public static String describe(PlayerEntity player) {
		int wushi = wushi(player);
		int wuwen = wuwen(player);
		int wunian = wunian(player);
		int raw = wushi + wuwen + wunian;
		int total = Math.min(MAX_PERCENT, raw);
		if (raw > total) {
			return String.format("无视 %d%% + 无闻 %d%% + 无念 %d%% = %d%%，封顶 %d%%（复苏增长 ×%d%%）",
					wushi, wuwen, wunian, raw, total, 100 - total);
		}
		return String.format("无视 %d%% + 无闻 %d%% + 无念 %d%% = %d%%（复苏增长 ×%d%%）",
				wushi, wuwen, wunian, total, 100 - total);
	}
}
