package he.bell;

import he.ExistenceOrNothingness;
import he.registry.ModItems;
import net.fabricmc.fabric.api.loot.v2.LootTableEvents;
import net.minecraft.class_2960;
import net.minecraft.class_44;
import net.minecraft.class_5341;
import net.minecraft.class_55;
import net.minecraft.class_77;

/**
 * 「？？？」铃的宝藏箱掉落。
 *
 * <h2>范围</h2>
 * 所有结构战利品箱：
 * <ul>
 *   <li>{@code smfs:chests/*}：神秘复苏自己的结构箱；</li>
 *   <li>{@code minecraft:chests/*}：原版结构箱，墓地实际用的就是
 *       {@code minecraft:chests/graveyard}；</li>
 *   <li>{@code existence_or_nothingness:chests/*}：本模组自己的结构箱
 *       （四相堂），同样参与 1% 掉落；</li>
 *   <li>排除奖励箱 {@code minecraft:chests/spawn_bonus_chest}（不是结构宝藏）。</li>
 * </ul>
 *
 * <h2>概率与唯一性</h2>
 * 每个箱子 1% 掷一次；再加一条
 * {@link BellUnclaimedLootCondition}，玩家一旦拿到铃（捡起或右键认主），
 * 之后所有箱子都不再生成。
 *
 * <p>多个箱子在玩家拿到之前各自生成是允许的：铃认主后
 * {@code BellActions#tick} 会把非主人的铃收走，不会出现两把在用的铃。
 *
 * @author 长河
 * @license MIT
 */
public final class BellLoot {

	/** 每个结构宝箱的生成概率。 */
	private static final float CHANCE = 0.01f;

	private BellLoot() {
	}

	public static void init() {
		BellUnclaimedLootCondition.init();
		BellDropLootCondition.init();
		LootTableEvents.MODIFY.register((resourceManager, lootManager, id, tableBuilder, source) -> {
			if (!source.isBuiltin() || !isTreasureChest(id)) {
				return;
			}
			// 1% 概率 + 200 箱保底合成在一条条件里：
			// 拆成两个 pool 时同一箱同时命中会出现两把铃。
			class_5341.class_210 drop = () -> BellDropLootCondition.INSTANCE;
			tableBuilder.method_336(class_55.method_347()
					.method_352(class_44.method_32448(1.0f))
					.method_351(class_77.method_411(ModItems.SOUL_BELL))
					.method_356(drop));
		});
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 「？？？」铃已接入结构宝箱（{}%，{} 箱保底）。",
				ExistenceOrNothingness.MOD_ID, CHANCE * 100.0f,
				BellDropLootCondition.PITY);
	}

	private static boolean isTreasureChest(class_2960 id) {
		String namespace = id.method_12836();
		if (!ExistenceOrNothingness.SMFS_MOD_ID.equals(namespace)
				&& !ExistenceOrNothingness.MOD_ID.equals(namespace)
				&& !"minecraft".equals(namespace)) {
			return false;
		}
		String path = id.method_12832();
		if (!path.startsWith("chests/")) {
			return false;
		}
		// 奖励箱不是结构宝藏箱
		return !("minecraft".equals(namespace) && "chests/spawn_bonus_chest".equals(path));
	}
}
