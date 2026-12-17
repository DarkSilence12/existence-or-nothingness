package he.skill;

import he.ExistenceOrNothingness;
import he.compat.SmfsCompat;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1657;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 「鬼域扩展」的共享状态与注册入口。
 *
 * <p>真正实现 {@code GhostDomainManager.GhostDomainExtension} 的是
 * {@link AddonDomainExtension}；那个类在旧本体上<b>不能被加载</b>
 * （接口不存在会 {@code NoClassDefFoundError}）。所以注册入口和生活状态都放在这里：
 * 检测到本体没有扩展点就直接跳过，K 键退回本体自己的规则。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainExtensionState {

	/** 由本扩展打开的鬼域；主鬼切走后用于收回多给的飞行。 */
	private static final Set<UUID> OPENED = new HashSet<>();

	/**
	 * 这座域是<b>哪只鬼</b>开的（{@code wuwen_ghost} / {@code wushi_ghost}）。
	 *
	 * <p>开域复苏要用它：本体只给「自己那十种鬼」复苏，附属鬼得自己记。
	 */
	private static final java.util.Map<UUID, String> OPENED_BY = new java.util.HashMap<>();

	private DomainExtensionState() {
	}

	public static void init() {
		// 重登时清掉可能残留的「自己身上的黑域 TARGET」（本体关域时不会清自己）
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.field_14140 != null
					&& !he.god.GodStore.isGod(handler.field_14140.method_5667())
					&& !WuwenDomain.isActive(handler.field_14140)) {
				handler.field_14140.method_6016(
						com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET);
			}
		});

		if (!SmfsCompat.HAS_DOMAIN_EXTENSION) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 本体没有 GhostDomainExtension 扩展点（旧版本体），"
							+ "K 键不会开无闻 / 无视鬼域，其余功能不受影响",
					ExistenceOrNothingness.MOD_ID);
			return;
		}
		try {
			Class.forName("he.skill.AddonDomainExtension")
					.getMethod("register")
					.invoke(null);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 注册本体鬼域扩展失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	static void markOpened(class_1657 player) {
		if (player != null) {
			OPENED.add(player.method_5667());
		}
	}

	/** 记下「这座域是哪只鬼开的」，开域复苏按它算。 */
	static void markOpened(class_1657 player, String ghostType) {
		if (player == null) {
			return;
		}
		markOpened(player);
		OPENED_BY.put(player.method_5667(), ghostType);
	}

	/** 这座域是被哪只鬼开的；不是本扩展开的返回 {@code null}。 */
	public static String openedBy(UUID id) {
		return id == null ? null : OPENED_BY.get(id);
	}

	/**
	 * 当前鬼域是不是由本扩展打开的。
	 *
	 * <p>主鬼切走、鬼域被本体关掉后自动失效，并顺手清掉本体
	 * {@code disableGhostDomain} 没清的那个「自己身上的 TARGET」。
	 */
	public static boolean isOpenByExtension(class_1657 player) {
		if (player == null) {
			return false;
		}
		// 神域是真正的本体黑域，不是本扩展开的：别把它当成「扩展域」顺手清 TARGET
		if (he.god.GodStore.isGod(player.method_5667())) {
			return false;
		}
		if (!WuwenDomain.isActive(player)) {
			OPENED_BY.remove(player.method_5667());
			if (OPENED.remove(player.method_5667())) {
				player.method_6016(
						com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET);
			}
			return false;
		}
		return OPENED.contains(player.method_5667());
	}

	public static void forget(UUID id) {
		if (id != null) {
			OPENED.remove(id);
			OPENED_BY.remove(id);
		}
	}

	public static void clear() {
		OPENED.clear();
		OPENED_BY.clear();
	}
}
