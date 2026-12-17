package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

/**
 * 无我鬼的「复苏值」增长规则。
 *
 * <h2>来源</h2>
 * <ul>
 *   <li>袭击（J · 抹除意识）成功一次 <b>+20</b>；</li>
 *   <li>四级（V · 失我） <b>+150</b>；</li>
 *   <li>七级（G · 丢失自我） <b>+250</b>。</li>
 * </ul>
 *
 * <p>无我鬼<b>不参与</b>无形鬼那套「三鬼压制复苏」，也不压别的鬼。
 * 日常 +50 仍由本体给。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoRevival {

	/** 袭击一次的复苏值。 */
	public static final int ERASE_GAIN = 20;

	/** 四级一次的复苏值。 */
	public static final int BORROW_GAIN = 150;

	/** 七级一次的复苏值。 */
	public static final int SELFLESS_GAIN = 250;

	private static final int DEFAULT_REQUIRED = 1000;

	private WuwoRevival() {
	}

	public static int addErase(ServerPlayerEntity player) {
		return add(player, ERASE_GAIN);
	}

	public static int addBorrow(ServerPlayerEntity player) {
		return add(player, BORROW_GAIN);
	}

	public static int addSelfless(ServerPlayerEntity player) {
		return add(player, SELFLESS_GAIN);
	}

	/** 往无我鬼所在槽位加复苏值，并夹到所需值。 */
	public static int add(PlayerEntity player, int gain) {
		if (player == null || gain <= 0) {
			return 0;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return 0;
		}
		int slot = WuwoSkillController.ghostSlot(player);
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
			if (afterLevel > beforeLevel && player instanceof ServerPlayerEntity serverPlayer) {
				serverPlayer.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.level_up",
						afterLevel), true);
				ExistenceOrNothingness.LOGGER.info("[{}] {} 的无我鬼复苏到 {} 级（{}/{}）",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(),
						afterLevel, next, required);
			}
			return next - cur;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 写入无我鬼复苏值失败",
					ExistenceOrNothingness.MOD_ID, t);
			return 0;
		}
	}

	/** 当前复苏值 / 所需复苏值；没驾驭返回 {@code null}。 */
	public static int[] progress(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return null;
		}
		int slot = WuwoSkillController.ghostSlot(player);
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
