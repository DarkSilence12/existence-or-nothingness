package he.skill;

import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.item.BlockGhostItem;
import com.xie.smfs.item.FogGhostItem;
import com.xie.smfs.item.FoodGhostItem;
import com.xie.smfs.item.GhostFireItem;
import com.xie.smfs.item.GhostOfficerItem;
import com.xie.smfs.item.GhostSmokeItem;
import com.xie.smfs.item.GhostWindItem;
import com.xie.smfs.item.QiaomenGhostItem;
import com.xie.smfs.item.SilentGhostEyeItem;
import com.xie.smfs.item.VillagerGhostItem;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.MainGhostManager;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;


/**
 * 无闻 / 无视鬼域的「本体扩展」—— 让 K 不要求这两只鬼是主鬼。
 *
 * <p>本体 {@code toggleGhostDomain} 的内置分支只认硬编码的内置鬼；
 * 但它提供了 {@link GhostDomainManager.GhostDomainExtension} 扩展点。
 * 本模组注册一个扩展：
 * <ul>
 *   <li>鬼母 5.5 级灰白域：驾驭鬼母且主鬼不是本体自带鬼域的鬼时优先接管 K，
 *       无闻 / 无视同时在场时鬼母优先（5.5 &gt; 4）；</li>
 *   <li>玩家驾驭了无闻 / 无视，且主鬼不是本体那些有鬼域的鬼 → 由本扩展接管 K；</li>
 *   <li>主鬼是本体鬼（鬼眼 / 鬼火 / 雾鬼…）时 <b>不抢</b>，让本体按自己的规则开；</li>
 *   <li>主鬼是无闻 / 无视时，开对应的鬼域；</li>
 *   <li>主鬼是别的鬼、两只都驾驭时，开等级更高的那只（同级优先无视）。</li>
 * </ul>
 *
 * <p>鬼相（{@code GuiXiangState.isMainGuiXiang}）与神（{@code GodStore.isGod}）
 * 都在本扩展之前让位：鬼相 K 归 {@code GuiXiangDomainExtension}，神 K 归神域。
 *
 * <p>这样就不再需要 {@code WushiSkillKeys} 自己轮询 K，也不会出现
 * 「本体开一个、附属再开一个」的双重开关。
 *
 * @author 长河
 * @license MIT
 */
public final class AddonDomainExtension implements GhostDomainManager.GhostDomainExtension {

	private AddonDomainExtension() {
	}

	/**
	 * 真正注册到本体。
	 *
	 * <p><b>只能由 {@link DomainExtensionState#init()} 反射调用</b>：
	 * 旧版本体没有 {@code GhostDomainExtension}，这个类一旦被直接加载就会
	 * {@code NoClassDefFoundError}。
	 */
	public static void register() {
		GhostDomainManager.registerGhostDomainExtension(new AddonDomainExtension());
		ExistenceOrNothingness.LOGGER.info("[{}] 已注册本体鬼域扩展（鬼母 5.5 / 无闻 / 无视，不要求主鬼）",
				ExistenceOrNothingness.MOD_ID);
	}

