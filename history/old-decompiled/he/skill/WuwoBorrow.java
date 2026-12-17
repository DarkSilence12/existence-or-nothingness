package he.skill;

import com.xie.smfs.manager.GhostDomainManager;
import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1309;
import net.minecraft.class_1322;
import net.minecraft.class_1324;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_5134;

/**
 * 无我鬼 · 四级「失我」—— 6 秒内把操控权交给鬼。
 *
 * <h2>效果</h2>
 * <ul>
 *   <li>鬼自动索敌 8 格、自动普攻（面板 ×1.0）、移速 +30%；</li>
 *   <li>玩家操作全部吞掉（{@code s2c_wuwo_ctrl} 100%），视角保留；</li>
 *   <li>免疫意识空白 / 定身；<b>没有任何免伤</b>；</li>
 *   <li>代价：自我值 -5；结束后 3 秒操控不稳（50% 吞键）+ 缓慢 II。</li>
 * </ul>
 *
 * <p>冷却 20 秒，复苏值 +150。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoBorrow {

	/** 持续 6 秒。 */
	public static final int DURATION_TICKS = 120;

	/** 冷却 20 秒。 */
	public static final int COOLDOWN_TICKS = 400;

	/** 自我值消耗。 */
	public static final int SELF_COST = 5;

	/** 索敌半径。 */
	private static final double RADIUS = 8.0;

	/** 每次普攻间隔。 */
	private static final int ATTACK_INTERVAL = 10;

	/** 代打里「抹除意识」的间隔（2 秒）。 */
	private static final int AUTO_ERASE_INTERVAL = 40;

	/**
	 * 结束后操控不稳的时长。
	 *
	 * <p>不稳的<b>概率</b>由客户端写死 50%（{@code WuwoClientState#shouldFail}），
	 * 这里只发时长；不要再用 {@code s2c_wuwo_ctrl} 下发一个 50 的常驻百分比。
	 */
	private static final int UNSTABLE_TICKS = 60;

	private static final UUID SPEED_ID = UUID.fromString("6b4c1c7e-4c17-4a55-9f5e-1b0f0c2d7a31");

	private static final Map<UUID, State> ACTIVE = new HashMap<>();

	private WuwoBorrow() {
	}

	/** 触发一次 V。 */
	public static boolean start(class_3222 player, int level, int cost) {
		if (player == null) {
			return false;
		}
		if (WuwoCollapse.isCollapsed(player)) {
			return false;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wuwo_borrow")) {
			long left = GhostDomainManager.getSkillCooldownRemaining(player, "eon_wuwo_borrow");
			player.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".cooldown",
					String.format("%.1f", left / 20.0)), true);
			return false;
		}
		if (WuwoSelf.get(player) < SELF_COST) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.not_enough_self"), true);
			return false;
		}
		WuwoSelf.drain(player, SELF_COST);
		GhostDomainManager.setSkillCooldown(player, "eon_wuwo_borrow", COOLDOWN_TICKS);
		ACTIVE.put(player.method_5667(), new State(DURATION_TICKS));
		ModNetworking.sendWuwoControl(player, 100, false);
		if (player.method_37908() instanceof class_3218 world) {
			world.method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
					class_3417.field_14858, class_3419.field_15248, 0.9f, 0.6f);
		}
		return true;
	}

	/** 每 tick 驱动。 */
	public static void tick(class_3218 world) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		var iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, State> entry = iterator.next();
			class_3222 player = world.method_8503() == null ? null
					: world.method_8503().method_3760().method_14602(entry.getKey());
			if (player == null || player.method_37908() != world) {
				continue;
			}
			State state = entry.getValue();
			if (!player.method_5805() || state.ticks <= 0) {
				iterator.remove();
				finish(player);
				continue;
			}
			state.ticks--;
			drive(player, state);
		}
	}

	private static void drive(class_3222 player, State state) {
		// 移速 +30%
		class_1324 speed = player.method_5996(class_5134.field_23719);
		if (speed != null && speed.method_6199(SPEED_ID) == null) {
			speed.method_26835(new class_1322(
					SPEED_ID, "eon_wuwo_borrow", 0.30, class_1322.class_1323.field_6331));
		}
		// 免疫意识空白 / 定身
		player.method_6016(he.registry.ModEffects.WUWO_BLANK);
		player.method_6016(class_1294.field_5909);

		class_1309 target = WuwoCombat.nearestTarget(player,
				WuwoCombat.searchRange(player, RADIUS));
		// 鬼替你打的时候，也会借玩家身上其他鬼的技能（每秒一次，见 WuwoBorrowedSkills）
		WuwoBorrowedSkills.tick(player, target, state.ticks);
		if (target == null) {
			return;
		}
		// 鬼域覆盖范围内直接扑过去
		double distance = player.method_5858(target);
		if (distance > 9.0 && state.ticks % ATTACK_INTERVAL == 0) {
			WuwoCombat.teleportNextTo(player, target);
		}
		if (state.ticks % ATTACK_INTERVAL == 0) {
			WuwoCombat.strike(player, target, 1.0f);
		}
		// 代打也会用「抹除意识」：每 2 秒一次
		if (state.ticks % AUTO_ERASE_INTERVAL == 0) {
			WuwoBlank.erase(player, target);
		}
	}

	private static void finish(class_3222 player) {
		class_1324 speed = player.method_5996(class_5134.field_23719);
		if (speed != null) {
			speed.method_6200(SPEED_ID);
		}
		player.method_6092(new class_1293(
				class_1294.field_5909, 60, 1, false, false, false));
		// 收手必须把操控权还回来：50% 只活在下面那 3 秒「操控不稳」窗口里。
		// 不能拿 s2c_wuwo_ctrl 把它常驻下去 —— 旧版就是这里发的 50，
		// 用一次失我之后玩家半秒按一下的键全被吞，直到重开客户端才恢复。
		ModNetworking.sendWuwoControl(player, 0, false);
		ModNetworking.sendWuwoUnstable(player, UNSTABLE_TICKS);
	}

	public static boolean isActive(class_3222 player) {
		return player != null && ACTIVE.containsKey(player.method_5667());
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			ACTIVE.remove(uuid);
		}
	}

	public static void clear() {
		ACTIVE.clear();
	}

	private static final class State {
		int ticks;

		State(int ticks) {
			this.ticks = ticks;
		}
	}
}
