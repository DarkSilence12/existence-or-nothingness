package he.anomaly;

import com.xie.smfs.item.PhotoItem;
import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellEnergy;
import he.entity.EchoEntity;
import he.skill.WuwoRealm;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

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
	private static ActionResult onUseEntity(PlayerEntity player, World world, Hand hand,
											Entity entity, EntityHitResult hit) {
		if (world.isClient() || !(player instanceof ServerPlayerEntity rescuer)) {
			return ActionResult.PASS;
		}
		if (!(entity instanceof EchoEntity echo)) {
			return ActionResult.PASS;
		}
		// 记忆回放体（本体影子）不是无我之境的救援虚影：右键不得开门 / discard
		if (he.entity.EchoEntity.isMemoryReplay(echo)) {
			return ActionResult.PASS;
		}
		UUID target = echo.getTargetUuid();
		if (target == null || WuwoRealm.lostOf(target) == null) {
			return ActionResult.PASS;
		}
		return tryOpen(rescuer, echo, target) ? ActionResult.SUCCESS : ActionResult.FAIL;
	}

	private static boolean tryOpen(ServerPlayerEntity rescuer, EchoEntity echo, UUID targetUuid) {
		WuwoRealm.Lost lost = WuwoRealm.lostOf(targetUuid);
		if (lost == null) {
			return false;
		}
		ItemStack main = rescuer.getMainHandStack();
		if (!(main.getItem() instanceof he.item.SoulBellItem)) {
			return false;
		}
		ItemStack off = rescuer.getOffHandStack();
		if (!PhotoItem.isNamedPhoto(off)) {
			rescuer.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_need_photo"), true);
			return false;
		}
		String name = off.getName().getString().replaceAll("§.", "").trim();
		String lostName = lost.name == null ? null : lost.name.replaceAll("§.", "").trim();
		if (lostName == null || !lostName.equalsIgnoreCase(name)) {
			rescuer.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_wrong_photo"), true);
			return false;
		}
		// 先把目标玩家和维度都确认存在，再扣能量；
		// 否则目标离线 / 维度缺失时会白扣 10 点铃能量。
		ServerPlayerEntity anomaly = rescuer.getServer() == null ? null
				: rescuer.getServer().getPlayerManager().getPlayer(targetUuid);
		ServerWorld realm = rescuer.getServer() == null ? null
				: rescuer.getServer().getWorld(WuwoRealm.REALM);
		if (realm == null || anomaly == null) {
			rescuer.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.realm_missing"), true);
			return false;
		}
		if (!BellEnergy.consume(main, ENERGY_COST)) {
			rescuer.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_no_energy",
					ENERGY_COST), true);
			return false;
		}
		// 门开：铺一条 1024 格的桥，异类站西端、活人站东端，中间全空
		BlockPos echoPos = echo.getBlockPos();
		SESSIONS.put(targetUuid, new Session(rescuer.getUuid(), lost, echoPos, WINDOW_TICKS));
		echo.discard();
		WuwoRealm.buildBridge(realm);
		anomaly.teleport(realm, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				-90.0f, 0.0f);
		rescuer.teleport(realm,
				WuwoRealm.RESCUE_DISTANCE + 0.5, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				90.0f, 0.0f);
		anomaly.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_open",
				rescuer.getName().getString(), (int) DOOR_OFFSET), false);
		rescuer.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_enter"), false);
		realm.playSound(null, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				net.minecraft.sound.SoundEvents.BLOCK_BELL_USE,
				net.minecraft.sound.SoundCategory.PLAYERS, 1.5f, 0.6f);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 为 {} 打开了无我之境的门（{} 格桥 / 5 分钟）",
				ExistenceOrNothingness.MOD_ID, rescuer.getName().getString(), lost.name,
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
			ServerPlayerEntity anomaly = server.getPlayerManager().getPlayer(entry.getKey());
			ServerPlayerEntity rescuer = server.getPlayerManager().getPlayer(session.rescuer);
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
					anomaly.sendMessage(Text.translatable(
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
			if (rescuer.getWorld() == anomaly.getWorld()
					&& rescuer.squaredDistanceTo(anomaly) <= MEET_RADIUS * MEET_RADIUS) {
				iterator.remove();
				closeGateQuietly(server);
				WuwoRealm.bringBack(anomaly);
				// 失败过一次的救援者会留在维度里；这次成功，把里面所有活人一起带出去
				int taken = takeEveryoneOut(server, session.lost, anomaly, rescuer);
				anomaly.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.meet"), false);
				rescuer.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.meet_other",
						anomaly.getName().getString()), false);
				ExistenceOrNothingness.LOGGER.info("[{}] {} 把 {} 带出了无我之境（另外带出 {} 名活人）",
						ExistenceOrNothingness.MOD_ID, rescuer.getName().getString(),
						anomaly.getName().getString(), taken);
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
									   ServerPlayerEntity anomaly, ServerPlayerEntity rescuer) {
		if (server == null || lost == null) {
			return 0;
		}
		ServerWorld spotWorld = server.getWorld(lost.dimension);
		ServerWorld realm = server.getWorld(WuwoRealm.REALM);
		if (spotWorld == null || realm == null) {
			return 0;
		}
		int taken = 0;
		// 传送会把玩家从维度的玩家列表里拿掉，先拷一份再遍历
		for (ServerPlayerEntity other : new ArrayList<>(realm.getPlayers())) {
			if (other == null || other == anomaly || WuwoRealm.isLost(other)) {
				continue;
			}
			// 黄金角螺旋，半径压在 0.35~0.55：死档点是本人站过的位置，同一格肯定能站
			double angle = taken * 2.399963229728653;
			double radius = 0.35 + 0.05 * Math.min(taken, 4);
			other.teleport(spotWorld,
					lost.x + 0.5 + Math.cos(angle) * radius,
					lost.y + 1.0,
					lost.z + 0.5 + Math.sin(angle) * radius,
					other.getYaw(), other.getPitch());
			if (other != rescuer) {
				other.sendMessage(Text.translatable(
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
										 ServerPlayerEntity anomaly, ServerPlayerEntity rescuer) {
		ServerWorld realm = server.getWorld(WuwoRealm.REALM);
		if (realm == null) {
			return;
		}
		// 铃门：活人带铃（背包里就行）到门前开；异类是这里的主人，走到门前门自己让开
		boolean rescuerAtGate = rescuer.getWorld() == realm
				&& WuwoRealm.nearGate(rescuer.getX(), rescuer.getZ());
		boolean anomalyAtGate = anomaly.getWorld() == realm
				&& WuwoRealm.nearGate(anomaly.getX(), anomaly.getZ());
		if (session.ticks % 10 == 0 && (rescuerAtGate || anomalyAtGate)) {
			boolean allowed = anomalyAtGate || hasBell(rescuer);
			if (allowed) {
				if (session.gateOpenTicks <= 0) {
					WuwoRealm.openGate(realm);
					if (rescuerAtGate) {
						rescuer.sendMessage(Text.translatable(
								"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.gate_open"), false);
					}
					realm.playSound(null, WuwoRealm.GATE_X + 0.5, WuwoRealm.SPAWN_Y + 1.0, 0.5,
							he.registry.ModSounds.RITUAL_BELL,
							net.minecraft.sound.SoundCategory.PLAYERS, 1.2f, 0.7f);
				}
				session.gateOpenTicks = WuwoRealm.GATE_OPEN_TICKS;
			} else if (rescuerAtGate && session.ticks % 40 == 0) {
				rescuer.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.gate_need_bell"), true);
			}
		}
		if (session.gateOpenTicks > 0) {
			session.gateOpenTicks--;
			if (session.gateOpenTicks == 0) {
				WuwoRealm.closeGate(realm);
				rescuer.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.gate_closed"), true);
			}
		}
		// 迷雾
		if (session.ticks % 20 == 0 && rescuer.getWorld() == realm
				&& WuwoRealm.inMist(rescuer.getX())) {
			rescuer.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(
					net.minecraft.entity.effect.StatusEffects.DARKNESS,
					120, 0, false, false, false));
			rescuer.addStatusEffect(new net.minecraft.entity.effect.StatusEffectInstance(
					net.minecraft.entity.effect.StatusEffects.SLOWNESS,
					80, 0, false, false, false));
			realm.playSound(null, rescuer.getX(), rescuer.getY(), rescuer.getZ(),
					net.minecraft.sound.SoundEvents.ENTITY_WARDEN_LISTENING,
					net.minecraft.sound.SoundCategory.AMBIENT, 0.5f, 0.5f);
		}
	}

	private static boolean hasBell(ServerPlayerEntity player) {
		if (player.getMainHandStack().getItem() instanceof he.item.SoulBellItem
				|| player.getOffHandStack().getItem() instanceof he.item.SoulBellItem) {
			return true;
		}
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			if (inventory.getStack(i).getItem() instanceof he.item.SoulBellItem) {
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
							 ServerPlayerEntity anomaly, ServerPlayerEntity rescuer) {
		closeGateQuietly(server);
		restoreEcho(server, anomalyUuid, anomaly);
		if (rescuer != null) {
			rescuer.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_closed_self"), false);
		}
		if (anomaly != null) {
			anomaly.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.door_closed"), false);
		}
	}

	/** 在死档点重新放一只虚影；本人离线也能放（只是没有装备外观）。 */
	private static void restoreEcho(MinecraftServer server, UUID anomalyUuid,
									ServerPlayerEntity anomaly) {
		if (server == null || anomalyUuid == null) {
			return;
		}
		WuwoRealm.Lost lost = WuwoRealm.lostOf(anomalyUuid);
		if (lost == null) {
			return;
		}
		ServerWorld world = server.getWorld(lost.dimension);
		if (world == null) {
			return;
		}
		he.entity.EchoEntity echo = WuwoRealm.spawnEchoFor(world, anomalyUuid, lost.name, anomaly,
				new BlockPos(lost.x, lost.y, lost.z));
		if (echo == null) {
			return;
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 救援失败，{} 的虚影已放回死档点（{} {} {}）",
				ExistenceOrNothingness.MOD_ID, lost.name, lost.x, lost.y, lost.z);
		if (anomaly != null) {
			anomaly.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.echo_returned"), false);
		}
	}

	/** 会话结束时把门关回去（没人走也不要留一道开着的门）。 */
	private static void closeGateQuietly(MinecraftServer server) {
		ServerWorld realm = server.getWorld(WuwoRealm.REALM);
		if (realm != null) {
			WuwoRealm.closeGate(realm);
		}
	}

	/** 把桥点亮（只发给指定的那一个人）。 */
	private static void lightBridge(ServerPlayerEntity viewer) {
		if (!(viewer.getWorld() instanceof ServerWorld world)
				|| !WuwoRealm.REALM.equals(world.getRegistryKey())) {
			return;
		}
		for (int x = 0; x <= WuwoRealm.RESCUE_DISTANCE; x += 8) {
			world.spawnParticles(viewer, net.minecraft.particle.ParticleTypes.END_ROD, true,
					x + 0.5, WuwoRealm.SPAWN_Y + 0.15, WuwoRealm.SPAWN_Z,
					1, 0.0, 0.0, 0.0, 0.0);
		}
	}

	/** 给异类标一下对岸活人的位置。 */
	private static void lightBeacon(ServerPlayerEntity rescuer, ServerPlayerEntity viewer) {
		if (!(viewer.getWorld() instanceof ServerWorld world)
				|| rescuer.getWorld() != world) {
			return;
		}
		world.spawnParticles(viewer, net.minecraft.particle.ParticleTypes.SOUL_FIRE_FLAME, true,
				rescuer.getX(), rescuer.getY() + 1.0, rescuer.getZ(),
				6, 0.3, 0.8, 0.3, 0.01);
	}

	/** 一声铃；pitch 越往后越沉。 */
	private static void toll(ServerPlayerEntity listener, int index) {
		if (!(listener.getWorld() instanceof ServerWorld world)) {
			return;
		}
		float pitch = 1.3f - 0.12f * (5 - Math.max(1, index));
		world.playSound(null, listener.getX(), listener.getY(), listener.getZ(),
				he.registry.ModSounds.RITUAL_BELL, net.minecraft.sound.SoundCategory.PLAYERS,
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
		final BlockPos echoPos;
		int ticks;
		/** 铃还要响多久；响完之前异类看不见桥。 */
		int ringTicks = RING_TICKS;
		/** 铃门还剩多久自动关（0 = 关着）。 */
		int gateOpenTicks;

		Session(UUID rescuer, WuwoRealm.Lost lost, BlockPos echoPos, int ticks) {
			this.rescuer = rescuer;
			this.lost = lost;
			this.echoPos = echoPos;
			this.ticks = ticks;
		}
	}
}
