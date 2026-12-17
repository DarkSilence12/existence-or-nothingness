package he.skill;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.registry.ModEffects;
import net.minecraft.class_1293;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_2398;
import net.minecraft.class_2487;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;

/**
 * 无形鬼 · 七级「抹除」——按双方灵异强度的差值决定要抹几次。
 *
 * <h2>判定</h2>
 * <pre>
 *   我的灵异强度 = 玩家面板「最大灵异强度」（归零时用无形鬼强度 3800 兜底）
 *   对方灵异强度 = 厉鬼：当前灵异强度
 *                  玩家：最大灵异强度
 *                  普通生物：最大生命 × 10
 *   需要次数 n   = clamp(ceil(对方 / 我), 1, 10)；对玩家至少 3 次
 * </pre>
 * 每次施放叠一层「被抹除」，叠满 n 层就<b>彻底抹除</b>：
 * 非玩家目标直接消散（不掉落、不留尸体），玩家也直接抹掉——
 * 不走死亡流程（没有掉落 / 死亡界面 / 死亡事件），而是断开连接并移除实体。
 *
 * <p>每次施放固定 +200 复苏值（见 {@link WuxingRevival}）。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingErasure {

	/** 单次抹除上限次数（再强也要抹 10 次）。 */
	public static final int MAX_CASTS = 10;

	/** 玩家最少要抹几次（活人的存在没那么容易抹干净）。 */
	public static final int MIN_PLAYER_CASTS = 3;

	/** 标记持续时间：80 秒内补刀都算（冷却 15 秒，连着抹不会断）。 */
	public static final int MARK_DURATION = 1600;

	/** 面板归零时的兜底灵异强度（= 无形鬼强度）。 */
	public static final int FALLBACK_STRENGTH = 3800;

	private WuxingErasure() {
	}

	/**
	 * 注册「被抹除的玩家重连时结算死亡」。
	 *
	 * <p>抹除当时只做 disconnect + discard（不触发死亡 / 掉落），
	 * 真正死亡放到玩家下次上线：下一 tick 调 {@code kill()}，
	 * 走原版死亡流程（死亡界面、重生、按原版规则掉落）。
	 */
	public static void init() {
		net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register(
				(handler, sender, server) -> {
					class_3222 player = handler.field_14140;
					if (player == null || !he.player.PlayerFlags.isErased(player.method_5667())) {
						return;
					}
					he.player.PlayerFlags.clearErased(player.method_5667());
					server.execute(() -> {
						if (player.method_31481() || player.method_29504() || !player.method_5805()) {
							return;
						}
						ExistenceOrNothingness.LOGGER.info(
								"[{}] 被抹除的 {} 重新上线，结算为正常死亡",
								ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
						player.method_5768();
					});
				});
	}

	/** 我的灵异强度（面板最大灵异强度，归零时用鬼的强度兜底）。 */
	public static int myStrength(class_1657 player) {
		int value = panelMaxSpirit(player);
		return value > 0 ? value : FALLBACK_STRENGTH;
	}

	/** 对方灵异强度（厉鬼 / 玩家 / 普通生物三种折算）。 */
	public static int targetStrength(class_1309 target) {
		if (target instanceof GhostEntity ghost) {
			return Math.max(1, ghost.getSpiritualStrength());
		}
		if (target instanceof class_1657 player) {
			return Math.max(1, panelMaxSpirit(player));
		}
		return Math.max(1, (int) Math.round(target.method_6063() * 10.0));
	}

	/**
	 * 玩家面板里的「最大灵异强度」。
	 *
	 * <p><b>必须读本体 NBT，不能读 {@code smfs:max_spirit} 属性</b>：
	 * 本体的灵异属性只在部分实体上实例化，玩家身上 {@code getAttributeValue}
	 * 会直接抛 {@code IllegalArgumentException: Can't find attribute}（实测）。
	 * 面板自己一直是存在玩家 NBT 里的。
	 */
	private static int panelMaxSpirit(class_1657 player) {
		if (player == null) {
			return 0;
		}
		try {
			class_2487 nbt = PlayerEvents.getSpiritAttributes(player);
			if (nbt != null) {
				return Math.max(0, (int) Math.round(nbt.method_10574("maxSpirit")));
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 读取玩家最大灵异强度失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return 0;
	}

	/** 彻底抹除需要几次。 */
	public static int requiredCasts(class_1657 player, class_1309 target) {
		int mine = myStrength(player);
		int theirs = targetStrength(target);
		int casts = (int) Math.ceil(theirs / (double) mine);
		casts = Math.max(1, Math.min(MAX_CASTS, casts));
		if (target instanceof class_1657) {
			casts = Math.max(MIN_PLAYER_CASTS, casts);
		}
		return casts;
	}

	/** 目标身上已有的层数（0 = 还没被抹过）。 */
	public static int layers(class_1309 target) {
		if (target == null) {
			return 0;
		}
		class_1293 effect = target.method_6112(ModEffects.WUXING_ERASURE);
		return effect == null ? 0 : effect.method_5578() + 1;
	}

	/**
	 * 抹一次。
	 *
	 * @return {@code true} = 这一次把目标彻底抹掉了
	 */
	public static boolean cast(class_3222 player, class_1309 target) {
		if (player == null || target == null) {
			return false;
		}
		int required = requiredCasts(player, target);
		int current = layers(target);
		int next = current + 1;
		int remaining = required - next;

		if (next < required) {
			target.method_6092(new class_1293(
					ModEffects.WUXING_ERASURE, MARK_DURATION, next - 1,
					false, false, false));
			smallBurst(target);
			// 第一次抹：在聊天栏留一条「大概要抹几次」的估算，之后只走动作栏进度
			if (current == 0) {
				player.method_7353(class_2561.method_43469(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.erase_start",
						target.method_5477().getString(),
						targetStrength(target), myStrength(player), required), false);
			}
			if (target instanceof class_3222 victim) {
				victim.method_7353(class_2561.method_43469(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.erasing",
						next, required, remaining), true);
			}
			player.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.erase_progress",
					target.method_5477().getString(), next, required, remaining), true);
			return false;
		}

		erase(player, target, required);
		return true;
	}

	/** 彻底抹除：目标从世界上消失。 */
	private static void erase(class_3222 player, class_1309 target, int required) {
		class_3218 world = (class_3218) player.method_37908();
		world.method_14199(class_2398.field_11233,
				target.method_23317(), target.method_23323(0.5), target.method_23321(),
				96, 0.5, 1.0, 0.5, 0.08);
		world.method_14199(class_2398.field_38002,
				target.method_23317(), target.method_23323(0.5), target.method_23321(),
				32, 0.4, 0.8, 0.4, 0.04);
		world.method_43128(null, target.method_23317(), target.method_23318(), target.method_23321(),
				class_3417.field_14858, class_3419.field_15251, 1.0f, 0.6f);

		String name = target.method_5477().getString();
		int theirs = targetStrength(target);
		int mine = myStrength(player);
		if (target instanceof class_3222 victim) {
			// 玩家也按「抹除」处理：不走正常死亡，先记一条「欠一次死亡」，
			// 再断开连接把人从服务器上抹掉；重连时由 init() 里的 JOIN 结算成
			// 正常死亡（死亡界面 / 重生 / 按原版规则掉落）。
			he.player.PlayerFlags.markErased(victim.method_5667());
			victim.field_13987.method_14367(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.erased_player"));
			victim.method_31472();
		} else {
			// 非玩家：直接消散，不掉落、不留尸体
			target.method_31472();
		}
		player.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.erased", name), false);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 的无形鬼彻底抹除了 {}（对方灵异强度 {} / 我的 {}，共 {} 次）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(), name,
				theirs, mine, required);
	}

	private static void smallBurst(class_1309 target) {
		if (target.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_11233,
					target.method_23317(), target.method_23323(0.5), target.method_23321(),
					24, 0.3, 0.6, 0.3, 0.03);
		}
	}
}
