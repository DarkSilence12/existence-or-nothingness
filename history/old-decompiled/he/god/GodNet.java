package he.god;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.class_2338;
import net.minecraft.class_239;
import net.minecraft.class_2540;
import net.minecraft.class_2561;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3965;
import java.util.List;

/**
 * 虚无神的网络包：一条状态同步、一条信标列表、一条金色提示、一条意图。
 *
 * @author 长河
 * @license MIT
 */
public final class GodNet {

	public static final class_2960 S2C_SYNC = new class_2960(ExistenceOrNothingness.MOD_ID, "god_sync");
	public static final class_2960 S2C_BEACONS = new class_2960(ExistenceOrNothingness.MOD_ID, "god_beacons");
	public static final class_2960 S2C_TOAST = new class_2960(ExistenceOrNothingness.MOD_ID, "god_toast");
	public static final class_2960 S2C_ERASED = new class_2960(ExistenceOrNothingness.MOD_ID, "god_erased");
	public static final class_2960 C2S_ACTION = new class_2960(ExistenceOrNothingness.MOD_ID, "god_action");

	private GodNet() {
	}

	public static void init() {
		// 不能按「物理客户端」跳过：单人游戏里服务端和客户端在同一个 JVM，
		// EnvType 永远是 CLIENT，一加这个判断面板的按钮就全哑了。
		ServerPlayNetworking.registerGlobalReceiver(C2S_ACTION, (server, player, handler, buf, sender) -> {
			String action = buf.method_10800(64);
			int arg = buf.readInt();
			String text = buf.method_10800(256);
			server.execute(() -> handle(player, action, arg, text));
		});
	}

	private static void handle(class_3222 player, String action, int arg, String text) {
		if (!GodRoute.isGod(player)) {
			return;
		}
		switch (action) {
			case "toggle" -> {
				GodStore.toggle(arg);
				syncAll(player.method_5682());
			}
			case "domain" -> {
				he.god.domain.DomainState.setFullDimension(arg == 1);
				he.god.domain.DomainNet.broadcast(player.method_5682());
				syncAll(player.method_5682());
			}
			case "domain_switch" -> {
				boolean on = arg == 1;
				he.god.domain.DomainState.setEnabled(on);
				he.god.domain.DomainNet.broadcast(player.method_5682());
				syncAll(player.method_5682());
			}
			case "radius" -> {
				he.god.domain.DomainState.setRadius(arg);
				he.god.domain.DomainNet.broadcast(player.method_5682());
				syncAll(player.method_5682());
			}
			// 信标域默认半径（不影响随身域）
			case "beacon_radius_all" -> {
				he.god.domain.DomainState.setBeaconRadius(arg);
				he.god.domain.DomainNet.broadcast(player.method_5682());
				sendBeacons(player);
				syncAll(player.method_5682());
			}
			// 单座信标域的半径：arg = 半径，text = 信标 key
			case "beacon_radius" -> {
				if (GodStore.setPinnedRadius(text, arg)) {
					he.god.domain.DomainNet.broadcast(player.method_5682());
					sendBeacons(player);
				}
			}
			case "place_beacon" -> placeBeacon(player);
			case "pin" -> {
				GodStore.pin(text);
				sendBeacons(player);
				sync(player);
			}
			case "unpin" -> {
				GodStore.unpin(text);
				sendBeacons(player);
				sync(player);
			}
			case "beacons" -> sendBeacons(player);
			case "lost_self" -> GodPowers.startLostSelf(player);
			case "auto_fight" -> GodPowers.toggleAutoFight(player);
			case "erase" -> eraseByName(player, text);
			case "erased_list" -> sendErased(player);
			case "unerase" -> unerase(player, text);
			// 面板「抹除」页：世界抹除总开关 / 单条追溯开关
			case "sweep" -> {
				BlockErasure.setSweepOnLoad(arg == 1);
				player.method_7353(class_2561.method_43470(arg == 1
						? "世界抹除：开（新加载的区块也会清掉已抹方块）"
						: "世界抹除：关（只清点过的那一片）").method_27692(arg == 1
						? net.minecraft.class_124.field_1061 : net.minecraft.class_124.field_1060), true);
				sync(player);
				sendErased(player);
			}
			case "sweep_type" -> {
				boolean on = arg == 1;
				if (GodStore.setSweep(text, on)) {
					player.method_7353(class_2561.method_43470((on ? "开始追溯清理：" : "已停止追溯：") + text),
							true);
				}
				sync(player);
				sendErased(player);
			}
			case "declare" -> {
				GodStore.setDeclaration(text);
				sync(player);
			}
			default -> {
			}
		}
	}

	private static void placeBeacon(class_3222 player) {
		class_239 hit = player.method_5745(16.0, 0.0f, false);
		class_2338 pos = hit.method_17783() == class_239.class_240.field_1332
				? ((class_3965) hit).method_17777().method_10093(((class_3965) hit).method_17780())
				: player.method_24515().method_10086(2);
		class_3218 world = (class_3218) player.method_37908();
		if (GodBeacon.placeFull(world, pos)) {
			player.method_7353(class_2561.method_43471("msg.existence_or_nothingness.god.beacon_placed"), true);
			sendBeacons(player);
			sync(player);
		} else {
			player.method_7353(class_2561.method_43471("msg.existence_or_nothingness.god.beacon_blocked"), true);
		}
	}

