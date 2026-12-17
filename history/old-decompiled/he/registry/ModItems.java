package he.registry;

import he.ExistenceOrNothingness;
import he.item.SoulBellItem;
import he.item.WunianGhostItem;
import he.item.WuxingGhostItem;
import net.minecraft.class_1792;
import net.minecraft.class_1814;
import net.minecraft.class_2378;
import net.minecraft.class_2960;
import net.minecraft.class_7923;
import he.item.WushiGhostItem;
import he.item.WuwenGhostItem;

/**
 * 物品注册。
 *
 * <p>物品 ID 与鬼类型同名（{@code wushi_ghost} / {@code wuwen_ghost}）——
 * 这是本体鬼眼物品的命名惯例（{@code taitou_ghost} 实体、鬼类型、物品同名），
 * 两者属于不同注册表，不会冲突。
 *
 * @author 长河
 * @license MIT
 */
public final class ModItems {

	/** 无视鬼驾驭物。 */
	public static final class_1792 WUSHI_GHOST = register(ExistenceOrNothingness.WUSHI_GHOST,
			new WushiGhostItem(new class_1792.class_1793().method_7889(1).method_7894(class_1814.field_8904)));

	/** 无闻鬼驾驭物。 */
	public static final class_1792 WUWEN_GHOST = register(ExistenceOrNothingness.WUWEN_GHOST,
			new WuwenGhostItem(new class_1792.class_1793().method_7889(1).method_7894(class_1814.field_8904)));

	/** 无念鬼驾驭物。 */
	public static final class_1792 WUNIAN_GHOST = register(ExistenceOrNothingness.WUNIAN_GHOST,
			new WunianGhostItem(new class_1792.class_1793().method_7889(1).method_7894(class_1814.field_8904)));

	/** 无形鬼驾驭物。 */
	public static final class_1792 WUXING_GHOST = register(ExistenceOrNothingness.WUXING_GHOST,
			new WuxingGhostItem(new class_1792.class_1793().method_7889(1).method_7894(class_1814.field_8904)));

	/** 无我鬼驾驭物。 */
	public static final class_1792 WUWO_GHOST = register(ExistenceOrNothingness.WUWO_GHOST,
			new he.item.WuwoGhostItem(new class_1792.class_1793().method_7889(1).method_7894(class_1814.field_8904)));

	/** 理论神格（？？？）——第六只鬼的驾驭物。 */
	public static final class_1792 GODHEAD = register(ExistenceOrNothingness.GODHEAD_GHOST,
			new he.item.GodheadItem(new class_1792.class_1793().method_7889(1).method_7894(class_1814.field_8904).method_24359()));

	/** 「？？？」——全存档唯一、绑定主人的铃。没有配方，只通过命令发放。 */
	public static final class_1792 SOUL_BELL = register("soul_bell",
			new SoulBellItem(new class_1792.class_1793().method_7889(1).method_7894(class_1814.field_8904).method_24359()));

	private ModItems() {
	}

	private static class_1792 register(String path, class_1792 item) {
		return class_2378.method_10230(class_7923.field_41178,
				new class_2960(ExistenceOrNothingness.MOD_ID, path), item);
	}

	public static void init() {
		ExistenceOrNothingness.LOGGER.info("[{}] 物品注册完成: {} / {} / {} / {} / {} / {}",
				ExistenceOrNothingness.MOD_ID,
				class_7923.field_41178.method_10221(WUSHI_GHOST),
				class_7923.field_41178.method_10221(WUWEN_GHOST),
				class_7923.field_41178.method_10221(WUNIAN_GHOST),
				class_7923.field_41178.method_10221(WUXING_GHOST),
				class_7923.field_41178.method_10221(WUWO_GHOST),
				class_7923.field_41178.method_10221(SOUL_BELL));
	}
}
