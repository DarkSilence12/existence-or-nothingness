package he.god;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 虚无神 · 全存档状态。
 *
 * <p>只有一个神，所以整份存档就是一条记录，写在 {@code eon_god.json}。
 * 和 {@link he.ritual.RitualStore} 一样的写法，不依赖本体的 ConfigAPI。
 *
 * @author 长河
 * @license MIT
 */
public final class GodStore {

	/** 没有神。 */
	public static final int STAGE_NONE = 0;
	/** 已驾驭理论神格，未破境。 */
	public static final int STAGE_CANDIDATE = 1;
	/** 伪神。 */
	public static final int STAGE_GOD = 2;
	/** 已终结，神位永久空置。 */
	public static final int STAGE_ENDED = 3;

	public static final long TOTAL_TICKS = 240_000L;
	public static final long FULL_DOMAIN_AT = 24_000L;
	/** 面板写 ∞，底层写 int 上限。 */
	public static final int INFINITE = Integer.MAX_VALUE;
	public static final String DEFAULT_DECLARATION = "我尚未被遗忘。";

	private static final String FILE_NAME = "eon_god.json";

	private static UUID god;
	private static int stage = STAGE_NONE;
	private static long remaining = TOTAL_TICKS;
	private static String declaration = DEFAULT_DECLARATION;
	/**
	 * 五无开关。第 4、5 条是「无位（抹方块）」和「无我（代打）」——
	 * 一个会拆世界、一个会自己动手，所以默认关，想要再自己开。
	 */
	private static final boolean[] TOGGLES = {true, true, true, false, false};
	private static final Set<String> BOUND = new LinkedHashSet<>();
	private static final Set<String> PINNED = new LinkedHashSet<>();
	/** 每座信标域单独覆盖的半径；没有条目就退回全局默认（DomainState.beaconRadius）。 */
	private static final java.util.Map<String, Integer> PINNED_RADIUS = new java.util.LinkedHashMap<>();
	private static final Set<UUID> PLAYER_WHITELIST = new LinkedHashSet<>();
	private static final Set<String> GHOST_WHITELIST = new LinkedHashSet<>();
	private static final Set<String> ERASED_TYPES = new LinkedHashSet<>();
	private static final Set<String> ERASED_BLOCKS = new LinkedHashSet<>();
	private static final Set<UUID> ERASED_PLAYERS = new LinkedHashSet<>();
	/** 要追溯到区块里的方块类型（见 {@link BlockErasure}）。 */
	private static final Set<String> SWEPT_BLOCKS = new LinkedHashSet<>();
	/** 无我代打出手间隔（tick）：10=0.5s，20=1s，40=2s。 */
	private static int autoFightInterval = 10;
	/** 玩家抹除在名单里的前缀。 */
	public static final String PLAYER_PREFIX = "player:";
	private static boolean eraEnded;

	private static Path file;
	private static long lastSaveTick;
	/** 存档是否已成功载入；坏档隔离后置 false，拒绝回写，避免空态覆盖好档。 */
	private static boolean loaded;

