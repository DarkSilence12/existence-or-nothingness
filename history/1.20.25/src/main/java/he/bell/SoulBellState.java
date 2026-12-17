package he.bell;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 「？？？」铃的存档级唯一状态。
 *
 * <p>一个存档只允许存在一把铃：{@code owner} 是唯一主人，
 * {@code exists} 表示这把铃是否已经被发放 / 被谁拿过。
 * 非主人手里的铃会被收走，暂存到 {@code pending}，等主人上线再还回去。
 *
 * <p>用世界存档根目录下的 {@code eon_soul_bell.json}，写法与
 * {@link he.skill.BlindWhitelist} 一致（本体的 ConfigAPI 不落盘）。
 * 物品栈用 NBT 序列化后再 Base64，避免手写物品字段。
 *
 * @author 长河
 * @license MIT
 */
public final class SoulBellState {

	private static final String FILE_NAME = "eon_soul_bell.json";

	private static Path file;
	/** 存档是否已成功载入（含文件不存在的全新档）；false 时拒绝回写，防止坏档被空态覆盖。 */
	private static boolean loaded;
	/** 坏档拒绝回写的 warn 只打一次，避免高频 save 刷屏；每次 load 开始时复位。 */
	private static boolean saveBlockedWarned;
	private static UUID owner;
	private static String ownerName = "";
	private static boolean exists;
	/** 铃是否已经被玩家拿到过：拿到以后，所有宝藏箱不再生成新的铃。 */
	private static boolean obtained;
	/** 被收走、等待还给主人的铃（Base64 NBT）。 */
	private static final List<String> PENDING = new ArrayList<>();
	/** 死亡保留：玩家死亡时暂存的驾驭物 / 铃（按玩家 UUID 分组的 Base64 NBT）。 */
	private static final java.util.Map<UUID, List<String>> DEATH_KEEP = new java.util.LinkedHashMap<>();
	/** 每个玩家的视力/听力召回状态（按模式分开，跨重启保留）。 */
	private static final java.util.Map<UUID, JsonObject> SENSES = new java.util.LinkedHashMap<>();
	/** 每个玩家的外置独立冷却（按效果 key 分开）。 */
	private static final java.util.Map<UUID, JsonObject> COOLDOWNS = new java.util.LinkedHashMap<>();
	/** 每个玩家通过铃召唤出来的鬼：uuid / type / born，用来算召唤上限。 */
	private static final java.util.Map<UUID, List<JsonObject>> SUMMONS = new java.util.LinkedHashMap<>();
	/** 每个玩家记录下来的「巅峰」：data = Base64 快照，at = 记录时间, ten = 记录时是否已有 10% 标记。 */
	private static final java.util.Map<UUID, JsonObject> PEAKS = new java.util.LinkedHashMap<>();
	/** 正在生效的身体召回：original / peak / end / weakAtStart / weakBase / bellSlot / death。 */
	private static final java.util.Map<UUID, JsonObject> BODY_ACTIVE = new java.util.LinkedHashMap<>();
	/** 效果结束后的 4 分钟虚弱：end / base。 */
	private static final java.util.Map<UUID, JsonObject> WEAK = new java.util.LinkedHashMap<>();
	/** 已经用掉「旁观救援」的玩家。 */
	private static final Set<UUID> SPECTATOR_USED = new LinkedHashSet<>();
	/** 永久 10% 面板惩罚标记。 */
	private static final Set<UUID> TEN_PERCENT = new LinkedHashSet<>();
	/** 每个玩家开过的宝藏箱数量（铃的保底计数）。 */
	private static final java.util.Map<UUID, Integer> CHEST_OPENS = new java.util.LinkedHashMap<>();

