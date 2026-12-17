package he.skill;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.class_1309;
import net.minecraft.class_1531;
import net.minecraft.class_1657;

/**
 * 无形鬼的「有形」判定 —— 全模组唯一来源。
 *
 * <h2>什么算有形</h2>
 * 有一具身体的活物：玩家、村民、动物、亡灵、史莱姆、厉鬼……
 * 无形鬼自己没有形体，所以它只对<b>有形之物</b>出手：
 * <ul>
 *   <li>骷髅 / 僵尸 / 幻翼 / 凋灵 / 史莱姆 —— 都有形体，<b>照打</b>
 *       （这点和无念鬼正好相反：无念只打有念头的）；</li>
 *   <li>盔甲架 —— 只是木头架子，不算；</li>
 *   <li>创造 / 旁观玩家、已经驾驭无形鬼的玩家 —— 不打。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingAttackRules {

	private WuxingAttackRules() {
	}

	/** 该生物是否有「形体」（最核心的判定）。 */
	public static boolean hasForm(class_1309 entity) {
		if (entity == null || !entity.method_5805()) {
			return false;
		}
		if (entity instanceof class_1531) {
			return false;
		}
		return true;
	}

	/** 野外的无形鬼能否主动袭击这个生物（玩家另见 {@link #canWildAttackPlayer}）。 */
	public static boolean canWildAttack(class_1309 entity) {
		return hasForm(entity);
	}

	/** 野外的无形鬼能否主动袭击这个玩家。 */
	public static boolean canWildAttackPlayer(class_1657 player) {
		if (player == null || player.method_7337() || player.method_7325()) {
			return false;
		}
		return hasForm(player);
	}

	/** 玩家按 V / G 时能否选中这个目标（厉鬼也允许）。 */
	public static boolean canPlayerAttack(class_1309 entity) {
		if (!hasForm(entity)) {
			return false;
		}
		if (entity instanceof class_1657 player
				&& (player.method_7337() || player.method_7325())) {
			return false;
		}
		return true;
	}

	/** 目标是否「无形」—— 仅用于没有目标时给玩家一句更准确的提示。 */
	public static boolean isFormless(class_1309 entity) {
		return entity != null && entity.method_5805() && !hasForm(entity);
	}

	/** 目标是不是厉鬼（抹除的「灵异强度」走鬼自己的面板）。 */
	public static boolean isGhost(class_1309 entity) {
		return entity instanceof GhostEntity;
	}
}