	private GodStore() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(GodStore::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 基础
	// ------------------------------------------------------------------

	public static UUID god() {
		return god;
	}

	public static int stage() {
		return stage;
	}

	public static boolean isGod(UUID id) {
		return id != null && stage == STAGE_GOD && id.equals(god);
	}

	public static boolean exists() {
		return stage == STAGE_GOD || stage == STAGE_ENDED;
	}

	public static void setGod(UUID id) {
		god = id;
		stage = STAGE_GOD;
		eraEnded = false;
		save();
	}

	public static void setStage(int value) {
		stage = value;
		save();
	}

	/**
	 * 退位 / 调试重置：把神位彻底空出来。
	 *
	 * <p>只清 {@code stage} 不清 {@code god} 的话，客户端那边 {@code godId}
	 * 还挂着上一位神，名字继续被遮成「？？？」；服务端也不会再广播新状态，
	 * 上一位神的客户端会一直停在「我是神」。
	 */
	public static void clearGod() {
		god = null;
		stage = STAGE_NONE;
		remaining = TOTAL_TICKS;
		autoFightInterval = 10;
		save();
	}

	public static long remaining() {
		return remaining;
	}

	public static void setRemaining(long value) {
		remaining = Math.max(0, value);
	}

	public static void tickRemaining() {
		if (stage == STAGE_GOD && remaining > 0) {
			remaining--;
		}
	}

	public static boolean fullDomain() {
		return he.god.domain.DomainState.fullDimension();
	}

	/** 神域总开关（真正的状态在 {@link he.god.domain.DomainState}）。 */
	public static boolean domainOn() {
		return he.god.domain.DomainState.enabled();
	}

	public static int radius() {
		return he.god.domain.DomainState.radius();
	}

	public static String declaration() {
		return declaration;
	}

	public static void setDeclaration(String value) {
		if (value == null || value.isBlank()) {
			declaration = DEFAULT_DECLARATION;
		} else {
			declaration = value.length() > 30 ? value.substring(0, 30) : value;
		}
		save();
	}

	public static boolean toggle(int index) {
		if (index < 0 || index >= TOGGLES.length) {
			return false;
		}
		TOGGLES[index] = !TOGGLES[index];
		save();
		return TOGGLES[index];
	}

	public static boolean toggleOn(int index) {
		return index >= 0 && index < TOGGLES.length && TOGGLES[index];
	}

	public static int toggleMask() {
		int mask = 0;
		for (int i = 0; i < TOGGLES.length; i++) {
			if (TOGGLES[i]) {
				mask |= 1 << i;
			}
		}
		return mask;
	}

	/** 无我代打出手间隔（tick）。 */
	public static int autoFightInterval() {
		return autoFightInterval;
	}

	public static void setAutoFightInterval(int value) {
		int clamped = Math.max(4, Math.min(40, value));
		if (autoFightInterval == clamped) {
			return;
		}
		autoFightInterval = clamped;
		save();
	}

	public static boolean eraEnded() {
		return eraEnded;
	}

	public static void endEra() {
		eraEnded = true;
		stage = STAGE_ENDED;
		save();
	}

	// ------------------------------------------------------------------
	// 信标
	// ------------------------------------------------------------------

	public static Set<String> bound() {
		return BOUND;
	}

	public static Set<String> pinned() {
		return PINNED;
	}

	public static boolean bind(String key) {
		return key != null && BOUND.add(key) && save();
	}

	public static boolean unbind(String key) {
		if (key == null) {
			return false;
		}
		PINNED.remove(key);
		PINNED_RADIUS.remove(key);
		return BOUND.remove(key) && save();
	}

	public static boolean pin(String key) {
		if (key == null || !BOUND.contains(key) || PINNED.size() >= 12) {
			return false;
		}
		PINNED.add(key);
		return save();
	}

	public static boolean unpin(String key) {
		if (key == null) {
			return false;
		}
		PINNED_RADIUS.remove(key);
		return PINNED.remove(key) && save();
	}

	public static boolean isPinned(String key) {
		return key != null && PINNED.contains(key);
	}

	/** 这座信标域的半径：单独设过就用自己的，否则用全局默认。 */
	public static int pinnedRadius(String key, int fallback) {
		Integer value = key == null ? null : PINNED_RADIUS.get(key);
		return value == null ? fallback : value;
	}

	/** 单独给一座信标域设半径（16~256）。 */
	public static boolean setPinnedRadius(String key, int value) {
		if (key == null || !BOUND.contains(key)) {
			return false;
		}
		int clamped = Math.max(16, Math.min(256, value));
		PINNED_RADIUS.put(key, clamped);
		return save();
	}

	// ------------------------------------------------------------------
	// 白名单
	// ------------------------------------------------------------------

	public static Set<UUID> playerWhitelist() {
		return PLAYER_WHITELIST;
	}

	public static Set<String> ghostWhitelist() {
		return GHOST_WHITELIST;
	}

	public static boolean playerAllowed(UUID id) {
		return id != null && PLAYER_WHITELIST.contains(id);
	}

	public static boolean ghostAllowed(String type) {
		return type != null && GHOST_WHITELIST.contains(type);
	}

	/**
	 * 把玩家加入神域白名单（幂等，立即存盘）。
	 *
	 * <p>旧版本只有 getter，没有任何运行时写入入口，白名单在正常游戏里永远是空的 ——
	 * 于是"白名单内玩家在域中不被挂断念"这条规则等于从未生效。
	 *
	 * @return 真的新增了才返回 {@code true}
	 */
	public static boolean addPlayerWhitelist(UUID id) {
		if (id == null || !PLAYER_WHITELIST.add(id)) {
			return false;
		}
		save();
		return true;
	}

	/** 把玩家移出神域白名单（幂等，立即存盘）。 */
	public static boolean removePlayerWhitelist(UUID id) {
		if (id == null || !PLAYER_WHITELIST.remove(id)) {
			return false;
		}
		save();
		return true;
	}

	/**
	 * 把一种鬼加入白名单（幂等，立即存盘）。
	 *
	 * <p>域内的压制与五无会跳过白名单内的鬼类型。
	 *
	 * @return 真的新增了才返回 {@code true}
	 */
	public static boolean addGhostWhitelist(String type) {
		if (type == null || type.isBlank() || !GHOST_WHITELIST.add(type)) {
			return false;
		}
		save();
		return true;
	}

	/** 把一种鬼移出白名单（幂等，立即存盘）。 */
	public static boolean removeGhostWhitelist(String type) {
		if (type == null || !GHOST_WHITELIST.remove(type)) {
			return false;
		}
		save();
		return true;
	}

	// ------------------------------------------------------------------
	// 抹除
	// ------------------------------------------------------------------

	public static Set<String> erasedTypes() {
		return ERASED_TYPES;
	}

	public static Set<String> erasedBlocks() {
		return ERASED_BLOCKS;
	}

	public static Set<UUID> erasedPlayers() {
		return ERASED_PLAYERS;
	}

	public static boolean isErasedPlayer(UUID id) {
		return id != null && ERASED_PLAYERS.contains(id);
	}

	public static void eraseType(String type) {
		if (type != null && ERASED_TYPES.add(type)) {
			save();
		}
	}

	public static void eraseBlock(String block) {
		if (block != null && ERASED_BLOCKS.add(block)) {
			save();
		}
	}

	public static void erasePlayer(UUID id) {
		if (id != null && ERASED_PLAYERS.add(id)) {
			ERASED_TYPES.add("player:" + id);
			save();
		}
	}

	/** 把被抹除的鬼/方块类型放回刷新（白名单）。 */
	public static void release(String type) {
		if (ERASED_TYPES.remove(type) || ERASED_BLOCKS.remove(type)) {
			save();
		}
	}

	/**
	 * 解封一条：{@code minecraft:zombie}、{@code minecraft:dirt}、{@code player:<uuid>} 都认。
	 *
	 * @return 真的解掉了一条才返回 {@code true}
	 */
	public static boolean unerase(String key) {
		if (key == null || key.isEmpty()) {
			return false;
		}
		boolean removed = false;
		if (key.startsWith(PLAYER_PREFIX)) {
			try {
				removed = ERASED_PLAYERS.remove(UUID.fromString(key.substring(PLAYER_PREFIX.length())));
			} catch (IllegalArgumentException ignored) {
				// 名字坏了就只按类型解
			}
		}
		removed |= ERASED_TYPES.remove(key);
		removed |= ERASED_BLOCKS.remove(key);
		removed |= SWEPT_BLOCKS.remove(key);
		if (removed) {
			save();
		}
		return removed;
	}

	/** 面板「抹除名单」用：类型 + 方块 + 玩家，排好序。 */
	public static List<String> erasedEntries() {
		List<String> list = new ArrayList<>(ERASED_TYPES);
		list.addAll(ERASED_BLOCKS);
		list.sort(String::compareTo);
		return list;
	}

	/** 需要追溯到区块里的方块类型（本次更新之后抹掉的）。 */
	public static Set<String> sweptBlocks() {
		return SWEPT_BLOCKS;
	}

	public static void markSwept(String block) {
		if (block != null && SWEPT_BLOCKS.add(block)) {
			save();
		}
	}

	/** 这条类型是不是正被「世界抹除」（新加载区块也清）。 */
	public static boolean isSwept(String block) {
		return block != null && SWEPT_BLOCKS.contains(block);
	}

	/**
	 * 单独开关某一条的「世界抹除」。
	 *
	 * <p>只动 {@link #SWEPT_BLOCKS}，不动封锁名单 —— 停了追溯以后，
	 * 这类方块仍然不能再放 / 不会再生成，只是现存的不再被追着清。
	 *
	 * @return 状态真的变了才返回 {@code true}
	 */
	public static boolean setSweep(String block, boolean on) {
		if (block == null || block.isEmpty()) {
			return false;
		}
		boolean changed = on ? SWEPT_BLOCKS.add(block) : SWEPT_BLOCKS.remove(block);
		if (changed) {
			save();
		}
		return changed;
	}

	public static List<String> erasedList() {
		List<String> list = new ArrayList<>(ERASED_TYPES);
		list.addAll(ERASED_BLOCKS);
		return list;
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	public static boolean save() {
		if (!loaded) {
			return false;
		}
		if (file == null) {
			return false;
		}
		try {
			JsonObject obj = new JsonObject();
			obj.addProperty("god", god == null ? "" : god.toString());
			obj.addProperty("stage", stage);
			obj.addProperty("remaining", remaining);
			obj.addProperty("autoFightInterval", autoFightInterval);
			obj.addProperty("declaration", declaration);
			JsonArray toggles = new JsonArray();
			for (boolean value : TOGGLES) {
				toggles.add(value);
			}
			obj.add("toggles", toggles);
			obj.add("bound", strings(BOUND));
			obj.add("pinned", strings(PINNED));
			JsonObject radii = new JsonObject();
			PINNED_RADIUS.forEach(radii::addProperty);
			obj.add("pinnedRadius", radii);
			obj.add("playerWhitelist", ids(PLAYER_WHITELIST));
			obj.add("ghostWhitelist", strings(GHOST_WHITELIST));
			obj.add("erasedTypes", strings(ERASED_TYPES));
			obj.add("erasedBlocks", strings(ERASED_BLOCKS));
			obj.add("sweptBlocks", strings(SWEPT_BLOCKS));
			obj.add("erasedPlayers", ids(ERASED_PLAYERS));
			obj.addProperty("eraEnded", eraEnded);
			return JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 虚无神存档写入失败",
					ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	public static void saveIfDue(long now) {
		if (now - lastSaveTick < 200) {
			return;
		}
		lastSaveTick = now;
		save();
	}

	private static JsonArray strings(Set<String> values) {
		JsonArray array = new JsonArray();
		values.forEach(array::add);
		return array;
	}

	private static JsonArray ids(Set<UUID> values) {
		JsonArray array = new JsonArray();
		values.forEach(id -> array.add(id.toString()));
		return array;
	}

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		JsonObject obj;
		try {
			// 只读解析，不碰内存；文件不存在时 readOrNull 返回 null（按全新存档处理）
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			// 解析失败：坏档隔离留证，内存保持原样，置 loaded=false 拒绝后续回写
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 虚无神存档解析失败，坏档已隔离，本次不加载: {}",
					ExistenceOrNothingness.MOD_ID, file, t);
			return;
		}
		// 解析成功（含文件不存在）后才清空内存重建
		reset();
		if (obj == null) {
			loaded = true;
			return;
		}
		try {
			String id = obj.has("god") ? obj.get("god").getAsString() : "";
			god = id.isEmpty() ? null : UUID.fromString(id);
			stage = obj.has("stage") ? obj.get("stage").getAsInt() : STAGE_NONE;
			remaining = obj.has("remaining") ? obj.get("remaining").getAsLong() : TOTAL_TICKS;
			autoFightInterval = obj.has("autoFightInterval")
					? Math.max(4, Math.min(40, obj.get("autoFightInterval").getAsInt())) : 10;
			declaration = obj.has("declaration")
					? obj.get("declaration").getAsString() : DEFAULT_DECLARATION;
			// 神域的开关 / 半径 / 全维度已经搬到 eon_domain.json（DomainState），
			// 旧存档里的这三个键就地忽略
			if (obj.has("toggles") && obj.get("toggles").isJsonArray()) {
				JsonArray toggles = obj.getAsJsonArray("toggles");
				for (int i = 0; i < TOGGLES.length && i < toggles.size(); i++) {
					TOGGLES[i] = toggles.get(i).getAsBoolean();
				}
			}
			readStrings(obj, "bound", BOUND);
			readStrings(obj, "pinned", PINNED);
			if (obj.has("pinnedRadius") && obj.get("pinnedRadius").isJsonObject()) {
				PINNED_RADIUS.clear();
				JsonObject radii = obj.getAsJsonObject("pinnedRadius");
				for (String key : radii.keySet()) {
					try {
						PINNED_RADIUS.put(key, radii.get(key).getAsInt());
					} catch (RuntimeException ignored) {
						// 单条脏数据就跳过，不影响别的信标
					}
				}
			}
			readStrings(obj, "ghostWhitelist", GHOST_WHITELIST);
			readStrings(obj, "erasedTypes", ERASED_TYPES);
			readStrings(obj, "erasedBlocks", ERASED_BLOCKS);
			readStrings(obj, "sweptBlocks", SWEPT_BLOCKS);
			readIds(obj, "playerWhitelist", PLAYER_WHITELIST);
			readIds(obj, "erasedPlayers", ERASED_PLAYERS);
			eraEnded = obj.has("eraEnded") && obj.get("eraEnded").getAsBoolean();
			loaded = true;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 虚无神存档载入：stage={} 剩余={} tick 神={}",
					ExistenceOrNothingness.MOD_ID, stage, remaining,
					god == null ? "无" : god);
		} catch (Throwable t) {
			// 重建中途失败：同样拒绝回写，避免半成品状态覆盖好档
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 虚无神存档重建失败，已拒绝回写: {}",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void readStrings(JsonObject obj, String key, Set<String> target) {
		if (!obj.has(key) || !obj.get(key).isJsonArray()) {
			return;
		}
		for (JsonElement element : obj.getAsJsonArray(key)) {
			try {
				target.add(element.getAsString());
			} catch (RuntimeException ignored) {
				// 单条坏数据跳过
			}
		}
	}

	private static void readIds(JsonObject obj, String key, Set<UUID> target) {
		if (!obj.has(key) || !obj.get(key).isJsonArray()) {
			return;
		}
		for (JsonElement element : obj.getAsJsonArray(key)) {
			try {
				target.add(UUID.fromString(element.getAsString()));
			} catch (RuntimeException ignored) {
				// 单条坏数据跳过
			}
		}
	}

	private static void reset() {
		god = null;
		stage = STAGE_NONE;
		remaining = TOTAL_TICKS;
		autoFightInterval = 10;
		declaration = DEFAULT_DECLARATION;
		// 和字段默认值保持一致：无位 / 无我（抹方块 / 代打）默认关
		TOGGLES[0] = true;
		TOGGLES[1] = true;
		TOGGLES[2] = true;
		TOGGLES[3] = false;
		TOGGLES[4] = false;
		BOUND.clear();
		PINNED.clear();
		PINNED_RADIUS.clear();
		PLAYER_WHITELIST.clear();
		GHOST_WHITELIST.clear();
		ERASED_TYPES.clear();
		ERASED_BLOCKS.clear();
		SWEPT_BLOCKS.clear();
		ERASED_PLAYERS.clear();
		eraEnded = false;
	}
}
