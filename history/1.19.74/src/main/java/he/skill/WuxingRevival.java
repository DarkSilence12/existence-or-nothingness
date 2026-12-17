package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

/**
 * 无形鬼的「复苏值」增长规则。
 *
 * <h2>来源</h2>
 * <ul>
 *   <li><b>袭击</b>（J · 抹去身形）成功一次 <b>+20</b>；</li>
 *   <li><b>放逐</b>（四级 · V）成功一次 <b>+150</b>；</li>
 *   <li><b>抹除</b>（七级 · G）成功一次 <b>+200</b>。</li>
 * </ul>
 *
 * <p>日常增长交给本体：本体每天给所有已驾驭的鬼 +50 复苏值
 * （{@code PlayerEvents#increaseRevivalDegreeDaily}），无形鬼不再另做每秒自动增长；
 * 那 +50 也受压制影响（见 {@link WuxingRevivalSuppression}）。
 *
 * <h2>压制</h2>
 * <p>驾驭了无视鬼 / 无闻鬼 / 无念鬼时，它们的等级会压无形鬼的复苏增长：
 * 三只分开算再相加，最多 -50%。{@link #add} 先折算再写，
 * 所以升级判定用的就是压制后的值，不会先升级再扣。
 *
 * <p>写入统一走本体 {@code TameableItemAPI#setGhostSlotRevivalDegree}：
 * 本体按 {@code revivalDegree / requiredRevivalDegree × 10} 自动升级并重算面板，
 * 所以这里不自己碰 level，也不碰 NBT。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingRevival {

	/** 袭击（J · 抹去身形）一次的复苏值。 */
	public static final int VANISH_GAIN = 20;

	/** 放逐一次的复苏值。 */
	public static final int BANISH_GAIN = 150;

	/** 抹除一次的复苏值。 */
	public static final int ERASE_GAIN = 200;

	/** 本体槽位默认所需复苏值（未初始化时兜底）。 */
	private static final int DEFAULT_REQUIRED = 1000;

	private WuxingRevival() {
	}

	/** 加一次「袭击」的复苏值。 */
	public static void addVanish(ServerPlayerEntity player) {
		add(player, VANISH_GAIN);
	}

	/** 加一次「放逐」的复苏值。 */
	public static void addBanish(ServerPlayerEntity player) {
		add(player, BANISH_GAIN);
	}

	/** 加一次「抹除」的复苏值。 */
	public static void addErase(ServerPlayerEntity player) {
		add(player, ERASE_GAIN);
	}

	/**
	 * 往无形鬼所在槽位加复苏值，并夹到所需值。
	 *
	 * <p>先按 {@link WuxingRevivalSuppression} 折算（三只鬼分开算再相加），
	 * 再交给本体写入 —— 本体的升级判定会直接用折算后的值。
	 *
	 * @return 实际增加的点数（已满 / 没驾驭 / 被完全压制时为 0）
	 */
	public static int add(PlayerEntity player, int gain) {
		if (player == null || gain <= 0) {
			return 0;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return 0;
		}
		int slot = WuxingSkillController.ghostSlot(player);
		if (slot < 0) {
			return 0;
		}
		int effective = WuxingRevivalSuppression.apply(player, gain);
		if (effective <= 0) {
			return 0;
		}
		try {
			int cur = api.getGhostSlotRevivalDegree(player, slot);
			int required = api.getGhostSlotRequiredRevivalDegree(player, slot);
			if (required <= 0) {
				required = DEFAULT_REQUIRED;
			}
			int next = Math.min(cur + effective, required);
			if (next <= cur) {
				return 0;
			}
			int beforeLevel = api.getGhostSlotLevel(player, slot);
			api.setGhostSlotRevivalDegree(player, slot, next);
			int afterLevel = api.getGhostSlotLevel(player, slot);
			if (afterLevel > beforeLevel && player instanceof ServerPlayerEntity serverPlayer) {
				serverPlayer.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.level_up",
						afterLevel), true);
				ExistenceOrNothingness.LOGGER.info("[{}] {} 的无形鬼复苏到 {} 级（{}/{}）",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(),
						afterLevel, next, required);
			}
			return next - cur;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 写入无形鬼复苏值失败",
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
		int slot = WuxingSkillController.ghostSlot(player);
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
