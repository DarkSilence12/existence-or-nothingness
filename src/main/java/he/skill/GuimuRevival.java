package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 鬼母的复苏值增长规则。
 *
 * <pre>
 *   J 腐朽之拥        +5 / 击
 *   V 记忆抹除        +40
 *   G 回忆杀          +35
 *   N 强行植入        +40
 *   记忆线复活        +100
 *   进入记忆基地      +5（每次成功进入一次）
 *   离开记忆基地      +5（每次成功离开一次）
 * </pre>
 *
 * <p>和现有驾驭物一样，写入统一走本体
 * {@code TameableItemAPI#setGhostSlotRevivalDegree}；本体负责按
 * 复苏值 / 所需值自动升级并重算面板，这里不直接改等级。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuRevival {

	/** 记忆抹除一次的复苏值。 */
	public static final int MOLT_GAIN = 40;

	/** 腐朽之拥每一击的复苏值（设计 §四：+5 / 击）。 */
	public static final int EMBRACE_GAIN = 5;

	/** 回忆杀一次的复苏值。 */
	public static final int RECALL_GAIN = 35;

	/** 记忆重启「强行植入」一次的复苏值。 */
	public static final int RESTART_GAIN = 40;

	/** 靠记忆线复活一次的复苏值。 */
	public static final int REVIVE_GAIN = 100;

	/** 进出记忆基地一次增加的复苏值（取代原每秒自动增长）。 */
	public static final int BASE_TRAVEL_GAIN = 5;

	/** 本体槽位默认所需复苏值（未初始化时兜底）。 */
	private static final int DEFAULT_REQUIRED = 1000;

	private GuimuRevival() {
	}

	public static void addMolt(ServerPlayerEntity player) {
		add(player, MOLT_GAIN);
	}

	/** 腐朽之拥每一击 +5。 */
	public static void addEmbrace(ServerPlayerEntity player) {
		add(player, EMBRACE_GAIN);
	}

	public static void addRecall(ServerPlayerEntity player) {
		add(player, RECALL_GAIN);
	}

	public static void addRestart(ServerPlayerEntity player) {
		add(player, RESTART_GAIN);
	}

	/** 靠记忆线复活：+100。 */
	public static void addRevive(ServerPlayerEntity player) {
		add(player, REVIVE_GAIN);
	}

	/** 成功进入记忆基地：+5，仅一次。 */
	public static void addBaseEnter(ServerPlayerEntity player) {
		add(player, BASE_TRAVEL_GAIN);
	}

	/** 成功离开记忆基地：+5，仅一次。 */
	public static void addBaseExit(ServerPlayerEntity player) {
		add(player, BASE_TRAVEL_GAIN);
	}

	/**
	 * 往鬼母所在槽位加复苏值，并夹到所需值。
	 *
	 * @return 实际增加的点数（已满 / 没驾驭时为 0）
	 */
	public static int add(PlayerEntity player, int gain) {
		if (player == null || gain <= 0) {
			return 0;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return 0;
		}
		int slot = GuimuSkillController.ghostSlot(player);
		if (slot < 0) {
			return 0;
		}
		try {
			int cur = api.getGhostSlotRevivalDegree(player, slot);
			int required = api.getGhostSlotRequiredRevivalDegree(player, slot);
			if (required <= 0) {
				required = DEFAULT_REQUIRED;
			}
			int next = Math.min(cur + gain, required);
			if (next <= cur) {
				return 0;
			}
			int beforeLevel = api.getGhostSlotLevel(player, slot);
			api.setGhostSlotRevivalDegree(player, slot, next);
			int afterLevel = api.getGhostSlotLevel(player, slot);
			if (afterLevel > beforeLevel) {
				// 升级静默：面板和复苏进度本身会变，不再额外弹提示。
				ExistenceOrNothingness.LOGGER.info("[{}] {} 的鬼母复苏到 {} 级（{}/{}）",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(),
						afterLevel, next, required);
			}
			return next - cur;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 写入鬼母复苏值失败",
					ExistenceOrNothingness.MOD_ID, t);
			return 0;
		}
	}

	/** 当前复苏值 / 所需复苏值；没驾驭返回 null。 */
	public static int[] progress(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return null;
		}
		int slot = GuimuSkillController.ghostSlot(player);
		if (slot < 0) {
			return null;
		}
		try {
			int cur = api.getGhostSlotRevivalDegree(player, slot);
			int required = api.getGhostSlotRequiredRevivalDegree(player, slot);
			if (required <= 0) {
				required = DEFAULT_REQUIRED;
			}
			return new int[]{cur, required};
		} catch (Throwable t) {
			return null;
		}
	}
}