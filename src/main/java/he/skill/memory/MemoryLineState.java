package he.skill.memory;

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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母记忆线（N · 记忆重启）的持久存档。
 *
 * <p>一次「记得你」= 一条 {@link Line}：记录当时的时间、宿主、维度、坐标、
 * 生命 / 饥饿 / 经验 / 状态，以及<b>当时身上拥有的物品快照</b>（背包 41 格 SNBT，
 * 供选线界面只读查看「那时候的自己拥有什么」）。<b>快照只用于展示，复活不拿来回滚背包</b>——
 * 复活只回滚玩家位置与状态，不替换当前背包；也不记鬼槽 / 复苏度。
 *
 * <p>同一个宿主对同一个玩家可以有多条线（相处一次一条、强行植入一次一条），
 * 但它们<b>共用一份记忆</b>：用掉其中任意一条，这个宿主的所有线一起消失。
 *
 * <p>落盘：存档根目录 {@code eon_guimu_memory_lines.json}，原子写。
 * 另存「待复活」名单：玩家死亡被取消后一直停留在这里，退出重进仍然继续选线。
 *
 * <p>本类只做数据，不做任何判定：相处计时在 {@link MemoryLineManager}，
 * 复活在 {@link MemoryLineRestore}，界面在 {@link MemoryLineUi}。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineState {

	/** 宿主是玩家。 */
	public static final String HOST_PLAYER = "player";
	/** 宿主是鬼主（驾驭着鬼的玩家）。 */
	public static final String HOST_GHOST_MASTER = "ghost_master";
	/** 宿主是村民。 */
	public static final String HOST_VILLAGER = "villager";
	/** 宿主是动物（被动生物 / 水生 / 环境生物）。 */
	public static final String HOST_ANIMAL = "animal";
	/** 宿主是怪物（敌对生物，含凋灵 / 监守者等 Boss）。 */
	public static final String HOST_MONSTER = "monster";
	/** 宿主是其它活物（末影龙、铁傀儡、流浪商人等未细分的有生命生物）。 */
	public static final String HOST_OTHER = "other";

	private static final String FILE_NAME = "eon_guimu_memory_lines.json";

	/** 线的主人 → 线列表（按建立时间递增）。 */
	private static final Map<UUID, List<Line>> LINES = new LinkedHashMap<>();
	/** 待复活玩家：死亡已被取消，正停在选线界面。 */
	private static final Set<UUID> PENDING = new HashSet<>();

	private static Path file;
	private static boolean loaded;

	private MemoryLineState() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(MemoryLineState::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 读写
	// ------------------------------------------------------------------

	/** 加一条线并落盘；宿主 / 主人 / 坐标非法时返回 {@code false}。 */
	public static boolean add(Line line) {
		if (line == null || line.owner() == null || line.host() == null || line.dimension() == null) {
			return false;
		}
		List<Line> list = LINES.computeIfAbsent(line.owner(), id -> new ArrayList<>());
		list.add(line);
		save();
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆线建立：{} → {}（{}，维度 {}）",
				ExistenceOrNothingness.MOD_ID, line.owner(), line.hostName(),
				line.hostType(), line.dimension());
		return true;
	}

	/** 某个玩家的所有线，按建立时间从新到旧。 */
	public static List<Line> linesOf(UUID owner) {
		List<Line> list = LINES.get(owner);
		if (list == null || list.isEmpty()) {
			return List.of();
		}
		List<Line> copy = new ArrayList<>(list);
		copy.sort((a, b) -> Long.compare(b.created(), a.created()));
		return copy;
	}

	/** 某个玩家一共有几条线（不同宿主也算多条）。 */
	public static int count(UUID owner) {
		List<Line> list = LINES.get(owner);
		return list == null ? 0 : list.size();
	}

	/** 某个玩家有没有至少一条线。 */
	public static boolean hasAny(UUID owner) {
		return count(owner) > 0;
	}

	/**
	 * 用掉一条线：这个宿主的所有线一起消失（共用一份记忆）。
	 *
	 * @return 实际移除的条数
	 */
	public static int consumeHost(UUID owner, UUID host) {
		List<Line> list = LINES.get(owner);
		if (list == null || host == null) {
			return 0;
		}
		int removed = 0;
		for (int i = list.size() - 1; i >= 0; i--) {
			if (list.get(i).host().equals(host)) {
				list.remove(i);
				removed++;
			}
		}
		if (list.isEmpty()) {
			LINES.remove(owner);
		}
		if (removed > 0) {
			save();
		}
		return removed;
	}

	/** 宿主死亡或消失（despawn / discard）：所有玩家关于这个宿主的线一起断掉。 */
	public static int removeByHost(UUID host) {
		if (host == null) {
			return 0;
		}
		int removed = 0;
		List<UUID> empty = new ArrayList<>();
		for (Map.Entry<UUID, List<Line>> entry : LINES.entrySet()) {
			List<Line> list = entry.getValue();
			for (int i = list.size() - 1; i >= 0; i--) {
				if (list.get(i).host().equals(host)) {
					list.remove(i);
					removed++;
				}
			}
			if (list.isEmpty()) {
				empty.add(entry.getKey());
			}
		}
		for (UUID id : empty) {
			LINES.remove(id);
		}
		if (removed > 0) {
			save();
			ExistenceOrNothingness.LOGGER.info("[{}] 宿主 {} 消失，断开 {} 条记忆线",
					ExistenceOrNothingness.MOD_ID, host, removed);
		}
		return removed;
	}

	/**
	 * 断某宿主线之前先取「哪些主人有关于这个宿主的线」，断线后据此通知这些主人
	 * 刷新已打开的选线界面（同宿主多条线只返回一次主人 UUID）。
	 */
	public static List<UUID> ownersOfHost(UUID host) {
		if (host == null) {
			return List.of();
		}
		List<UUID> owners = new ArrayList<>();
		for (Map.Entry<UUID, List<Line>> entry : LINES.entrySet()) {
			for (Line line : entry.getValue()) {
				if (line.host().equals(host)) {
					owners.add(entry.getKey());
					break;
				}
			}
		}
		return owners;
	}

	// ------------------------------------------------------------------
	// 待复活
	// ------------------------------------------------------------------

	public static void markPending(UUID player, boolean pending) {
		boolean changed = pending ? PENDING.add(player) : PENDING.remove(player);
		if (changed) {
			save();
		}
	}

	public static boolean isPending(UUID player) {
		return player != null && PENDING.contains(player);
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		LINES.clear();
		PENDING.clear();
		JsonObject obj;
		try {
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线存档载入失败，本次不覆盖",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		if (obj == null) {
			loaded = true;
			return;
		}
		try {
			if (obj.has("lines") && obj.get("lines").isJsonArray()) {
				JsonArray array = obj.getAsJsonArray("lines");
				for (JsonElement element : array) {
					if (!element.isJsonObject()) {
						continue;
					}
					Line line = readLine(element.getAsJsonObject());
					if (line == null) {
						continue;
					}
					LINES.computeIfAbsent(line.owner(), id -> new ArrayList<>()).add(line);
				}
			}
			if (obj.has("pending") && obj.get("pending").isJsonArray()) {
				for (JsonElement element : obj.getAsJsonArray("pending")) {
					try {
						if (element.isJsonPrimitive()) {
							PENDING.add(UUID.fromString(element.getAsString()));
						}
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			loaded = true;
			ExistenceOrNothingness.LOGGER.info("[{}] 记忆线存档已载入：{} 条线 / {} 个待复活",
					ExistenceOrNothingness.MOD_ID,
					LINES.values().stream().mapToInt(List::size).sum(), PENDING.size());
		} catch (Throwable t) {
			LINES.clear();
			PENDING.clear();
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线存档解析失败，本次不覆盖",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 供外部（管理器）立刻落盘。 */
	public static void save() {
		if (file == null || !loaded) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			JsonArray lines = new JsonArray();
			for (List<Line> list : LINES.values()) {
				for (Line line : list) {
					lines.add(writeLine(line));
				}
			}
			obj.add("lines", lines);
			JsonArray pending = new JsonArray();
			PENDING.forEach(id -> pending.add(id.toString()));
			obj.add("pending", pending);
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线存档保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static JsonObject writeLine(Line line) {
		JsonObject item = new JsonObject();
		item.addProperty("owner", line.owner().toString());
		item.addProperty("host", line.host().toString());
		item.addProperty("hostType", line.hostType());
		item.addProperty("hostName", line.hostName());
		item.addProperty("dim", line.dimension());
		item.addProperty("x", line.x());
		item.addProperty("y", line.y());
		item.addProperty("z", line.z());
		item.addProperty("health", line.health());
		item.addProperty("food", line.food());
		item.addProperty("xpLevel", line.xpLevel());
		item.addProperty("xp", line.xp());
		item.addProperty("day", line.day());
		item.addProperty("timeOfDay", line.timeOfDay());
		item.addProperty("created", line.created());
		if (line.inventorySnbt() != null && !line.inventorySnbt().isEmpty()) {
			item.addProperty("inv", line.inventorySnbt());
		}
		item.addProperty("itemCount", line.itemCount());
		if (line.mainHand() != null && !line.mainHand().isEmpty()) {
			item.addProperty("mainHand", line.mainHand());
		}
		JsonArray effects = new JsonArray();
		for (Effect effect : line.effects()) {
			JsonObject e = new JsonObject();
			e.addProperty("id", effect.id());
			e.addProperty("duration", effect.duration());
			e.addProperty("amplifier", effect.amplifier());
			effects.add(e);
		}
		item.add("effects", effects);
		return item;
	}

	private static Line readLine(JsonObject item) {
		try {
			List<Effect> effects = new ArrayList<>();
			if (item.has("effects") && item.get("effects").isJsonArray()) {
				for (JsonElement element : item.getAsJsonArray("effects")) {
					if (!element.isJsonObject()) {
						continue;
					}
					JsonObject e = element.getAsJsonObject();
					effects.add(new Effect(e.get("id").getAsString(),
							e.get("duration").getAsInt(), e.get("amplifier").getAsInt()));
				}
			}
			return new Line(
					UUID.fromString(item.get("owner").getAsString()),
					UUID.fromString(item.get("host").getAsString()),
					item.has("hostType") ? item.get("hostType").getAsString() : HOST_PLAYER,
					item.has("hostName") ? item.get("hostName").getAsString() : "?",
					item.get("dim").getAsString(),
					item.get("x").getAsDouble(),
					item.get("y").getAsDouble(),
					item.get("z").getAsDouble(),
					item.get("health").getAsFloat(),
					item.has("food") ? item.get("food").getAsInt() : 20,
					item.has("xpLevel") ? item.get("xpLevel").getAsInt() : 0,
					item.has("xp") ? item.get("xp").getAsInt() : 0,
					item.has("day") ? item.get("day").getAsLong() : 0L,
					item.has("timeOfDay") ? item.get("timeOfDay").getAsLong() : 0L,
					item.has("created") ? item.get("created").getAsLong() : 0L,
					item.has("inv") && item.get("inv").isJsonPrimitive() ? item.get("inv").getAsString() : "",
					item.has("itemCount") ? item.get("itemCount").getAsInt() : 0,
					item.has("mainHand") && item.get("mainHand").isJsonPrimitive() ? item.get("mainHand").getAsString() : "",
					List.copyOf(effects));
		} catch (RuntimeException ignored) {
			// 单条坏数据跳过
			return null;
		}
	}

	/**
	 * 一条记忆线。
	 *
	 * @param owner      线的主人（记住别人的那个人）
	 * @param host       被记住的宿主
	 * @param hostType   {@link #HOST_PLAYER} / {@link #HOST_GHOST_MASTER} / {@link #HOST_VILLAGER} /
	 *                   {@link #HOST_ANIMAL} / {@link #HOST_MONSTER} / {@link #HOST_OTHER}
	 * @param hostName   建立当天的宿主名字（宿主改名也按当时记）
	 * @param dimension  维度 id 字符串
	 * @param day        世界第几天（{@code totalTime / 24000}）
	 * @param timeOfDay  当天时刻（0–23999）
	 * @param created    真实时间戳（毫秒），只用于排序与展示
	 * @param inventorySnbt 记录时刻的背包 41 格 SNBT（{@code PlayerInventory.writeNbt} 输出，空格省略）；空串表示当时身上什么都没有 / 旧数据
	 * @param itemCount  记录时刻背包内非空物品堆的数量（只用于界面概览）
	 * @param mainHand   记录时刻主手物品 id（如 {@code minecraft:diamond_sword}）；空串表示空手
	 * @param effects    记录时刻的状态效果
	 */
	public record Line(UUID owner, UUID host, String hostType, String hostName,
					   String dimension, double x, double y, double z,
					   float health, int food, int xpLevel, int xp,
					   long day, long timeOfDay, long created,
					   String inventorySnbt, int itemCount, String mainHand,
					   List<Effect> effects) {

		/** 出生点式的显示名：宿主名 + 维度短名。 */
		public String shortDimension() {
			if (dimension == null) {
				return "?";
			}
			int colon = dimension.indexOf(':');
			return colon >= 0 ? dimension.substring(colon + 1) : dimension;
		}
	}

	/** 一条状态效果（复活时按原样补回）。 */
	public record Effect(String id, int duration, int amplifier) {
	}
}