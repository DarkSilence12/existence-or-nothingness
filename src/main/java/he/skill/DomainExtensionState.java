package he.skill;

import he.ExistenceOrNothingness;
import he.compat.SmfsCompat;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.player.PlayerEntity;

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
		// 重登时清掉可能残留的「自己身上的黑域 TARGET」（本体关域时不会清自己）。
		// 无闻 / 无视开的是本体 BLACK_GHOST_DOMAIN 效果；鬼母灰白域（1.20.70 起）走
		// GRAY_GHOST_DOMAIN，本体 GrayGhostDomainEffect 不会给 opener 自己挂 TARGET。
		// 所以这里只看黑域效果在不在：在就保留 TARGET，不在才是残留，避免借某一只鬼的
		// isActive 当「任意黑域」代理造成语义误读。
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.player != null
					&& !he.god.GodStore.isGod(handler.player.getUuid())
					&& !handler.player.hasStatusEffect(
							com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN)) {
				handler.player.removeStatusEffect(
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

	static void markOpened(PlayerEntity player) {
		if (player != null) {
			OPENED.add(player.getUuid());
		}
	}

	/** 记下「这座域是哪只鬼开的」，开域复苏按它算。 */
	static void markOpened(PlayerEntity player, String ghostType) {
		if (player == null) {
			return;
		}
		markOpened(player);
		OPENED_BY.put(player.getUuid(), ghostType);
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
	public static boolean isOpenByExtension(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		// 神域是真正的本体黑域，不是本扩展开的：别把它当成「扩展域」顺手清 TARGET
		if (he.god.GodStore.isGod(player.getUuid())) {
			return false;
		}
		// 无闻 / 无视开的都是同一个本体 BLACK_GHOST_DOMAIN 效果；1.20.70 起鬼母灰白域改走
		// 本体灰域 GRAY_GHOST_DOMAIN 效果（见 GuimuDomain）。这里两种都算「扩展开的域还在」，
		// 不再借某一只鬼的 isActive 当代理（名字只代表单个鬼）。
		if (!isExtensionDomainEffectPresent(player)) {
			OPENED_BY.remove(player.getUuid());
			if (OPENED.remove(player.getUuid())) {
				player.removeStatusEffect(
						com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET);
				player.removeStatusEffect(
						com.xie.smfs.registry.ModEffects.GRAY_GHOST_DOMAIN_TARGET);
			}
			return false;
		}
		return OPENED.contains(player.getUuid());
	}

	public static void forget(UUID id) {
		if (id != null) {
			OPENED.remove(id);
			OPENED_BY.remove(id);
		}
	}

	/**
	 * 扩展开的域（无闻 / 无视 = 本体黑域效果；鬼母 = 本体灰域效果）还在不在。
	 *
	 * <p>1.20.70 起鬼母灰白域不再借 {@code BLACK_GHOST_DOMAIN}，所以这里黑 / 灰两种效果
	 * 任一在场都算「域还开着」，否则重登复苏（{@link AddonDomainRevival}）与
	 * {@link GuiyuDomainCompat#isAddonDomainSource} 会把鬼母域误判成已关闭。
	 */
	private static boolean isExtensionDomainEffectPresent(PlayerEntity player) {
		return player.hasStatusEffect(com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN)
				|| player.hasStatusEffect(com.xie.smfs.registry.ModEffects.GRAY_GHOST_DOMAIN);
	}

	public static void clear() {
		OPENED.clear();
		OPENED_BY.clear();
	}
}
