package he.skill;

import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1297;
import net.minecraft.class_238;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.server.MinecraftServer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无形鬼的 J「抹去自我身形」——短暂消失、位移并免伤。
 *
 * <h2>表现</h2>
 * <ol>
 *   <li>按出手时的移动键方向位移 <b>3 格</b>（没按方向键就原地不动）；</li>
 *   <li>隐形 <b>1 秒</b>（原版隐身效果，会自动到期，不会留成永久隐形），
 *       原地留一圈黑色残影粒子；</li>
 *   <li>这 1 秒内 <b>免疫一切伤害</b>（{@code PlayerEntity#damage} 在 HEAD 取消）。</li>
 * </ol>
 *
 * <p>只服务端调用；客户端看到的是原版隐形 + 粒子，不需要额外同步。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingVanish {

	/** 隐形 / 免伤时长。 */
	public static final int DURATION = 20;

	/** 位移距离。 */
	public static final double DISTANCE = 3.0;

	private static final class State {

		final boolean hadInvisibility;
		int ticks;

		State(boolean hadInvisibility) {
			this.hadInvisibility = hadInvisibility;
			this.ticks = DURATION;
		}
	}

	private static final Map<UUID, State> ACTIVE = new HashMap<>();

	private WuxingVanish() {
	}

	/**
	 * 触发一次「抹去自我身形」。
	 *
	 * @param forward  移动键前后（-1 ~ 1）
	 * @param sideways 移动键左右（-1 ~ 1，左为正，和原版 Input 一致）
	 * @return 是否真的施放成功（玩家失效 / 不在服务端时返回 {@code false}）
	 */
	public static boolean trigger(class_3222 player, float forward, float sideways) {
		if (player == null || !player.method_5805()) {
			return false;
		}
		if (!(player.method_37908() instanceof class_3218 world)) {
			return false;
		}
		// 残影留在「原来的位置」：先记下来再位移
		double originX = player.method_23317();
		double originY = player.method_23323(0.5);
		double originZ = player.method_23321();

		class_243 direction = inputDirection(player, forward, sideways);
		if (direction.method_1027() > 1.0e-4) {
			teleportForward(player, world, direction);
		}

		State previous = ACTIVE.get(player.method_5667());
		boolean hadInvisibility = previous != null
				? previous.hadInvisibility
				: player.method_6059(class_1294.field_5905);
		ACTIVE.put(player.method_5667(), new State(hadInvisibility));
		player.method_6092(new class_1293(
				class_1294.field_5905, DURATION, 0, false, false, false));

		// 残影：原地一圈黑色粒子 + 一道向下的黑雾
		world.method_14199(class_2398.field_11233,
				originX, originY, originZ,
				48, 0.35, 0.9, 0.35, 0.04);
		world.method_14199(class_2398.field_38002,
				originX, originY - 0.2, originZ,
				12, 0.3, 0.4, 0.3, 0.01);
		return true;
	}

	/** 是否处于「身形被抹去」的免伤窗口。 */
	public static boolean isImmune(class_1297 entity) {
		return entity != null && ACTIVE.containsKey(entity.method_5667());
	}

	/** 本次隐形还剩多少 tick（只用于提示 / 调试）。 */
	public static int remaining(class_1297 entity) {
		State state = entity == null ? null : ACTIVE.get(entity.method_5667());
		return state == null ? 0 : state.ticks;
	}

	/** 每 tick 推进（只在有记录时才有开销）。 */
	public static void tick(class_3218 world) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		MinecraftServer server = world.method_8503();
		if (server == null) {
			return;
		}
		var iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, State> entry = iterator.next();
			State state = entry.getValue();
			class_3222 player = server.method_3760().method_14602(entry.getKey());
			if (player == null) {
				iterator.remove();
				continue;
			}
			// 换维度了：交给玩家当前所在维度的 tick 处理
			if (player.method_37908() != world) {
				continue;
			}
			if (!player.method_5805() || state.ticks <= 1) {
				finish(player, state);
				iterator.remove();
				continue;
			}
			state.ticks--;
		}
	}

	/** 退出 / 死亡时兜底，避免隐形效果残留。 */
	public static void forget(class_3222 player) {
		if (player == null) {
			return;
		}
		State state = ACTIVE.remove(player.method_5667());
		if (state != null) {
			finish(player, state);
		}
	}

	public static void clear() {
		ACTIVE.clear();
	}

	private static void finish(class_3222 player, State state) {
		if (!state.hadInvisibility) {
			player.method_6016(class_1294.field_5905);
		}
		if (player.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_11233,
					player.method_23317(), player.method_23323(0.5), player.method_23321(),
					16, 0.3, 0.6, 0.3, 0.02);
		}
	}

	// ------------------------------------------------------------------
	// 方向 / 位移
	// ------------------------------------------------------------------

	/**
	 * 把「前后 / 左右」移动键换算成世界方向。
	 *
	 * <p>原版坐标：yaw 0 = 南（+Z），前方 = (-sin, 0, cos)，左方 = (cos, 0, sin)。
	 */
	private static class_243 inputDirection(class_3222 player, float forward, float sideways) {
		double yaw = Math.toRadians(player.method_36454());
		double sin = Math.sin(yaw);
		double cos = Math.cos(yaw);
		double x = -sin * forward + cos * sideways;
		double z = cos * forward + sin * sideways;
		class_243 direction = new class_243(x, 0.0, z);
		if (direction.method_1027() < 1.0e-4) {
			return class_243.field_1353;
		}
		return direction.method_1029();
	}

	/** 沿方向找第一个能站下的落点，最多后退到 1 格。 */
	private static void teleportForward(class_3222 player, class_3218 world, class_243 direction) {
		for (double scale = 1.0; scale >= 0.34; scale -= 0.22) {
			double x = player.method_23317() + direction.field_1352 * DISTANCE * scale;
			double z = player.method_23321() + direction.field_1350 * DISTANCE * scale;
			class_238 box = player.method_5829().method_989(x - player.method_23317(), 0.0, z - player.method_23321());
			if (!world.method_8587(player, box)) {
				continue;
			}
			player.method_14251(world, x, player.method_23318(), z, player.method_36454(), player.method_36455());
			player.method_18799(class_243.field_1353);
			return;
		}
	}
}
