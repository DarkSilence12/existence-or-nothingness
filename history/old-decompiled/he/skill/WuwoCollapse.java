package he.skill;

import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellEnergy;
import he.network.ModNetworking;
import he.player.SelfCarrier;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1271;
import net.minecraft.class_1294;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1934;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无我鬼 · 「丢失自我」—— 自我值归零后的 60 秒。
 *
 * <h2>流程</h2>
 * <ol>
 *   <li>自我值归零 → 进入 60 秒倒计时，身体由鬼接管（自动攻击、不能操作）；</li>
 *   <li>这 60 秒里<b>正常受伤、会死</b>；被打死 = 永久死档；</li>
 *   <li>60 秒内摇铃（消耗 <b>10 点铃魂</b>）→ 自我值回满 100，解除；</li>
 *   <li>60 秒到点 → <b>永久死档</b>：角色被锁成旁观，重登保持。</li>
 * </ol>
 *
 * <h2>为什么是旁观锁定</h2>
 * 不做「删存档」：把玩家切成旁观、记录 {@code eon_wuwo_dead}，
 * 重进服务器仍然是旁观。管理员用 {@code /changhe wuwo restore} 解除。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoCollapse {

	/** 60 秒。 */
	public static final int WINDOW_TICKS = 1200;

	/** 摇铃召回消耗的铃魂（整管）。 */
	public static final int RESCUE_ENERGY = 10;

	/** 每秒倒计时；key = 玩家 uuid。 */
	private static final Map<UUID, Integer> REMAINING = new HashMap<>();

	/** 在丢失自我期间死掉、等重生后统一死档的玩家。 */
	private static final java.util.Set<UUID> DEATH_PENDING = new java.util.HashSet<>();

	/** 允许切一次模式的玩家（管理员 restore 用）。 */
	private static final java.util.Set<UUID> MODE_ALLOWED = new java.util.HashSet<>();

	private WuwoCollapse() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		// 摇铃自救（手持任意物品右键都算：服务端自己去背包里找铃）
		UseItemCallback.EVENT.register((player, world, hand) -> {
			if (world.method_8608() || !(player instanceof class_3222 serverPlayer)) {
				return class_1271.method_22430(class_1799.field_8037);
			}
			if (!isCollapsed(serverPlayer)) {
				return class_1271.method_22430(class_1799.field_8037);
			}
			return tryRescue(serverPlayer, null);
		});
		// 别人拿铃对你右键
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.method_8608() || !(player instanceof class_3222 rescuer)) {
				return net.minecraft.class_1269.field_5811;
			}
			if (!(entity instanceof class_3222 victim) || !isCollapsed(victim)) {
				return net.minecraft.class_1269.field_5811;
			}
			class_1799 bell = rescuer.method_5998(hand);
			if (!(bell.method_7909() instanceof he.item.SoulBellItem)) {
				return net.minecraft.class_1269.field_5811;
			}
			class_1271<class_1799> result = tryRescue(victim, rescuer);
			return result.method_5467().method_23665()
					? net.minecraft.class_1269.field_5812
					: net.minecraft.class_1269.field_5814;
		});
		// 死亡重生：崩溃状态里死了也算死档
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			// alive=true 是「跨维度重生」（末地 → 主世界在原版就是 respawnPlayer），
			// 不是真死：以前没判会把从末地回来的人直接判成永久死档、流放进无我之境。
			if (!alive) {
				return;
			}
			if (isCollapsed(newPlayer) || DEATH_PENDING.remove(newPlayer.method_5667())) {
				finish(newPlayer);
			}
		});
		// onJoin 统一由 WuwoSkillController 的 JOIN 调一次，避免重复流放 / 重复提示
	}

	/** 进服：已经被锁死的角色塞回无我之境（不再切旁观）。 */
	public static void onJoin(class_3222 player) {
		if (player == null) {
			return;
		}
		// 重启后先把流放记录读回来
		WuwoRealm.restoreLost(player);
		if (player instanceof SelfCarrier carrier && carrier.eon$isWuwoDead()) {
			if (!WuwoRealm.isLost(player)) {
				WuwoRealm.confine(player, true);
			}
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.dead_join"), false);
		}
	}

	// ------------------------------------------------------------------
	// 进入 / 退出
	// ------------------------------------------------------------------

	/** 自我值归零：进入 60 秒窗口。 */
	public static void begin(class_3222 player) {
		if (player == null || isCollapsed(player)) {
			return;
		}
		// 神格免疫 · 五无归一：神不进丢失自我窗口
		if (he.god.GodImmunity.active(player)) {
			WuwoSelf.set(player, WuwoSelf.MAX);
			return;
		}
		REMAINING.put(player.method_5667(), WINDOW_TICKS);
		// 身体交给鬼：只放行「使用」键（唯一的自救动作是摇铃）
		ModNetworking.sendWuwoControl(player, 100, true);
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.collapse_start"), false);
		if (player.method_37908() instanceof class_3218 world) {
			world.method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
					class_3417.field_38830, class_3419.field_15248, 0.6f, 0.5f);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 进入丢失自我（60 秒）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
	}

	public static boolean isCollapsed(class_1657 player) {
		return player != null && REMAINING.containsKey(player.method_5667());
	}

	/** 剩余秒数（向上取整）。 */
	public static int remainingSeconds(class_1657 player) {
		if (player == null) {
			return 0;
		}
		Integer ticks = REMAINING.get(player.method_5667());
		return ticks == null ? 0 : (ticks + 19) / 20;
	}

	/** 结束（救回 / 死档都走这里）。 */
	private static void end(class_3222 player) {
		REMAINING.remove(player.method_5667());
		player.method_6075();
		player.method_6016(class_1294.field_5909);
		ModNetworking.sendWuwoControl(player, 0, false);
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	public static void tick(class_3218 world) {
		if (REMAINING.isEmpty()) {
			return;
		}
		var iterator = REMAINING.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Integer> entry = iterator.next();
			class_3222 player = world.method_8503() == null ? null
					: world.method_8503().method_3760().method_14602(entry.getKey());
			if (player == null || player.method_37908() != world) {
				continue;
			}
			int left = entry.getValue() - 1;
			if (!player.method_5805()) {
				// 在丢失自我里死掉：记下来，重生 / 被外部救活后统一处理
				iterator.remove();
				if (DEATH_PENDING.add(player.method_5667())) {
					ModNetworking.sendWuwoControl(player, 0, false);
				}
				continue;
			}
			if (left <= 0) {
				iterator.remove();
				finish(player);
				continue;
			}
			entry.setValue(left);
			// 身体由鬼接管：自动攻击附近目标（0.5 秒一击）
			if (left % 10 == 0) {
				autoAttack(player);
			}
			// 抹除意识仍然 1 秒一次，别跟着攻击频率一起翻倍
			if (left % 20 == 0) {
				autoErase(player);
				// 60 秒代打同样借玩家其他鬼的技能
				WuwoBorrowedSkills.tick(player,
						WuwoCombat.nearestTarget(player, WuwoCombat.searchRange(player, 12.0)),
						left);
			}
			if (left % 100 == 0) {
				player.method_7353(class_2561.method_43469(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.collapse_tick",
					 (left + 19) / 20), true);
			}
		}
	}

	/** 鬼替你出手：12 格内最近的目标，面板 ×1.0；太远就瞬移过去。 */
	private static void autoAttack(class_3222 player) {
		net.minecraft.class_1309 target =
				WuwoCombat.nearestTarget(player, WuwoCombat.searchRange(player, 12.0));
		if (target == null) {
			return;
		}
		if (player.method_5858(target) > 9.0) {
			WuwoCombat.teleportNextTo(player, target);
		}
		WuwoCombat.strike(player, target, 1.0f);
	}

	/** 身体被鬼接管时也会放「抹除意识」（1 秒一次）。 */
	private static void autoErase(class_3222 player) {
		net.minecraft.class_1309 target =
				WuwoCombat.nearestTarget(player, WuwoCombat.searchRange(player, 12.0));
		if (target != null) {
			WuwoBlank.erase(player, target);
		}
	}

	// ------------------------------------------------------------------
	// 铃救
	// ------------------------------------------------------------------

	/**
	 * 摇铃唤回。
	 *
	 * @param victim  丢失自我的玩家
	 * @param rescuer 摇铃的人；{@code null} 表示自己救自己
	 */
	private static class_1271<class_1799> tryRescue(class_3222 victim,
														  class_3222 rescuer) {
		class_3222 ringer = rescuer == null ? victim : rescuer;
		class_1799 bell = BellActions.findBell(ringer);
		if (bell.method_7960()) {
			victim.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_no_bell"), true);
			return class_1271.method_22431(class_1799.field_8037);
		}
		if (!BellEnergy.consume(bell, RESCUE_ENERGY)) {
			victim.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_no_energy",
					RESCUE_ENERGY), true);
			return class_1271.method_22431(class_1799.field_8037);
		}
		end(victim);
		WuwoSelf.set(victim, WuwoSelf.MAX);
		victim.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_done"), false);
		if (rescuer != null && rescuer != victim) {
			rescuer.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_other",
					victim.method_5477().getString()), false);
			victim.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_by",
					rescuer.method_5477().getString()), false);
		}
		playRing(victim);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 被 {} 用铃唤回（铃魂 -{}）",
				ExistenceOrNothingness.MOD_ID, victim.method_5477().getString(),
				ringer.method_5477().getString(), RESCUE_ENERGY);
		return class_1271.method_22427(bell);
	}

	private static void playRing(class_3222 player) {
		if (!(player.method_37908() instanceof class_3218 world)) {
			return;
		}
		world.method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
				class_3417.field_17265, class_3419.field_15248, 1.2f, 0.6f);
		world.method_14199(net.minecraft.class_2398.field_23114,
				player.method_23317(), player.method_23318() + 1.0, player.method_23321(),
				32, 0.4, 0.6, 0.4, 0.02);
	}

	// ------------------------------------------------------------------
	// 永久死档
	// ------------------------------------------------------------------

	/** 到点：把角色塞进无我之境并锁死（不再切旁观）。 */
	private static void finish(class_3222 player) {
		REMAINING.remove(player.method_5667());
		DEATH_PENDING.remove(player.method_5667());
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoDead(true);
		}
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.dead"), false);
		ModNetworking.sendWuwoControl(player, 0, false);
		WuwoRealm.confine(player, true);
		if (player.method_37908() instanceof class_3218 world) {
			world.method_8503().method_3760().method_43514(
					class_2561.method_43469("msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.dead_broadcast",
							player.method_5477().getString()), false);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 永久死档（丢失自我）：已流放进无我之境",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
	}

	/**
	 * 每秒对账：丢失自我期间死掉、但被别人（比如铃的身体召回）救活的玩家。
	 *
	 * <p>原来这里会留下「自我值 0 + 操控压制 100」的残局，玩家看起来就是定住不动。
	 * 现在被外部救活 = 从边缘拉回来：自我值回到 30，操控立刻恢复。
	 */
	public static void reconcile(class_3222 player) {
		if (player == null || !player.method_5805()) {
			return;
		}
		if (!DEATH_PENDING.remove(player.method_5667())) {
			return;
		}
		WuwoSelf.set(player, 30);
		ModNetworking.sendWuwoControl(player, 0, false);
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.external_rescue"), false);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 在丢失自我中被外部救回，自我值重置为 30",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
	}

	/** 是否允许这一次模式切换（管理员 restore 用）。 */
	public static boolean modeChangeAllowed(class_1657 player) {
		return player != null && MODE_ALLOWED.contains(player.method_5667());
	}

	/**
	 * 强制切成生存（流放进无我之境时用一次）。
	 *
	 * <p>被锁死的角色必须停在生存：创造能敲屏障、能飞，是我们唯一不想让他待的模式。
	 * 这里自己放行一次，之后所有模式切换继续被 {@code WuwoGamemodeLockMixin} 拦掉。
	 */
	public static void forceSurvival(class_3222 player) {
		if (player == null) {
			return;
		}
		if (player.field_13974.method_14257() == class_1934.field_9215) {
			return;
		}
		MODE_ALLOWED.add(player.method_5667());
		try {
			player.method_7336(class_1934.field_9215);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 强制生存失败",
					ExistenceOrNothingness.MOD_ID, t);
		} finally {
			MODE_ALLOWED.remove(player.method_5667());
		}
	}

	/** 管理员恢复：清死档、放回现实、解锁模式。 */
	public static boolean restore(class_3222 player) {
		REMAINING.remove(player.method_5667());
		DEATH_PENDING.remove(player.method_5667());
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoDead(false);
			carrier.eon$setWuwoSelf(WuwoSelf.MAX);
		}
		// 先解掉「不准切模式」的锁，再切成生存
		MODE_ALLOWED.add(player.method_5667());
		try {
			player.method_7336(class_1934.field_9215);
		} finally {
			MODE_ALLOWED.remove(player.method_5667());
		}
		// 从无我之境送回死档点（没有记录就送回主世界出生点）
		if (!WuwoRealm.bringBack(player)) {
			if (player instanceof SelfCarrier carrier) {
				carrier.eon$clearWuwoLost();
				carrier.eon$setWuwoDead(false);
			}
			class_3218 overworld = player.method_5682() == null ? null : player.method_5682().method_30002();
			if (overworld != null) {
				var spawn = overworld.method_43126();
				player.method_14251(overworld, spawn.method_10263() + 0.5, spawn.method_10264() + 1.0,
						spawn.method_10260() + 0.5, player.method_36454(), player.method_36455());
			}
		}
		ModNetworking.sendWuwoControl(player, 0, false);
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.restored"), false);
		return true;
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			REMAINING.remove(uuid);
		}
	}

	public static void clear() {
		REMAINING.clear();
		DEATH_PENDING.clear();
		MODE_ALLOWED.clear();
	}

	/** 附近有多少人正在丢失自我（调试用）。 */
	public static int activeCount() {
		return REMAINING.size();
	}

	/** 供 {@link WuwoSelfless} 在爆发结束后调用。 */
	public static void beginAfterBurst(class_3222 player) {
		begin(player);
	}

	/** 玩家是否被锁死。 */
	public static boolean isDead(class_1657 player) {
		return player instanceof SelfCarrier carrier && carrier.eon$isWuwoDead();
	}

	/** 让摇铃者背包里的铃能被别人捡走（死档时铃掉在原地）。 */
	public static class_1799 takeBell(class_3222 player) {
		return BellActions.takeBell(player);
	}
}
