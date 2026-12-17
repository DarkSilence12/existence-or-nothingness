package he.registry;

import he.ExistenceOrNothingness;
import he.item.SoulBellItem;
import he.item.WunianGhostItem;
import he.item.WuxingGhostItem;
import he.item.WushiGhostItem;
import he.item.WuwenGhostItem;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import net.minecraft.util.Rarity;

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
	public static final Item WUSHI_GHOST = register(ExistenceOrNothingness.WUSHI_GHOST,
			new WushiGhostItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

	/** 无闻鬼驾驭物。 */
	public static final Item WUWEN_GHOST = register(ExistenceOrNothingness.WUWEN_GHOST,
			new WuwenGhostItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

	/** 无念鬼驾驭物。 */
	public static final Item WUNIAN_GHOST = register(ExistenceOrNothingness.WUNIAN_GHOST,
			new WunianGhostItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

	/** 无形鬼驾驭物。 */
	public static final Item WUXING_GHOST = register(ExistenceOrNothingness.WUXING_GHOST,
			new WuxingGhostItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

	/** 无我鬼驾驭物。 */
	public static final Item WUWO_GHOST = register(ExistenceOrNothingness.WUWO_GHOST,
			new he.item.WuwoGhostItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

	/** 鬼相驾驭物 —— 沈林的空脸。 */
	public static final Item GUIXIANG_GHOST = register(ExistenceOrNothingness.GUIXIANG_GHOST,
			new he.item.GuiXiangGhostItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

	/** 鬼母驾驭物 —— 记录时间的那只鬼。 */
	public static final Item GUIMU_GHOST = register(ExistenceOrNothingness.GUIMU_GHOST,
			new he.item.GuimuGhostItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC)));

	/** 理论神格（？？？）——第六只鬼的驾驭物。 */
	public static final Item GODHEAD = register(ExistenceOrNothingness.GODHEAD_GHOST,
			new he.item.GodheadItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC).fireproof()));

	/** 「？？？」——全存档唯一、绑定主人的铃。没有配方，结构宝箱 1% 或命令获取。 */
	public static final Item SOUL_BELL = register("soul_bell",
			new SoulBellItem(new Item.Settings().maxCount(1).rarity(Rarity.EPIC).fireproof()));

	// ------------------------------------------------------------------
	// 刷怪蛋（1.20.1 原版 SpawnEggItem，模型走 minecraft:item/template_spawn_egg）
	// ------------------------------------------------------------------

	/** 无视鬼刷怪蛋。 */
	public static final Item WUSHI_GHOST_SPAWN_EGG = register(ExistenceOrNothingness.WUSHI_GHOST + "_spawn_egg",
			new net.minecraft.item.SpawnEggItem(ModEntities.WUSHI_GHOST, 0x121216, 0x6E6E78,
					new Item.Settings()));

	/** 无闻鬼刷怪蛋。 */
	public static final Item WUWEN_GHOST_SPAWN_EGG = register(ExistenceOrNothingness.WUWEN_GHOST + "_spawn_egg",
			new net.minecraft.item.SpawnEggItem(ModEntities.WUWEN_GHOST, 0x1A1210, 0x8A6A4C,
					new Item.Settings()));

	/** 无念鬼刷怪蛋。 */
	public static final Item WUNIAN_GHOST_SPAWN_EGG = register(ExistenceOrNothingness.WUNIAN_GHOST + "_spawn_egg",
			new net.minecraft.item.SpawnEggItem(ModEntities.WUNIAN_GHOST, 0x2A0C0C, 0xA03A3A,
					new Item.Settings()));

	/** 无形鬼刷怪蛋。 */
	public static final Item WUXING_GHOST_SPAWN_EGG = register(ExistenceOrNothingness.WUXING_GHOST + "_spawn_egg",
			new net.minecraft.item.SpawnEggItem(ModEntities.WUXING_GHOST, 0x0B2424, 0x2F7F7F,
					new Item.Settings()));

	/** 无我鬼刷怪蛋。 */
	public static final Item WUWO_GHOST_SPAWN_EGG = register(ExistenceOrNothingness.WUWO_GHOST + "_spawn_egg",
			new net.minecraft.item.SpawnEggItem(ModEntities.WUWO_GHOST, 0x101631, 0x455C99,
					new Item.Settings()));

	/** 张和刷怪蛋（他继承 GhostMasterEntity，本身是 MobEntity，直接用原版蛋）。 */
	public static final Item ZHANG_HE_SPAWN_EGG = register("zhang_he_spawn_egg",
			new net.minecraft.item.SpawnEggItem(ModEntities.ZHANG_HE, 0x6A4B2A, 0xD1A66B,
					new Item.Settings()));

	private ModItems() {
	}

	private static Item register(String path, Item item) {
		return Registry.register(Registries.ITEM,
				new Identifier(ExistenceOrNothingness.MOD_ID, path), item);
	}

	public static void init() {
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 物品注册完成: {} / {} / {} / {} / {} / {} / {} / {} / {}",
				ExistenceOrNothingness.MOD_ID,
				Registries.ITEM.getId(WUSHI_GHOST),
				Registries.ITEM.getId(WUWEN_GHOST),
				Registries.ITEM.getId(WUNIAN_GHOST),
				Registries.ITEM.getId(WUXING_GHOST),
				Registries.ITEM.getId(WUWO_GHOST),
				Registries.ITEM.getId(GUIXIANG_GHOST),
				Registries.ITEM.getId(GUIMU_GHOST),
				Registries.ITEM.getId(GODHEAD),
				Registries.ITEM.getId(SOUL_BELL));
	}
}
