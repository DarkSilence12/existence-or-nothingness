package he.client;

import he.god.GodNet;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.network.PacketByteBuf;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端缓存的虚无神状态。
 *
 * @author 长河
 * @license MIT
 */
public final class GodClientState {

	/** 与 {@link he.god.GodStore} 对齐的阶段值（编译期常量，不会把服务端类拉进客户端）。 */
	private static final int STAGE_NONE = he.god.GodStore.STAGE_NONE;
	private static final int STAGE_GOD = he.god.GodStore.STAGE_GOD;

	public static int stage;
	public static long remaining;
	public static int toggles = 0b11111;
	public static boolean fullDomain;
	public static int radius = 64;
	/** 信标域的默认半径（和随身域分开设）。 */
	public static int beaconRadius = 64;
	public static String declaration = "";
	public static int erasedCount;
	public static boolean ending;
	/** 神域总开关（面板「神域」页那个按钮）。 */
	public static boolean domainOn = true;
	public static String godId = "";
	public static int rev;
	/**
	 * 白名单列表专用版本号：只在收到 S2C_WHITELIST 时自增。
	 *
	 * <p>服务端每秒的 S2C_SYNC 也会让 {@link #rev} 自增；白名单页有输入框，
	 * 若跟随全局 rev 会每秒重建、丢焦点，所以该页只跟这个专用计数。
	 */
	public static int whitelistRev;
	/** 「世界抹除」（新加载区块也追溯清理）总开关。 */
	public static boolean sweepOnLoad;
	/** 无我代打出手间隔（tick）：10=0.5s，20=1s，40=2s。 */
	public static int autoFightInterval = 10;
	/**
	 * 服务端告诉<b>本机玩家</b>：你就是这位神。
	 *
	 * <p>全存档只有一位神，但状态包是发给所有人的。以前客户端拿 {@link #stage}
	 * 自己判，结果每个人都被当成神 —— 面板 / 轮盘 / HUD / 鬼域键全被接管。
	 * 现在只认服务端这一位，别人始终是普通玩家。
	 */
	public static boolean selfGod;

	public static String toast = "";
	public static long toastAt;

	public static final List<String> BEACONS = new ArrayList<>();
	public static final List<Boolean> PINNED = new ArrayList<>();
	/** 与 {@link #BEACONS} 一一对应：这一座信标域自己的半径。 */
	public static final List<Integer> BEACON_RADII = new ArrayList<>();
	/** 抹除名单（类型 / 方块 / player:uuid）。 */
	public static final List<String> ERASED = new ArrayList<>();
	/** 与 {@link #ERASED} 一一对应：这一条是不是正在被「世界抹除」追溯清理。 */
	public static final List<Boolean> SWEPT = new ArrayList<>();
	/** 白名单玩家：UUID + 服务端解析出的名字（name 为空 = 离线且无缓存，面板显示 UUID 前 8 位）。 */
	public static final List<WhitelistPlayer> WHITELIST_PLAYERS = new ArrayList<>();
	/** 白名单鬼类型：完整实体 ID 字符串（如 smfs:wushi_ghost）。 */
	public static final List<String> WHITELIST_GHOSTS = new ArrayList<>();
	/** 当前在线玩家（不含本机神）：白名单页「选在线玩家」按钮循环填入用。 */
	public static final List<WhitelistPlayer> ONLINE_PLAYERS = new ArrayList<>();

	private GodClientState() {
	}

