package he.bell;

import com.google.gson.JsonObject;
import he.registry.ModEffects;
import he.skill.SenseState;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.class_1291;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1799;
import net.minecraft.class_2398;
import net.minecraft.class_2561;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 视力 / 听力召回。
 *
 * <p>流程：
 * <ol>
 *   <li>触发后 2 分钟：清掉失明/失聪类效果，并每 tick 再清一次（归位窗口）；</li>
 *   <li>2 分钟结束：归位窗口关闭，强制加上 10 级失明/失聪，持续 5 分钟；</li>
 *   <li>7 分钟结束：清掉强制效果，状态删除。</li>
 * </ol>
 *
 * <p><b>冷却走 {@link BellCooldowns} 的外置独立冷却</b>：
 * 视力 5 分钟、听力 5 分钟，两者互不影响；不使用原版物品冷却条。
 * 强制丧失期间同样禁止再次触发。
 *
 * <p>状态写进 {@link SoulBellState} 的 {@code senses}，按模式分开，跨重启/重登保留。
 *
 * @author 长河
 * @license MIT
 */
public final class BellSenses {

	/** 恢复时长 2 分钟。 */
	private static final long RESTORE_MS = 120_000L;
	/** 之后强制丧失 5 分钟。 */
	private static final long PENALTY_MS = 300_000L;
	/** 强制失明/失聪的等级（10 级 = amplifier 9）。 */
	private static final int FORCED_AMPLIFIER = 9;

	/** key = uuid + "|" + mode。 */
	private static final Map<String, Sense> ACTIVE = new HashMap<>();
	private static class_1291 smfsDeafness;
	private static boolean smfsLookedUp;