	@Override
	public boolean matches(PlayerEntity player, ItemStack stack) {
		if (GuiXiangVirtualMain.isActive()) {
			// 鬼相正在借本体 K 分支开目标鬼域，别让无闻 / 无视扩展抢走
			return false;
		}
		if (!(player instanceof ServerPlayerEntity)) {
			return false;
		}
		// 主鬼是鬼相：K 归鬼相扩展（红域 / 复制黑域），不要让无闻 / 无视抢走
		if (GuiXiangState.isMainGuiXiang(player)) {
			return false;
		}
		// 神不玩鬼域：神域期间按 K 只开神域，绝不带出身上任何一只鬼的鬼域。
		// 这是上一版「神域一开，别的鬼的域也跟着冒出来」的直接教训。
		if (he.god.GodStore.isGod(player.getUuid())) {
			return false;
		}
		try {
			// 鬼母：5.5 级灰白域。只要驾驭了鬼母，且主鬼不是本体自带鬼域的鬼，
			// 就由鬼母域接管 K；无闻 / 无视同时在场时鬼母优先（5.5 > 4）。
			if (GuimuSkillController.ghostLevel(player) > 0
					&& !hasBaseDomainMainGhost(player)) {
				return true;
			}
			return isAddonDomainSource(player);
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * 这次按 K 是否应该由本扩展接管。
	 *
	 * <p>抽成公开静态方法，给 {@code GuiyuDomainCompat} 在重登后补层数时复用：
	 * 只有「确实由附属鬼开域」才补 2/4 层，不能把本体鬼域也改写成附属层数。
	 */
	public static boolean isAddonDomainSource(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		// 神不玩鬼域：神域期间按 K 只开神域，绝不带出身上任何一只鬼的鬼域。
		if (he.god.GodStore.isGod(player.getUuid())) {
			return false;
		}
		try {
			// 主鬼是本体那些有鬼域的鬼时让本体先处理，避免抢掉红域 / 绿域 / 雾域等
			if (hasBaseDomainMainGhost(player)) {
				return false;
			}
			if (!hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST)
					&& !hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST)) {
				return false;
			}
			// 主鬼不是本模组的鬼、但身上还有本体鬼域时，让本体按自己的回退规则开
			String main = mainGhostType(player);
			boolean addonMain = ExistenceOrNothingness.WUWEN_GHOST.equals(main)
					|| ExistenceOrNothingness.WUSHI_GHOST.equals(main);
			return addonMain || !hasAnyBaseDomainGhost(player);
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * 1.20.93：此刻按 K 会不会走到鬼母灰白域（与 {@link #matches} 的鬼母分支同一套条件）。
	 * 给 {@link DomainPreArm} 用：决定未开域时要不要预置 5.5。
	 */
	public static boolean wouldOpenGuimu(ServerPlayerEntity player) {
		if (player == null || GuiXiangVirtualMain.isActive()) {
			return false;
		}
		if (GuiXiangState.isMainGuiXiang(player) || he.god.GodStore.isGod(player.getUuid())) {
			return false;
		}
		try {
			return GuimuSkillController.ghostLevel(player) > 0 && !hasBaseDomainMainGhost(player);
		} catch (Throwable t) {
			return false;
		}
	}

	@Override
	public void enable(PlayerEntity player, int level) {
		if (!(player instanceof ServerPlayerEntity serverPlayer)) {
			return;
		}
		int wuwen = WuwenSkillController.ghostLevel(player);
		int wushi = WushiSkillController.ghostLevel(player);
		int guimu = GuimuSkillController.ghostLevel(player);
		String main = mainGhostType(player);

		// 鬼母优先：5.5 级灰白域。主鬼是本体自带鬼域的鬼时，matches 已经返回 false，
		// 不会走到这里；这里再兜一层，防止本体在别的路径直接调 enable。
		if (guimu > 0 && !hasBaseDomainMainGhost(player)) {
			openGuimu(serverPlayer, guimu);
			return;
		}
		if (ExistenceOrNothingness.WUWEN_GHOST.equals(main) && wuwen > 0) {
			openWuwen(serverPlayer, wuwen);
			return;
		}
		if (ExistenceOrNothingness.WUSHI_GHOST.equals(main) && wushi > 0) {
			openWushi(serverPlayer, wushi);
			return;
		}
		if (wuwen > 0 && wushi > 0) {
			if (wuwen > wushi) {
				openWuwen(serverPlayer, wuwen);
			} else {
				openWushi(serverPlayer, wushi);
			}
			return;
		}
		if (wuwen > 0) {
			openWuwen(serverPlayer, wuwen);
		} else if (wushi > 0) {
			openWushi(serverPlayer, wushi);
		}
	}

	/**
	 * 鬼相 K 的兜底：目标相没有自己的鬼域时，按以前「身上有别的鬼域就直接开」的逻辑，
	 * 从玩家真实驾驭的无闻 / 无视里开一只。
	 */
	public static boolean openFallback(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		int wuwen = WuwenSkillController.ghostLevel(player);
		int wushi = WushiSkillController.ghostLevel(player);
		if (wuwen <= 0 && wushi <= 0) {
			return false;
		}
		if (wuwen >= wushi) {
			openWuwen(player, wuwen);
		} else {
			openWushi(player, wushi);
		}
		return GhostDomainManager.isGhostDomainActive(player);
	}

	private static void openWuwen(ServerPlayerEntity player, int ghostLevel) {
		DomainExtensionState.markOpened(player, ExistenceOrNothingness.WUWEN_GHOST);
		WuwenDomain.open(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 用本体 K 张开无闻鬼域（鬼等级 {}，鬼域第 {} 层）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), ghostLevel,
				GuiyuDomainCompat.addonLevel(player));
	}

	private static void openGuimu(ServerPlayerEntity player, int ghostLevel) {
		DomainExtensionState.markOpened(player, ExistenceOrNothingness.GUIMU_GHOST);
		GuimuDomain.open(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 用本体 K 张开鬼母灰白域（鬼等级 {}，鬼域 {} 级）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), ghostLevel,
				GuimuDomain.LEVEL);
	}

	private static void openWushi(ServerPlayerEntity player, int ghostLevel) {
		DomainExtensionState.markOpened(player, ExistenceOrNothingness.WUSHI_GHOST);
		WushiDomain.open(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 用本体 K 张开无视鬼域（鬼等级 {}，鬼域第 {} 层）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), ghostLevel,
				GuiyuDomainCompat.addonLevel(player));
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	private static boolean hasBaseDomainMainGhost(PlayerEntity player) {
		return MainGhostManager.isMainGhostType(player, SilentGhostEyeItem.class)
				|| MainGhostManager.isMainGhostType(player, GhostFireItem.class)
				|| MainGhostManager.isMainGhostType(player, FogGhostItem.class)
				|| MainGhostManager.isMainGhostType(player, BlockGhostItem.class)
				|| MainGhostManager.isMainGhostType(player, FoodGhostItem.class)
				|| MainGhostManager.isMainGhostType(player, QiaomenGhostItem.class)
				|| MainGhostManager.isMainGhostType(player, VillagerGhostItem.class)
				|| MainGhostManager.isMainGhostType(player, GhostWindItem.class)
				|| MainGhostManager.isMainGhostType(player, GhostOfficerItem.class)
				|| MainGhostManager.isMainGhostType(player, GhostSmokeItem.class);
	}

	/** 身上是否驾驭了任意一只本体鬼域鬼（用于让本体保留回退开域权）。 */
	private static boolean hasAnyBaseDomainGhost(PlayerEntity player) {
		return GhostDomainManager.hasValidGhostEye(player)
				|| GhostDomainManager.hasValidGhostFire(player)
				|| GhostDomainManager.hasFogGhost(player)
				|| GhostDomainManager.hasBlockGhost(player)
				|| GhostDomainManager.hasFoodGhost(player)
				|| GhostDomainManager.hasQiaomenGhost(player)
				|| GhostDomainManager.hasVillagerGhost(player)
				|| GhostDomainManager.hasGhostWind(player)
				|| GhostDomainManager.hasGhostOfficer(player)
				|| GhostDomainManager.hasGhostSmoke(player);
	}

	private static boolean hasTamed(PlayerEntity player, String ghostType) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ghostType);
		} catch (Throwable t) {
			return false;
		}
	}

	private static String mainGhostType(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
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