	public static void init() {
		ClientPlayNetworking.registerGlobalReceiver(GodNet.S2C_SYNC, (client, handler, buf, sender) -> {
			int stage = buf.readInt();
			long remaining = buf.readLong();
			int toggles = buf.readInt();
			boolean full = buf.readBoolean();
			int radius = buf.readInt();
			int beaconRadius = buf.readInt();
			String declaration = buf.readString(64);
			buf.readInt(); // 信标域数量：客户端不展示，只读包保持顺序
			int erased = buf.readInt();
			boolean ending = buf.readBoolean();
			String godId = buf.readString(64);
			boolean domainOn = buf.readBoolean();
			boolean sweepOnLoad = buf.readBoolean();
			boolean selfGod = buf.readBoolean();
			int autoFightInterval = buf.readInt();
			client.execute(() -> {
				GodClientState.stage = stage;
				GodClientState.remaining = remaining;
				GodClientState.toggles = toggles;
				GodClientState.fullDomain = full;
				GodClientState.radius = radius;
				GodClientState.beaconRadius = beaconRadius;
				GodClientState.declaration = declaration;
				GodClientState.erasedCount = erased;
				GodClientState.ending = ending;
				GodClientState.godId = godId;
				GodClientState.domainOn = domainOn;
				GodClientState.sweepOnLoad = sweepOnLoad;
				GodClientState.selfGod = selfGod;
				GodClientState.autoFightInterval = autoFightInterval;
				GodClientState.rev++;
			});
		});
		ClientPlayNetworking.registerGlobalReceiver(GodNet.S2C_BEACONS, (client, handler, buf, sender) -> {
			int size = buf.readInt();
			List<String> keys = new ArrayList<>();
			List<Boolean> pins = new ArrayList<>();
			List<Integer> radii = new ArrayList<>();
			for (int i = 0; i < size; i++) {
				keys.add(buf.readString(128));
				pins.add(buf.readBoolean());
				radii.add(buf.readInt());
			}
			client.execute(() -> {
				BEACONS.clear();
				BEACONS.addAll(keys);
				PINNED.clear();
				PINNED.addAll(pins);
				BEACON_RADII.clear();
				BEACON_RADII.addAll(radii);
				// 面板靠 rev 重建控件：钉 / 拔以后按钮文字要跟着变
				GodClientState.rev++;
			});
		});
		ClientPlayNetworking.registerGlobalReceiver(GodNet.S2C_TOAST, (client, handler, buf, sender) -> {
			String text = buf.readString(256);
			client.execute(() -> {
				toast = text;
				toastAt = System.currentTimeMillis();
			});
		});
		ClientPlayNetworking.registerGlobalReceiver(GodNet.S2C_ERASED, (client, handler, buf, sender) -> {
			int size = buf.readInt();
			List<String> entries = new ArrayList<>();
			List<Boolean> swept = new ArrayList<>();
			for (int i = 0; i < size; i++) {
				entries.add(buf.readString(160));
				swept.add(buf.readBoolean());
			}
			client.execute(() -> {
				ERASED.clear();
				ERASED.addAll(entries);
				SWEPT.clear();
				SWEPT.addAll(swept);
				GodClientState.rev++;
			});
		});
		ClientPlayNetworking.registerGlobalReceiver(GodNet.S2C_WHITELIST, (client, handler, buf, sender) -> {
			int playerCount = buf.readInt();
			List<WhitelistPlayer> players = new ArrayList<>();
			for (int i = 0; i < playerCount; i++) {
				java.util.UUID uuid = java.util.UUID.fromString(buf.readString(36));
				String name = buf.readString(16);
				players.add(new WhitelistPlayer(uuid, name));
			}
			int ghostCount = buf.readInt();
			List<String> ghosts = new ArrayList<>();
			for (int i = 0; i < ghostCount; i++) {
				ghosts.add(buf.readString(256));
			}
			int onlineCount = buf.isReadable() ? buf.readInt() : 0;
			List<WhitelistPlayer> online = new ArrayList<>();
			for (int i = 0; i < onlineCount; i++) {
				java.util.UUID uuid = java.util.UUID.fromString(buf.readString(36));
				String name = buf.readString(16);
				online.add(new WhitelistPlayer(uuid, name));
			}
			client.execute(() -> {
				WHITELIST_PLAYERS.clear();
				WHITELIST_PLAYERS.addAll(players);
				WHITELIST_GHOSTS.clear();
				WHITELIST_GHOSTS.addAll(ghosts);
				ONLINE_PLAYERS.clear();
				ONLINE_PLAYERS.addAll(online);
				// 面板靠 rev 重建：增删 / 打开拉取后整份刷新
				GodClientState.rev++;
				GodClientState.whitelistRev++;
			});
		});
		ClientPlayNetworking.registerGlobalReceiver(GodNet.S2C_OPEN_PANEL, (client, handler, buf, sender) ->
				client.execute(() -> {
					if (GodClientState.isGod()) {
						client.setScreen(new GodPanelScreen());
					}
				}));
	}

	/**
	 * 本机玩家是不是虚无神。
	 *
	 * <p>只认服务端随包下发的 {@link #selfGod}。存档里有神、别人是神，
	 * 都不代表<b>你</b>能开面板 / 轮盘 / 用鬼域键。
	 */
	public static boolean isGod() {
		return stage == STAGE_GOD && selfGod;
	}

	/** 这个 UUID 是不是那位神（用来遮名字）。 */
	public static boolean isGodName(java.util.UUID id) {
		return id != null && !godId.isEmpty() && godId.equals(id.toString());
	}

	/** 换存档 / 断线：把上一份存档的神状态清干净，别带给下一位玩家。 */
	public static void reset() {
		stage = STAGE_NONE;
		remaining = 0L;
		toggles = 0b11111;
		fullDomain = false;
		radius = 64;
		beaconRadius = 64;
		declaration = "";
		erasedCount = 0;
		ending = false;
		domainOn = true;
		godId = "";
		sweepOnLoad = false;
		selfGod = false;
		toast = "";
		toastAt = 0L;
		BEACONS.clear();
		PINNED.clear();
		BEACON_RADII.clear();
		ERASED.clear();
		SWEPT.clear();
		WHITELIST_PLAYERS.clear();
		WHITELIST_GHOSTS.clear();
		ONLINE_PLAYERS.clear();
		whitelistRev = 0;
		rev++;
	}

	/** 白名单玩家条目：UUID + 服务端解析出的名字（name 为空时面板退化为 UUID 前 8 位）。 */
	public record WhitelistPlayer(java.util.UUID uuid, String name) {
	}

	public static boolean toggle(int index) {
		return (toggles & (1 << index)) != 0;
	}

	public static void send(String action, int arg, String text) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeString(action, 64);
		buf.writeInt(arg);
		buf.writeString(text == null ? "" : text, 256);
		ClientPlayNetworking.send(GodNet.C2S_ACTION, buf);
	}
}
