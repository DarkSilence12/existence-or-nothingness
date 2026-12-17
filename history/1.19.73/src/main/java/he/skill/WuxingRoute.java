package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;

/**
 * 无形鬼的主鬼判定 —— 技能派发 / 沉寂免疫都查这里。
 *
 * <h2>为什么要单独一个类</h2>
 * 本体的 {@code GhostSkillSystem#getCurrentSkillType} 有一条隐藏优先级：
 * <b>手里拿着厉鬼碎片（shard）时，碎片类型优先于主鬼</b>。
 * 无形鬼要在「被沉寂也照常响应」这一点上和本体保持一致，
 * 就必须用同一套优先级判断「现在算不算无形鬼」。
 *
 * <p>客户端 / 服务端都能用，不引用任何客户端类。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingRoute {

	private WuxingRoute() {
	}

	/** 当前生效的鬼是不是无形鬼（手里的碎片优先，其次看主鬼）。 */
	public static boolean isWuxingCurrent(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		for (Hand hand : Hand.values()) {
			ItemStack stack = player.getStackInHand(hand);
			if (!(stack.getItem() instanceof BaseGhostEyeItem eye)) {
				continue;
			}
			if (BaseGhostEyeItem.isShard(stack)
					&& ExistenceOrNothingness.WUXING_GHOST.equals(eye.getGhostType())) {
				return true;
			}
		}
		return ExistenceOrNothingness.WUXING_GHOST.equals(mainGhostType(player));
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
