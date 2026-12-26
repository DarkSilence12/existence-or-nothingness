package he.client;

import net.minecraft.text.Text;

/**
 * 客户端鬼相状态缓存。
 *
 * <p>服务端每秒同步一次；HUD 只负责画，不做任何判定。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangClientState {

	public static boolean active;
	public static String type = "";
	public static int level;
	public static int remaining;
	public static boolean unmasked;
	public static int redLevel;
	public static String hint = "";
	public static int revival;
	public static boolean main;
	/** 服务端同步的「存在异类」占位状态（非虚无异类 eon_anomaly）；决定 J 开面板与取消化相 CD。 */
	public static boolean existenceAnomaly;

	private GuiXiangClientState() {
	}

	public static void apply(boolean active, String type, int level, int remaining,
							 boolean unmasked, int redLevel, String hint, int revival,
							 boolean main, boolean existenceAnomaly) {
		GuiXiangClientState.active = active;
		GuiXiangClientState.type = type == null ? "" : type;
		GuiXiangClientState.level = level;
		GuiXiangClientState.remaining = remaining;
		GuiXiangClientState.unmasked = unmasked;
		GuiXiangClientState.redLevel = redLevel;
		GuiXiangClientState.hint = hint == null ? "" : hint;
		GuiXiangClientState.revival = revival;
		GuiXiangClientState.main = main;
		GuiXiangClientState.existenceAnomaly = existenceAnomaly;
	}

	public static void reset() {
		active = false;
		type = "";
		level = 0;
		remaining = 0;
		unmasked = false;
		redLevel = 0;
		hint = "";
		revival = 0;
		main = false;
		existenceAnomaly = false;
	}

	/** 鬼类型 -> 显示名；本模组五鬼 + 鬼相走自己的 key，本体鬼走 smfs key。 */
	public static String displayType() {
		if (type == null || type.isEmpty()) {
			return "";
		}
		String ownKey = "item.existence_or_nothingness." + type;
		String own = Text.translatable(ownKey).getString();
		if (!own.equals(ownKey)) {
			return clean(own);
		}
		String baseKey = "item.smfs." + type;
		String base = Text.translatable(baseKey).getString();
		return clean(base.equals(baseKey) ? type : base);
	}

	/** 带颜色的显示名，HUD 直接用这个，避免 § 格式码被当成普通字符画出来。 */
	public static Text displayText() {
		String name = displayType();
		if (name.isEmpty()) {
			return Text.literal("无");
		}
		return Text.literal(name).formatted(net.minecraft.util.Formatting.GOLD);
	}

	/** 去掉语言文件里的 § 颜色码，只留可读名字。 */
	private static String clean(String value) {
		return value == null ? "" : value.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
	}
}
