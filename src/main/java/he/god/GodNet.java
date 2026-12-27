package he.god;

import com.mojang.authlib.GameProfile;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 虚无神的网络包：一条状态同步、一条信标列表、一条金色提示、一条意图。
 *
 * @author 长河
 * @license MIT
 */
public final class GodNet {

	public static final Identifier S2C_SYNC = new Identifier(ExistenceOrNothingness.MOD_ID, "god_sync");
	public static final Identifier S2C_BEACONS = new Identifier(ExistenceOrNothingness.MOD_ID, "god_beacons");
	public static final Identifier S2C_TOAST = new Identifier(ExistenceOrNothingness.MOD_ID, "god_toast");
	public static final Identifier S2C_ERASED = new Identifier(ExistenceOrNothingness.MOD_ID, "god_erased");
	/** 白名单整份同步：玩家 UUID+名字、鬼类型 ID 字符串（面板「白名单」页用）。 */
	public static final Identifier S2C_WHITELIST = new Identifier(ExistenceOrNothingness.MOD_ID, "god_whitelist");
	/** 聊天栏「面板」：服务端确认是虚无神后，让客户端直接打开神谕面板。 */
	public static final Identifier S2C_OPEN_PANEL = new Identifier(
			ExistenceOrNothingness.MOD_ID, "god_open_panel");
	public static final Identifier C2S_ACTION = new Identifier(ExistenceOrNothingness.MOD_ID, "god_action");

	private GodNet() {
	}

	public static void init() {
		// 不能按「物理客户端」跳过：单人游戏里服务端和客户端在同一个 JVM，
		// EnvType 永远是 CLIENT，一加这个判断面板的按钮就全哑了。
		ServerPlayNetworking.registerGlobalReceiver(C2S_ACTION, (server, player, handler, buf, sender) -> {
			// 长度守卫：本包固定 String(64) + int + String(256)。截断 / 超长 / 伪造包在
			// 网络线程直接丢弃，不切主线程，避免 readString/readInt 越界抛异常
			// （对齐 ModNetworking 各 C2S 接收器的 isReadable 守卫；变长字符串的
			// 字节数由长度前缀决定，isReadable 无法预先算准，故再用 try/catch 兜底）。
			if (!buf.isReadable()) {
				return;
			}
			final String action;
			final int arg;
			final String text;
			try {
				action = buf.readString(64);
				if (!buf.isReadable(4)) {
					return;
				}
				arg = buf.readInt();
				text = buf.readString(256);
			} catch (RuntimeException malformed) {
				return;
			}
			server.execute(() -> handle(player, action, arg, text));
		});
	}

