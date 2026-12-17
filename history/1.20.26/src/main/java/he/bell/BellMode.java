package he.bell;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;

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

	public Text displayName() {
		return Text.translatable("bell." + he.ExistenceOrNothingness.MOD_ID + ".mode." + id);
	}

	public BellMode next() {
		BellMode[] values = values();
		return values[(ordinal() + 1) % values.length];
	}

	public BellMode previous() {
		BellMode[] values = values();
		return values[(ordinal() - 1 + values.length) % values.length];
	}

	public static BellMode get(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return VISION;
		}
		NbtCompound nbt = stack.getNbt();
		if (nbt == null || !nbt.contains(KEY)) {
			return VISION;
		}
		String value = nbt.getString(KEY);
		for (BellMode mode : values()) {
			if (mode.id.equals(value)) {
				return mode;
			}
		}
		return VISION;
	}

	public static void set(ItemStack stack, BellMode mode) {
		if (stack == null || stack.isEmpty() || mode == null) {
			return;
		}
		stack.getOrCreateNbt().putString(KEY, mode.id);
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
