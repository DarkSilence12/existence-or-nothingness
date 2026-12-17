package he.bell;

import com.google.gson.JsonObject;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.other.FissuredSpearEntity;
import com.xie.smfs.item.PhotoItem;
import com.xie.smfs.item.SpiritWeapon;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.registry.ModEntities;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_1282;
import net.minecraft.class_1297;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_2487;
import net.minecraft.class_2520;
import net.minecraft.class_2558;
import net.minecraft.class_2561;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_5250;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 「？？？」的意识残响。
 *
 * <p>副手持一张<b>改名成某玩家名字的灵异照片</b>（本体 {@code smfs:photo}）右键摇铃：
 * 消耗照片 + 2 点铃魂，在面前生成那个玩家的「意识残响」（{@code smfs:player_ghost}）。
 * <b>本尊必须在线</b>：离线时召不出来（残响要把伤害结算回本尊，离线没法结算）。
 *
 * <p>残响默认是<b>静止影子</b>：关 AI、不移动、不主动攻击，持续 3 分钟。
 * 本尊会收到一条可点击消息：
 * <ul>
 *   <li>{@code [进入残响]}：记录本尊当前位置，把本尊传送到残响处，移除残响实体，
 *       3 分钟后送回；期间死亡会被拦下，以 1 点生命送回、不掉落；</li>
 *   <li>{@code [拒绝]}：什么也不做，残响继续当静止影子。</li>
 * </ul>
 *
 * <p>静止残响被<b>锈迹斑斑的柴刀 / 发裂的长枪（红） / 发裂的长枪（紫） / 许愿长枪</b>
 * 命中时，除了残响自己受伤，本尊也吃一次同额伤害（本尊在线才生效）。
 *
 * <p>残响占用 {@link BellSummon} 的召唤位；召唤上限满时最早放出的鬼或残响会被驱散。
 *
 * @author 长河
 * @license MIT
 */
public final class BellEcho {

	/** 召残响消耗的铃魂。 */
	public static final int ENERGY_COST = 2;

	/** 残响持续 3 分钟。 */
	public static final long DURATION_MS = 180_000L;

	/** 能隔着残响打到本尊的四种武器。 */
	private static final Set<String> WEAPONS = Set.of(
			"rusty_firewood_knife",
			"fissured_spear_red",
			"fissured_spear_purple",
			"wish_spear");

	private static final String MSG = "msg.existence_or_nothingness.bell.echo";

	/**
	 * 同一次攻击里本体可能对残响触发多次 ALLOW_DAMAGE（它自己还会再套一次灵异伤害），
	 * 同一 tick 只允许传导一次，避免伤害反复叠加。
	 */
	private static final java.util.Map<UUID, Integer> LAST_FORWARD = new java.util.HashMap<>();

	/** 传导过程中的重入保护：传导伤害时触发的嵌套事件不再二次传导。 */
	private static final ThreadLocal<Boolean> FORWARDING = ThreadLocal.withInitial(() -> false);

	private BellEcho() {
	}

