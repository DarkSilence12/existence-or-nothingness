package he.bell;

import com.xie.smfs.common.events.PlayerEvents;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_2487;
import net.minecraft.class_3532;

/**
 * 铃魂 —— 驱动「？？？」的唯一资源。
 *
 * <p>没有耐久；每次使用扣铃魂，铃魂靠消耗玩家当前的灵异强度补充：
 * <b>2000 点当前灵异强度 = 1 点铃魂</b>。
 *
 * <p>铃魂存在物品 NBT 里。铃是存档唯一物品，不存在复制多把来刷能量的问题。
 *
 * @author 长河
 * @license MIT
 */
public final class BellEnergy {

	/** 铃魂上限（普通人）。 */
	public static final int MAX = 10;

	/** 换 1 点铃魂需要的当前灵异强度。 */
	public static final float SPIRIT_PER_POINT = 2000.0F;

	private static final String KEY = "Energy";

	private BellEnergy() {
	}

	/**
	 * 这场存档里这把铃的上限。
	 *
	 * <p>虚无异类（以及成神后的它）不在世界规则里，铃魂**没有上限**：
	 * {@link Integer#MAX_VALUE}。普通玩家仍然是 10。
	 */
	public static int cap(class_1799 stack) {
		try {
			java.util.UUID owner = SoulBellState.owner();
			if (owner != null && he.ritual.RitualStore.isAnomaly(owner)) {
				return Integer.MAX_VALUE;
			}
		} catch (Throwable ignored) {
			// 铃还没认主 / 存档还没载入
		}
		return MAX;
	}

	/** 面板显示用：异类的上限写成 ∞。 */
	public static String displayMax(class_1799 stack) {
		int cap = cap(stack);
		return cap == Integer.MAX_VALUE ? "∞" : String.valueOf(cap);
	}

	public static int get(class_1799 stack) {
		if (stack == null || stack.method_7960()) {
			return 0;
		}
		class_2487 nbt = stack.method_7969();
		return nbt == null ? 0 : class_3532.method_15340(nbt.method_10550(KEY), 0, cap(stack));
	}

	public static void set(class_1799 stack, int value) {
		if (stack == null || stack.method_7960()) {
			return;
		}
		stack.method_7948().method_10569(KEY, class_3532.method_15340(value, 0, cap(stack)));
	}

	public static int missing(class_1799 stack) {
		return cap(stack) - get(stack);
	}

	/** 消耗铃魂；不够返回 false。 */
	public static boolean consume(class_1799 stack, int points) {
		int current = get(stack);
		if (current < points) {
			return false;
		}
		set(stack, current - points);
		return true;
	}

	/**
	 * 读取玩家<b>面板上显示</b>的当前灵异强度。
	 *
	 * <p><b>不要用 {@link PlayerEvents#getCurrentSpirit}</b>：本体 26.10.24 里它读的是
	 * 玩家实体上的 {@code smfs:current_spirit} 属性实例，而玩家属性容器里根本没注册
	 * 这个自定义属性，所以永远取到 0。本体的 HUD（{@code SpiritHudOverlay}）和
	 * {@code handleSpiritDamage} 都直接读 {@code smfs_spirit_data.currentSpirit}，
	 * 这里跟本体保持一致，否则面板显示 2611、铃却认定你是 0。
	 */
	public static float currentSpirit(class_1657 player) {
		if (player == null) {
			return 0.0F;
		}
		class_2487 data = PlayerEvents.getSpiritAttributes(player);
		return data == null ? 0.0F : (float) data.method_10574("currentSpirit");
	}

	/**
	 * 消耗玩家<b>当前</b>灵异强度给铃充能。
	 *
	 * <p>扣的是会自然恢复的 {@code currentSpirit}，不是 {@code maxSpirit}。
	 * 规则：
	 * <ul>
	 *   <li>当前值必须 ≥ 2000，才扣 2000 充 1 点；</li>
	 *   <li>5000 → 3000 → 1000；1000 不够 2000，直接失败；</li>
	 *   <li><b>永远不会扣成负数</b>。历史版本留下的负值先归零再判断。</li>
	 * </ul>
	 *
	 * @param points 想充几点（会被剩余空位截断）
	 * @return 实际充上的点数；铃魂已满或当前灵异强度不足时返回 0
	 */
	public static int charge(class_1657 player, class_1799 stack, int points) {
		if (player == null || stack == null || stack.method_7960()) {
			return 0;
		}
		int can = Math.min(points, missing(stack));
		if (can <= 0) {
			return 0;
		}
		float current = currentSpirit(player);
		if (current < 0.0F) {
			// 修掉旧版本“扣成负数”留下的欠账，绝不让它继续往下扣
			PlayerEvents.setCurrentSpirit(player, 0.0F);
			current = 0.0F;
		}
		float cost = can * SPIRIT_PER_POINT;
		if (current + 1.0E-4F < cost) {
			return 0;
		}
		PlayerEvents.setCurrentSpirit(player, current - cost);
		set(stack, get(stack) + can);
		return can;
	}
}