	private SoulBellState() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(SoulBellState::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	// ------------------------------------------------------------------
	// 查询
	// ------------------------------------------------------------------

	public static boolean exists() {
		return exists;
	}

	/** 铃是否已经被玩家拿到过（认主之前也算）。 */
	public static boolean obtained() {
		return obtained;
	}

	/** 标记「铃已经被人拿到」：之后宝藏箱不再生成。 */
	public static void markObtained() {
		if (!obtained) {
			obtained = true;
			save();
		}
	}

	/** 调试用：允许重新从箱子里刷铃。 */
	public static void clearObtained() {
		if (obtained) {
			obtained = false;
			save();
		}
	}

	public static UUID owner() {
		return owner;
	}

	public static String ownerName() {
		return ownerName == null ? "" : ownerName;
	}

	public static boolean isOwner(PlayerEntity player) {
		return player != null && owner != null && owner.equals(player.getUuid());
	}

	public static boolean hasPending() {
		return !PENDING.isEmpty();
	}

	// ------------------------------------------------------------------
	// 修改
	// ------------------------------------------------------------------

	/** 绑定给玩家。已经被别人绑定时返回 false。 */
	public static boolean bind(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		if (exists && owner != null && !owner.equals(player.getUuid())) {
			return false;
		}
		owner = player.getUuid();
		ownerName = player.getName().getString();
		exists = true;
		obtained = true;
		save();
		return true;
	}

	/** 解除绑定（管理员命令）。铃本体不删除。 */
	public static void unbind() {
		owner = null;
		ownerName = "";
		exists = false;
		save();
	}

	/** 把一把铃暂存起来，等主人上线归还。 */
	public static void storePending(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return;
		}
		String encoded = encode(stack);
		if (encoded == null) {
			return;
		}
		PENDING.add(encoded);
		save();
	}

	/** 取出所有暂存的铃，并清空暂存区。 */
	public static List<ItemStack> drainPending() {
		List<ItemStack> result = new ArrayList<>();
		for (String encoded : PENDING) {
			ItemStack stack = decode(encoded);
			if (stack != null && !stack.isEmpty()) {
				result.add(stack);
			}
		}
		PENDING.clear();
		save();
		return result;
	}

	// ------------------------------------------------------------------
	// 死亡保留（驾驭物 / 铃）
	// ------------------------------------------------------------------

	/** 玩家死亡时把一件受保护物品收进暂存区，重生 / 上线后归还。 */
	public static void storeDeathKeep(UUID player, ItemStack stack) {
		if (player == null || stack == null || stack.isEmpty()) {
			return;
		}
		String encoded = encode(stack);
		if (encoded == null) {
			return;
		}
		DEATH_KEEP.computeIfAbsent(player, key -> new ArrayList<>()).add(encoded);
		save();
	}

	/** 取出某玩家死亡时保留的物品，并清空该玩家的暂存。 */
	public static List<ItemStack> drainDeathKeep(UUID player) {
		List<ItemStack> result = new ArrayList<>();
		if (player == null) {
			return result;
		}
		List<String> encoded = DEATH_KEEP.remove(player);
		if (encoded == null) {
			return result;
		}
		for (String value : encoded) {
			ItemStack stack = decode(value);
			if (stack != null && !stack.isEmpty()) {
				result.add(stack);
			}
		}
		save();
		return result;
	}

	// ------------------------------------------------------------------
	// 视力 / 听力召回状态
	// ------------------------------------------------------------------

	public static JsonObject sense(UUID uuid, String mode) {
		if (uuid == null || mode == null) {
			return null;
		}
		JsonObject root = SENSES.get(uuid);
		return root != null && root.has(mode) ? root.getAsJsonObject(mode) : null;
	}

	public static void putSense(UUID uuid, String mode, JsonObject data) {
		if (uuid == null || mode == null || data == null) {
			return;
		}
		JsonObject root = SENSES.computeIfAbsent(uuid, key -> new JsonObject());
		root.add(mode, data);
		save();
	}

	public static void removeSense(UUID uuid, String mode) {
		if (uuid == null || mode == null) {
			return;
		}
		JsonObject root = SENSES.get(uuid);
		if (root == null) {
			return;
		}
		root.remove(mode);
		if (root.size() == 0) {
			SENSES.remove(uuid);
		}
		save();
	}

	// ------------------------------------------------------------------
	// 外置独立冷却
	// ------------------------------------------------------------------

	public static JsonObject cooldowns(UUID uuid) {
		return uuid == null ? null : COOLDOWNS.get(uuid);
	}

	public static void putCooldowns(UUID uuid, JsonObject data) {
		if (uuid == null || data == null) {
			return;
		}
		COOLDOWNS.put(uuid, data);
		save();
	}

