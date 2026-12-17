package he.registry;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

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

	public static final ItemGroup MAIN = FabricItemGroup.builder()
			.icon(() -> new ItemStack(ModItems.WUSHI_GHOST))
			.displayName(Text.translatable("itemGroup." + ExistenceOrNothingness.MOD_ID + ".main"))
			.entries((displayContext, entries) -> {
				// 只放五只鬼的驾驭物（无视 / 无闻 / 无念 / 无形 / 无我）。
				// 「？？？」铃**不进创造栏**：它只能从结构宝箱 1% 掉落 / 命令获取，
				// 放进创造栏会破坏「全存档唯一、靠运气遇到」的设计。
				entries.add(ModItems.WUSHI_GHOST);
				entries.add(ModItems.WUWEN_GHOST);
				entries.add(ModItems.WUNIAN_GHOST);
				entries.add(ModItems.WUXING_GHOST);
				entries.add(ModItems.WUWO_GHOST);
				entries.add(ModItems.GUIXIANG_GHOST);
				entries.add(ModItems.GUIMU_GHOST);
				// 刷怪蛋单独排在后面：验鬼 / 摆场景时随手拿，不用 /summon 敲 id。
				entries.add(ModItems.WUSHI_GHOST_SPAWN_EGG);
				entries.add(ModItems.WUWEN_GHOST_SPAWN_EGG);
				entries.add(ModItems.WUNIAN_GHOST_SPAWN_EGG);
				entries.add(ModItems.WUXING_GHOST_SPAWN_EGG);
				entries.add(ModItems.WUWO_GHOST_SPAWN_EGG);
				entries.add(ModItems.ZHANG_HE_SPAWN_EGG);
			})
			.build();

	private ModItemGroups() {
	}

	public static void init() {
		Registry.register(Registries.ITEM_GROUP,
				new Identifier(ExistenceOrNothingness.MOD_ID, "main"), MAIN);
		ExistenceOrNothingness.LOGGER.info("[{}] 创造栏注册完成: {}",
				ExistenceOrNothingness.MOD_ID, Registries.ITEM_GROUP.getId(MAIN));
	}
}
