package he.registry;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.minecraft.class_1761;
import net.minecraft.class_1799;
import net.minecraft.class_2378;
import net.minecraft.class_2561;
import net.minecraft.class_2960;
import net.minecraft.class_7923;

/**
 * 本模组独立的创造模式物品栏。
 *
 * <p><b>不往神秘复苏的 {@code smfs:ghost_items} 里塞东西</b> ——
 * 附属模组的内容单独一栏，找起来清楚，也不会污染本体物品组。
 *
 * <p>写法参考本体的 {@code ModItems.GHOST_GROUP}：
 * {@code FabricItemGroup.builder()} + {@code icon/displayName/entries}。
 *
 * @author 长河
 * @license MIT
 */
public final class ModItemGroups {

	public static final class_1761 MAIN = FabricItemGroup.builder()
			.method_47320(() -> new class_1799(ModItems.WUSHI_GHOST))
			.method_47321(class_2561.method_43471("itemGroup." + ExistenceOrNothingness.MOD_ID + ".main"))
			.method_47317((displayContext, entries) -> {
				// 只放四只鬼的驾驭物。
				// 「？？？」铃**不进创造栏**：它只能从结构宝箱 1% 掉落 / 命令获取，
				// 放进创造栏会破坏「全存档唯一、靠运气遇到」的设计。
				entries.method_45421(ModItems.WUSHI_GHOST);
				entries.method_45421(ModItems.WUWEN_GHOST);
				entries.method_45421(ModItems.WUNIAN_GHOST);
				entries.method_45421(ModItems.WUXING_GHOST);
				entries.method_45421(ModItems.WUWO_GHOST);
			})
			.method_47324();

	private ModItemGroups() {
	}

	public static void init() {
		class_2378.method_10230(class_7923.field_44687,
				new class_2960(ExistenceOrNothingness.MOD_ID, "main"), MAIN);
		ExistenceOrNothingness.LOGGER.info("[{}] 创造栏注册完成: {}",
				ExistenceOrNothingness.MOD_ID, class_7923.field_44687.method_10221(MAIN));
	}
}
