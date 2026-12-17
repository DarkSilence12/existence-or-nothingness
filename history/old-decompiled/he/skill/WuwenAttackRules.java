package he.skill;

import com.xie.smfs.entity.GhostEntity;
import net.minecraft.class_1309;
import net.minecraft.class_1506;
import net.minecraft.class_1531;
import net.minecraft.class_1547;
import net.minecraft.class_1657;

/**
 * 无闻鬼的袭击对象判定 —— 全模组唯一来源。
 *
 * <h2>能打谁</h2>
 * <ul>
 *   <li>目标必须<b>听得见</b>（{@link WuwenHearing#canHear}）；</li>
 *   <li><b>骷髅豁免</b>：原版骷髅 / 流浪者 / 凋灵骷髅 / 骷髅马都不打；</li>
 *   <li>盔甲架没有听觉，不打；</li>
 *   <li>野外的无闻鬼不主动打其它厉鬼；玩家主动按 J 可以打鬼
 *       （和无视鬼的「袭击」规则保持一致）；</li>
 *   <li>玩家目标额外排除创造 / 旁观（避免骚扰）。</li>
 * </ul>
 *
 * <p>「主音量 0」与「失聪药水」的豁免都在 {@link WuwenHearing} 里，
 * 这里只做组合，不重复写判断。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwenAttackRules {

	private WuwenAttackRules() {
	}

	/** 骷髅系豁免（含骷髅马）。 */
	public static boolean isSkeleton(class_1309 entity) {
		return entity instanceof class_1547
				|| entity instanceof class_1506;
	}

	/** 野外的无闻鬼实体能否主动袭击这个目标（玩家另见 {@link #canWildAttackPlayer}）。 */
	public static boolean canWildAttack(class_1309 entity) {
		if (entity == null || !entity.method_5805()) {
			return false;
		}
		if (isSkeleton(entity) || entity instanceof class_1531) {
			return false;
		}
		// 鬼 AI 之间不互殴
		if (entity instanceof GhostEntity) {
			return false;
		}
		return WuwenHearing.canHear(entity);
	}

	/** 野外的无闻鬼实体能否主动袭击这个玩家。 */
	public static boolean canWildAttackPlayer(class_1657 player) {
		if (player == null || player.method_7337() || player.method_7325()) {
			return false;
		}
		return canWildAttack(player);
	}

	/** 玩家按 J 时能否选中这个目标（厉鬼也允许）。 */
	public static boolean canPlayerAttack(class_1309 entity) {
		if (entity == null || !entity.method_5805()) {
			return false;
		}
		if (isSkeleton(entity) || entity instanceof class_1531) {
			return false;
		}
		if (entity instanceof class_1657 player
				&& (player.method_7337() || player.method_7325())) {
			return false;
		}
		return WuwenHearing.canHear(entity);
	}

	/** 目标是否属于「豁免 / 听不见」—— 仅用于没有目标时给玩家一句提示。 */
	public static boolean isProtected(class_1309 entity) {
		return entity != null
				&& (isSkeleton(entity) || !WuwenHearing.canHear(entity));
	}
}
