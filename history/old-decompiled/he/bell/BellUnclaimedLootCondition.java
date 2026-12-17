package he.bell;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonSerializationContext;
import he.ExistenceOrNothingness;
import net.minecraft.class_2378;
import net.minecraft.class_2960;
import net.minecraft.class_47;
import net.minecraft.class_5335;
import net.minecraft.class_5341;
import net.minecraft.class_5342;
import net.minecraft.class_7923;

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
public final class BellUnclaimedLootCondition implements class_5341 {

	public static final BellUnclaimedLootCondition INSTANCE = new BellUnclaimedLootCondition();

	public static final class_5342 TYPE = class_2378.method_10230(
			class_7923.field_41135,
			new class_2960(ExistenceOrNothingness.MOD_ID, "bell_unclaimed"),
			new class_5342(new class_5335<BellUnclaimedLootCondition>() {
				@Override
				public void toJson(JsonObject json, BellUnclaimedLootCondition object,
								   JsonSerializationContext context) {
					// 无字段
				}

				@Override
				public BellUnclaimedLootCondition method_517(JsonObject json,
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
	public class_5342 method_29325() {
		return TYPE;
	}

	@Override
	public boolean test(class_47 lootContext) {
		return !SoulBellState.obtained();
	}
}
