package he.item;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import he.god.GodRitual;
import java.util.List;
import net.minecraft.class_124;
import net.minecraft.class_1268;
import net.minecraft.class_1271;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1836;
import net.minecraft.class_1937;
import net.minecraft.class_2561;
import net.minecraft.class_3222;

/**
 * 理论神格（？？？）—— 第六只鬼的驾驭物。
 *
 * <p>面板全 0，不提供任何战力，只证明「你已经站在神位前面」。
 * 只有虚无异类、且五鬼齐的时候才能驾驭。
 *
 * <p><b>名字与说明全部是乱码</b>：它还没有名字。真正的名字只留在代码与日志里。
 * 交互失败的动作栏提示保留，否则玩家不知道手为什么点不动。
 *
 * @author 长河
 * @license MIT
 */
public class GodheadItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT =
			"item." + ExistenceOrNothingness.MOD_ID + ".godhead";

	public GodheadItem(class_1793 settings) {
		super(settings, 0, 0, 0, 0, 0.0);
	}

	@Override
	public class_1271<class_1799> method_7836(class_1937 world, class_1657 player, class_1268 hand) {
		if (!world.field_9236) {
			if (he.god.GodStore.stage() == he.god.GodStore.STAGE_GOD
					|| he.god.GodStore.stage() == he.god.GodStore.STAGE_ENDED) {
				player.method_7353(class_2561.method_43471(LANG_ROOT + ".taken")
						.method_27692(class_124.field_1061), true);
				return class_1271.method_22431(player.method_5998(hand));
			}
			if (!he.ritual.AnomalyEffects.isAnomaly(player)) {
				player.method_7353(class_2561.method_43471(LANG_ROOT + ".need_anomaly")
						.method_27692(class_124.field_1061), true);
				return class_1271.method_22431(player.method_5998(hand));
			}
			if (player instanceof class_3222 serverPlayer
					&& !GodRitual.hasFiveGhosts(serverPlayer)) {
				player.method_7353(class_2561.method_43471(LANG_ROOT + ".need_five")
						.method_27692(class_124.field_1061), true);
				return class_1271.method_22431(player.method_5998(hand));
			}
		}
		return super.method_7836(world, player, hand);
	}

	@Override
	public class_2561 method_7864(class_1799 stack) {
		return GodRitual.garbleText();
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.GODHEAD_GHOST;
	}

	@Override
	protected class_2561 getBindSuccessMessage(int slot) {
		return GodRitual.garbleText();
	}

	@Override
	protected void sendSlotsFullMessage(class_1657 player) {
		player.method_7353(GodRitual.garbleText().method_27692(class_124.field_1061), true);
	}

	@Override
	public void method_7851(class_1799 stack, class_1937 world, List<class_2561> tooltip, class_1836 context) {
		tooltip.add(GodRitual.garbleText().method_27692(class_124.field_1063));
		tooltip.add(GodRitual.garbleText().method_27692(class_124.field_1063));
		tooltip.add(GodRitual.garbleText().method_27692(class_124.field_1063));
	}
}
