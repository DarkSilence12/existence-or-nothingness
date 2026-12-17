package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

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
		// 感受进行中维持原 20 tick 巡检节奏；提前结束（stopPerception 把计数清零，
		// 含服务端效果早退 / 被净化）后不能等巡检节拍，否则旧到期时间内描边会残留。
		boolean active = perceptionTicks > 0;
		if (active && tickCounter % 20 != 0) {
			return;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.world == null) {
			GLOW_UNTIL.clear();
			return;
		}

		Iterator<Map.Entry<Integer, Integer>> it = GLOW_UNTIL.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<Integer, Integer> e = it.next();
			Entity entity = client.world.getEntityById(e.getKey());
			// 统一按「当前是否仍应有感受」置位：已结束时无论原到期时间是否到都关闭描边。
			boolean expired = !active || tickCounter > e.getValue();
			if (entity == null) {
				it.remove();
				continue;
			}
			if (expired) {
				entity.setGlowing(false);
				it.remove();
			} else {
				entity.setGlowing(true);
			}
		}
	}

	/** 退出世界时清理。 */
	public static void reset() {
		perceptionTicks = 0;
		GLOW_UNTIL.clear();
	}
}
