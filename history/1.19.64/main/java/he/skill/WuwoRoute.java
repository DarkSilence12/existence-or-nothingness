package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;

/**
 * 无我鬼的主鬼判定 —— 按键直通 / 代打借技都查这里。
 *
 * <p>只看<b>主鬼槽</b>，不像 {@link WuxingRoute} 那样让手里的厉鬼碎片优先：
 * 服务端 {@link AddonSkillRouter} 是按主鬼分发的，客户端按碎片判、服务端按主鬼派，
 * 会出现「按键被吞了也没放技能」。无我鬼本来也没有拿碎片放技能这条路径。
 *
 * <p>客户端 / 服务端都能用，不引用任何客户端类。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoRoute {

	private WuwoRoute() {
	}

	/**
	 * 当前生效的鬼是不是无我鬼。
	 *
	 * <p>这里<b>只看主鬼</b>，不学 {@link WuxingRoute} 的「手里碎片优先」：
	 * 服务端的 {@link AddonSkillRouter} 是按主鬼分发的，客户端要是按碎片判成无我、
	 * 服务端却按主鬼分给别的鬼，就会出现「按键被吞了但也没放技能」。
	 * 无我鬼本来也没有「拿碎片放技能」这条路径。
	 */
	public static boolean isWuwoCurrent(PlayerEntity player) {
		return ExistenceOrNothingness.WUWO_GHOST.equals(mainGhostType(player));
	}

	/** 主鬼槽里的鬼类型；没有主鬼返回 {@code null}。 */
	public static String mainGhostType(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return null;
		}
		try {
			int slot = MainGhostManager.getMainGhostSlot(player);
			if (slot < 0) {
				return null;
			}
			return api.getGhostTypeInSlot(player, slot);
		} catch (Throwable t) {
			return null;
		}
	}
}
