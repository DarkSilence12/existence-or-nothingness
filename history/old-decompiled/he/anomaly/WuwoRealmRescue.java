package he.anomaly;

import com.xie.smfs.item.PhotoItem;
import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellEnergy;
import he.entity.EchoEntity;
import he.skill.WuwoRealm;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.class_1268;
import net.minecraft.class_1269;
import net.minecraft.class_1297;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1937;
import net.minecraft.class_2338;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3966;
import net.minecraft.server.MinecraftServer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 唤回虚无异类：铃 + 写着名字的照片 → 门开 5 分钟 → 双方互相奔赴。
 *
 * <h2>流程</h2>
 * <ol>
 *   <li>异类丢自我后，死档点留下一个虚影；</li>
 *   <li>手持铃 + 副手拿着写着异类名字的灵异照片，右键虚影：开一道门，
 *       消耗 <b>10 点铃魂</b>，活人被拉进无我之境、落在离异类 8 格的位置；</li>
 *   <li>维度里的异类收到提示，双方互相走；<b>3 格内</b>算汇合；</li>
 *   <li>汇合后两人一起被送回死档点，异类自我值回满；</li>
 *   <li>5 分钟没汇合 → 门关，活人留在无我之境（也成了等救援的人）。</li>
 * </ol>
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoRealmRescue {

	/** 5 分钟窗口。 */
	public static final int WINDOW_TICKS = 6000;

	/** 铃响：5 声，每 20 tick 一声；响完异类才看得见桥。 */
	public static final int RING_TICKS = 100;
	private static final int RING_INTERVAL = 20;

	/** 汇合距离（格）。 */
	public static final double MEET_RADIUS = 3.0;

	/** 进门消耗的铃魂。 */
	public static final int ENERGY_COST = 10;

	/** 活人被拉进去后，与异类相隔的距离。 */
	private static final double DOOR_OFFSET = WuwoRealm.RESCUE_DISTANCE;

	/** 会话：key = 异类 uuid。 */
	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	private WuwoRealmRescue() {
	}

	public static void init() {
		UseEntityCallback.EVENT.register(WuwoRealmRescue::onUseEntity);
		ServerTickEvents.END_SERVER_TICK.register(WuwoRealmRescue::tick);
		ExistenceOrNothingness.LOGGER.info("[{}] 无我之境唤回流程已挂载（5 分钟 / 互相奔赴）",
				ExistenceOrNothingness.MOD_ID);
	}

	/** 右键虚影。 */
	private static class_1269 onUseEntity(class_1657 player, class_1937 world, class_1268 hand,
											class_1297 entity, class_3966 hit) {
		if (world.method_8608() || !(player instanceof class_3222 rescuer)) {
			return class_1269.field_5811;
		}
		if (!(entity instanceof EchoEntity echo)) {
			return class_1269.field_5811;
		}
		UUID target = echo.getTargetUuid();
		if (target == null || WuwoRealm.lostOf(target) == null) {
			return class_1269.field_5811;
		}
		return tryOpen(rescuer, echo, target) ? class_1269.field_5812 : class_1269.field_5814;
	}

	private static boolean tryOpen(class_3222 rescuer, EchoEntity echo, UUID targetUuid) {
		WuwoRealm.Lost lost = WuwoRealm.lostOf(targetUuid);
		if (lost == null) {
			return false;
		}
		class_1799 main = rescuer.method_6047();
		if (!(main.method_7909() instanceof he.item.SoulBellItem)) {
			return false;
		}
		class_1799 off = rescuer.method_6079();
		if (!PhotoItem.isNamedPhoto(off)) {
			rescuer.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_need_photo"), true);
			return false;
		}
		String name = off.method_7964().getString().replaceAll("§.", "").trim();
		if (!lost.name.equals(name)) {
			rescuer.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_wrong_photo"), true);
			return false;
		}
		if (!BellEnergy.consume(main, ENERGY_COST)) {
			rescuer.method_7353(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_no_energy",
					ENERGY_COST), true);
			return false;
		}
		class_3222 anomaly = rescuer.method_5682() == null ? null
				: rescuer.method_5682().method_3760().method_14602(targetUuid);
		class_3218 realm = rescuer.method_5682() == null ? null
				: rescuer.method_5682().method_3847(WuwoRealm.REALM);
		if (realm == null || anomaly == null) {
			rescuer.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.realm_missing"), true);
			return false;
		}
		// 门开：铺一条 1024 格的桥，异类站西端、活人站东端，中间全空
		class_2338 echoPos = echo.method_24515();
		SESSIONS.put(targetUuid, new Session(rescuer.method_5667(), lost, echoPos, WINDOW_TICKS));
		echo.method_31472();
		WuwoRealm.buildBridge(realm);
		anomaly.method_14251(realm, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				-90.0f, 0.0f);
		rescuer.method_14251(realm,
				WuwoRealm.RESCUE_DISTANCE + 0.5, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				90.0f, 0.0f);
		anomaly.method_7353(class_2561.method_43469(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_open",
				rescuer.method_5477().getString(), (int) DOOR_OFFSET), false);
		rescuer.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_enter"), false);
		realm.method_43128(null, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				net.minecraft.class_3417.field_17265,
				net.minecraft.class_3419.field_15248, 1.5f, 0.6f);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 为 {} 打开了无我之境的门（{} 格桥 / 5 分钟）",
				ExistenceOrNothingness.MOD_ID, rescuer.method_5477().getString(), lost.name,
				(int) DOOR_OFFSET);
		return true;
	}

	private static void tick(MinecraftServer server) {
		if (SESSIONS.isEmpty()) {
			return;
		}
		var iterator = SESSIONS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Session> entry = iterator.next();
			Session session = entry.getValue();
			class_3222 anomaly = server.method_3760().method_14602(entry.getKey());
			class_3222 rescuer = server.method_3760().method_14602(session.rescuer);
			if (anomaly == null || rescuer == null) {
				// 有一方下线：这一趟算失败，虚影放回死档点，别人还能再开一次门。
				// （原来这里是 continue，会话会永远卡在 SESSIONS 里，门也一直开着。）
				iterator.remove();
				fail(server, entry.getKey(), anomaly, rescuer);
				continue;
			}

			// 铃响：5 声；响完之前异类看不见桥，活人一进来就能看见
			if (session.ringTicks > 0) {
				session.ringTicks--;
				if (session.ringTicks % RING_INTERVAL == 0) {
					toll(anomaly, session.ringTicks / RING_INTERVAL);
				}
				if (session.ringTicks == 0) {
					anomaly.method_7353(class_2561.method_43471(
							"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.bridge_lit"), false);
				}
			}
			// 桥的发光：活人从进门起就能看见；异类响完才看得见
			if (session.ticks % 10 == 0) {
				lightBridge(rescuer);
				if (session.ringTicks <= 0) {
					lightBridge(anomaly);
					// 给异类一个对岸的定位光
					lightBeacon(rescuer, anomaly);
				}
			}

			// 铃门 + 迷雾：都是冲着活人来的阻拦
			driveGateAndMist(server, session, anomaly, rescuer);

			// 救援者不是「流放」玩家，WuwoRealm#contain 不会管他；
			// 桥上有断口，掉下去必须由这里兜底拉回检查点。
			WuwoRealm.ensureSafe(rescuer);

			if (session.ticks-- <= 0) {
				iterator.remove();
				fail(server, entry.getKey(), anomaly, rescuer);
				continue;
			}
			// 双方互相奔赴：3 格内算汇合
			if (rescuer.method_37908() == anomaly.method_37908()
					&& rescuer.method_5858(anomaly) <= MEET_RADIUS * MEET_RADIUS) {
				iterator.remove();
				closeGateQuietly(server);
				WuwoRealm.bringBack(anomaly);
				// 失败过一次的救援者会留在维度里；这次成功，把里面所有活人一起带出去
				int taken = takeEveryoneOut(server, session.lost, anomaly, rescuer);
				anomaly.method_7353(class_2561.method_43471(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.meet"), false);
				rescuer.method_7353(class_2561.method_43469(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.meet_other",
						anomaly.method_5477().getString()), false);
				ExistenceOrNothingness.LOGGER.info("[{}] {} 把 {} 带出了无我之境（另外带出 {} 名活人）",
						ExistenceOrNothingness.MOD_ID, rescuer.method_5477().getString(),
						anomaly.method_5477().getString(), taken);
			}
		}
	}

	/**
	 * 成功救援时把无我之境里的活人一起带出去。
	 *
	 * <p>以前只传送救援者本人；如果上一次救援失败、救援者被留在维度里，
	 * 下一次成功时他就出不来了。现在所有「不是失踪者」的玩家都送回死档点：
	 * <ul>
	 *   <li>仍在等自己救援的失踪者（{@link WuwoRealm#isLost}）不动——他们有各自的死档点；</li>
	 *   <li>落点围在异类身边 1 格以内（同一格空气里小范围散开），
	 *       不会因为传到隔壁方块而卡进墙里；</li>
	 *   <li>当前救援者额外收到的是「你把 X 带出去了」，其他人收另一条提示。</li>
	 * </ul>
	 *
	 * @return 除异类以外带出去的人数
	 */
	private static int takeEveryoneOut(MinecraftServer server, WuwoRealm.Lost lost,
									   class_3222 anomaly, class_3222 rescuer) {
		if (server == null || lost == null) {
			return 0;
		}
		class_3218 spotWorld = server.method_3847(lost.dimension);
		class_3218 realm = server.method_3847(WuwoRealm.REALM);
		if (spotWorld == null || realm == null) {
			return 0;
		}
		int taken = 0;
		// 传送会把玩家从维度的玩家列表里拿掉，先拷一份再遍历
		for (class_3222 other : new ArrayList<>(realm.method_18456())) {
			if (other == null || other == anomaly || WuwoRealm.isLost(other)) {
				continue;
			}
			// 黄金角螺旋，半径压在 0.35~0.55：死档点是本人站过的位置，同一格肯定能站
			double angle = taken * 2.399963229728653;
			double radius = 0.35 + 0.05 * Math.min(taken, 4);
			other.method_14251(spotWorld,
					lost.x + 0.5 + Math.cos(angle) * radius,
					lost.y + 1.0,
					lost.z + 0.5 + Math.sin(angle) * radius,
					other.method_36454(), other.method_36455());
			if (other != rescuer) {
				other.method_7353(class_2561.method_43471(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.taken_out"), false);
			}
			taken++;
		}
		return taken;
	}

	/**
	 * 铃门与迷雾。
	 *
	 * <p>铃门只拦活人：救援者带铃走到门前 4 格内，门响一声并开
	 * {@link WuwoRealm#GATE_OPEN_TICKS} tick；门开期间只要人还在门口就一直续。
	 * 没带铃（理论上不会，开门就要铃）只提示，不开。
	 *
	 * <p>迷雾段里每 20 tick 挂一次黑暗 + 缓慢，逼人靠铃光找方向。
	 */
	private static void driveGateAndMist(MinecraftServer server, Session session,
										 class_3222 anomaly, class_3222 rescuer) {
		class_3218 realm = server.method_3847(WuwoRealm.REALM);
		if (realm == null) {
			return;
		}
		// 铃门：活人带铃（背包里就行）到门前开；异类是这里的主人，走到门前门自己让开
		boolean rescuerAtGate = rescuer.method_37908() == realm
				&& WuwoRealm.nearGate(rescuer.method_23317(), rescuer.method_23321());
		boolean anomalyAtGate = anomaly.method_37908() == realm
				&& WuwoRealm.nearGate(anomaly.method_23317(), anomaly.method_23321());
		if (session.ticks % 10 == 0 && (rescuerAtGate || anomalyAtGate)) {
			boolean allowed = anomalyAtGate || hasBell(rescuer);
			if (allowed) {
				if (session.gateOpenTicks <= 0) {
					WuwoRealm.openGate(realm);
					if (rescuerAtGate) {
						rescuer.method_7353(class_2561.method_43471(
								"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.gate_open"), false);
					}
					realm.method_43128(null, WuwoRealm.GATE_X + 0.5, WuwoRealm.SPAWN_Y + 1.0, 0.5,
							he.registry.ModSounds.RITUAL_BELL,
							net.minecraft.class_3419.field_15248, 1.2f, 0.7f);
				}
				session.gateOpenTicks = WuwoRealm.GATE_OPEN_TICKS;
			} else if (rescuerAtGate && session.ticks % 40 == 0) {
				rescuer.method_7353(class_2561.method_43471(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.gate_need_bell"), true);
			}
		}
		if (session.gateOpenTicks > 0) {
			session.gateOpenTicks--;
			if (session.gateOpenTicks == 0) {
				WuwoRealm.closeGate(realm);
				rescuer.method_7353(class_2561.method_43471(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.gate_closed"), true);
			}
		}
		// 迷雾
		if (session.ticks % 20 == 0 && rescuer.method_37908() == realm
				&& WuwoRealm.inMist(rescuer.method_23317())) {
			rescuer.method_6092(new net.minecraft.class_1293(
					net.minecraft.class_1294.field_38092,
					120, 0, false, false, false));
			rescuer.method_6092(new net.minecraft.class_1293(
					net.minecraft.class_1294.field_5909,
					80, 0, false, false, false));
			realm.method_43128(null, rescuer.method_23317(), rescuer.method_23318(), rescuer.method_23321(),
					net.minecraft.class_3417.field_38070,
					net.minecraft.class_3419.field_15256, 0.5f, 0.5f);
		}
	}

	private static boolean hasBell(class_3222 player) {
		if (player.method_6047().method_7909() instanceof he.item.SoulBellItem
				|| player.method_6079().method_7909() instanceof he.item.SoulBellItem) {
			return true;
		}
		var inventory = player.method_31548();
		for (int i = 0; i < inventory.method_5439(); i++) {
			if (inventory.method_5438(i).method_7909() instanceof he.item.SoulBellItem) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 一趟救援失败（5 分钟到点 / 有一方下线）：关门、通知还在线的人，
	 * 并把虚影<b>放回死档点</b>。
	 *
	 * <p>放回去之后，照片追踪会重新指向它，别人（或者同一个人）还能再开一次门；
	 * 如果这期间目标已经被别的途径救回去了（{@code WuwoRealm.Lost} 没了），就不放。
	 */
	private static void fail(MinecraftServer server, UUID anomalyUuid,
							 class_3222 anomaly, class_3222 rescuer) {
		closeGateQuietly(server);
		restoreEcho(server, anomalyUuid, anomaly);
		if (rescuer != null) {
			rescuer.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_closed_self"), false);
		}
		if (anomaly != null) {
			anomaly.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_closed"), false);
		}
	}

	/** 在死档点重新放一只虚影；本人离线也能放（只是没有装备外观）。 */
	private static void restoreEcho(MinecraftServer server, UUID anomalyUuid,
									class_3222 anomaly) {
		if (server == null || anomalyUuid == null) {
			return;
		}
		WuwoRealm.Lost lost = WuwoRealm.lostOf(anomalyUuid);
		if (lost == null) {
			return;
		}
		class_3218 world = server.method_3847(lost.dimension);
		if (world == null) {
			return;
		}
		he.entity.EchoEntity echo = WuwoRealm.spawnEchoFor(world, anomalyUuid, lost.name, anomaly,
				new class_2338(lost.x, lost.y, lost.z));
		if (echo == null) {
			return;
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 救援失败，{} 的虚影已放回死档点（{} {} {}）",
				ExistenceOrNothingness.MOD_ID, lost.name, lost.x, lost.y, lost.z);
		if (anomaly != null) {
			anomaly.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.echo_returned"), false);
		}
	}

	/** 会话结束时把门关回去（没人走也不要留一道开着的门）。 */
	private static void closeGateQuietly(MinecraftServer server) {
		class_3218 realm = server.method_3847(WuwoRealm.REALM);
		if (realm != null) {
			WuwoRealm.closeGate(realm);
		}
	}

	/** 把桥点亮（只发给指定的那一个人）。 */
	private static void lightBridge(class_3222 viewer) {
		if (!(viewer.method_37908() instanceof class_3218 world)
				|| !WuwoRealm.REALM.equals(world.method_27983())) {
			return;
		}
		for (int x = 0; x <= WuwoRealm.RESCUE_DISTANCE; x += 8) {
			world.method_14166(viewer, net.minecraft.class_2398.field_11207, true,
					x + 0.5, WuwoRealm.SPAWN_Y + 0.15, WuwoRealm.SPAWN_Z,
					1, 0.0, 0.0, 0.0, 0.0);
		}
	}

	/** 给异类标一下对岸活人的位置。 */
	private static void lightBeacon(class_3222 rescuer, class_3222 viewer) {
		if (!(viewer.method_37908() instanceof class_3218 world)
				|| rescuer.method_37908() != world) {
			return;
		}
		world.method_14166(viewer, net.minecraft.class_2398.field_22246, true,
				rescuer.method_23317(), rescuer.method_23318() + 1.0, rescuer.method_23321(),
				6, 0.3, 0.8, 0.3, 0.01);
	}

	/** 一声铃；pitch 越往后越沉。 */
	private static void toll(class_3222 listener, int index) {
		if (!(listener.method_37908() instanceof class_3218 world)) {
			return;
		}
		float pitch = 1.3f - 0.12f * (5 - Math.max(1, index));
		world.method_43128(null, listener.method_23317(), listener.method_23318(), listener.method_23321(),
				he.registry.ModSounds.RITUAL_BELL, net.minecraft.class_3419.field_15248,
				1.2f, pitch);
	}

	public static boolean isOpening(UUID anomaly) {
		return anomaly != null && SESSIONS.containsKey(anomaly);
	}

	public static void clear() {
		SESSIONS.clear();
	}

	private static final class Session {
		final UUID rescuer;
		final WuwoRealm.Lost lost;
		final class_2338 echoPos;
		int ticks;
		/** 铃还要响多久；响完之前异类看不见桥。 */
		int ringTicks = RING_TICKS;
		/** 铃门还剩多久自动关（0 = 关着）。 */
		int gateOpenTicks;

		Session(UUID rescuer, WuwoRealm.Lost lost, class_2338 echoPos, int ticks) {
			this.rescuer = rescuer;
			this.lost = lost;
			this.echoPos = echoPos;
			this.ticks = ticks;
		}
	}
}
