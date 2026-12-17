package he.skill;

import com.xie.smfs.common.events.PlayerEvents;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;

/**
 * 厉鬼「袭击」的伤害 = <b>玩家的灵异攻击 × 倍率</b>。
 *
 * <p>本体的鬼域范围袭击（{@code GhostDomainManager}）就是这么算的：
 * <pre>
 *   面板灵异伤害 × 临时倍率 + 临时固定值
 *   → 低于 0 时兜底 5 点
 *   → 再乘鬼自己的袭击倍率
 * </pre>
 *
 * <p><b>不写死数值</b>：以前本模组把袭击写成固定 20 / 50 / 100 点，
 * 那等于完全绕开了玩家面板，鬼越强反而越没用。现在统一走这里：
 * <ul>
 *   <li>无视鬼 / 无闻鬼：100% 灵异攻击；</li>
 *   <li>无念鬼：150% 灵异攻击。</li>
 * </ul>
 *
 * <p>目标侧的抗性仍由本体结算：打厉鬼走
 * {@code GhostEntity#handleSkillSpiritDamage}（内部扣灵异抗性），
 * 打玩家走 {@code PlayerEvents#handleSpiritDamage}。
 *
 * @author 长河
 * @license MIT
 */
public final class SpiritAttack {

	/** 其余三只鬼的 J 袭击冷却：1 秒（20 tick）。无形鬼的 J 没有冷却。 */
	public static final int COOLDOWN_TICKS = 20;

	/** 面板灵异伤害为 0 时的兜底值，与本体鬼域袭击一致。 */
	private static final float FALLBACK = 5.0f;

	private SpiritAttack() {
	}

	/**
	 * 计算一次袭击的原始灵异伤害。
	 *
	 * @param player     施法者
	 * @param multiplier 袭击倍率（1.0 = 100%）
	 * @return 未经目标抗性减免的伤害；玩家面板异常时返回 0
	 */
	public static float damage(PlayerEntity player, float multiplier) {
		return damage(player, multiplier, FALLBACK);
	}

	/**
	 * 计算一次袭击的原始灵异伤害（自定义兜底值）。
	 *
	 * <p>无形鬼被沉寂时玩家面板会被本体清零，这时候技能要靠鬼自己的力量发动，
	 * 所以由调用方传入 {@code fallback}（无形鬼 = 力量 150）。
	 *
	 * @param player     施法者
	 * @param multiplier 袭击倍率（1.0 = 100%）
	 * @param fallback   面板为 0 时的兜底值
	 */
	public static float damage(PlayerEntity player, float multiplier, float fallback) {
		if (player == null) {
			return 0f;
		}
		float spirit = panel(player);
		if (spirit <= 0f) {
			spirit = fallback;
		}
		return spirit * multiplier;
	}

	/**
	 * 读取玩家面板的灵异攻击（不兜底，读不到时为 0）。
	 */
	public static float panel(PlayerEntity player) {
		if (player == null) {
			return 0f;
		}
		try {
			NbtCompound nbt = PlayerEvents.getSpiritAttributes(player);
			if (nbt != null) {
				float base = (float) nbt.getDouble("spiritDamage");
				float tempAdd = (float) nbt.getDouble("tempSpiritDamage");
				float tempMul = nbt.contains("tempSpiritDamageMultiplier")
						? (float) nbt.getDouble("tempSpiritDamageMultiplier")
						: 1.0f;
				return base * tempMul + tempAdd;
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 读取玩家灵异攻击失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return 0f;
	}

	/** 100% 灵异攻击倍率（无视鬼 / 无闻鬼）。 */
	public static float hundred(PlayerEntity player) {
		return damage(player, 1.0f);
	}
}