	// ------------------------------------------------------------------
	// 召唤记录（驾驭物招鬼 / 之后的照片残响共用）
	// ------------------------------------------------------------------

	/** 取某玩家的召唤记录；没有就建一个空表。 */
	public static List<JsonObject> summons(UUID player) {
		if (player == null) {
			return new ArrayList<>();
		}
		return SUMMONS.computeIfAbsent(player, key -> new ArrayList<>());
	}

	public static java.util.Map<UUID, List<JsonObject>> summonsView() {
		return SUMMONS;
	}

	public static void addSummon(UUID player, UUID entity, String type) {
		if (player == null || entity == null) {
			return;
		}
		JsonObject record = new JsonObject();
		record.addProperty("kind", "ghost");
		record.addProperty("uuid", entity.toString());
		record.addProperty("type", type == null ? "" : type);
		record.addProperty("born", System.currentTimeMillis());
		addSummonRecord(player, record);
	}

	/** 通用召唤记录（鬼 / 残响共用），调用方负责填好字段。 */
	public static void addSummonRecord(UUID player, JsonObject record) {
		if (player == null || record == null) {
			return;
		}
		summons(player).add(record);
		save();
	}

	/** 鬼死亡 / 被移除时清掉它的记录，腾出召唤位。 */
	public static void removeSummon(UUID entity) {
		if (entity == null) {
			return;
		}
		String id = entity.toString();
		boolean changed = false;
		for (List<JsonObject> list : SUMMONS.values()) {
			changed |= list.removeIf(record -> record != null && record.has("uuid")
					&& id.equals(record.get("uuid").getAsString()));
		}
		if (changed) {
			save();
		}
	}

	// ------------------------------------------------------------------
	// 巅峰 / 身体 / 永久惩罚
	// ------------------------------------------------------------------

	/** 某玩家记录的巅峰快照对象；没记录返回 null。 */
	public static JsonObject peak(UUID player) {
		return player == null ? null : PEAKS.get(player);
	}

	/** 某玩家记录的巅峰快照 Base64；没记录返回 null。 */
	public static String peakData(UUID player) {
		JsonObject record = peak(player);
		return record != null && record.has("data") ? record.get("data").getAsString() : null;
	}

	public static void putPeak(UUID player, String data, boolean ten, String name) {
		if (player == null || data == null) {
			return;
		}
		JsonObject record = new JsonObject();
		record.addProperty("data", data);
		record.addProperty("at", System.currentTimeMillis());
		record.addProperty("ten", ten);
		record.addProperty("name", name == null ? "" : name);
		PEAKS.put(player, record);
		save();
	}

	public static void removePeak(UUID player) {
		if (player != null && PEAKS.remove(player) != null) {
			save();
		}
	}

	public static JsonObject bodyActive(UUID player) {
		return player == null ? null : BODY_ACTIVE.get(player);
	}

	public static void putBodyActive(UUID player, JsonObject record) {
		if (player == null || record == null) {
			return;
		}
		BODY_ACTIVE.put(player, record);
		save();
	}

	public static void removeBodyActive(UUID player) {
		if (player != null && BODY_ACTIVE.remove(player) != null) {
			save();
		}
	}
	public static JsonObject weak(UUID player) {
		return player == null ? null : WEAK.get(player);
	}

	public static void putWeak(UUID player, JsonObject record) {
		if (player == null || record == null) {
			return;
		}
		WEAK.put(player, record);
		save();
	}

	public static void removeWeak(UUID player) {
		if (player != null && WEAK.remove(player) != null) {
			save();
		}
	}

	public static boolean spectatorUsed(UUID player) {
		return player != null && SPECTATOR_USED.contains(player);
	}

	public static void markSpectatorUsed(UUID player) {
		if (player != null && SPECTATOR_USED.add(player)) {
			save();
		}
	}

	public static void clearSpectatorUsed(UUID player) {
		if (player != null && SPECTATOR_USED.remove(player)) {
			save();
		}
	}

	/** 已经开了多少个宝藏箱（铃的保底进度）。 */
	public static int chestOpens(UUID player) {
		if (player == null) {
			return 0;
		}
		Integer value = CHEST_OPENS.get(player);
		return value == null ? 0 : value;
	}

