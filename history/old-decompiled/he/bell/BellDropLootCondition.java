package he.bell;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonSerializationContext;
import he.ExistenceOrNothingness;
import net.minecraft.class_1297;
import net.minecraft.class_181;
import net.minecraft.class_2378;
import net.minecraft.class_2960;
import net.minecraft.class_3222;
import net.minecraft.class_47;
import net.minecraft.class_5335;
import net.minecraft.class_5341;
import net.minecraft.class_5342;
import net.minecraft.class_7923;

/**
 * 宝藏箱里要不要生成「？？？」铃 —— 1% 概率 + 200 箱保底。
 *
 * <h2>为什么是一条条件而不是两条</h2>
 * 如果写成「1% 池 + 保底池」两个 pool，同一箱同时命中时箱子里会出现两把铃。
 * 合成一条之后，一次结算只可能加一把。
 *
 * <h2>保底怎么数</h2>
 * 每次结算先看 {@link SoulBellState#obtained()}（铃已经被拿到就不再生成），
 * 然后掷 1%；没中就按<b>开箱玩家</b>记一次，计数到 200 的整数倍时必出。
 * 计数按玩家存在存档里（{@code eon_soul_bell.json} 的 {@code chestOpens}），
 * 重启不丢；只有「能出铃的宝藏箱」才会计数（普通箱子不参与）。
 *
 * <p>开箱玩家来自 {@code LootContextParameters.THIS_ENTITY}：1.20.1 的
 * {@code LootableContainerBlockEntity#generateLoot(PlayerEntity)} 在玩家打开时
 * 会把它塞进上下文。没有玩家（漏斗 / 爆炸）时只按 1% 掷，不计数。
 *
 * @author 长河
 * @license MIT
 */
public final class BellDropLootCondition implements class_5341 {

	/** 每次开箱的原始概率。 */
	public static final float CHANCE = 0.01F;

	/** 保底：每开多少个宝藏箱必定出一把。 */
	public static final int PITY = 200;

	public static final BellDropLootCondition INSTANCE = new BellDropLootCondition();

	public static final class_5342 TYPE = class_2378.method_10230(
			class_7923.field_41135,
			new class_2960(ExistenceOrNothingness.MOD_ID, "bell_drop"),
			new class_5342(new class_5335<BellDropLootCondition>() {
				@Override
				public void toJson(JsonObject json, BellDropLootCondition object,
								   JsonSerializationContext context) {
					// 无字段
				}

				@Override
				public BellDropLootCondition method_517(JsonObject json,
													  JsonDeserializationContext context) {
					return INSTANCE;
				}
			}));

	private BellDropLootCondition() {
	}

	/** 触发类加载（注册 TYPE）。 */
	public static void init() {
		// 空方法：调用即初始化
	}

	@Override
	public class_5342 method_29325() {
		return TYPE;
	}

	@Override
	public boolean test(class_47 lootContext) {
		// 铃已经被拿到：任何箱子都不再生成
		if (SoulBellState.obtained()) {
			return false;
		}
		if (lootContext.method_294().method_43057() < CHANCE) {
			return true;
		}
		class_1297 entity = lootContext.method_296(class_181.field_1226);
		if (!(entity instanceof class_3222 player)) {
			return false;
		}
		int count = SoulBellState.addChestOpen(player.method_5667());
		if (count % PITY != 0) {
			return false;
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 的宝藏箱保底触发：第 {} 个箱子必出一把「？？？」",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), count);
		player.method_7353(net.minecraft.class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".bell.pity"), true);
		return true;
	}
}
