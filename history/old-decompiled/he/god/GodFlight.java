package he.god;

import he.ExistenceOrNothingness;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.class_124;
import net.minecraft.class_1656;
import net.minecraft.class_2561;
import net.minecraft.class_3222;

/**
 * 神格飞行 —— 成神就该会飞。
 *
 * <h2>为什么不用创造模式</h2>
 * <p>神在生存里，靠 {@code PlayerAbilities#allowFlying} 给它一双翅膀：
 * 双击空格起飞 / 下降，落地自动收。本体在换维度、死亡重生、切模式时会调
 * {@code resetLevelAbilities} 把 {@code allowFlying} 清掉，所以这里<b>每 tick 补一次</b>
 * （只在真的被清掉时才发包，不会刷屏）。
 *
 * <p>只收回<b>自己发出去的</b>飞行（{@link #GRANTED} 记录）：创造 / 旁观、或者别的模组
 * 给的飞行不碰；退位（{@code /eon god reset}）、终局之后才收。
 *
 * <h2>穿墙</h2>
 * <p>「无位」开着并且<b>正在飞</b>时，服务端和客户端同时把 {@code noClip} 打开，
 * 可以直接穿过山体（对应定稿里「无位 → 穿墙」）。走路时不穿墙，免得一脚踩进虚空。
 * <b>两边必须一起改</b>，只改服务端会被客户端碰撞拉回去（橡皮筋），
 * 客户端那一半在 {@code he.client.GodFlightClient}。
 *
 * @author 长河
 * @license MIT
 */
public final class GodFlight {

	/** 被本模组授予过飞行的玩家。 */
	private static final Set<UUID> GRANTED = ConcurrentHashMap.newKeySet();

	/** 神的飞行速度（原版默认 0.05，神给一倍）。 */
	private static final float GOD_FLY_SPEED = 0.10F;

	/** 原版默认飞行速度，收回时还原。 */
	private static final float VANILLA_FLY_SPEED = 0.05F;

	private GodFlight() {
	}

	/** 每 tick 由 {@link GodPowers#tick} 调一次。 */
	public static void tick(class_3222 player) {
		if (player == null) {
			return;
		}
		boolean god = GodStore.isGod(player.method_5667()) && !GodRoute.isEnding();
		if (god) {
			grant(player);
		} else if (GRANTED.contains(player.method_5667())) {
			revoke(player);
		}
		updateNoClip(player, god);
	}

	/** 退位 / 终局 / 下线时手动收回。 */
	public static void revoke(class_3222 player) {
		if (player == null) {
			return;
		}
		player.field_5960 = false;
		if (!GRANTED.remove(player.method_5667())) {
			return;
		}
		if (player.method_7337() || player.method_7325()) {
			return;
		}
		class_1656 abilities = player.method_31549();
		boolean wasFlying = abilities.field_7479;
		abilities.field_7478 = false;
		abilities.field_7479 = false;
		abilities.method_7248(VANILLA_FLY_SPEED);
		player.method_7355();
		if (wasFlying) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".god.flight_off")
					.method_27692(class_124.field_1080), true);
		}
	}

	public static boolean hasFlight(class_3222 player) {
		return player != null && GRANTED.contains(player.method_5667());
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			GRANTED.remove(uuid);
		}
	}

	public static void clear() {
		GRANTED.clear();
	}

	// ------------------------------------------------------------------
	// 内部
	// ------------------------------------------------------------------

	private static void grant(class_3222 player) {
		if (player.method_7337() || player.method_7325()) {
			// 创造 / 旁观本来就能飞，别抢人家的能力，也不记进 GRANTED
			return;
		}
		class_1656 abilities = player.method_31549();
		boolean first = GRANTED.add(player.method_5667());
		boolean changed = false;
		if (!abilities.field_7478) {
			abilities.field_7478 = true;
			changed = true;
		}
		if (Math.abs(abilities.method_7252() - GOD_FLY_SPEED) > 1.0e-4f) {
			abilities.method_7248(GOD_FLY_SPEED);
			changed = true;
		}
		if (changed) {
			player.method_7355();
		}
		if (first) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".god.flight_on")
					.method_27692(class_124.field_1065), true);
			ExistenceOrNothingness.LOGGER.info("[{}] {} 成神，飞行已启用",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
		}
	}

	/** 「无位」+ 正在飞 = 穿墙；别的组合一律不穿。 */
	private static void updateNoClip(class_3222 player, boolean god) {
		boolean noclip = god && GodStore.toggleOn(3) && player.method_31549().field_7479;
		if (player.field_5960 != noclip) {
			player.field_5960 = noclip;
		}
	}
}
