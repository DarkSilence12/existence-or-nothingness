package he.god;

import com.xie.smfs.api.GhostSpawnAPI;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.manager.AdvancementManager;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.class_124;
import net.minecraft.class_1269;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1297;
import net.minecraft.class_1299;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_1747;
import net.minecraft.class_1799;
import net.minecraft.class_2248;
import net.minecraft.class_2338;
import net.minecraft.class_2398;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_7923;
import java.util.UUID;

/**
 * 虚无神的「手」：∞ 攻击、抹除、丢失自我。
 *
 * <p>∞ 不写进属性，只在结算处判定：打谁谁死、挨打不扣血。
 * 抹除走「个体消失 + 类型进封锁清单」，生成口再拦一道。
 *
 * @author 长河
 * @license MIT
 */
public final class GodPowers {

	/** 丢失自我：接触即抹除的窗口（tick）。 */
	private static final int LOST_SELF_TICKS = 100;
	private static long lostSelfUntil;

	/** 代打出手间隔（tick）。 */
	private static final int AUTO_FIGHT_INTERVAL = 10;
	/** 代打索敌半径（格）。 */
	private static final double AUTO_FIGHT_RANGE = 6.0;
	private static int autoTicks;

	private GodPowers() {
	}

	public static void init() {
		// 神性触碰：打中即抹除 —— 不看伤害，只看有没有命中。
		// 生物进类型黑名单（生成口一起拦），玩家进 UUID 名单（永 ban）。
		AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.method_8608() || !isGod(player)) {
				return class_1269.field_5811;
			}
			hit(entity, player);
			return class_1269.field_5812;
		});
		// 丢失自我期间，右键也能抹
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.method_8608() || !isGod(player) || !isLostSelf()) {
				return class_1269.field_5811;
			}
			hit(entity, player);
			return class_1269.field_5812;
		});
		// 方块：只有「无位」开着时才能抹
		AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
			if (world.method_8608() || !isGod(player) || !GodStore.toggleOn(3)) {
				return class_1269.field_5811;
			}
			eraseBlock((class_3218) world, pos, player);
			return class_1269.field_5812;
		});
		// 被抹掉的方块类型不能再放
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (world.method_8608()) {
				return class_1269.field_5811;
			}
			class_1799 stack = player.method_5998(hand);
			if (!(stack.method_7909() instanceof class_1747 blockItem)) {
				return class_1269.field_5811;
			}
			String id = class_7923.field_41175.method_10221(blockItem.method_7711()).toString();
			if (GodStore.erasedBlocks().contains(id)) {
				player.method_7353(class_2561.method_43470("这个方块已经不存在了。")
						.method_27692(class_124.field_1080), true);
				return class_1269.field_5814;
			}
			return class_1269.field_5811;
		});
		// ∞ 生命：神的受伤直接取消
		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
			if (entity instanceof class_3222 player && isGod(player)) {
				return false;
			}
			return true;
		});
	}

	public static boolean isGod(class_1657 player) {
		return player instanceof class_3222 serverPlayer
				&& GodStore.isGod(serverPlayer.method_5667());
	}

	/** 丢失自我窗口。 */
	public static void startLostSelf(class_3222 player) {
		lostSelfUntil = System.currentTimeMillis() + LOST_SELF_TICKS * 50L;
		player.method_37908().method_8396(null, player.method_24515(), class_3417.field_38830,
				class_3419.field_15248, 1.2f, 0.5f);
		player.method_7353(class_2561.method_43471("msg.existence_or_nothingness.god.lost_self")
				.method_27692(class_124.field_1064), true);
	}

	public static boolean isLostSelf() {
		return lostSelfUntil > 0 && System.currentTimeMillis() < lostSelfUntil;
	}

	public static void tick(net.minecraft.server.MinecraftServer server) {
		if (lostSelfUntil > 0 && System.currentTimeMillis() >= lostSelfUntil) {
			lostSelfUntil = 0;
		}
		// 神格飞行：每 tick 补一次（换维度 / 重生 / 切模式都可能被本体清掉）
		class_3222 god = GodRoute.godPlayer(server);
		if (god != null) {
			GodFlight.tick(god);
		}
		tickAutoFight(server);
	}

	// ------------------------------------------------------------------
	// 代打（X 开关）
	// ------------------------------------------------------------------

	public static boolean isAutoFight() {
		return GodStore.toggleOn(4);
	}

	/**
	 * X：代打模式随开随关。
	 *
	 * <p>代打开关就是五无里的最后一条「无我」—— 面板 / 轮盘上的那张卡
	 * 和 X 是同一个开关，不存在两套状态。
	 */
	public static void toggleAutoFight(class_3222 player) {
		boolean on = GodStore.toggle(4);
		if (player != null) {
			player.method_7353(class_2561.method_43470(on
							? "代打模式：开（X 关闭）"
							: "代打模式：关")
					.method_27692(on ? class_124.field_1065 : class_124.field_1080), true);
			player.method_37908().method_8396(null, player.method_24515(),
					on ? class_3417.field_14703 : class_3417.field_19344,
					class_3419.field_15248, 0.7f, on ? 1.4f : 0.8f);
			GodNet.syncAll(player.method_5682());
		}
	}

	/**
	 * 代打：每 0.5 秒自己找最近的活物打一下。
	 *
	 * <p>走的是和玩家攻击同一条 {@link #hit} —— 所以打中即抹除，不额外算伤害。
	 * 玩家不打（避免代打把联机队友永 ban），自己驾驭的鬼也不打。
	 */
	private static void tickAutoFight(net.minecraft.server.MinecraftServer server) {
		if (!GodStore.toggleOn(4) || server == null) {
			return;
		}
		if (++autoTicks % AUTO_FIGHT_INTERVAL != 0) {
			return;
		}
		class_3222 god = GodRoute.godPlayer(server);
		if (god == null || !god.method_5805()) {
			return;
		}
		net.minecraft.class_238 box = god.method_5829().method_1014(AUTO_FIGHT_RANGE);
		class_1309 best = null;
		double bestDistance = Double.MAX_VALUE;
		for (class_1309 candidate : god.method_37908().method_8390(class_1309.class, box,
				e -> e != god && e.method_5805()
						&& !(e instanceof class_1657)
						&& !isGodsTamedGhost(god, e))) {
			double distance = candidate.method_5858(god);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = candidate;
			}
		}
		if (best == null) {
			return;
		}
		hit(best, god);
	}

	/** 自己驾驭的鬼不打（不然代打第一下就把自己的鬼抹了）。 */
	private static boolean isGodsTamedGhost(class_3222 god, class_1309 entity) {
		if (!(entity instanceof GhostEntity)) {
			return false;
		}
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(god,
					class_7923.field_41177.method_10221(entity.method_5864()).method_12832());
		} catch (Throwable t) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 抹除
	// ------------------------------------------------------------------

	/** 打中即抹除：不看伤害，只看有没有命中。 */
	public static void hit(class_1297 entity, class_1657 source) {
		if (entity == null || entity == source) {
			return;
		}
		if (entity instanceof class_3222 target) {
			erasePlayer(target, source);
			return;
		}
		erase(entity, source);
	}

	/** 抹掉一个实体：玩家永ban，其它类型进封锁清单。 */
	public static void erase(class_1297 entity, class_1657 source) {
		if (!(entity.method_37908() instanceof class_3218 world)) {
			return;
		}
		if (entity instanceof class_3222 target) {
			erasePlayer(target, source);
			return;
		}
		String type = class_7923.field_41177.method_10221(entity.method_5864()).toString();
		GodStore.eraseType(type);
		// 厉鬼还要接进主包的封锁：封锁界面里看得到，封满了照样能解「终结灵异时代」
		lockInBase(world, entity.method_5864(), source);
		dissolve(world, entity);
		if (entity instanceof class_1309 living) {
			living.method_6033(0);
		}
		entity.method_31472();
		world.method_8396(null, entity.method_24515(), class_3417.field_19344,
				class_3419.field_15248, 1.0f, 0.6f);
		pushList(source);
	}

	/**
	 * 把被抹掉的厉鬼接进主包的封锁体系。
	 *
	 * <p>{@code GhostSpawnAPI.lockGhostType} 让它出现在主包的封锁名单里；
	 * {@code AdvancementManager.onGhostTypeLocked} 是主包判断「所有鬼都封完了没有」的入口 ——
	 * 只有走这一句，玩家才能在封完以后正常解锁「终结灵异时代」。
	 */
	private static void lockInBase(class_3218 world, class_1299<?> type, class_1657 source) {
		try {
			if (!AdvancementManager.isGhostEntityType(type)) {
				return;
			}
			GhostSpawnAPI.lockGhostType(world, type);
			if (source instanceof class_3222 god) {
				AdvancementManager.onGhostTypeLocked(god, type);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 抹除厉鬼时接主包封锁失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 名单变了就把新名单推给神（面板正开着的话会立刻刷新）。 */
	private static void pushList(class_1657 source) {
		if (source instanceof class_3222 god) {
			GodNet.sendErased(god);
		}
	}

	/** 抹掉一个玩家：记进名单，当场踢下线，之后永ban。 */
	public static void erasePlayer(class_3222 target, class_1657 source) {
		GodStore.erasePlayer(target.method_5667());
		GodStore.save();
		class_3218 world = (class_3218) target.method_37908();
		dissolve(world, target);
		world.method_8396(null, target.method_24515(), class_3417.field_14879,
				class_3419.field_15248, 1.2f, 0.4f);
		target.field_13987.method_14367(class_2561.method_43471(
				"msg.existence_or_nothingness.god.erased"));
		if (source != null) {
			source.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.god.erase_done", target.method_5477().getString())
					.method_27692(class_124.field_1064), false);
		}
		pushList(source);
	}

	/** 抹掉一个方块：这一格 + 类型黑名单 + 附近区块里的同类方块（排队清理）。 */
	public static void eraseBlock(class_3218 world, class_2338 pos, class_1657 source) {
		class_2248 block = world.method_8320(pos).method_26204();
		if (world.method_8320(pos).method_26215()) {
			return;
		}
		String id = class_7923.field_41175.method_10221(block).toString();
		GodStore.eraseBlock(id);
		// 之后每个区块加载时登记、tick 末尾限流清理（老存档里已抹的类型不追溯，见 BlockErasure）
		GodStore.markSwept(id);
		int removed = BlockErasure.sweepLoaded(world, pos, block);
		world.method_14199(class_2398.field_11251, pos.method_10263() + 0.5, pos.method_10264() + 0.5, pos.method_10260() + 0.5,
				12, 0.4, 0.4, 0.4, 0.02);
		if (source != null) {
			source.method_7353(class_2561.method_43470("已抹除方块 " + id + "（本区块清掉 " + removed
							+ " 格，周边区块排队清理中）")
					.method_27692(class_124.field_1080), true);
		}
		pushList(source);
	}

	private static void dissolve(class_3218 world, class_1297 entity) {
		world.method_14199(class_2398.field_11233,
				entity.method_23317(), entity.method_23323(0.5), entity.method_23321(), 40, 0.5, 0.8, 0.5, 0.05);
		world.method_14199(class_2398.field_11207,
				entity.method_23317(), entity.method_23323(0.5), entity.method_23321(), 16, 0.3, 0.6, 0.3, 0.02);
	}

	/** 普通攻击：∞ 伤害，直接清空生命。 */
	private static void kill(class_1297 entity) {
		if (entity instanceof class_1309 living) {
			living.method_5768();
		} else {
			entity.method_31472();
		}
	}

	/** 神自己的日常维护：不饿、不烧、不憋、不摔、不吃负面、能飞。 */
	public static void upkeep(class_3222 player) {
		player.method_7344().method_7580(20);
		player.method_7344().method_7581(20.0f);
		player.method_5855(300);
		player.method_5646();
		// 神格飞行（上线 / 每秒补一次）
		GodFlight.tick(player);
		// 五无归一：失明 / 失聪 / 断念 / 中毒 / 凋零 …… 一律不留
		// （混合了 mixin 的硬拦截，这里只是兜底）
		GodImmunity.purify(player);
		// 无人见：世界看不见你
		if (GodStore.toggleOn(0)) {
			player.method_6092(new class_1293(class_1294.field_5905, 40, 0,
					false, false, false));
		}
	}

	public static String uuidKey(UUID id) {
		return id == null ? "" : id.toString();
	}
}

