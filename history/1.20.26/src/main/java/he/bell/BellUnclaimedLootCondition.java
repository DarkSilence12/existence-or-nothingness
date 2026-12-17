package he.bell;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonSerializationContext;
import he.ExistenceOrNothingness;
import net.minecraft.loot.condition.LootCondition;
import net.minecraft.loot.condition.LootConditionType;
import net.minecraft.loot.context.LootContext;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import net.minecraft.util.JsonSerializer;

/**
 * 战利品条件：铃还没有被任何玩家拿到过。
 *
 * <p>1% 的随机条件只能保证「每次开箱掷一次骰子」；
 * 真正让「拿到以后其他箱子不再刷」生效的是这一条：
 * 箱子被打开、战利品表结算时再读一次 {@link SoulBellState#obtained()}。
 *
 * <p>JSON 序列化器只用于注册；空对象即可。
 *
 * @author 长河
 * @license MIT
 */
public final class BellUnclaimedLootCondition implements LootCondition {

	public static final BellUnclaimedLootCondition INSTANCE = new BellUnclaimedLootCondition();

	public static final LootConditionType TYPE = Registry.register(
			Registries.LOOT_CONDITION_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "bell_unclaimed"),
			new LootConditionType(new JsonSerializer<BellUnclaimedLootCondition>() {
				@Override
				public void toJson(JsonObject json, BellUnclaimedLootCondition object,
								   JsonSerializationContext context) {
					// 无字段
				}

				@Override
				public BellUnclaimedLootCondition fromJson(JsonObject json,
														  JsonDeserializationContext context) {
					return INSTANCE;
				}
			}));

	private BellUnclaimedLootCondition() {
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
		return !SoulBellState.obtained();
	}
}