	/** 开一个宝藏箱：计数 +1 并落盘，返回新的计数。 */
	public static int addChestOpen(UUID player) {
		if (player == null) {
			return 0;
		}
		int next = chestOpens(player) + 1;
		CHEST_OPENS.put(player, next);
		save();
		return next;
	}

	/** 调试：直接改保底计数。 */
	public static void setChestOpens(UUID player, int count) {
		if (player == null) {
			return;
		}
		if (count <= 0) {
			CHEST_OPENS.remove(player);
		} else {
			CHEST_OPENS.put(player, count);
		}
		save();
	}
	public static boolean tenPercent(UUID player) {
		return player != null && TEN_PERCENT.contains(player);
	}

	public static void markTenPercent(UUID player) {
		if (player != null && TEN_PERCENT.add(player)) {
			save();
		}
	}

	public static void clearTenPercent(UUID player) {
		if (player != null && TEN_PERCENT.remove(player)) {
			save();
		}
	}
	// ------------------------------------------------------------------
	// 序列化
	// ------------------------------------------------------------------

	private static String encode(ItemStack stack) {
		try {
			NbtCompound nbt = stack.writeNbt(new NbtCompound());
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			try (DataOutputStream out = new DataOutputStream(bytes)) {
				NbtIo.write(nbt, out);
			}
			return Base64.getEncoder().encodeToString(bytes.toByteArray());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 铃铛暂存序列化失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	private static ItemStack decode(String encoded) {
		try {
			byte[] bytes = Base64.getDecoder().decode(encoded);
			try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
				NbtCompound nbt = NbtIo.read(in);
				return nbt == null ? ItemStack.EMPTY : ItemStack.fromNbt(nbt);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 铃铛暂存反序列化失败",
					ExistenceOrNothingness.MOD_ID, t);
			return ItemStack.EMPTY;
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		saveBlockedWarned = false;
		JsonObject obj;
		try {
			obj = JsonFiles.readOrNull(file);
		} catch (Throwable t) {
			// 解析失败：先把坏档挪走留证，再置 loaded=false 拒绝回写；此时尚未清空内存，保持原态。
			JsonFiles.quarantine(file);
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 铃铛状态载入失败，坏档已备份，本次不覆盖正式存档",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		// 读文件成功（含文件不存在）后先无条件重置全部静态表 / 标量：同 JVM 退回标题再开一个
		// 无此 JSON 的新档时，避免上一档的铃铛状态残留并被写进新档（对齐 GodStore#load 的 reset 样板）。
		owner = null;
		ownerName = "";
		exists = false;
		PENDING.clear();
		DEATH_KEEP.clear();
		obtained = false;
		SENSES.clear();
		COOLDOWNS.clear();
		SUMMONS.clear();
		PEAKS.clear();
		BODY_ACTIVE.clear();
		WEAK.clear();
		SPECTATOR_USED.clear();
		TEN_PERCENT.clear();
		CHEST_OPENS.clear();
		if (obj == null) {
			// 文件不存在：按全新存档处理，内存已清空，允许后续保存。
			loaded = true;
			return;
		}
		try {
			if (obj.has("owner") && !obj.get("owner").isJsonNull()) {
				try {
					owner = UUID.fromString(obj.get("owner").getAsString());
				} catch (RuntimeException ignored) {
					owner = null;
				}
			}
			// 顶层标量同样先判原始类型：手改档 / 跨版本类型变化时单字段坏数据不应穿透外层导致整档拒载。
			ownerName = obj.has("ownerName") && obj.get("ownerName").isJsonPrimitive()
					? obj.get("ownerName").getAsString() : "";
			exists = obj.has("exists") && obj.get("exists").isJsonPrimitive()
					&& obj.get("exists").getAsBoolean();
			obtained = (obj.has("obtained") && obj.get("obtained").isJsonPrimitive()
					&& obj.get("obtained").getAsBoolean()) || exists;
			if (obj.has("pending") && obj.get("pending").isJsonArray()) {
				JsonArray array = obj.getAsJsonArray("pending");
				for (JsonElement element : array) {
					if (element != null && element.isJsonPrimitive()) {
						PENDING.add(element.getAsString());
					}
				}
			}
			if (obj.has("deathKeep") && obj.get("deathKeep").isJsonObject()) {
				JsonObject deathKeep = obj.getAsJsonObject("deathKeep");
				for (java.util.Map.Entry<String, JsonElement> entry : deathKeep.entrySet()) {
					try {
						UUID uuid = UUID.fromString(entry.getKey());
						if (entry.getValue() == null || !entry.getValue().isJsonArray()) {
							continue;
						}
						List<String> list = new ArrayList<>();
						for (JsonElement element : entry.getValue().getAsJsonArray()) {
							if (element != null && element.isJsonPrimitive()) {
								list.add(element.getAsString());
							}
						}
						if (!list.isEmpty()) {
							DEATH_KEEP.put(uuid, list);
						}
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			if (obj.has("senses") && obj.get("senses").isJsonObject()) {
				JsonObject senses = obj.getAsJsonObject("senses");
				for (java.util.Map.Entry<String, JsonElement> entry : senses.entrySet()) {
					try {
						UUID uuid = UUID.fromString(entry.getKey());
						JsonObject value = entry.getValue().getAsJsonObject();
						if (value.has("mode")) {
							// 旧格式：一个玩家只存一个模式，迁移成 { mode: {...} }
							JsonObject modeRoot = new JsonObject();
							modeRoot.add(value.get("mode").getAsString(), value);
							SENSES.put(uuid, modeRoot);
						} else {
							SENSES.put(uuid, value);
						}
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			if (obj.has("cooldowns") && obj.get("cooldowns").isJsonObject()) {
				JsonObject cooldowns = obj.getAsJsonObject("cooldowns");
				for (java.util.Map.Entry<String, JsonElement> entry : cooldowns.entrySet()) {
					try {
						COOLDOWNS.put(UUID.fromString(entry.getKey()),
								entry.getValue().getAsJsonObject());
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			if (obj.has("summons") && obj.get("summons").isJsonObject()) {
				JsonObject summons = obj.getAsJsonObject("summons");
				for (java.util.Map.Entry<String, JsonElement> entry : summons.entrySet()) {
					try {
						UUID uuid = UUID.fromString(entry.getKey());
						if (!entry.getValue().isJsonArray()) {
							continue;
						}
						List<JsonObject> list = new ArrayList<>();
						for (JsonElement element : entry.getValue().getAsJsonArray()) {
							if (element != null && element.isJsonObject()
									&& element.getAsJsonObject().has("uuid")) {
								list.add(element.getAsJsonObject());
							}
						}
						if (!list.isEmpty()) {
							SUMMONS.put(uuid, list);
						}
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			loadObjectMap(obj, "peaks", PEAKS);
			loadObjectMap(obj, "bodyActive", BODY_ACTIVE);
			loadObjectMap(obj, "weak", WEAK);
			loadUuidSet(obj, "spectatorUsed", SPECTATOR_USED);
			loadUuidSet(obj, "tenPercent", TEN_PERCENT);
			loadUuidIntMap(obj, "chestOpens", CHEST_OPENS);
			loaded = true;
			ExistenceOrNothingness.LOGGER.info("[{}] 铃铛状态载入：owner={} exists={} pending={} peaks={} body={}",
					ExistenceOrNothingness.MOD_ID, ownerName, exists, PENDING.size(),
					PEAKS.size(), BODY_ACTIVE.size());
		} catch (Throwable t) {
			// 重建中途失败：内存可能处于半态，拒绝回写，避免把半态写回正式文件。
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 铃铛状态重建失败，已拒绝回写",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 读 { uuid: {...} } 形式的状态表；坏条目跳过。 */
	private static void loadObjectMap(JsonObject root, String key,
									 java.util.Map<UUID, JsonObject> target) {
		if (root == null || !root.has(key) || !root.get(key).isJsonObject()) {
			return;
		}
		for (java.util.Map.Entry<String, JsonElement> entry
				: root.getAsJsonObject(key).entrySet()) {
			try {
				if (entry.getValue() != null && entry.getValue().isJsonObject()) {
					target.put(UUID.fromString(entry.getKey()),
							entry.getValue().getAsJsonObject());
				}
			} catch (RuntimeException ignored) {
				// 单条坏数据跳过
			}
		}
	}

	/** 读 [uuid, uuid, ...] 形式的集合；坏条目跳过。 */
	private static void loadUuidSet(JsonObject root, String key, Set<UUID> target) {
		if (root == null || !root.has(key) || !root.get(key).isJsonArray()) {
			return;
		}
		for (JsonElement element : root.getAsJsonArray(key)) {
			try {
				if (element != null && element.isJsonPrimitive()) {
					target.add(UUID.fromString(element.getAsString()));
				}
			} catch (RuntimeException ignored) {
				// 单条坏数据跳过
			}
		}
	}

	/** 读 { uuid: int } 形式的计数表；坏条目跳过。 */
	private static void loadUuidIntMap(JsonObject root, String key,
									   java.util.Map<UUID, Integer> target) {
		if (root == null || !root.has(key) || !root.get(key).isJsonObject()) {
			return;
		}
		for (java.util.Map.Entry<String, JsonElement> entry
				: root.getAsJsonObject(key).entrySet()) {
			try {
				if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
					int value = entry.getValue().getAsInt();
					if (value > 0) {
						target.put(UUID.fromString(entry.getKey()), value);
					}
				}
			} catch (RuntimeException ignored) {
				// 单条坏数据跳过
			}
		}
	}

	public static void save() {
		if (file == null) {
			return;
		}
		if (!loaded) {
			if (!saveBlockedWarned) {
				saveBlockedWarned = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 铃铛状态未成功载入，拒绝回写以保护坏档: {}",
						ExistenceOrNothingness.MOD_ID, file);
			}
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			if (owner != null) {
				obj.addProperty("owner", owner.toString());
			}
			obj.addProperty("ownerName", ownerName);
			obj.addProperty("exists", exists);
			obj.addProperty("obtained", obtained);
			JsonArray pending = new JsonArray();
			PENDING.forEach(pending::add);
			obj.add("pending", pending);
			JsonObject deathKeep = new JsonObject();
			DEATH_KEEP.forEach((uuid, list) -> {
				if (list.isEmpty()) {
					return;
				}
				JsonArray array = new JsonArray();
				list.forEach(array::add);
				deathKeep.add(uuid.toString(), array);
			});
			obj.add("deathKeep", deathKeep);
			JsonObject senses = new JsonObject();
			SENSES.forEach((uuid, data) -> senses.add(uuid.toString(), data));
			obj.add("senses", senses);
			JsonObject cooldowns = new JsonObject();
			COOLDOWNS.forEach((uuid, data) -> cooldowns.add(uuid.toString(), data));
			obj.add("cooldowns", cooldowns);
			JsonObject summons = new JsonObject();
			SUMMONS.forEach((uuid, list) -> {
				if (list.isEmpty()) {
					return;
				}
				JsonArray array = new JsonArray();
				list.forEach(array::add);
				summons.add(uuid.toString(), array);
			});
			obj.add("summons", summons);
			JsonObject chestOpens = new JsonObject();
			CHEST_OPENS.forEach((uuid, count) -> {
				if (count != null && count > 0) {
					chestOpens.addProperty(uuid.toString(), count);
				}
			});
			obj.add("chestOpens", chestOpens);
			JsonObject peaks = new JsonObject();
			PEAKS.forEach((uuid, data) -> peaks.add(uuid.toString(), data));
			obj.add("peaks", peaks);
			JsonObject bodyActive = new JsonObject();
			BODY_ACTIVE.forEach((uuid, data) -> bodyActive.add(uuid.toString(), data));
			obj.add("bodyActive", bodyActive);
			JsonObject weak = new JsonObject();
			WEAK.forEach((uuid, data) -> weak.add(uuid.toString(), data));
			obj.add("weak", weak);
			JsonArray spectatorUsed = new JsonArray();
			SPECTATOR_USED.forEach(uuid -> spectatorUsed.add(uuid.toString()));
			obj.add("spectatorUsed", spectatorUsed);
			JsonArray tenPercent = new JsonArray();
			TEN_PERCENT.forEach(uuid -> tenPercent.add(uuid.toString()));
			obj.add("tenPercent", tenPercent);
			// 临时文件 + ATOMIC_MOVE 覆盖，任何时刻正式文件要么是旧内容、要么是新内容。
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 铃铛状态保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