	private static void handle(ServerPlayerEntity player, String action, int arg, String text) {
		if (!GodRoute.isGod(player)) {
			return;
		}
		switch (action) {
			case "toggle" -> {
				GodStore.toggle(arg);
				syncAll(player.getServer());
			}
			case "domain" -> {
				he.god.domain.DomainState.setFullDimension(arg == 1);
				he.god.domain.DomainNet.broadcast(player.getServer());
				syncAll(player.getServer());
			}
			case "domain_switch" -> {
				boolean on = arg == 1;
				he.god.domain.DomainState.setEnabled(on);
				he.god.domain.DomainNet.broadcast(player.getServer());
				syncAll(player.getServer());
			}
			case "radius" -> {
				he.god.domain.DomainState.setRadius(arg);
				he.god.domain.DomainNet.broadcast(player.getServer());
				syncAll(player.getServer());
			}
			// 信标域默认半径（不影响随身域）
			case "beacon_radius_all" -> {
				he.god.domain.DomainState.setBeaconRadius(arg);
				he.god.domain.DomainNet.broadcast(player.getServer());
				sendBeacons(player);
				syncAll(player.getServer());
			}
			// 单座信标域的半径：arg = 半径，text = 信标 key
			case "beacon_radius" -> {
				if (GodStore.setPinnedRadius(text, arg)) {
					he.god.domain.DomainNet.broadcast(player.getServer());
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
			case "auto_speed" -> {
				GodStore.setAutoFightInterval(arg);
				syncAll(player.getServer());
			}
			case "erase" -> eraseByName(player, text);
			case "erased_list" -> sendErased(player);
			case "unerase" -> unerase(player, text);
			// 面板「白名单」页：打开时拉一次整份名单；增删后服务端回发整份名单
			case "whitelist_list" -> sendWhitelist(player);
			case "whitelist_player_add" -> whitelistPlayerAdd(player, text);
			case "whitelist_player_remove" -> whitelistPlayerRemove(player, text);
			case "whitelist_ghost_add" -> whitelistGhostAdd(player, text);
			case "whitelist_ghost_remove" -> whitelistGhostRemove(player, text);
			// 面板「抹除」页：世界抹除总开关 / 单条追溯开关
			case "sweep" -> {
				// 总开关打开时：清空旧游标并主动把当前已加载区块入队重扫（不是只翻标志位）
				BlockErasure.setSweepOnLoad(arg == 1, player.getServer());
				player.sendMessage(Text.literal(arg == 1
						? "世界抹除：开（新加载的区块也会清掉已抹方块）"
						: "世界抹除：关（只清点过的那一片）").formatted(arg == 1
						? net.minecraft.util.Formatting.RED : net.minecraft.util.Formatting.GREEN), true);
				sync(player);
				sendErased(player);
			}
			case "sweep_type" -> {
				boolean on = arg == 1;
				if (GodStore.setSweep(text, on)) {
					// 名单变化：旧游标失效，已加载区块从头重扫；停止追溯则该类型不再匹配
					BlockErasure.onSweepSetChanged(player.getServer());
					player.sendMessage(Text.literal((on ? "开始追溯清理：" : "已停止追溯：") + text),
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

	private static void placeBeacon(ServerPlayerEntity player) {
		HitResult hit = player.raycast(16.0, 0.0f, false);
		BlockPos pos = hit.getType() == HitResult.Type.BLOCK
				? ((BlockHitResult) hit).getBlockPos().offset(((BlockHitResult) hit).getSide())
				: player.getBlockPos().up(2);
		ServerWorld world = (ServerWorld) player.getWorld();
		if (GodBeacon.placeFull(world, pos)) {
			player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.beacon_placed"), true);
			sendBeacons(player);
			sync(player);
		} else {
			player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.beacon_blocked"), true);
		}
	}

	private static void eraseByName(ServerPlayerEntity player, String name) {
		ServerPlayerEntity target = player.getServer() == null ? null
				: player.getServer().getPlayerManager().getPlayer(name);
		if (target == null) {
			player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.no_player"), true);
			return;
		}
		GodPowers.erasePlayer(target, player);
		syncAll(player.getServer());
	}

	/**
	 * 从抹除名单里解封一条。
	 *
	 * <p>如果是厉鬼类型，主包那边的封锁也要一起放开 ——
	 * 否则「封锁界面」里还挂着，成就判定也会停留在已封锁。
	 */
	private static void unerase(ServerPlayerEntity player, String key) {
		if (key == null || key.isEmpty() || !GodStore.unerase(key)) {
			player.sendMessage(Text.literal("名单里没有这一条：" + key), true);
			sendErased(player);
			return;
		}
		try {
			if (!key.startsWith(GodStore.PLAYER_PREFIX)) {
				var type = net.minecraft.registry.Registries.ENTITY_TYPE.get(new Identifier(key));
				if (type != null && com.xie.smfs.manager.AdvancementManager.isGhostEntityType(type)) {
					com.xie.smfs.api.GhostSpawnAPI.unlockGhostType(
							(net.minecraft.server.world.ServerWorld) player.getWorld(), type);
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 解除封锁时放开主包鬼类型失败：{}",
					ExistenceOrNothingness.MOD_ID, key, t);
		}
		player.sendMessage(Text.literal("已解除封锁：" + key), true);
		sendErased(player);
		sync(player);
	}

	/** 把抹除名单整份推给客户端（面板「抹除」页用）；每条带上「是否正在追溯清理」。 */
	public static void sendErased(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		List<String> entries = GodStore.erasedEntries();
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeInt(entries.size());
		for (String entry : entries) {
			buf.writeString(entry, 160);
			buf.writeBoolean(GodStore.isSwept(entry));
		}
		ServerPlayNetworking.send(player, S2C_ERASED, buf);
	}

	// ---------------------------- 白名单 ----------------------------

	/**
	 * 把白名单整份推给客户端：玩家发 UUID + 名字（离线无缓存时名字为空，
	 * 客户端显示 UUID 前 8 位），鬼类型发完整实体 ID 字符串，
	 * 末尾附带当前在线玩家（UI「选在线玩家」一键填入用）。
	 */
	public static void sendWhitelist(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		MinecraftServer server = player.getServer();
		List<UUID> players = new ArrayList<>(GodStore.playerWhitelist());
		players.sort(Comparator.comparing(UUID::toString));
		List<String> ghosts = new ArrayList<>(GodStore.ghostWhitelist());
		ghosts.sort(String::compareTo);
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeInt(players.size());
		for (UUID id : players) {
			buf.writeString(id.toString(), 36);
			buf.writeString(playerDisplayName(server, id), 16);
		}
		buf.writeInt(ghosts.size());
		for (String ghost : ghosts) {
			buf.writeString(ghost, 256);
		}
		List<ServerPlayerEntity> online = new ArrayList<>();
		if (server != null) {
			for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
				if (p != null && p != player) {
					online.add(p);
				}
			}
		}
		online.sort(Comparator.comparing(p -> p.getName().getString()));
		buf.writeInt(online.size());
		for (ServerPlayerEntity p : online) {
			buf.writeString(p.getUuid().toString(), 36);
			buf.writeString(p.getName().getString(), 16);
		}
		ServerPlayNetworking.send(player, S2C_WHITELIST, buf);
	}

	/** 按名字解析玩家档案：先查在线玩家，再查 usercache（离线但进过本存档的玩家）；都没有返回 null。 */
	private static GameProfile resolvePlayerProfile(MinecraftServer server, String name) {
		if (server == null || name == null || name.isBlank()) {
			return null;
		}
		String trimmed = name.trim();
		ServerPlayerEntity online = server.getPlayerManager().getPlayer(trimmed);
		if (online != null) {
			return online.getGameProfile();
		}
		return server.getUserCache().findByName(trimmed).orElse(null);
	}

	/** 按 UUID 取显示名：在线用实体名，离线查 usercache；都没有返回空串（客户端退化为 UUID 前 8 位）。 */
	private static String playerDisplayName(MinecraftServer server, UUID id) {
		if (server == null || id == null) {
			return "";
		}
		ServerPlayerEntity online = server.getPlayerManager().getPlayer(id);
		if (online != null) {
			return online.getName().getString();
		}
		return server.getUserCache().getByUuid(id).map(GameProfile::getName).orElse("");
	}

	private static void whitelistPlayerAdd(ServerPlayerEntity player, String name) {
		if (name == null || name.isBlank()) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.whitelist.player_empty"), true);
			return;
		}
		GameProfile profile = resolvePlayerProfile(player.getServer(), name);
		if (profile == null) {
			// 找不到该名字的玩家档案（不在线且 usercache 无记录）：明确报错，不静默失败
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.whitelist.invalid_player", name.trim()), true);
			return;
		}
		boolean added = GodStore.addPlayerWhitelist(profile.getId());
		// 已在域内挂着神域五无的玩家：加入白名单立刻摘掉残留效果，不必等 10 秒自然过期
		ServerPlayerEntity target = player.getServer() == null ? null
				: player.getServer().getPlayerManager().getPlayer(profile.getId());
		he.god.domain.DomainServer.clearWhitelistedDebuffs(target);
		player.sendMessage(Text.translatable(added
				? "msg.existence_or_nothingness.god.whitelist.player_added"
				: "msg.existence_or_nothingness.god.whitelist.player_exists",
				profile.getName()), true);
		sendWhitelist(player);
	}

	private static void whitelistPlayerRemove(ServerPlayerEntity player, String uuidText) {
		UUID id;
		try {
			id = UUID.fromString(uuidText == null ? "" : uuidText.trim());
		} catch (IllegalArgumentException badUuid) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.whitelist.invalid_uuid",
					String.valueOf(uuidText)), true);
			return;
		}
		boolean removed = GodStore.removePlayerWhitelist(id);
		String display = playerDisplayName(player.getServer(), id);
		if (display.isEmpty()) {
			display = id.toString();
		}
		player.sendMessage(Text.translatable(removed
				? "msg.existence_or_nothingness.god.whitelist.player_removed"
				: "msg.existence_or_nothingness.god.whitelist.player_absent",
				display), true);
		sendWhitelist(player);
	}

	private static void whitelistGhostAdd(ServerPlayerEntity player, String raw) {
		String input = raw == null ? "" : raw.trim();
		if (input.isEmpty()) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.whitelist.ghost_empty"), true);
			return;
		}
		Identifier id = resolveGhostWhitelistId(input);
		// 必须是注册表里真实存在的实体 ID（如 existence_or_nothingness:wushi_ghost）；
		// 同时兼容裸鬼类型（wushi_ghost）与旧文档里的 smfs:wushi_ghost 写法
		if (id == null) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.whitelist.invalid_ghost", input), true);
			return;
		}
		String canonical = id.toString();
		boolean added = GodStore.addGhostWhitelist(canonical);
		player.sendMessage(Text.translatable(added
				? "msg.existence_or_nothingness.god.whitelist.ghost_added"
				: "msg.existence_or_nothingness.god.whitelist.ghost_exists",
				canonical), true);
		sendWhitelist(player);
	}

	/**
	 * 把鬼白名单输入解析成真实注册的实体 ID。
	 *
	 * <p>依次尝试：完整实体 ID → 裸鬼类型（wushi_ghost，补本模组命名空间）
	 * → 旧文档常用的 smfs: 前缀别名（smfs:wushi_ghost 映射到本模组实际注册的
	 * existence_or_nothingness:wushi_ghost）。都找不到返回 null。
	 */
	private static Identifier resolveGhostWhitelistId(String input) {
		Identifier id = Identifier.tryParse(input);
		if (id == null) {
			return null;
		}
		if (net.minecraft.registry.Registries.ENTITY_TYPE.containsId(id)) {
			return id;
		}
		if (input.indexOf(':') < 0) {
			Identifier bare = new Identifier(ExistenceOrNothingness.MOD_ID, input);
			if (net.minecraft.registry.Registries.ENTITY_TYPE.containsId(bare)) {
				return bare;
			}
		}
		if ("smfs".equals(id.getNamespace())) {
			Identifier alias = new Identifier(ExistenceOrNothingness.MOD_ID, id.getPath());
			if (net.minecraft.registry.Registries.ENTITY_TYPE.containsId(alias)) {
				return alias;
			}
		}
		return null;
	}

	private static void whitelistGhostRemove(ServerPlayerEntity player, String raw) {
		String key = raw == null ? "" : raw.trim();
		if (key.isEmpty()) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.whitelist.ghost_empty"), true);
			return;
		}
		// 移除不做注册表校验：即使该实体当前未注册（模组卸载 / 改名），也要能把旧条目删掉
		boolean removed = GodStore.removeGhostWhitelist(key);
		if (!removed) {
			// 输入的是裸鬼类型 / smfs: 别名时，再按解析后的规范实体 ID 删一次
			Identifier id = resolveGhostWhitelistId(key);
			if (id != null) {
				removed = GodStore.removeGhostWhitelist(id.toString());
			}
		}
		player.sendMessage(Text.translatable(removed
				? "msg.existence_or_nothingness.god.whitelist.ghost_removed"
				: "msg.existence_or_nothingness.god.whitelist.ghost_absent",
				key), true);
		sendWhitelist(player);
	}

