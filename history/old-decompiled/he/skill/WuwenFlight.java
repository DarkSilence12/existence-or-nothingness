package he.skill;

import he.ExistenceOrNothingness;
import com.xie.smfs.api.TameableItemAPI;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.class_1656;
import net.minecraft.class_2561;
import net.minecraft.class_3222;

/**
 * 「双鬼共鸣」—— 同时驾驭无闻鬼与无视鬼时，张开鬼域即可飞行。
 *
 * <h2>规则</h2>
 * <ul>
 *   <li>无闻鬼单独：<b>不可飞行</b>；</li>
 *   <li>同时驾驭无闻鬼 + 无视鬼，且鬼域张开：允许飞行；</li>
 *   <li>鬼域收起、少驾驭一只、或玩家失去鬼域时：收回飞行能力。</li>
 * </ul>
 *
 * <h2>为什么不直接写死 allowFlying</h2>
 * 本体的 {@code GhostDomainManager#disableGhostDomain} 在收域时会调用
 * {@code resetLevelAbilities} 把 allowFlying 清掉（创造 / 旁观除外）。
 * 我们只负责「开域时补上」，收域时交给本体；万一本体清理失败，
 * 这里再用 {@link #revoke} 兜底。
 *
 * <p>只收回<b>自己发出去的</b>飞行（{@link #GRANTED} 记录），
 * 避免把其它模组给玩家的飞行能力一起关掉。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwenFlight {

	/** 被本模组授予过飞行的玩家。 */
	private static final Set<UUID> GRANTED = new HashSet<>();

	/** 本体鬼域飞行使用的默认速度。 */
	private static final float FLY_SPEED = 0.05F;

	private WuwenFlight() {
	}

	// ------------------------------------------------------------------
	// 外部入口
	// ------------------------------------------------------------------

	/** 鬼域张开时调用一次，双鬼条件满足就立刻给飞行。 */
	public static void onDomainOpened(class_3222 player) {
		tick(player);
	}

	/** 每秒由 {@link WuwenSkillController} 调用一次。 */
	public static void tick(class_3222 player) {
		if (player == null) {
			return;
		}
		boolean want = WuwenDomain.isActive(player) && hasBothGhosts(player);
		boolean granted = GRANTED.contains(player.method_5667());
		boolean extension = DomainExtensionState.isOpenByExtension(player);

		if (want) {
			// 死亡 / 换维度后本体可能把 allowFlying 清掉，
			// 即使已经记录过也要补一次；补的时候不重复刷提示。
			if (!isCreativeOrSpectator(player) && !player.method_31549().field_7478) {
				grant(player, !granted);
			}
		} else if (granted) {
			revoke(player);
		} else if (extension && !isCreativeOrSpectator(player)
				&& player.method_31549().field_7478) {
			// 本体在自定义鬼域等级 ≥3 时会顺手给飞行；
			// 但本模组的规则是「双鬼共鸣才飞」，单鬼时把这份多给的收掉。
			revokeUnearned(player);
		}
	}

	/** 收域 / 退出时收回（只收回本模组授予的）。 */
	public static void revoke(class_3222 player) {
		if (player == null) {
			return;
		}
		if (!GRANTED.remove(player.method_5667())) {
			return;
		}
		if (!isCreativeOrSpectator(player)) {
			class_1656 abilities = player.method_31549();
			boolean wasFlying = abilities.field_7478 || abilities.field_7479;
			abilities.field_7478 = false;
			abilities.field_7479 = false;
			abilities.method_7248(FLY_SPEED);
			player.method_7355();
			if (wasFlying) {
				player.method_7353(class_2561.method_43471(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwen.flight_off"), true);
			}
		}
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			GRANTED.remove(uuid);
		}
	}

	public static void clear() {
		GRANTED.clear();
	}

	public static boolean hasFlight(class_3222 player) {
		return player != null && GRANTED.contains(player.method_5667());
	}

	// ------------------------------------------------------------------
	// 内部
	// ------------------------------------------------------------------

	private static void grant(class_3222 player, boolean notify) {
		class_1656 abilities = player.method_31549();
		abilities.field_7478 = true;
		abilities.method_7248(FLY_SPEED);
		player.method_7355();
		GRANTED.add(player.method_5667());
		if (notify) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwen.flight_on"), true);
			ExistenceOrNothingness.LOGGER.info("[{}] {} 双鬼共鸣，鬼域飞行已启用",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
		}
	}

	/** 收回不是本模组授予、但由扩展鬼域附带的多余飞行（不刷提示）。 */
	private static void revokeUnearned(class_3222 player) {
		class_1656 abilities = player.method_31549();
		abilities.field_7478 = false;
		abilities.field_7479 = false;
		abilities.method_7248(FLY_SPEED);
		player.method_7355();
	}

	/** 同时驾驭无闻鬼与无视鬼。 */
	private static boolean hasBothGhosts(class_3222 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ExistenceOrNothingness.WUWEN_GHOST)
					&& api.hasTamedGhost(player, ExistenceOrNothingness.WUSHI_GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	private static boolean isCreativeOrSpectator(class_3222 player) {
		return player.method_7337() || player.method_7325();
	}
}
