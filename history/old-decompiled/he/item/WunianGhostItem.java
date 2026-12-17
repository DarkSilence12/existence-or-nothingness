package he.item;

import he.ExistenceOrNothingness;
import com.xie.smfs.item.BaseGhostEyeItem;
import java.util.List;
import net.minecraft.class_124;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1836;
import net.minecraft.class_1937;
import net.minecraft.class_2561;

/**
 * 无念鬼 —— 驾驭物本体（物品形态，格式与本体鬼眼物品一致）。
 *
 * <p>右键使用即可驾驭。绑定流程由 {@code BaseGhostEyeItem#use()} 负责，
 * 本类不覆写 {@code use()}。
 *
 * <p>数值：强度 2800 / 抗性 50 / 力量 100 / 理智 300 / 复苏因子 0.3。
 * 比另外两只鬼高出一档，且是唯一带理智加成的鬼。
 *
 * @author 长河
 * @license MIT
 */
public class WunianGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT =
			"item." + ExistenceOrNothingness.MOD_ID + ".wunian_ghost";

	public WunianGhostItem(class_1793 settings) {
		// 强度 2800 / 抗性 50 / 力量 100 / 理智 300 / 复苏因子 0.3
		super(settings, 2800, 50, 100, 300, 0.3);
	}

	@Override
	public class_2561 method_7864(class_1799 stack) {
		return class_2561.method_43471(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.WUNIAN_GHOST;
	}

	@Override
	protected class_2561 getBindSuccessMessage(int slot) {
		return class_2561.method_43471(LANG_ROOT + ".bind_success");
	}

	@Override
	protected void sendSlotsFullMessage(class_1657 player) {
		player.method_7353(class_2561.method_43470("槽位已满，无法绑定更多").method_27692(class_124.field_1061), true);
	}

	/**
	 * 完全按本体鬼眼物品的模板排版：
	 * 来源 / 描述 / 类型 / 五项属性 / 右键开始驾驭。
	 */
	@Override
	public void method_7851(class_1799 stack, class_1937 world, List<class_2561> tooltip, class_1836 context) {
		tooltip.add(class_2561.method_43471(LANG_ROOT + ".description.source"));
		tooltip.add(class_2561.method_43471(LANG_ROOT + ".description.desc"));
		tooltip.add(class_2561.method_43471(LANG_ROOT + ".description.type"));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.max_spirit", getMaxSpiritBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.spirit_resistance", getSpiritResistanceBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.spirit_damage", getSpiritDamageBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.sanity", getSanityBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.revival_factor",
				String.format("%.1f", getRevivalFactor() * 100.0)));
		tooltip.add(class_2561.method_43471("item.smfs.ghost_eye.usage"));
	}
}