	public static void init() {
		// 传导不挂在 ALLOW_DAMAGE 上：那个事件只要前面有人返回 false 就会短路，
		// 后面的监听器（包括我们）根本不会执行。改由 EchoEntity#damage 直接调用。
		ServerLivingEntityEvents.ALLOW_DEATH.register(BellEcho::onAllowDeath);
		// 残响被打死：立刻释放召唤位（残响不是 GhostEntity，BellSummon 的死亡监听管不到）
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof EchoEntity) {
				SoulBellState.removeSummon(entity.method_5667());
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.field_14140));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onDisconnect(handler.field_14140));
		ServerTickEvents.END_SERVER_TICK.register(BellEcho::tick);
	}

	// ------------------------------------------------------------------
	// 召唤
	// ------------------------------------------------------------------

	/**
	 * 尝试用副手的灵异照片召来残响。
	 *
	 * @return {@code true} 表示这次右键已经被“残响”处理；{@code false} 表示副手不是改名照片
	 */
	public static boolean trySummon(class_3222 caster, class_1799 bell) {
		class_1799 offhand = caster.method_6079();
		if (!PhotoItem.isNamedPhoto(offhand)) {
			return false;
		}
		if (BellSnapshot.isPeak(offhand)) {
			caster.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.bell.body.peak_item"), true);
			return true;
		}
		String name = offhand.method_7964().getString().replaceAll("§.", "").trim();
		if (name.isEmpty()) {
			caster.method_7353(class_2561.method_43471(MSG + ".no_target"), true);
			return true;
		}
		if (BellEnergy.get(bell) < ENERGY_COST) {
			caster.method_7353(class_2561.method_43469(MSG + ".no_energy", ENERGY_COST), true);
			return true;
		}
		MinecraftServer server = caster.method_5682();
		if (server == null) {
			return true;
		}

		// 残响要把伤害结算回本尊，本尊必须在线：离线时直接召不出来。
		class_3222 online = server.method_3760().method_14566(name);
		if (online == null) {
			caster.method_7353(class_2561.method_43469(MSG + ".target_offline", name), true);
			return true;
		}
		UUID targetUuid = online.method_5667();
		String targetName = online.method_7334().getName();

		class_3218 world = (class_3218) caster.method_37908();
		EchoEntity echo = ModEntities.ECHO.method_5883(world);
		if (echo == null) {
			caster.method_7353(class_2561.method_43471(MSG + ".no_entity"), true);
			return true;
		}

		double yaw = Math.toRadians(caster.method_36454());
		double x = caster.method_23317() - Math.sin(yaw) * 2.0;
		double z = caster.method_23321() + Math.cos(yaw) * 2.0;

		echo.setTargetPlayer(targetUuid, targetName);
		// 一比一快照：装备、姿势、朝向都按召唤这一刻的本尊复制
		echo.copyEquipmentFrom(online);
		echo.method_5660(online.method_5715());
		echo.method_18380(online.method_18376());
		echo.method_36456(online.method_36454());
		echo.method_5847(online.method_5791());
		echo.field_6283 = online.field_6283;
		echo.method_36457(online.method_36455());
		echo.method_5875(true);
		echo.method_5971();
		echo.method_5665(class_2561.method_43470("§d" + targetName + " §7的意识残响"));
		echo.method_5880(true);
		echo.method_5808(x, caster.method_23318(), z, caster.method_36454(), 0.0F);
		echo.method_6033(echo.method_6063());
		if (!world.method_8649(echo)) {
			echo.method_31472();
			caster.method_7353(class_2561.method_43471(MSG + ".no_entity"), true);
			return true;
		}

		// 落地成功后再腾召唤位
		BellSummon.makeRoom(server, caster);

		long now = System.currentTimeMillis();
		JsonObject record = new JsonObject();
		record.addProperty("kind", "echo");
		record.addProperty("uuid", echo.method_5845());
		record.addProperty("type", "echo");
		record.addProperty("born", now);
		record.addProperty("target", targetUuid.toString());
		record.addProperty("targetName", targetName);
		record.addProperty("expire", now + DURATION_MS);
		record.addProperty("entered", false);
		record.addProperty("returnAt", 0L);
		record.addProperty("pendingReturn", false);
		record.addProperty("world", world.method_27983().method_29177().toString());
		record.addProperty("x", x);
		record.addProperty("y", caster.method_23318());
		record.addProperty("z", z);
		record.addProperty("yaw", caster.method_36454());
		SoulBellState.addSummonRecord(caster.method_5667(), record);

		BellEnergy.consume(bell, ENERGY_COST);
		offhand.method_7934(1);

		world.method_43128(null, x, caster.method_23318(), z,
				class_3417.field_19167, class_3419.field_15248, 0.9F, 0.8F);
		world.method_14199(class_2398.field_23114,
				x, caster.method_23318() + 1.0, z, 24, 0.5, 0.8, 0.5, 0.02);
		caster.method_7353(class_2561.method_43469(MSG + ".summoned", targetName), true);

		sendInvite(online, caster, echo.method_5667());
		return true;
	}

	private static void sendInvite(class_3222 target, class_3222 caster, UUID echoId) {
		String id = echoId.toString();
		class_5250 invite = class_2561.method_43470("§5" + caster.method_5477().getString()
						+ " §7召来了你的意识残响。 ")
				.method_10852(class_2561.method_43470("§a[进入残响]").method_27694(style -> style
						.method_10958(new class_2558(class_2558.class_2559.field_11750,
								"/changhe echo enter " + id))))
				.method_10852(class_2561.method_43470("  "))
				.method_10852(class_2561.method_43470("§c[拒绝]").method_27694(style -> style
						.method_10958(new class_2558(class_2558.class_2559.field_11750,
								"/changhe echo deny " + id))));
		target.method_7353(invite, false);
	}

	// ------------------------------------------------------------------
	// 进入 / 拒绝
	// ------------------------------------------------------------------

	public static boolean enter(class_3222 target, UUID echoId) {
		if (target == null || echoId == null) {
			return false;
		}
		JsonObject record = findRecord(echoId);
		if (record == null) {
			target.method_7353(class_2561.method_43471(MSG + ".gone"), true);
			return false;
		}
		if (!isTarget(record, target)) {
			target.method_7353(class_2561.method_43471(MSG + ".not_yours"), true);
			return false;
		}
		if (bool(record, "entered")) {
			target.method_7353(class_2561.method_43471(MSG + ".already"), true);
			return true;
		}
		long now = System.currentTimeMillis();
		if (now > longOf(record, "expire")) {
			cleanup(target.method_5682(), record);
			target.method_7353(class_2561.method_43471(MSG + ".gone"), true);
			return false;
		}
		class_1297 entity = BellSummon.find(target.method_5682(), echoId);
		if (!(entity instanceof EchoEntity echo) || echo.method_31481()) {
			SoulBellState.removeSummon(echoId);
			target.method_7353(class_2561.method_43471(MSG + ".gone"), true);
			return false;
		}

		class_3218 echoWorld = (class_3218) echo.method_37908();
		double ex = echo.method_23317();
		double ey = echo.method_23318();
		double ez = echo.method_23321();
		float echoYaw = echo.method_36454();

		// 记录本尊的原位置
		class_3218 originWorld = (class_3218) target.method_37908();
		record.addProperty("ow", originWorld.method_27983().method_29177().toString());
		record.addProperty("ox", target.method_23317());
		record.addProperty("oy", target.method_23318());
		record.addProperty("oz", target.method_23321());
		record.addProperty("oyaw", target.method_36454());
		record.addProperty("opitch", target.method_36455());
		record.addProperty("entered", true);
		record.addProperty("returnAt", now + DURATION_MS);
		record.addProperty("pendingReturn", false);

		echo.method_31472();
		target.method_14251(echoWorld, ex, ey, ez, echoYaw, 0.0F);
		SoulBellState.save();

		target.method_7353(class_2561.method_43471(MSG + ".entered"), false);
		echoWorld.method_14199(class_2398.field_23114,
				ex, ey + 1.0, ez, 30, 0.5, 1.0, 0.5, 0.03);
		echoWorld.method_43128(null, ex, ey, ez,
				class_3417.field_19167, class_3419.field_15248, 0.9F, 0.6F);
		return true;
	}

	public static boolean deny(class_3222 target, UUID echoId) {
		if (target == null || echoId == null) {
			return false;
		}
		JsonObject record = findRecord(echoId);
		if (record == null) {
			target.method_7353(class_2561.method_43471(MSG + ".gone"), true);
			return false;
		}
		if (!isTarget(record, target)) {
			target.method_7353(class_2561.method_43471(MSG + ".not_yours"), true);
			return false;
		}
		target.method_7353(class_2561.method_43471(MSG + ".denied"), true);
		return true;
	}

	/** 玩家当前是否正「进入」在某个残响里（死亡由残响负责送回）。 */
	public static boolean isInside(class_3222 player) {
		JsonObject record = enteredRecord(player);
		return record != null && bool(record, "entered");
	}

	// ------------------------------------------------------------------
	// 每 0.5 秒
	// ------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (server.method_3780() % 10 != 0) {
			return;
		}
		int tick = server.method_3780();
		LAST_FORWARD.entrySet().removeIf(entry -> tick - entry.getValue() > 200);
		long now = System.currentTimeMillis();
		List<JsonObject> records = allEchoRecords();
		for (JsonObject record : records) {
			if (bool(record, "entered")) {
				if (now >= longOf(record, "returnAt")) {
					class_3222 target = targetPlayer(server, record);
					if (target != null) {
						returnTarget(server, target, record, MSG + ".expired");
					} else {
						// 本尊不在线：等上线再送回
						record.addProperty("entered", false);
						record.addProperty("pendingReturn", true);
						SoulBellState.save();
					}
				}
			} else if (bool(record, "pendingReturn")) {
				// 等 JOIN 处理
			} else if (now >= longOf(record, "expire")) {
				disperse(server, record);
			} else {
				lockPosition(server, record);
			}
		}
	}

	private static void lockPosition(MinecraftServer server, JsonObject record) {
		class_1297 entity = BellSummon.find(server, uuidOf(record));
		if (entity instanceof EchoEntity echo && !echo.method_31481()) {
			echo.method_18799(class_243.field_1353);
			echo.method_5977(true);
			echo.method_5875(true);
			echo.method_5808(
					doubleOf(record, "x"),
					doubleOf(record, "y"),
					doubleOf(record, "z"),
					(float) doubleOf(record, "yaw"),
					echo.method_36455());
		}
	}

	/** 时间到：残响消散；本尊在线就在本尊位置冒粒子。 */
	private static void disperse(MinecraftServer server, JsonObject record) {
		class_3222 target = targetPlayer(server, record);
		class_1297 entity = BellSummon.find(server, uuidOf(record));
		double px;
		double py;
		double pz;
		class_3218 world;
		if (target != null) {
			world = (class_3218) target.method_37908();
			px = target.method_23317();
			py = target.method_23318();
			pz = target.method_23321();
			target.method_7353(class_2561.method_43471(MSG + ".expired"), true);
		} else if (entity != null) {
			world = (class_3218) entity.method_37908();
			px = entity.method_23317();
			py = entity.method_23318();
			pz = entity.method_23321();
		} else {
			SoulBellState.removeSummon(uuidOf(record));
			return;
		}
		if (entity != null) {
			entity.method_31472();
		}
		world.method_14199(class_2398.field_23114, px, py + 1.0, pz, 30, 0.4, 0.8, 0.4, 0.02);
		world.method_43128(null, px, py, pz,
				class_3417.field_19167, class_3419.field_15248, 0.7F, 0.7F);
		SoulBellState.removeSummon(uuidOf(record));
	}

	// ------------------------------------------------------------------
	// 回归 / 死亡 / 上下线
	// ------------------------------------------------------------------

	/**
	 * 把本尊送回记录的位置。
	 *
	 * @param messageKey 回归提示
	 */
	private static void returnTarget(MinecraftServer server, class_3222 target,
									 JsonObject record, String messageKey) {
		if (server == null) {
			record.addProperty("entered", false);
			record.addProperty("pendingReturn", true);
			SoulBellState.save();
			return;
		}
		class_3218 world = worldOf(server, str(record, "ow"));
		double x = doubleOf(record, "ox");
		double y = doubleOf(record, "oy");
		double z = doubleOf(record, "oz");
		float yaw = (float) doubleOf(record, "oyaw");
		float pitch = (float) doubleOf(record, "opitch");
		if (world == null) {
			world = server.method_30002();
			x = world.method_43126().method_10263() + 0.5;
			y = world.method_43126().method_10264();
			z = world.method_43126().method_10260() + 0.5;
			yaw = 0.0F;
			pitch = 0.0F;
		}
		target.method_14251(world, x, y, z, yaw, pitch);
		target.method_6033(Math.max(1.0F, target.method_6032()));
		target.method_5646();
		target.method_7353(class_2561.method_43471(messageKey), false);
		SoulBellState.removeSummon(uuidOf(record));
	}

	private static boolean onAllowDeath(class_1309 entity, class_1282 source, float amount) {
		if (!(entity instanceof class_3222 player)) {
			return true;
		}
		JsonObject record = enteredRecord(player);
		if (record == null) {
			return true;
		}
		// 先给 1 点生命并送回，再取消这次死亡
		player.method_6033(1.0F);
		returnTarget(player.method_5682(), player, record, MSG + ".died");
		return false;
	}

	private static void onJoin(class_3222 player) {
		JsonObject record = enteredRecord(player);
		if (record == null) {
			return;
		}
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return;
		}
		// 等一 tick，避免和登录时的初始位置同步打架
		server.execute(() -> {
			if (!player.method_31481()) {
				returnTarget(server, player, record, MSG + ".returned");
			}
		});
	}

	private static void onDisconnect(class_3222 player) {
		JsonObject record = enteredRecord(player);
		if (record == null) {
			return;
		}
		// 不在这里传送：先记成“待回归”，下次上线再送回，避免和下线存档抢位置
		record.addProperty("entered", false);
		record.addProperty("pendingReturn", true);
		SoulBellState.save();
	}

	/** 召唤位满了被挤掉时调用；进入中的本尊会被送回。 */
	public static void evict(MinecraftServer server, JsonObject record) {
		if (record == null) {
			return;
		}
		if (bool(record, "entered")) {
			class_3222 target = targetPlayer(server, record);
			if (target != null) {
				returnTarget(server, target, record, MSG + ".evicted");
			} else {
				record.addProperty("entered", false);
				record.addProperty("pendingReturn", true);
				SoulBellState.save();
			}
			return;
		}
		class_1297 entity = BellSummon.find(server, uuidOf(record));
		if (entity != null) {
			if (entity.method_37908() instanceof class_3218 world) {
				world.method_14199(class_2398.field_23114,
						entity.method_23317(), entity.method_23318() + 1.0, entity.method_23321(),
						20, 0.4, 0.7, 0.4, 0.02);
				world.method_43128(null, entity.method_23317(), entity.method_23318(), entity.method_23321(),
						class_3417.field_19167, class_3419.field_15248, 0.7F, 0.7F);
			}
			entity.method_31472();
		}
	}

	private static void cleanup(MinecraftServer server, JsonObject record) {
		class_1297 entity = BellSummon.find(server, uuidOf(record));
		if (entity != null) {
			entity.method_31472();
		}
		SoulBellState.removeSummon(uuidOf(record));
	}

	// ------------------------------------------------------------------
	// 四种武器传伤害
	// ------------------------------------------------------------------

	/** 诊断日志开关：定位完“伤害不传导”后改回 false 即可。 */
	private static final boolean DIAG = true;

	private static void diag(String format, Object... args) {
		if (DIAG) {
			ExistenceOrNothingness.LOGGER.info("[EON][echo] " + format, args);
		}
	}

	/**
	 * 残响挨打时把伤害转给本尊。
	 *
	 * <p>由 {@link EchoEntity#method_5643} 在 {@code super.damage} 之前调用，<b>不挂</b>
	 * {@code ServerLivingEntityEvents.ALLOW_DAMAGE}：那个事件是「谁可以取消伤害」的链，
	 * 只要前面有别的模组（本体自己、补丁、附属）先返回 {@code false}，后面的监听器就<b>整个被跳过</b>，
	 * 我们的传导永远不会执行——残响照样受伤/死亡，本尊却一点事没有，正是之前的症状。
	 * 挂在实体自己的 {@code damage} 上，任何伤害入口都一定会经过这里。
	 */
	public static void forwardEchoDamage(EchoEntity echo, class_1282 source, float amount) {
		if (echo == null || echo.method_37908().field_9236) {
			return;
		}
		JsonObject record = findRecord(echo.method_5667());
		if (record == null) {
			diag("残响 {} 挨打，但找不到召唤记录", echo.method_5845());
			return;
		}
		if (bool(record, "entered")) {
			diag("残响 {} 的记录是“进入中”，不传导", echo.method_5845());
			return;
		}
		// 只锁定“玩家攻击”：按玩家实体（UUID）认，绝不按名字。
		// 怪物、环境伤害、同名的其它实体都不触发传导（残响自身照常受伤）。
		class_1657 attacker = attackerOf(source);
		if (attacker == null) {
			diag("来源 {} 找不到玩家攻击者（attacker={} / 直接来源={}），不传导",
					source.method_5525(), nameOf(source.method_5529()), nameOf(source.method_5526()));
			return;
		}
		if (!isFourWeapon(source, attacker)) {
			diag("武器不在传导名单：main={} off={} 来源={}",
					itemId(attacker.method_6047()),
					itemId(attacker.method_6079()), source.method_5525());
			return;
		}
		MinecraftServer server = echo.method_5682();
		class_3222 target = targetPlayer(server, record);
		if (target == null) {
			diag("本尊 {}（{}）不在线，不传导", str(record, "targetName"), str(record, "target"));
			return;
		}
		if (!target.method_5805()) {
			diag("本尊 {} 已经死亡，不传导", target.method_5477().getString());
			return;
		}
		// 传导过程中的嵌套伤害、同一 tick 的重复结算，都只算一次
		if (FORWARDING.get()) {
			diag("重入保护：这次是传导过程中产生的嵌套伤害，跳过");
			return;
		}
		int tick = server == null ? 0 : server.method_3780();
		Integer last = LAST_FORWARD.get(echo.method_5667());
		if (last != null && last == tick) {
			diag("同一 tick 已经传导过一次，跳过");
			return;
		}
		LAST_FORWARD.put(echo.method_5667(), tick);

		// 结算方式：整下伤害当成一次对玩家的灵异攻击，交给本体的 handleSpiritDamage 走它自己的规则：
		//   - 先按本尊的灵异抗性减伤；
		//   - 有灵异值 → 先扣灵异值，溢出的部分才扣血；
		//   - 没有灵异值 → 用 baseAmount 直接扣血。
		// baseAmount 必须传「灵异伤害」本身，不能传物理数值：本体自己的鬼攻击玩家就是这么调的
		// （handleSpiritDamage(player, 鬼的灵异伤害, 鬼的灵异伤害, source)），
		// 之前传物理数值，没驾驭厉鬼、灵异值为 0 的玩家就只吃那几点物理，灵异伤害等于没结算。
		class_1282 safe = ModDamageSources.ghost(target.method_37908());
		FORWARDING.set(true);
		try {
			class_1799 weapon = weaponOf(source, attacker);
			float spiritBase = spiritDamageOf(weapon, attacker);
			if (spiritBase <= 0.0F) {
				// 没有灵异加成的武器：至少按这一下的物理数值当灵异伤害
				spiritBase = amount;
			}
			float healthBefore = target.method_6032();
			float spiritBefore = spiritOf(target);
			float settled = 0.0F;
			if (target.method_5805()) {
				settled = PlayerEvents.handleSpiritDamage(target, spiritBase, spiritBase, safe);
			}
			float spiritAfter = spiritOf(target);
			float healthAfter = target.method_6032();

			diag("传导·灵异攻击：攻击者={} 武器={} 物理值={} 面板灵异={} 结算灵异={} 本尊灵异值 {} -> {} 血量 {} -> {}",
					attacker.method_5477().getString(), itemId(weapon), round(amount), round(spiritBase),
					round(settled), round(spiritBefore), round(spiritAfter),
					round(healthBefore), round(healthAfter));

			target.method_7353(class_2561.method_43471(MSG + ".hit"), true);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[EON][echo] 传导伤害时抛出异常", t);
		} finally {
			FORWARDING.set(false);
		}
	}

	/** 本尊当前的灵异值（本体面板 currentSpirit）。 */
	private static float spiritOf(class_1657 player) {
		return number(PlayerEvents.getSpiritAttributes(player), "currentSpirit", 0.0F);
	}

	/** 攻击者：只认玩家本身或玩家投出的长枪；其它实体一律返回 null。 */
	private static class_1657 attackerOf(class_1282 source) {
		if (source.method_5529() instanceof class_1657 player) {
			return player;
		}
		// 有些模组只把玩家塞进 source/直接来源，不设 attacker
		if (source.method_5526() instanceof class_1657 player) {
			return player;
		}
		if (source.method_5526() instanceof FissuredSpearEntity spear
				&& spear.method_24921() instanceof class_1657 player) {
			return player;
		}
		if (source.method_5529() instanceof FissuredSpearEntity spear
				&& spear.method_24921() instanceof class_1657 player) {
			return player;
		}
		return null;
	}

	private static String itemId(class_1799 stack) {
		if (stack == null || stack.method_7960()) {
			return "空手";
		}
		return class_7923.field_41178.method_10221(stack.method_7909()).toString();
	}

	private static String nameOf(Object value) {
		return value == null ? "null" : value.getClass().getSimpleName();
	}

	private static float round(float value) {
		return Math.round(value * 10.0F) / 10.0F;
	}

	/** 找出这次伤害对应的四把武器之一；投掷物必须是这个玩家自己扔的。 */
	private static class_1799 weaponOf(class_1282 source, class_1657 attacker) {
		if (source.method_5526() instanceof FissuredSpearEntity spear
				&& spear.method_24921() == attacker
				&& isFourWeapon(spear.getOriginalStack())) {
			return spear.getOriginalStack();
		}
		if (attacker != null) {
			if (isFourWeapon(attacker.method_6047())) {
				return attacker.method_6047();
			}
			if (isFourWeapon(attacker.method_6079())) {
				return attacker.method_6079();
			}
		}
		return class_1799.field_8037;
	}

	/**
	 * 复刻本体的灵异伤害公式：玩家面板灵异伤害 × 临时倍率 + 临时加值，
	 * 再叠加武器自带的灵异伤害加成/倍率。实际扣血/扣灵异由
	 * {@link PlayerEvents#handleSpiritDamage} 按本尊的灵异抗性结算。
	 */
	private static float spiritDamageOf(class_1799 stack, class_1657 attacker) {
		if (stack == null || stack.method_7960() || attacker == null
				|| !(stack.method_7909() instanceof SpiritWeapon weapon)) {
			return 0.0F;
		}
		class_2487 attrs = PlayerEvents.getSpiritAttributes(attacker);
		float panel = number(attrs, "spiritDamage", 0.0F);
		float temp = number(attrs, "tempSpiritDamage", 0.0F);
		float multiplier = number(attrs, "tempSpiritDamageMultiplier", 1.0F);
		float total = panel * multiplier + temp;
		float bonus = weapon.getSpiritDamageBonus();
		if (total <= 0.0F) {
			return bonus;
		}
		return bonus + total * weapon.getSpiritDamageMultiplier();
	}

	private static float number(class_2487 nbt, String key, float def) {
		if (nbt == null || !nbt.method_10545(key)) {
			return def;
		}
		byte type = nbt.method_10540(key);
		if (type == class_2520.field_33253) {
			return nbt.method_10550(key);
		}
		if (type == class_2520.field_33254) {
			return nbt.method_10537(key);
		}
		if (type == class_2520.field_33256) {
			return (float) nbt.method_10574(key);
		}
		return nbt.method_10583(key);
	}

	private static boolean isFourWeapon(class_1282 source, class_1657 attacker) {
		if (source.method_5526() instanceof FissuredSpearEntity spear) {
			// 必须是这个玩家自己投出的长枪，别人的/怪物扔的不算
			return spear.method_24921() == attacker && isFourWeapon(spear.getOriginalStack());
		}
		return attacker != null
				&& (isFourWeapon(attacker.method_6047()) || isFourWeapon(attacker.method_6079()));
	}

	private static boolean isFourWeapon(class_1799 stack) {
		if (stack == null || stack.method_7960()) {
			return false;
		}
		class_2960 id = class_7923.field_41178.method_10221(stack.method_7909());
		return "smfs".equals(id.method_12836()) && WEAPONS.contains(id.method_12832());
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	private static List<JsonObject> allEchoRecords() {
		List<JsonObject> result = new ArrayList<>();
		for (List<JsonObject> list : SoulBellState.summonsView().values()) {
			for (JsonObject record : list) {
				if ("echo".equals(kindOf(record))) {
					result.add(record);
				}
			}
		}
		return result;
	}

	private static JsonObject findRecord(UUID echoId) {
		if (echoId == null) {
			return null;
		}
		for (JsonObject record : allEchoRecords()) {
			if (echoId.toString().equals(str(record, "uuid"))) {
				return record;
			}
		}
		return null;
	}

	private static JsonObject enteredRecord(class_3222 player) {
		if (player == null) {
			return null;
		}
		String id = player.method_5667().toString();
		for (JsonObject record : allEchoRecords()) {
			if (id.equals(str(record, "target"))
					&& (bool(record, "entered") || bool(record, "pendingReturn"))) {
				return record;
			}
		}
		return null;
	}

	private static boolean isTarget(JsonObject record, class_3222 player) {
		return player != null && player.method_5667().toString().equals(str(record, "target"));
	}

	private static class_3222 targetPlayer(MinecraftServer server, JsonObject record) {
		if (server == null) {
			return null;
		}
		try {
			return server.method_3760().method_14602(UUID.fromString(str(record, "target")));
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static class_3218 worldOf(MinecraftServer server, String id) {
		if (server == null || id == null) {
			return null;
		}
		for (class_3218 world : server.method_3738()) {
			if (world.method_27983().method_29177().toString().equals(id)) {
				return world;
			}
		}
		return null;
	}

	private static String kindOf(JsonObject record) {
		return record != null && record.has("kind") ? record.get("kind").getAsString() : "";
	}

	private static UUID uuidOf(JsonObject record) {
		try {
			return record != null && record.has("uuid")
					? UUID.fromString(record.get("uuid").getAsString())
					: null;
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static String str(JsonObject record, String key) {
		try {
			return record != null && record.has(key) ? record.get(key).getAsString() : "";
		} catch (Throwable ignored) {
			return "";
		}
	}

	private static boolean bool(JsonObject record, String key) {
		try {
			return record != null && record.has(key) && record.get(key).getAsBoolean();
		} catch (Throwable ignored) {
			return false;
		}
	}

	private static long longOf(JsonObject record, String key) {
		try {
			return record != null && record.has(key) ? record.get(key).getAsLong() : 0L;
		} catch (Throwable ignored) {
			return 0L;
		}
	}

	private static double doubleOf(JsonObject record, String key) {
		try {
			return record != null && record.has(key) ? record.get(key).getAsDouble() : 0.0D;
		} catch (Throwable ignored) {
			return 0.0D;
		}
	}
}