	private static void eraseByName(class_3222 player, String name) {
		class_3222 target = player.method_5682() == null ? null
				: player.method_5682().method_3760().method_14566(name);
		if (target == null) {
			player.method_7353(class_2561.method_43471("msg.existence_or_nothingness.god.no_player"), true);
			return;
		}
		GodPowers.erasePlayer(target, player);
		syncAll(player.method_5682());
	}

	/**
	 * 从抹除名单里解封一条。
	 *
	 * <p>如果是厉鬼类型，主包那边的封锁也要一起放开 ——
	 * 否则「封锁界面」里还挂着，成就判定也会停留在已封锁。
	 */
	private static void unerase(class_3222 player, String key) {
		if (key == null || key.isEmpty() || !GodStore.unerase(key)) {
			player.method_7353(class_2561.method_43470("名单里没有这一条：" + key), true);
			sendErased(player);
			return;
		}
		try {
			if (!key.startsWith(GodStore.PLAYER_PREFIX)) {
				var type = net.minecraft.class_7923.field_41177.method_10223(new class_2960(key));
				if (type != null && com.xie.smfs.manager.AdvancementManager.isGhostEntityType(type)) {
					com.xie.smfs.api.GhostSpawnAPI.unlockGhostType(
							(net.minecraft.class_3218) player.method_37908(), type);
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 解除封锁时放开主包鬼类型失败：{}",
					ExistenceOrNothingness.MOD_ID, key, t);
		}
		player.method_7353(class_2561.method_43470("已解除封锁：" + key), true);
		sendErased(player);
		sync(player);
	}

	/** 把抹除名单整份推给客户端（面板「抹除」页用）；每条带上「是否正在追溯清理」。 */
	public static void sendErased(class_3222 player) {
		if (player == null) {
			return;
		}
		List<String> entries = GodStore.erasedEntries();
		class_2540 buf = PacketByteBufs.create();
		buf.writeInt(entries.size());
		for (String entry : entries) {
			buf.method_10788(entry, 160);
			buf.writeBoolean(GodStore.isSwept(entry));
		}
		ServerPlayNetworking.send(player, S2C_ERASED, buf);
	}

	public static void sync(class_3222 player) {
		if (player == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
		buf.writeInt(GodStore.stage());
		buf.writeLong(GodStore.remaining());
		buf.writeInt(GodStore.toggleMask());
		buf.writeBoolean(he.god.domain.DomainState.fullDimension());
		buf.writeInt(he.god.domain.DomainState.radius());
		// 信标域的默认半径（和随身域分开）
		buf.writeInt(he.god.domain.DomainState.beaconRadius());
		buf.method_10788(GodStore.declaration(), 64);
		buf.writeInt(GodStore.bound().size());
		buf.writeInt(GodStore.erasedList().size());
		buf.writeBoolean(GodRoute.isEnding());
		buf.method_10788(GodStore.god() == null ? "" : GodStore.god().toString(), 64);
		buf.writeBoolean(he.god.domain.DomainState.enabled());
		// 面板「抹除」页的「世界抹除」总开关状态
		buf.writeBoolean(BlockErasure.sweepOnLoad());
		// 「这一份状态的接收者本人是不是神」——客户端只拿这一位决定开不开放
		// 面板 / 轮盘 / HUD。以前客户端拿 stage 自己判，结果全服所有玩家都被当成神：
		// 别人按 K 被我们的按键拦截吞掉，开不了自己的鬼域；O / R 也直接弹神的面板。
		buf.writeBoolean(GodStore.isGod(player.method_5667()));
		ServerPlayNetworking.send(player, S2C_SYNC, buf);
	}

	public static void syncAll(net.minecraft.server.MinecraftServer server) {
		if (server == null) {
			return;
		}
		for (class_3222 player : server.method_3760().method_14571()) {
			sync(player);
		}
	}

	public static void sendBeacons(class_3222 player) {
		class_2540 buf = PacketByteBufs.create();
		List<String> keys = List.copyOf(GodStore.bound());
		buf.writeInt(keys.size());
		for (String key : keys) {
			buf.method_10788(key, 128);
			buf.writeBoolean(GodStore.isPinned(key));
			// 这一座自己的半径（没单独设过就是全局默认）
			buf.writeInt(GodStore.pinnedRadius(key, he.god.domain.DomainState.beaconRadius()));
		}
		ServerPlayNetworking.send(player, S2C_BEACONS, buf);
	}

	public static void toast(class_3222 player, String text) {
		class_2540 buf = PacketByteBufs.create();
		buf.method_10788(text, 256);
		ServerPlayNetworking.send(player, S2C_TOAST, buf);
	}

	public static void toastAll(net.minecraft.server.MinecraftServer server, String text) {
		if (server == null) {
			return;
		}
		for (class_3222 player : server.method_3760().method_14571()) {
			toast(player, text);
		}
	}
}

