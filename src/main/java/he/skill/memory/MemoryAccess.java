package he.skill.memory;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import he.anomaly.ExistenceAnomaly;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/**
 * 记忆回溯的统一门禁：<b>存在异类 + 鬼母</b>，缺一不可。
 *
 * <h2>为什么是两道门</h2>
 * <ul>
 *   <li>鬼母只是「记住时间」的那只鬼：她能把一段过去录下来，但没有把人送回去的力量；</li>
 *   <li>存在异类是存在线身份：只有已经不在「正常存在」里的人，才能翻回自己的过去；</li>
 *   <li>两样同时成立，记忆回溯才开；单独驾驭鬼母或单独占位存在异类都不开。</li>
 * </ul>
 *
 * <p>记录、面板、入侵三处都从这里取判据，避免各处各写一套条件后走偏。
 * 调试名单（{@code /changhe memory on}）仍然是开发用的旁路，只影响
 * {@link MemoryRecorder#isEnabled}，不改变这里的严格判定。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryAccess {

	/** 缺哪一道门。 */
	public enum Denial {
		/** 两道门都开。 */
		NONE,
		/** 还不是存在异类。 */
		NOT_EXISTENCE_ANOMALY,
		/** 没有驾驭鬼母。 */
		NO_GUIMU,
		/** 两样都缺（提示按更前置的存在异类算）。 */
		BOTH
	}

	private MemoryAccess() {
	}

	/** 鬼母潜行袭击（记忆面板 / 记忆基地 / 记忆直播）的统一拒绝提示。 */
	public static final String EXISTENCE_ANOMALY_REQUIRED_HINT =
			"只有存在异类才能使用鬼母的记忆能力。";

	/**
	 * 鬼母潜行袭击的统一门禁：不是存在异类时给出灰字提示并返回 {@code false}。
	 * 供面板打开、全部面板动作、C2S 二次校验与记忆直播入口复用。
	 */
	public static boolean requireExistenceAnomaly(ServerPlayerEntity player) {
		if (isExistenceAnomaly(player)) {
			return true;
		}
		if (player != null) {
			ExistenceOrNothingness.LOGGER.info("[{}] 拒绝非存在异类使用鬼母记忆能力：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
			player.sendMessage(Text.literal(EXISTENCE_ANOMALY_REQUIRED_HINT).formatted(Formatting.GRAY), true);
		}
		return false;
	}

	/** 玩家是否已经是存在线「存在异类」（占位标记已写入即可）。 */
	public static boolean isExistenceAnomaly(ServerPlayerEntity player) {
		return player != null && ExistenceAnomaly.isPlaceholder(player);
	}

	/** 玩家是否驾驭着鬼母。 */
	public static boolean hasGuimu(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ExistenceOrNothingness.GUIMU_GHOST);
		} catch (Throwable ignored) {
			return false;
		}
	}

	/** 记忆回溯是否开放：存在异类且同时驾驭鬼母。 */
	public static boolean allowed(ServerPlayerEntity player) {
		return isExistenceAnomaly(player) && hasGuimu(player);
	}

	/** 细判缺哪一道门，给提示用。 */
	public static Denial check(ServerPlayerEntity player) {
		boolean anomaly = isExistenceAnomaly(player);
		boolean guimu = hasGuimu(player);
		if (anomaly && guimu) {
			return Denial.NONE;
		}
		if (!anomaly && !guimu) {
			return Denial.BOTH;
		}
		return anomaly ? Denial.NO_GUIMU : Denial.NOT_EXISTENCE_ANOMALY;
	}

	/**
	 * 不能回溯时的提示；可以回溯时返回 {@code null}。
	 *
	 * <p>用户要求连「记忆没有回应」也不要，所以被拒时返回空串：
	 * 调用方看到空串只当作失败，不往聊天栏写任何字。
	 */
	public static String denialMessage(ServerPlayerEntity player) {
		if (player == null) {
			return null;
		}
		return switch (check(player)) {
			case NONE -> null;
			default -> "";
		};
	}
}
