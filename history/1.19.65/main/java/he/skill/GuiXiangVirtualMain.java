package he.skill;

import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.MainGhostManager;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 化相期间把「主鬼槽」临时虚拟成目标鬼的驾驭物。
 *
 * <p>只在本模组主动调用本体鬼域开关时打开这个开关，用来让本体
 * {@code GhostDomainManager.toggleGhostDomain} 用它自己的分支去开目标鬼的鬼域。
 * 开关外一切查询仍是真实的鬼相，不会污染驾驭界面、HUD、化相判定。
 *
 * <p>这样主包以后新增走本体 {@code toggleGhostDomain} 的鬼，鬼相不用再加一行
 * 鬼名映射；本体自己认得的目标鬼域会自动开出来。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangVirtualMain {

	private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();
	private static final ThreadLocal<String> TYPE = new ThreadLocal<>();
	private static final ThreadLocal<Integer> LEVEL = new ThreadLocal<>();

	private GuiXiangVirtualMain() {
	}

	public static void run(ServerPlayerEntity player, Runnable action) {
		runWithType(player, GuiXiangState.activeType(player), GuiXiangState.activeLevel(player), action);
	}

	public static void runWithType(ServerPlayerEntity player, String ghostType, int ghostLevel,
			Runnable action) {
		if (player == null || ghostType == null || ghostType.isEmpty() || action == null) {
			return;
		}
		Boolean previous = ACTIVE.get();
		String previousType = TYPE.get();
		Integer previousLevel = LEVEL.get();
		ACTIVE.set(Boolean.TRUE);
		TYPE.set(ghostType);
		LEVEL.set(ghostLevel);
		try {
			action.run();
		} finally {
			if (previous == null) {
				ACTIVE.remove();
			} else {
				ACTIVE.set(previous);
			}
			if (previousType == null) {
				TYPE.remove();
			} else {
				TYPE.set(previousType);
			}
			if (previousLevel == null) {
				LEVEL.remove();
			} else {
				LEVEL.set(previousLevel);
			}
		}
	}

	public static boolean isActive() {
		return Boolean.TRUE.equals(ACTIVE.get());
	}

	/** 主鬼槽虚拟成目标驾驭物；不在虚拟状态返回 null。 */
	public static ItemStack virtualItem(PlayerEntity player, int slot) {
		if (player == null) {
			return null;
		}
		if (isActive() && GuiXiangState.isActive(player)) {
			int main = MainGhostManager.getMainGhostSlot(player);
			if (slot != main) {
				// 临时 K 调用栈里只让本体看见目标这一只鬼，避免它拿玩家自己驾驭的其它鬼开错域
				return ItemStack.EMPTY;
			}
			BaseGhostEyeItem item = GuiXiangState.itemFor(currentType());
			return item == null ? ItemStack.EMPTY : new ItemStack(item);
		}
		String window = GuiXiangState.isActive(player) ? GuiXiangServerWindow.type(player) : null;
		if (window != null) {
			int main = MainGhostManager.getMainGhostSlot(player);
			if (slot != main) {
				// 常驻窗口只替身主鬼槽，其它槽必须返回 null 让本体读真实数据，
				// 否则服务端会以为玩家只驾驭了目标这一只鬼。
				return null;
			}
			BaseGhostEyeItem item = GuiXiangState.itemFor(window);
			return item == null ? ItemStack.EMPTY : new ItemStack(item);
		}
		return null;
	}

	/** 主鬼槽虚拟成目标鬼类型；不在虚拟状态返回 null。 */
	public static String virtualType(PlayerEntity player, int slot) {
		if (player == null) {
			return null;
		}
		if (isActive() && GuiXiangState.isActive(player)) {
			if (slot != MainGhostManager.getMainGhostSlot(player)) {
				return "";
			}
			return currentType();
		}
		String window = GuiXiangState.isActive(player) ? GuiXiangServerWindow.type(player) : null;
		if (window != null) {
			return slot == MainGhostManager.getMainGhostSlot(player) ? window : null;
		}
		return null;
	}

	/** 主鬼槽等级虚拟成相等级；不在虚拟状态返回 null。 */
	public static Integer virtualLevel(PlayerEntity player, int slot) {
		if (player == null) {
			return null;
		}
		if (isActive() && GuiXiangState.isActive(player)) {
			if (slot != MainGhostManager.getMainGhostSlot(player)) {
				return 0;
			}
			Integer level = LEVEL.get();
			return level == null ? GuiXiangState.activeLevel(player) : level;
		}
		Integer window = GuiXiangState.isActive(player) ? GuiXiangServerWindow.level(player) : null;
		if (window != null) {
			return slot == MainGhostManager.getMainGhostSlot(player) ? window : null;
		}
		return null;
	}

	private static String currentType() {
		return TYPE.get();
	}

	/** 当前虚拟调用栈里的目标鬼类型；不在虚拟状态返回 null。 */
	public static String currentTypeOrNull() {
		return isActive() ? TYPE.get() : null;
	}

	/**
	 * 客户端：技能桥「临时把当前鬼类型换成目标鬼」的那一瞬间，主鬼槽也按目标鬼回话。
	 *
	 * <p>附属的技能按键大多先在自己客户端判断「主鬼是不是我」，
	 * 化相时真实主鬼是鬼相，它们会直接 return，连包都不发。
	 * 这个窗口只在按 V/G/N/J 的调用栈里存在，不影响 HUD 与正常主鬼。
	 */
	public static String clientType(PlayerEntity player, int slot) {
		if (player == null || !player.getWorld().isClient()) {
			return null;
		}
		String override = he.client.GhostSkillTypeOverride.get();
		if (override == null) {
			return null;
		}
		return slot == MainGhostManager.getMainGhostSlot(player) ? override : null;
	}

	public static ItemStack clientItem(PlayerEntity player, int slot) {
		String type = clientType(player, slot);
		if (type == null) {
			return null;
		}
		BaseGhostEyeItem item = GuiXiangState.itemFor(type);
		return item == null ? ItemStack.EMPTY : new ItemStack(item);
	}

	public static Integer clientLevel(PlayerEntity player, int slot) {
		return clientType(player, slot) == null ? null : he.client.GuiXiangClientState.level;
	}

	/** 用本体自己的 K 分支去开目标鬼的鬼域；成功返回 true。 */
	public static boolean openBaseDomain(ServerPlayerEntity player) {
		if (player == null || !GuiXiangState.isActive(player)) {
			return false;
		}
		run(player, () -> com.xie.smfs.manager.GhostDomainManager.toggleGhostDomain(player));
		return com.xie.smfs.manager.GhostDomainManager.isGhostDomainActive(player);
	}

	/**
	 * 目标相自己没有鬼域时，按以前的逻辑：从玩家真实驾驭的鬼里找一只能开域的，直接开。
	 *
	 * <p>逐只套本体 K 分支，不写鬼名：能开的自然开，开不了的 continue。
	 */
	public static boolean openOwnedBaseDomain(ServerPlayerEntity player) {
		if (player == null || !GuiXiangState.isActive(player)) {
			return false;
		}
		for (int slot = 0; slot < 10; slot++) {
			if (com.xie.smfs.manager.GhostDomainManager.isGhostDomainActive(player)) {
				return true;
			}
			String type = GuiXiangState.rawGhostTypeInSlot(player, slot);
			if (type == null || type.isEmpty()
					|| he.ExistenceOrNothingness.GUIXIANG_GHOST.equals(type)) {
				continue;
			}
			int level = GuiXiangState.rawGhostLevelInSlot(player, slot);
			runWithType(player, type, level,
					() -> com.xie.smfs.manager.GhostDomainManager.toggleGhostDomain(player));
			if (com.xie.smfs.manager.GhostDomainManager.isGhostDomainActive(player)) {
				return true;
			}
		}
		return false;
	}
}
