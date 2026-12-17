package he.player;

import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.stat.Stats;

/**
 * 「真死」与「死亡被取消」的唯一判据：{@code minecraft:deaths} 统计。
 *
 * <p>原版 {@code ServerPlayerEntity#onDeath} 里会把这个统计 +1；而死亡在
 * {@code ALLOW_DEATH} 里被取消时，{@code onDeath} 整段不执行，统计也不会涨。
 * 所以：
 * <ul>
 *   <li>统计涨了 → 真死，掉落已经发生，任何人都不该把玩家「救」回来；</li>
 *   <li>统计没涨 → 死亡被别的模组取消了，东西没掉、人还停在 0 血。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class DeathStats {

	private DeathStats() {
	}

	/** 死亡次数；读不到统计时返回 -1（调用方应当「不猜」）。 */
	public static int deaths(ServerPlayerEntity player) {
		if (player == null) {
			return -1;
		}
		try {
			return player.getStatHandler().getStat(Stats.CUSTOM.getOrCreateStat(Stats.DEATHS));
		} catch (Throwable t) {
			return -1;
		}
	}
}
