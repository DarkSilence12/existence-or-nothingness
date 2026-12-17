package he.skill;

import he.ExistenceOrNothingness;
import he.api.GuiXiangApi;
import com.xie.smfs.manager.GhostDomainManager;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 鬼相的 K 键扩展。
 *
 * <p>主鬼是鬼相时接管 K：
 * <ul>
 *   <li>白板 -> 张开鬼相红域（guiyu 鬼眼层数表）；</li>
 *   <li>化相成无视 / 无闻 -> 张开对应的黑色鬼域（2 / 4 层）；</li>
 *   <li>化相成其它鬼 -> 先借本体 / 附属自己的鬼域扩展开目标域；开不出来再从玩家
 *       真实驾驭的鬼里找一只能开的域；都没有就安静不开，不提示“这个相没有鬼域”。</li>
 * </ul>
 *
 * <p>主鬼不是鬼相时不抢 K，让本体 / {@link AddonDomainExtension} 按原规则处理。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangDomainExtension implements GhostDomainManager.GhostDomainExtension {

	private GuiXiangDomainExtension() {
	}

	public static void register() {
		GhostDomainManager.registerGhostDomainExtension(new GuiXiangDomainExtension());
		ExistenceOrNothingness.LOGGER.info("[{}] 已注册鬼相鬼域扩展（K 红域 / 复制黑域）",
				ExistenceOrNothingness.MOD_ID);
	}

	@Override
	public boolean matches(PlayerEntity player, ItemStack stack) {
		if (GuiXiangVirtualMain.isActive()) {
			// 正在借本体 K 分支开目标鬼域，别把自己再匹配回来造成递归
			return false;
		}
		return player instanceof ServerPlayerEntity
				&& !he.god.GodStore.isGod(player.getUuid())
				&& GuiXiangState.isMainGuiXiang(player);
	}

	@Override
	public void enable(PlayerEntity player, int level) {
		if (!(player instanceof ServerPlayerEntity serverPlayer)) {
			return;
		}
		if (!GuiXiangState.isActive(serverPlayer)) {
			GuiXiangDomain.openRed(serverPlayer);
			return;
		}
		String type = GuiXiangState.activeType(serverPlayer);
		ExistenceOrNothingness.LOGGER.info("[GUIXIANG-K] target={} level={}", type,
				GuiXiangState.activeLevel(serverPlayer));
		if (ExistenceOrNothingness.WUSHI_GHOST.equals(type)
				|| ExistenceOrNothingness.WUWEN_GHOST.equals(type)) {
			GuiXiangDomain.openCopied(serverPlayer);
			return;
		}
		// 附属自定义域：K 第二次按要能关掉
		if (GuiXiangApi.isDomainOpen(serverPlayer, type)) {
			GuiXiangApi.closeDomain(serverPlayer, type);
			return;
		}
		// 自动桥：先开目标鬼自己的鬼域
		if (GuiXiangVirtualMain.openBaseDomain(serverPlayer)) {
			ExistenceOrNothingness.LOGGER.info("[GUIXIANG-K] target={} opened by own/base extension", type);
			return;
		}
		// 目标相没有域：按以前逻辑，从玩家真实驾驭的鬼里找一只能开的，直接开
		if (GuiXiangVirtualMain.openOwnedBaseDomain(serverPlayer)) {
			ExistenceOrNothingness.LOGGER.info("[GUIXIANG-K] target={} opened from another owned ghost", type);
			return;
		}
		if (AddonDomainExtension.openFallback(serverPlayer)) {
			ExistenceOrNothingness.LOGGER.info("[GUIXIANG-K] target={} opened by addon fallback", type);
			return;
		}
		// 自动桥接不上，再让附属注册的 API 接
		if (GuiXiangApi.openDomain(serverPlayer, type)) {
			ExistenceOrNothingness.LOGGER.info("[GUIXIANG-K] target={} opened by API", type);
			return;
		}
		// 都没有就安静地不开，不刷「这个相没有鬼域」
		ExistenceOrNothingness.LOGGER.info("[GUIXIANG-K] target={} no domain available, silent", type);
	}
}
