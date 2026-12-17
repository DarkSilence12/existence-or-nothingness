package he.client;

import he.ExistenceOrNothingness;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;

/**
 * 鬼母 · 本体驾驭面板的觉醒显示。
 *
 * <p>只在主鬼是鬼母、玩家已经同时满足“鬼母 + 存在异类”、并且本体
 * {@code GhostControlScreen} 打开时，把 {@code getGhostTypeInSlot} 的返回值
 * 临时换成 {@link ExistenceOrNothingness#GUIMU_AWAKENED_GHOST}，让面板技能表
 * 多出“技能三·十级：记忆重启”。
 *
 * <p>真实鬼仍是 {@code guimu_ghost}；NBT、技能判定、鬼域、复苏都不动。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class GuimuPanelDisplay {

	private static final String GHOST_CONTROL_SCREEN =
			"com.xie.smfs.client.screen.GhostControlScreen";

	private GuimuPanelDisplay() {
	}

	public static boolean shouldShow() {
		if (!GuimuClientState.main || !GuimuClientState.awakened) {
			return false;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		return client != null
				&& client.currentScreen != null
				&& GHOST_CONTROL_SCREEN.equals(client.currentScreen.getClass().getName());
	}

	public static String displayType() {
		return ExistenceOrNothingness.GUIMU_AWAKENED_GHOST;
	}
}