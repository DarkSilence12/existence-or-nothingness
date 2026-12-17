package he.ritual;

import he.ExistenceOrNothingness;
import net.minecraft.class_1268;
import net.minecraft.class_1269;
import net.minecraft.class_1297;
import net.minecraft.class_1308;
import net.minecraft.class_1309;
import net.minecraft.class_1408;
import net.minecraft.class_1429;
import net.minecraft.class_1439;
import net.minecraft.class_1569;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_238;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_3966;
import net.minecraft.class_3988;
import net.minecraft.server.MinecraftServer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 异类的两条「世界不再围着你转」。
 *
 * <h2>存在稀薄</h2>
 * 敌对生物（{@link class_1569}）不会主动把你设成目标；只有<b>先动手打它</b>
 * 之后 60 秒内，那只生物才被允许锁你。判定入口
 * {@link #canTarget(class_1308, class_1309)} 由 {@code MobTargetAnomalyMixin}
 * 挂在 {@code MobEntity#setTarget} 上调。
 *
 * <h2>世界迟钝</h2>
 * <ul>
 *   <li>村民 / 流浪商人：不交易（{@code UseEntityCallback} 直接吞掉交互）；</li>
 *   <li>动物：靠近就受惊跑开（每秒一次，给一小段朝反方向的寻路）；</li>
 *   <li>铁傀儡：把异类当敌对目标。</li>
 * </ul>
 *
 * <p>只对 {@link AnomalyEffects#isAnomaly} 为真的玩家生效，普通玩家完全不受影响。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyPassives {

	/** 打了怪之后，允许它锁你多久。 */
	private static final long PROVOKE_MS = 60_000L;

	/** 动物受惊的半径。 */
	private static final double ANIMAL_RANGE = 6.0;

	/** 铁傀儡敌对的半径。 */
	private static final double GOLEM_RANGE = 16.0;

	/** 被打过的生物 uuid → 允许反锁的截止时间。 */
	private static final Map<UUID, Long> PROVOKED = new HashMap<>();

	private AnomalyPassives() {
	}

	/** 注册村民交互拦截。由主初始化器调用。 */
	public static void init() {
		net.fabricmc.fabric.api.event.player.UseEntityCallback.EVENT.register(
				AnomalyPassives::onUseEntity);
		ExistenceOrNothingness.LOGGER.info("[{}] 异类被动已挂载（存在稀薄 / 世界迟钝）",
				ExistenceOrNothingness.MOD_ID);
	}

	private static class_1269 onUseEntity(class_1657 player, class_1937 world, class_1268 hand,
											class_1297 entity, class_3966 hit) {
		if (!world.field_9236 && blockTrade(player, entity)) {
			return class_1269.field_5812;
		}
		return class_1269.field_5811;
	}

	/**
	 * 这只怪能不能把 target 设成目标。
	 *
	 * @return {@code false} 表示这一下 {@code setTarget} 要被拦掉
	 */
	public static boolean canTarget(class_1308 mob, class_1309 target) {
		if (mob == null || !(target instanceof class_1657 player)) {
			return true;
		}
		if (!(mob instanceof class_1569) || !AnomalyEffects.isAnomaly(player)) {
			return true;
		}
		Long until = PROVOKED.get(mob.method_5667());
		return until != null && until > System.currentTimeMillis();
	}

	/** 异类打了某只生物：允许它反锁 60 秒。 */
	public static void markProvoked(class_1297 mob) {
		if (mob == null || mob.method_37908().field_9236) {
			return;
		}
		PROVOKED.put(mob.method_5667(), System.currentTimeMillis() + PROVOKE_MS);
		if (PROVOKED.size() > 512) {
			long now = System.currentTimeMillis();
			PROVOKED.entrySet().removeIf(e -> e.getValue() < now);
		}
	}

	/**
	 * 异类右键村民 / 流浪商人：不交易。
	 *
	 * @return {@code true} 表示这次交互已经被吞掉
	 */
	public static boolean blockTrade(class_1657 player, class_1297 entity) {
		if (!(player instanceof class_3222 serverPlayer)
				|| !(entity instanceof class_3988 merchant)
				|| !AnomalyEffects.isAnomaly(serverPlayer)) {
			return false;
		}
		serverPlayer.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.no_trade"), true);
		merchant.method_37908().method_43128(null, merchant.method_23317(), merchant.method_23318(), merchant.method_23321(),
				class_3417.field_15008, class_3419.field_15254, 1.0f, 0.9f);
		return true;
	}

	/** 每秒一次的世界反应。 */
	public static void tick(MinecraftServer server) {
		if (server.method_3780() % 20 != 0) {
			return;
		}
		for (class_3222 player : server.method_3760().method_14571()) {
			if (!AnomalyEffects.isAnomaly(player) || player.method_7325()
					|| !(player.method_37908() instanceof class_3218 world)) {
				continue;
			}
			try {
				scareAnimals(world, player);
				angerGolems(world, player);
				// 存在稀薄：怪物近身 8 格，每 10 秒丢一次目标
				if (server.method_3780() % 200 == 0) {
					dropUnprovokedTargets(world, player);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 异类世界反应异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
	}

	/** 动物惊逃：给一小段朝反方向的寻路 + 偶尔一声受惊叫。 */
	private static void scareAnimals(class_3218 world, class_3222 player) {
		class_238 box = player.method_5829().method_1014(ANIMAL_RANGE);
		for (class_1429 animal : world.method_8390(class_1429.class, box,
				a -> a.method_5805())) {
			class_243 away = animal.method_19538().method_1020(player.method_19538());
			if (away.method_1027() < 0.01) {
				away = new class_243(1.0, 0.0, 0.0);
			}
			away = away.method_1029().method_1021(6.0);
			class_1408 navigation = animal.method_5942();
			navigation.method_6337(animal.method_23317() + away.field_1352, animal.method_23318(),
					animal.method_23321() + away.field_1350, 1.35);
			if (world.field_9229.method_43048(4) == 0) {
				world.method_43128(null, animal.method_23317(), animal.method_23318(), animal.method_23321(),
						class_3417.field_14601, class_3419.field_15254,
						0.5f, 0.8f + world.field_9229.method_43057() * 0.5f);
				world.method_14199(class_2398.field_11251,
						animal.method_23317(), animal.method_23323(0.6), animal.method_23321(),
						3, 0.2, 0.2, 0.2, 0.01);
			}
		}
	}

	/** 铁傀儡敌对：没目标的铁傀儡把异类当目标。 */
	private static void angerGolems(class_3218 world, class_3222 player) {
		class_238 box = player.method_5829().method_1014(GOLEM_RANGE);
		for (class_1439 golem : world.method_8390(class_1439.class, box,
				g -> g.method_5805())) {
			if (golem.method_5968() == null) {
				golem.method_5980(player);
			}
		}
	}

	/** 已经锁着异类的敌对生物：没被打过就松开（近身 8 格，每 10 秒一次）。 */
	private static void dropUnprovokedTargets(class_3218 world, class_3222 player) {
		class_238 box = player.method_5829().method_1014(8.0);
		for (class_1308 mob : world.method_8390(class_1308.class, box,
				m -> m.method_5968() == player)) {
			if (!canTarget(mob, player)) {
				mob.method_5980(null);
			}
		}
	}

	/** 下线 / 服务器关闭时清记录。 */
	public static void clear() {
		PROVOKED.clear();
	}

	/** 调试用一行：当前有多少只怪被允许反锁。 */
	public static String describe() {
		long now = System.currentTimeMillis();
		long alive = PROVOKED.values().stream().filter(v -> v > now).count();
		return alive + " 只";
	}
}