	private BellSenses() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(server -> ACTIVE.clear());
		ServerTickEvents.END_SERVER_TICK.register(BellSenses::tick);
	}

	// ------------------------------------------------------------------
	// 触发
	// ------------------------------------------------------------------

	public static void trigger(class_3222 player, class_1799 stack, BellMode mode) {
		if (mode != BellMode.VISION && mode != BellMode.HEARING) {
			return;
		}
		long now = System.currentTimeMillis();

		// 外置独立冷却：视力/听力各算各的
		long cooldown = BellCooldowns.remaining(player, mode.id());
		if (cooldown > 0L) {
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.bell.senses.cooldown",
					mode.displayName(), BellCooldowns.format(cooldown)), true);
			return;
		}

		Sense active = active(player, mode.id());
		if (active != null && now < active.penaltyEnd) {
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.bell.senses.penalty_busy",
					mode.displayName(),
					BellCooldowns.format(active.penaltyEnd - now)), true);
			return;
		}

		// 只有 10 级损失才算「已经失去」；1~9 级仍然拥有视力 / 听力
		boolean lost = "vision".equals(mode.id())
				? SenseState.visionLevel(player) >= SenseState.LOST_LEVEL
				: SenseState.hearingLevel(player) >= SenseState.LOST_LEVEL;
		if (!lost) {
			player.method_7353(class_2561.method_43471("vision".equals(mode.id())
					? "msg.existence_or_nothingness.bell.senses.no_loss_vision"
					: "msg.existence_or_nothingness.bell.senses.no_loss_hearing"), true);
			return;
		}

		List<class_1291> effects = effectsFor(mode.id());

		if (!BellEnergy.consume(stack, 1)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.senses.no_energy"), true);
			return;
		}

		for (class_1291 effect : effects) {
			player.method_6016(effect);
		}

		long restoreEnd = now + RESTORE_MS;
		long penaltyEnd = restoreEnd + PENALTY_MS;
		Sense sense = new Sense(player.method_5667(), mode.id(), restoreEnd, penaltyEnd);
		ACTIVE.put(sense.key, sense);

		JsonObject json = new JsonObject();
		json.addProperty("mode", sense.mode);
		json.addProperty("restoreEnd", sense.restoreEnd);
		json.addProperty("penaltyEnd", sense.penaltyEnd);
		SoulBellState.putSense(player.method_5667(), sense.mode, json);

		// 外置冷却：5 分钟，从触发算；也不使用原版物品冷却条
		BellCooldowns.set(player, stack, mode.id(), 300_000L);
		// 把恢复/强制丧失的结束时间镜像给客户端，tooltip 才能显示当前阶段
		stack.method_7948().method_10544("Restore_" + mode.id(), restoreEnd);
		stack.method_7948().method_10544("Penalty_" + mode.id(), penaltyEnd);

		player.method_7353(class_2561.method_43471("vision".equals(mode.id())
				? "msg.existence_or_nothingness.bell.senses.restored_vision"
				: "msg.existence_or_nothingness.bell.senses.restored_hearing"), true);
		ring(player, "vision".equals(mode.id()) ? 1.35f : 1.55f);
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		long now = System.currentTimeMillis();

		// 重登/重启后把在线玩家的存档状态重新装进缓存
		for (class_3222 player : server.method_3760().method_14571()) {
			active(player, BellMode.VISION.id());
			active(player, BellMode.HEARING.id());
		}

		for (Sense sense : new ArrayList<>(ACTIVE.values())) {
			class_3222 player = server.method_3760().method_14602(sense.uuid);
			if (player == null) {
				continue;
			}
			if (now < sense.restoreEnd) {
				for (class_1291 effect : effectsFor(sense.mode)) {
					player.method_6016(effect);
				}
			} else if (now < sense.penaltyEnd) {
				applyForced(player, sense, now);
				if (!sense.penaltyNotified) {
					sense.penaltyNotified = true;
					player.method_7353(class_2561.method_43471("vision".equals(sense.mode)
							? "msg.existence_or_nothingness.bell.senses.penalty_vision"
							: "msg.existence_or_nothingness.bell.senses.penalty_hearing"), true);
				}
			} else {
				class_1291 forced = forcedEffect(sense.mode);
				if (forced != null) {
					player.method_6016(forced);
				}
				ACTIVE.remove(sense.key);
				SoulBellState.removeSense(sense.uuid, sense.mode);
			}
		}
	}

	/**
	 * 铃是否正在接管这条感官。
	 *
	 * <p>恢复窗口（前 2 分钟）铃会每秒清一次失明 / 失聪，强制丧失窗口（后 5 分钟）
	 * 铃自己挂 10 级；这两段时间里野生鬼的侵蚀不应该再往里写 buff，
	 * 否则会互相擦掉。强制丧失结束后才交还给鬼。
	 */
	public static boolean isSenseOverridden(class_3222 player, BellMode mode) {
		if (player == null || mode == null) {
			return false;
		}
		Sense sense = active(player, mode.id());
		return sense != null && System.currentTimeMillis() < sense.penaltyEnd;
	}

	private static void applyForced(class_3222 player, Sense sense, long now) {
		class_1291 forced = forcedEffect(sense.mode);
		if (forced == null) {
			return;
		}
		int duration = (int) Math.max(40L, (sense.penaltyEnd - now) / 50L + 40L);
		class_1293 current = player.method_6112(forced);
		if (current != null
				&& current.method_5578() >= FORCED_AMPLIFIER
				&& current.method_5584() > duration - 100) {
			return;
		}
		player.method_6092(new class_1293(
				forced, duration, FORCED_AMPLIFIER, false, false, true));
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	private static Sense active(class_3222 player, String mode) {
		String key = player.method_5667() + "|" + mode;
		Sense cached = ACTIVE.get(key);
		if (cached != null) {
			return cached;
		}
		JsonObject json = SoulBellState.sense(player.method_5667(), mode);
		if (json == null) {
			return null;
		}
		try {
			Sense sense = new Sense(
					player.method_5667(),
					json.get("mode").getAsString(),
					json.get("restoreEnd").getAsLong(),
					json.get("penaltyEnd").getAsLong());
			ACTIVE.put(key, sense);
			return sense;
		} catch (Throwable t) {
			SoulBellState.removeSense(player.method_5667(), mode);
			return null;
		}
	}

	private static List<class_1291> effectsFor(String mode) {
		List<class_1291> effects = new ArrayList<>();
		if ("vision".equals(mode)) {
			effects.add(ModEffects.WUSHI_BLINDNESS);
			effects.add(class_1294.field_5919);
			effects.add(class_1294.field_38092);
		} else {
			effects.add(ModEffects.WUWEN_DEAFNESS);
			class_1291 deafness = smfsDeafness();
			if (deafness != null) {
				effects.add(deafness);
			}
		}
		return effects;
	}

	/**
	 * 强制丧失期间挂的效果：视力用原版失明（10 级），
	 * 听力用本体失聪（二元失聪）。
	 *
	 * <p>不直接用本模组的 {@code wushi_blindness} / {@code wuwen_deafness}：
	 * 那两条每秒会被技能控制器按被动等级重写，会把强制 10 级降回去。
	 */
	private static class_1291 forcedEffect(String mode) {
		return "vision".equals(mode) ? class_1294.field_5919 : smfsDeafness();
	}

	private static class_1291 smfsDeafness() {
		if (!smfsLookedUp) {
			smfsLookedUp = true;
			try {
				smfsDeafness = class_7923.field_41174.method_10223(new class_2960("smfs", "deafness"));
			} catch (Throwable ignored) {
				smfsDeafness = null;
			}
		}
		return smfsDeafness;
	}

	private static void ring(class_3222 player, float pitch) {
		player.method_37908().method_43128(null, player.method_23317(), player.method_23318(), player.method_23321(),
				class_3417.field_19167, class_3419.field_15248, 0.8f, pitch);
		if (player.method_37908() instanceof class_3218 world) {
			world.method_14199(class_2398.field_23114,
					player.method_23317(), player.method_23318() + 1.0, player.method_23321(),
					16, 0.4, 0.6, 0.4, 0.02);
		}
	}

	private static final class Sense {
		private final UUID uuid;
		private final String mode;
		private final String key;
		private final long restoreEnd;
		private final long penaltyEnd;
		private boolean penaltyNotified;

		private Sense(UUID uuid, String mode, long restoreEnd, long penaltyEnd) {
			this.uuid = uuid;
			this.mode = mode;
			this.key = uuid + "|" + mode;
			this.restoreEnd = restoreEnd;
			this.penaltyEnd = penaltyEnd;
		}
	}
}
