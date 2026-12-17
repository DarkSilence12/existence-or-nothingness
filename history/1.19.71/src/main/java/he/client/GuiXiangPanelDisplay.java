package he.client;

import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.util.GhostUtils;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 鬼相 · 本体驾驭面板的显示替身。
 *
 * <p>化相期间不改真实主鬼槽，只在打开本体 {@code GhostControlScreen} 时，
 * 让面板把主鬼槽画成目标鬼的驾驭物，并在名字后加「（鬼相）」。
 * 点开槽位时本体仍然按 {@code getGhostTypeInSlot} 查技能说明，
 * 所以这里也把类型临时换成目标鬼，弹出的技能列表就是相复制到的那只鬼的。
 *
 * <p>显示替身只在这个屏幕打开时生效，不影响技能判定、化相状态和 K 键。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class GuiXiangPanelDisplay {

	private static final String GHOST_CONTROL_SCREEN =
			"com.xie.smfs.client.screen.GhostControlScreen";

	/** 面板每帧都会取名字，缓存住，避免每帧重复查映射 / 刷日志。 */
	private static final Map<String, String> NAME_CACHE = new ConcurrentHashMap<>();
	private static final Map<String, BaseGhostEyeItem> ITEM_CACHE = new ConcurrentHashMap<>();

	private GuiXiangPanelDisplay() {
	}

	/** 当前是否应该把面板主槽显示成目标鬼。 */
	public static boolean shouldShow() {
		if (!GuiXiangClientState.active || !GuiXiangClientState.main) {
			return false;
		}
		if (GuiXiangClientState.type == null || GuiXiangClientState.type.isEmpty()) {
			return false;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		return client != null
				&& client.currentScreen != null
				&& GHOST_CONTROL_SCREEN.equals(client.currentScreen.getClass().getName());
	}

	/** 面板主槽的显示物：目标鬼的驾驭物副本，名字带「（鬼相）」。 */
	public static ItemStack displayItem() {
		String type = GuiXiangClientState.type;
		BaseGhostEyeItem item = itemFor(type);
		if (item == null) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = new ItemStack(item);
		String ghostName = NAME_CACHE.get(type);
		if (ghostName == null) {
			try {
				ghostName = GhostUtils.getGhostDisplayName(type);
			} catch (Throwable t) {
				ghostName = "";
			}
			if (ghostName == null || ghostName.isEmpty() || ghostName.equals(type)) {
				ghostName = stack.getName().getString();
			}
			ghostName = ghostName.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
			NAME_CACHE.put(type, ghostName);
		}
		Text name = Text.literal(ghostName)
				.append(Text.literal("（鬼相）").formatted(Formatting.GOLD));
		stack.setCustomName(name);
		return stack;
	}

	/** 面板主槽的显示类型：点开槽位时按目标鬼查技能说明。 */
	public static String displayType() {
		return GuiXiangClientState.type;
	}

	/** 面板主槽的显示等级：跟化相等级一致。 */
	public static int displayLevel() {
		return GuiXiangClientState.level;
	}

	/**
	 * 按鬼类型自动找驾驭物，不维护鬼名单。
	 *
	 * <p>只认 {@link BaseGhostEyeItem}，所以主包和附属的鬼只要用本体驾驭物
	 * 就会被找到；找不到就退回普通面板，不硬编任何鬼名。
	 */
	private static BaseGhostEyeItem itemFor(String ghostType) {
		if (ghostType == null || ghostType.isEmpty()) {
			return null;
		}
		BaseGhostEyeItem cached = ITEM_CACHE.get(ghostType);
		if (cached != null) {
			return cached;
		}
		BaseGhostEyeItem fallback = null;
		for (Item item : Registries.ITEM) {
			if (item instanceof BaseGhostEyeItem eye && ghostType.equals(eye.getGhostType())) {
				// 面板画完整驾驭物，不优先画碎片
				if (!BaseGhostEyeItem.isShard(new ItemStack(eye))) {
					ITEM_CACHE.put(ghostType, eye);
					return eye;
				}
				fallback = eye;
			}
		}
		if (fallback != null) {
			ITEM_CACHE.put(ghostType, fallback);
		}
		return fallback;
	}
}