	public static void sync(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeInt(GodStore.stage());
		buf.writeLong(GodStore.remaining());
		buf.writeInt(GodStore.toggleMask());
		buf.writeBoolean(he.god.domain.DomainState.fullDimension());
		buf.writeInt(he.god.domain.DomainState.radius());
		// 信标域的默认半径（和随身域分开）
		buf.writeInt(he.god.domain.DomainState.beaconRadius());
		buf.writeString(GodStore.declaration(), 64);
		buf.writeInt(GodStore.bound().size());
		buf.writeInt(GodStore.erasedList().size());
		buf.writeBoolean(GodRoute.isEnding());
		buf.writeString(GodStore.god() == null ? "" : GodStore.god().toString(), 64);
		buf.writeBoolean(he.god.domain.DomainState.enabled());
		// 面板「抹除」页的「世界抹除」总开关状态
		buf.writeBoolean(BlockErasure.sweepOnLoad());
		// 「这一份状态的接收者本人是不是神」——客户端只拿这一位决定开不开放
		// 面板 / 轮盘 / HUD。以前客户端拿 stage 自己判，结果全服所有玩家都被当成神：
		// 别人按 K 被我们的按键拦截吞掉，开不了自己的鬼域；O / R 也直接弹神的面板。
		buf.writeBoolean(GodStore.isGod(player.getUuid()));
		// 无我代打速度：客户端面板显示 / 循环 0.5s → 1s → 2s
		buf.writeInt(GodStore.autoFightInterval());
		ServerPlayNetworking.send(player, S2C_SYNC, buf);
	}

	public static void syncAll(net.minecraft.server.MinecraftServer server) {
		if (server == null) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			sync(player);
		}
	}

	/** 聊天栏「面板」：只发给已确认的虚无神，客户端收到后开屏。 */
	public static void openPanel(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		ServerPlayNetworking.send(player, S2C_OPEN_PANEL, PacketByteBufs.create());
	}

	public static void sendBeacons(ServerPlayerEntity player) {		PacketByteBuf buf = PacketByteBufs.create();
		List<String> keys = List.copyOf(GodStore.bound());
		buf.writeInt(keys.size());
		for (String key : keys) {
			buf.writeString(key, 128);
			buf.writeBoolean(GodStore.isPinned(key));
			// 这一座自己的半径（没单独设过就是全局默认）
			buf.writeInt(GodStore.pinnedRadius(key, he.god.domain.DomainState.beaconRadius()));
		}
		ServerPlayNetworking.send(player, S2C_BEACONS, buf);
	}

	public static void toast(ServerPlayerEntity player, String text) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeString(text, 256);
		ServerPlayNetworking.send(player, S2C_TOAST, buf);
	}

	public static void toastAll(net.minecraft.server.MinecraftServer server, String text) {
		if (server == null) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			toast(player, text);
		}
	}
}

