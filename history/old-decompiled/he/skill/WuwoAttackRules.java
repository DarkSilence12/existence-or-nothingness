package he.skill;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.class_1309;
import net.minecraft.class_1506;
import net.minecraft.class_1507;
import net.minecraft.class_1528;
import net.minecraft.class_1531;
import net.minecraft.class_1547;
import net.minecraft.class_1593;
import net.minecraft.class_1621;
import net.minecraft.class_1642;
import net.minecraft.class_1657;

/**
 * 无我鬼的「意识」判定 —— 全模组唯一来源。
 *
 * <h2>什么算有意识</h2>
 * 会主动行动、有「我」的东西：玩家、村民、灾厄村民、动物、绝大多数怪物。
 * 以下<b>没有意识</b>，无我鬼抹不掉：
 * <ul>
 *   <li>骷髅系、僵尸系、幻翼、凋灵、史莱姆/岩浆怪；</li>
 *   <li>盔甲架（只是木头架子）。</li>
 * </ul>
 *
 * <p>厉鬼有意识（鬼就是执念本身），所以无我鬼能抹掉厉鬼的意识。
 * 这一点和无形鬼正相反：<b>无形鬼免疫沉寂，但挡不住意识抹除</b>。
 *
 * <p>注意：这份名单和无念鬼的「有念头」是两套独立判定，彼此<b>不做任何联动</b>。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoAttackRules {

	private WuwoAttackRules() {
	}

	/** 该生物是否有「意识」（最核心的判定）。 */
	public static boolean hasConsciousness(class_1309 entity) {
		if (entity == null || !entity.method_5805()) {
			return false;
		}
		// 执念本身：厉鬼一律算有意识
		if (entity instanceof GhostEntity) {
			return true;
		}
		if (entity instanceof class_1657) {
			return true;
		}
		if (entity instanceof class_1531) {
			return false;
		}
		if (entity instanceof class_1621) {
			return false;
		}
		if (entity instanceof class_1547 || entity instanceof class_1506) {
			return false;
		}
		if (entity instanceof class_1642 || entity instanceof class_1507) {
			return false;
		}
		if (entity instanceof class_1593 || entity instanceof class_1528) {
			return false;
		}
		return true;
	}

	/** 野外的无我鬼能否主动袭击这个生物。 */
	public static boolean canWildAttack(class_1309 entity) {
		return hasConsciousness(entity);
	}

	/** 野外的无我鬼能否主动袭击这个玩家。 */
	public static boolean canWildAttackPlayer(class_1657 player) {
		if (player == null || player.method_7337() || player.method_7325()) {
			return false;
		}
		return hasConsciousness(player);
	}

	/** 玩家按 J 时能否选中这个目标（厉鬼也允许）。 */
	public static boolean canPlayerAttack(class_1309 entity) {
		if (!hasConsciousness(entity)) {
			return false;
		}
		if (entity instanceof class_1657 player
				&& (player.method_7337() || player.method_7325())) {
			return false;
		}
		return true;
	}

	/** 目标是否「没有意识」—— 仅用于没有目标时给玩家一句更准确的提示。 */
	public static boolean isUnconscious(class_1309 entity) {
		return entity != null && entity.method_5805() && !hasConsciousness(entity);
	}

	/** 目标是不是厉鬼（意识抹除的「灵异强度」走鬼自己的面板）。 */
	public static boolean isGhost(class_1309 entity) {
		return entity instanceof GhostEntity;
	}
}
