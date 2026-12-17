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
 * 无视鬼 —— 驾驭物本体（物品形态，命名与提示文本沿用本体的鬼眼物品格式）。
 *
 * <p>右键使用即可驾驭。绑定流程由 {@code BaseGhostEyeItem#use()} 负责，
 * 本类不覆写 {@code use()}。
 *
 * <p>必须继承 {@code BaseGhostEyeItem}：本体靠
 * {@code TameableItemAPI#getGhostType(ItemStack)} 识别鬼类型，
 * 而它只对 {@code BaseGhostEyeItem} 生效。
 *
 * <p>命名约定与本体一致：物品 ID = 鬼类型 = {@code wushi_ghost}，
 * 名称用 {@code item.existence_or_nothingness.wushi_ghost}（金色「无视鬼」），
 * tooltip 用「来源 / 描述 / 类型 / 属性 / 右键开始驾驭」这一套本体模板。
 *
 * @author 长河
 * @license MIT
 */
public class WushiGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT = "item." + ExistenceOrNothingness.MOD_ID + ".wushi_ghost";

	public WushiGhostItem(class_1793 settings) {
		// 强度 1500 / 抗性 5 / 力量 20 / 理智 0 / 复苏因子 0.1
		super(settings, 1500, 5, 20, 0, 0.1);
	}

	@Override
	public class_2561 method_7864(class_1799 stack) {
		return class_2561.method_43471(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.WUSHI_GHOST;
	}

	@Override
	protected class_2561 getBindSuccessMessage(int slot) {
		return class_2561.method_43471(LANG_ROOT + ".bind_success");
	}

	@Override
	protected void sendSlotsFullMessage(class_1657 player) {
		// 与本体鬼眼物品相同的提示文本
		player.method_7353(class_2561.method_43470("槽位已满，无法绑定更多").method_27692(class_124.field_1061), true);
	}

	/**
	 * 完全按本体 {@code TaitouGhostItem} 等鬼眼物品的模板排版：
	 * 来源 / 描述 / 类型 / 五项属性 / 右键开始驾驭。
	 *
	 * <p>属性那五行直接用本体的共享 key（{@code item.smfs.ghost_eye.*}），
	 * 数值从基类字段取，不重复写死。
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
