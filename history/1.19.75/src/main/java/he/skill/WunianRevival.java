package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

/**
 * 无念鬼的「复苏值」增长规则 —— 全模组唯一来源。
 *
 * <h2>三种来源</h2>
 * <ul>
 *   <li><b>断念</b> +100，<b>沉寂</b> +150；</li>
 *   <li><b>自动复苏</b>：驾驭期间每秒 +10；</li>
 *   <li>同时驾驭无闻 + 无视时，鬼域技能（断念 / 沉寂）的复苏值<b>减半</b>。</li>
 * </ul>
 *
 * <h2>自动复苏的削减</h2>
 * <pre>
 *   削减 = min(1, (无闻等级 + 无视等级) / 20)
 *   每秒 = round(10 × (1 - 削减))
 * </pre>
 * 两只都 10 级正好 100%，不再自动增长；只驾驭一只 10 级则减半。
 *
 * <p>写入统一走本体 {@code TameableItemAPI#setGhostSlotRevivalDegree}：
 * 本体内部会按 {@code revivalDegree / requiredRevivalDegree × 10} 自动升级，
 * 并重算面板属性，所以这里不自己碰 level，也不碰 NBT。
 *
 * @author 长河
 * @license MIT
 */
public final class WunianRevival {

	/** 断念一次的复苏值。 */
	public static final int BREAK_GAIN = 100;

	/** 沉寂一次的复苏值。 */
	public static final int SILENCE_GAIN = 150;

	/** 自动复苏：每秒点数。 */
	public static final int AUTO_PER_SECOND = 10;

	/** 本体槽位默认所需复苏值（未初始化时兜底）。 */
	private static final int DEFAULT_REQUIRED = 1000;

	private WunianRevival() {
	}

	// ------------------------------------------------------------------
	// 增加
	// ------------------------------------------------------------------

	/** 加一次「断念」的复苏值（自动处理双鬼减半）。 */
	public static void addBreak(ServerPlayerEntity player) {
		add(player, skillGain(player, BREAK_GAIN));
	}

	/** 加一次「沉寂」的复苏值（自动处理双鬼减半）。 */
	public static void addSilence(ServerPlayerEntity player) {
		add(player, skillGain(player, SILENCE_GAIN));
	}

	/**
	 * 每秒的自动复苏。
	 *
	 * <p>没驾驭无闻 / 无视时按满速 +10；驾驭了按两只的等级削减；
	 * 两只都 10 级时正好为 0，不再增长。
	 */
	public static void growAuto(ServerPlayerEntity player) {
		int wuwen = WuwenSkillController.ghostLevel(player);
		int wushi = WushiSkillController.ghostLevel(player);
		double reduction = Math.min(1.0, (wuwen + wushi) / 20.0);
		int gain = (int) Math.round(AUTO_PER_SECOND * (1.0 - reduction));
		if (gain <= 0) {
			return;
		}
		add(player, gain);
	}

	/**
	 * 鬼域技能的复苏值：同时驾驭无闻 + 无视时减半。
	 */
	public static int skillGain(PlayerEntity player, int base) {
		if (hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST)) {
			return Math.max(1, base / 2);
		}
		return base;
	}

	/**
	 * 往无念鬼所在槽位加复苏值，并夹到所需值。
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
		int slot = WunianSkillController.ghostSlot(player);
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
						"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.level_up",
						afterLevel), true);
				ExistenceOrNothingness.LOGGER.info("[{}] {} 的无念鬼复苏到 {} 级（{}/{}）",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(),
						afterLevel, next, required);
			}
			return next - cur;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 写入无念鬼复苏值失败",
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
		int slot = WunianSkillController.ghostSlot(player);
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

	private static boolean hasTamed(PlayerEntity player, String ghostType) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ghostType);
		} catch (Throwable t) {
			return false;
		}
	}
}
