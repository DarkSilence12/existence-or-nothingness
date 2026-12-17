package he.item;

import he.ExistenceOrNothingness;
import com.xie.smfs.item.BaseGhostEyeItem;
import java.util.List;
import net.minecraft.class_124;
import net.minecraft.class_1268;
import net.minecraft.class_1271;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1836;
import net.minecraft.class_1937;
import net.minecraft.class_2561;

/**
 * 无我鬼 —— 驾驭物本体（物品形态，格式与本体鬼眼物品一致）。
 *
 * <p><b>只有虚无异类能驾驭</b>：右键时先看 {@code AnomalyEffects.isAnomaly}，
 * 普通玩家会被直接拒绝，绑定流程整个不跑。
 *
 * <p>数值：强度 3200 / 抗性 100 / 力量 120 / 理智 150 / 复苏因子 0.5。
 * 强度是它唯一的判定尺子（抹除意识的时长、对撞都靠它），所以给到五只里第二高；
 * 理智最低、复苏因子最高 —— 自我最先崩。
 *
 * @author 长河
 * @license MIT
 */
public class WuwoGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT =
			"item." + ExistenceOrNothingness.MOD_ID + ".wuwo_ghost";

	public WuwoGhostItem(class_1793 settings) {
		// 强度 3200 / 抗性 100 / 力量 120 / 理智 150 / 复苏因子 0.5
		super(settings, 3200, 100, 120, 150, 0.5);
	}

	/**
	 * 驾驭入口：非虚无异类一律拒绝。
	 *
	 * <p>只在服务端判断——客户端读不到服务端的异类标签。
	 */
	@Override
	public class_1271<class_1799> method_7836(class_1937 world, class_1657 player, class_1268 hand) {
		if (!world.field_9236 && !he.ritual.AnomalyEffects.isAnomaly(player)) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.need_anomaly")
					.method_27692(class_124.field_1061), true);
			return class_1271.method_22431(player.method_5998(hand));
		}
		return super.method_7836(world, player, hand);
	}

	@Override
	public class_2561 method_7864(class_1799 stack) {
		return class_2561.method_43471(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.WUWO_GHOST;
	}

	@Override
	protected class_2561 getBindSuccessMessage(int slot) {
		return class_2561.method_43471(LANG_ROOT + ".bind_success");
	}

	@Override
	protected void sendSlotsFullMessage(class_1657 player) {
		player.method_7353(class_2561.method_43471(LANG_ROOT + ".slots_full")
				.method_27692(class_124.field_1061), true);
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
		// 驾驭门槛：只有虚无异类
		tooltip.add(class_2561.method_43471(LANG_ROOT + ".description.anomaly_only")
				.method_27692(class_124.field_1061));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.max_spirit", getMaxSpiritBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.spirit_resistance", getSpiritResistanceBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.spirit_damage", getSpiritDamageBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.sanity", getSanityBonus()));
		tooltip.add(class_2561.method_43469("item.smfs.ghost_eye.revival_factor",
				String.format("%.1f", getRevivalFactor() * 100.0)));
		tooltip.add(class_2561.method_43471("item.smfs.ghost_eye.usage"));
	}
}
