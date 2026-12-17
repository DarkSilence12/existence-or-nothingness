package he.bell;

import net.minecraft.class_1799;
import net.minecraft.class_2487;
import net.minecraft.class_2561;

/**
 * 铃的三个「念头」。
 *
 * <p>视力 / 听力由 {@link BellSenses} 处理，身体由 {@link BellBody} 处理；
 * 这里只负责选择与显示。
 *
 * @author 长河
 * @license MIT
 */
public enum BellMode {

	VISION("vision"),
	HEARING("hearing"),
	BODY("body"),
	/** 第五声：只有异类能用（16 格内所有鬼硬直 3 秒）。 */
	FIFTH("fifth"),
	/** 唤回自我：10 铃魂换 30 自我值（无我鬼的「自我」）。 */
	SELF("self");

	private static final String KEY = "Mode";

	private final String id;

	BellMode(String id) {
		this.id = id;
	}

	public String id() {
		return id;
	}

	public class_2561 displayName() {
		return class_2561.method_43471("bell." + he.ExistenceOrNothingness.MOD_ID + ".mode." + id);
	}

	public BellMode next() {
		BellMode[] values = values();
		return values[(ordinal() + 1) % values.length];
	}

	public static BellMode get(class_1799 stack) {
		if (stack == null || stack.method_7960()) {
			return VISION;
		}
		class_2487 nbt = stack.method_7969();
		if (nbt == null || !nbt.method_10545(KEY)) {
			return VISION;
		}
		String value = nbt.method_10558(KEY);
		for (BellMode mode : values()) {
			if (mode.id.equals(value)) {
				return mode;
			}
		}
		return VISION;
	}

	public static void set(class_1799 stack, BellMode mode) {
		if (stack == null || stack.method_7960() || mode == null) {
			return;
		}
		stack.method_7948().method_10582(KEY, mode.id);
	}

	public static BellMode byId(String id) {
		if (id != null) {
			for (BellMode mode : values()) {
				if (mode.id.equalsIgnoreCase(id)) {
					return mode;
				}
			}
		}
		return null;
	}
}
