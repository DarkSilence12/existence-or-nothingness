package he.client;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.class_1297;
import net.minecraft.class_310;

/**
 * 客户端技能状态（只影响显示，不做任何玩法判定）。
 *
 * <p>服务端每秒下发「感受」的剩余时长和可见实体 id 列表，
 * 这里按剩余时长倒计时，并给对应实体打开原版 {@code glowing}
 * （自带穿墙描边），到期自动关闭。
 * 全程不涉及自定义着色器，也不会每 tick 全图扫描。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiClientState {

	/** 感受剩余 tick。 */
	private static int perceptionTicks;

	/** 实体 id -> 到期 tick（客户端自己计数）。 */
	private static final Map<Integer, Integer> GLOW_UNTIL = new HashMap<>();
	private static int tickCounter;

	private WushiClientState() {
	}

	// ---------------- 同步入口 ----------------

	public static boolean isPerceptionActive() {
		return perceptionTicks > 0;
	}

	/**
	 * 应用服务端下发的感受视野。
	 *
	 * @param ids           实体 id
	 * @param durationTicks 剩余时长（tick）；由服务端按结束时刻算出
	 */
	public static void applyVision(int[] ids, int durationTicks) {
		if (durationTicks <= 0) {
			return;
		}
		int now = tickCounter;
		for (int id : ids) {
			GLOW_UNTIL.put(id, now + durationTicks);
		}
		perceptionTicks = Math.max(perceptionTicks, durationTicks);
	}

	/** 服务端要求立即结束感受（收起鬼域时）。 */
	public static void stopPerception() {
		perceptionTicks = 0;
	}

	/** 每 tick 调用一次（客户端）。 */
	public static void clientTick() {
		tickCounter++;
		if (perceptionTicks > 0) {
			perceptionTicks--;
		}
		if (tickCounter % 20 != 0) {
			return;
		}
		class_310 client = class_310.method_1551();
		if (client.field_1687 == null) {
			GLOW_UNTIL.clear();
			return;
		}

		Iterator<Map.Entry<Integer, Integer>> it = GLOW_UNTIL.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<Integer, Integer> e = it.next();
			class_1297 entity = client.field_1687.method_8469(e.getKey());
			boolean expired = tickCounter > e.getValue();
			if (entity == null) {
				it.remove();
				continue;
			}
			if (expired) {
				entity.method_5834(false);
				it.remove();
			} else {
				entity.method_5834(true);
			}
		}
	}

	/** 退出世界时清理。 */
	public static void reset() {
		perceptionTicks = 0;
		GLOW_UNTIL.clear();
	}
}
