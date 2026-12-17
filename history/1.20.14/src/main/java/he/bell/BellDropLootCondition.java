package he.bell;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonSerializationContext;
import he.ExistenceOrNothingness;
import net.minecraft.entity.Entity;
import net.minecraft.loot.condition.LootCondition;
import net.minecraft.loot.condition.LootConditionType;
import net.minecraft.loot.context.LootContext;
import net.minecraft.loot.context.LootContextParameters;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.JsonSerializer;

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
public final class BellDropLootCondition implements LootCondition {

	/** 每次开箱的原始概率。 */
	public static final float CHANCE = 0.01F;

	/** 保底：每开多少个宝藏箱必定出一把。 */
	public static final int PITY = 200;

	public static final BellDropLootCondition INSTANCE = new BellDropLootCondition();

	public static final LootConditionType TYPE = Registry.register(
			Registries.LOOT_CONDITION_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "bell_drop"),
			new LootConditionType(new JsonSerializer<BellDropLootCondition>() {
				@Override
				public void toJson(JsonObject json, BellDropLootCondition object,
								   JsonSerializationContext context) {
					// 无字段
				}

				@Override
				public BellDropLootCondition fromJson(JsonObject json,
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
	public LootConditionType getType() {
		return TYPE;
	}

	@Override
	public boolean test(LootContext lootContext) {
		// 铃已经被拿到：任何箱子都不再生成
		if (SoulBellState.obtained()) {
			return false;
		}
		if (lootContext.getRandom().nextFloat() < CHANCE) {
			return true;
		}
		Entity entity = lootContext.get(LootContextParameters.THIS_ENTITY);
		if (!(entity instanceof ServerPlayerEntity player)) {
			return false;
		}
		int count = SoulBellState.addChestOpen(player.getUuid());
		if (count % PITY != 0) {
			return false;
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 的宝藏箱保底触发：第 {} 个箱子必出一把「？？？」",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), count);
		player.sendMessage(net.minecraft.text.Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".bell.pity"), true);
		return true;
	}
}
