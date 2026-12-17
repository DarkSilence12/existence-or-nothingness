package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.StringNbtReader;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 一段被鬼母记住的时间。
 *
 * <p>记录半径按 8 个区块算（128 格），玩家加载范围内的人都记。
 * 不保存地形方块：入侵时直接回到真实地形上，记忆只是叠在上面的东西，
 * 所以没有墙、没有房间，也没有区块复制。
 *
 * @author 长河
 * @license MIT
 */
public final class MemorySegment {

	/** Frame.flags 位：姿态和动作，回放时用。 */
	public static final int FLAG_SNEAK = 1;
	public static final int FLAG_SPRINT = 2;
	public static final int FLAG_SWIM = 4;
	public static final int FLAG_GLIDE = 8;
	public static final int FLAG_USING = 16;
	public static final int FLAG_ON_GROUND = 32;
	public static final int FLAG_CRAWL = 64;
	public static final int FLAG_SLEEP = 128;
	public static final int FLAG_INVISIBLE = 256;

	public String id = UUID.randomUUID().toString();
	/** 记录格式版本：1 = 只记地面/容器；2 = 连鬼眼和鬼槽一起记；3 = 每件东西带归属玩家；4 = 玩家轨迹；5 = 三维方块 + 普通背包；6 = 每件东西带出现时间；7 = 不再记录整包背包快照。 */
	public int version = 9;
	/** 这一段是谁的时间线（鬼母的主人）。 */
	public String owner = "";
	public String dimension = "minecraft:overworld";
	public int x;
	public int y;
	public int z;
	public long startTick;
	public long endTick;
	public long startEpoch;

	public final List<Participant> participants = new ArrayList<>();
	public final List<String> events = new ArrayList<>();

	/** 这段记忆里可被追溯拿走的东西：驾驭物、地面掉落物、摸过的容器里的物品。 */
	public final List<StoredObject> objects = new ArrayList<>();

	/** 每个参与者的行动轨迹；旧段没有，入侵时不生成轨迹实体。 */
	public final List<Track> tracks = new ArrayList<>();

	/** 这段记忆的地表高度图；重建过去地形用。 */
	public MemoryTerrain terrain = new MemoryTerrain();

	/** 记录点附近的三维方块快照；旧段没有，重建时只用高度图。 */
	public MemoryVolume volume = new MemoryVolume();

	/** 这一段里已经查过的容器，避免反复翻箱（只在记录期使用，不存档）。 */
	public final transient Set<String> scannedContainers = new HashSet<>();
	/** 记录期间已经做过“打开前快照”的容器；只用于录制，不写进段。 */
	public final transient Set<String> openedContainers = new HashSet<>();

	public static final class Participant {
		public String uuid = "";
		public String name = "";
		public double x;
		public double y;
		public double z;

		public Participant() {
		}

		public Participant(UUID uuid, String name, double x, double y, double z) {
			this.uuid = uuid == null ? "" : uuid.toString();
			this.name = name == null ? "" : name;
			this.x = x;
			this.y = y;
			this.z = z;
		}
	}

	/**
	 * 一个参与者在这一段里的行动轨迹。
	 *
	 * <p>位置是相对段原点的坐标，和 {@link StoredObject} 用同一套坐标；
	 * 每 2 tick 一个点，回放时在相邻点之间插值。
	 */
	public static final class Track {
		public String uuid = "";
		public String name = "";
		/** 0 = 玩家影子；1 = 生物/鬼影子。 */
		public int kind;
		/** kind=1 时的实体类型 id。 */
		public String entityType = "";
		/** kind=1 时的实体初始 NBT（去掉 UUID/坐标/运动）。 */
		public String entitySnbt = "";
		public final List<Frame> frames = new ArrayList<>();
		/** 装备变化；只在物品真的换了时记一条。 */
		public final List<Gear> gear = new ArrayList<>();
		/** 挥手、使用、攻击等动作；只用于回放动画。 */
		public final List<Action> actions = new ArrayList<>();
	}

	/** 一个轨迹点：t 是相对段开始的 tick。 */
	public static final class Frame {
		public int t;
		public float x;
		public float y;
		public float z;
		public float yaw;
		public float pitch;
		public int flags;
	}

	/** 六个装备槽的 SNBT 快照。 */
	public static final class Gear {
		public int t;
		public String main = "";
		public String off = "";
		public String head = "";
		public String chest = "";
		public String legs = "";
		public String feet = "";
	}

	/** 回放用的动作；type 见 MemoryRecorder 的 ACTION_*。 */
	public static final class Action {
		public int t;
		public int type;
		public int hand;
	}

	/** 记忆里的一件东西：因果 id + 完整物品 NBT + 相对原点的位置 + 归属。 */
	public static final class StoredObject {
		public String causalId = "";
		public String itemSnbt = "";
		public double x;
		public double y;
		public double z;
		/** 相对段开始的 tick。旧段没有，回放时按顺序补放。 */
		public int t;
		/** 记录时被目标从容器拿走/移出的相对 tick；0 表示一直没拿走。 */
		public int removedAt;
		/** 记录时这件东西的初始数量；旧段为 -1，按 itemSnbt 里的数量读。 */
		public int initialCount = -1;
		/** 现实容器里现在还剩多少；容器物件专用，旧段为 -1。 */
		public int remaining = -1;
		/** 目标从容器里拿走的累计数量；只用于回放和报告。 */
		public int targetRemoved;
		/** 容器物件在记录时所在的槽位；非容器物件为 -1。 */
		public int sourceSlot = -1;
		/** 目标在现实里对这件东西做过的数量变化；t 是段内 tick，delta 正数是放回、负数是拿走。 */
		public final List<QuantityChange> changes = new ArrayList<>();
		/** 这件东西是谁的：背包/鬼槽的主人，或掉落物的丢弃者。旧段为空，回填成时间段主人。 */
		public final List<String> owners = new ArrayList<>();
		/** ground / container / inventory / ghost_slot / craft。 */
		public String source = "ground";
		/**
		 * 这一批被合成成了一件什么（{@code CausalLedger.Craft} 的 id）。
		 *
		 * <p>材料被合成以后现实里已经没有了，记忆里不能让人再把材料本身拿走；
		 * 结算时顺着这条链换成成品，再按成品追回材料。
		 */
		public String craftedInto = "";
		/** 从哪个容器摸到的；只用于调试和排查，不参与结算。 */
		public String containerKey = "";

		/** 记录时数量 + 到某个段内 tick 为止的数量变化；回放按这个算，而不是直接看现实当前值。 */
		public int countAt(int elapsed) {
			int count = initialCount >= 0 ? initialCount : remaining;
			if (count < 0) {
				try {
					ItemStack stack = ItemStack.fromNbt(StringNbtReader.parse(itemSnbt));
					count = stack.isEmpty() ? 0 : stack.getCount();
				} catch (Exception ignored) {
					count = 0;
				}
			}
			for (QuantityChange change : changes) {
				if (change.t <= elapsed) {
					count += change.delta;
				}
			}
			return Math.max(0, count);
		}

		/** 记一条目标侧的数量变化；同一 tick 合并，避免一秒内反复开关刷爆 JSON。 */
		public void addChange(int t, int delta) {
			if (delta == 0) {
				return;
			}
			if (!changes.isEmpty()) {
				QuantityChange last = changes.get(changes.size() - 1);
				if (last.t == t) {
					last.delta += delta;
					if (last.delta == 0) {
						changes.remove(changes.size() - 1);
					}
					return;
				}
			}
			QuantityChange change = new QuantityChange();
			change.t = Math.max(0, t);
			change.delta = delta;
			changes.add(change);
		}

		public boolean owns(UUID uuid) {
			return uuid != null && owners.contains(uuid.toString());
		}

		public boolean owns(String uuid) {
			return uuid != null && owners.contains(uuid);
		}

		public void addOwner(UUID uuid) {
			if (uuid != null) {
				addOwner(uuid.toString());
			}
		}

		public void addOwner(String uuid) {
			if (uuid == null || uuid.isEmpty() || owners.contains(uuid)) {
				return;
			}
			owners.add(uuid);
		}
	}

	/** 一件东西在现实里被目标拿走/放回的数量变化。 */
	public static final class QuantityChange {
		public int t;
		public int delta;
	}

	public boolean hasParticipant(UUID uuid) {
		if (uuid == null) {
			return false;
		}
		String key = uuid.toString();
		for (Participant participant : participants) {
			if (key.equals(participant.uuid)) {
				return true;
			}
		}
		return false;
	}

	public StoredObject object(String causalId) {
		if (causalId == null) {
			return null;
		}
		for (StoredObject object : objects) {
			if (causalId.equals(object.causalId)) {
				return object;
			}
		}
		return null;
	}

	/** 记一条事件；只看不结算，用来给面板/后续回放提供“发生了什么”。 */
	public void addEvent(int t, String text) {
		if (text == null || text.isEmpty() || events.size() >= 128) {
			return;
		}
		String value = text.length() > 160 ? text.substring(0, 160) : text;
		events.add("t=" + Math.max(0, t) + "|" + value);
	}

	public Track track(String uuid) {
		if (uuid == null) {
			return null;
		}
		for (Track track : tracks) {
			if (uuid.equals(track.uuid)) {
				return track;
			}
		}
		return null;
	}

	public Track trackOrCreate(UUID uuid, String name) {
		if (uuid == null) {
			return null;
		}
		Track existing = track(uuid.toString());
		if (existing != null) {
			if (name != null && !name.isEmpty()) {
				existing.name = name;
			}
			return existing;
		}
		Track track = new Track();
		track.uuid = uuid.toString();
		track.name = name == null ? "" : name;
		track.kind = 0;
		tracks.add(track);
		return track;
	}

	/** 给一只生物建轨迹；uuid 用原始实体 UUID，类型和初始 NBT 只写一次。 */
	public Track entityTrackOrCreate(String uuid, String type, String snbt) {
		if (uuid == null || uuid.isEmpty()) {
			return null;
		}
		Track existing = track(uuid);
		if (existing != null) {
			return existing;
		}
		Track track = new Track();
		track.uuid = uuid;
		track.name = type == null ? "" : type;
		track.kind = 1;
		track.entityType = type == null ? "" : type;
		track.entitySnbt = snbt == null ? "" : snbt;
		tracks.add(track);
		return track;
	}

	/** 旧段没有归属：把这一段里的东西都算到时间段主人头上。 */
	public void inheritOwners() {
		if (owner == null || owner.isEmpty()) {
			return;
		}
		for (StoredObject object : objects) {
			if (object.owners.isEmpty()) {
				object.addOwner(owner);
			}
		}
	}

	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("id", id);
		json.addProperty("v", version);
		json.addProperty("owner", owner);
		json.addProperty("dim", dimension);
		json.addProperty("x", x);
		json.addProperty("y", y);
		json.addProperty("z", z);
		json.addProperty("start", startTick);
		json.addProperty("end", endTick);
		json.addProperty("epoch", startEpoch);

		JsonArray people = new JsonArray();
		for (Participant participant : participants) {
			JsonObject one = new JsonObject();
			one.addProperty("u", participant.uuid);
			one.addProperty("n", participant.name);
			one.addProperty("x", participant.x);
			one.addProperty("y", participant.y);
			one.addProperty("z", participant.z);
			people.add(one);
		}
		json.add("people", people);

		JsonArray eventArray = new JsonArray();
		events.forEach(eventArray::add);
		json.add("events", eventArray);

		JsonArray objectArray = new JsonArray();
		for (StoredObject object : objects) {
			JsonObject one = new JsonObject();
			one.addProperty("id", object.causalId);
			one.addProperty("item", object.itemSnbt);
			one.addProperty("x", object.x);
			one.addProperty("y", object.y);
			one.addProperty("z", object.z);
			one.addProperty("t", object.t);
			if (object.removedAt > 0) {
				one.addProperty("rt", object.removedAt);
			}
			if (object.initialCount >= 0) {
				one.addProperty("ic", object.initialCount);
			}
			if (object.remaining >= 0) {
				one.addProperty("rem", object.remaining);
			}
			if (object.targetRemoved > 0) {
				one.addProperty("tr", object.targetRemoved);
			}
			if (object.sourceSlot >= 0) {
				one.addProperty("ss", object.sourceSlot);
			}
			one.addProperty("src", object.source);
			if (!object.craftedInto.isEmpty()) {
				one.addProperty("ci", object.craftedInto);
			}
			if (!object.containerKey.isEmpty()) {
				one.addProperty("ck", object.containerKey);
			}
			JsonArray owners = new JsonArray();
			object.owners.forEach(owners::add);
			one.add("owners", owners);
			if (!object.changes.isEmpty()) {
				JsonArray changes = new JsonArray();
				for (QuantityChange change : object.changes) {
					JsonArray values = new JsonArray();
					values.add(change.t);
					values.add(change.delta);
					changes.add(values);
				}
				one.add("ch", changes);
			}
			objectArray.add(one);
		}
		json.add("objects", objectArray);
		json.add("terrain", terrain.toJson());
		if (volume != null && !volume.isEmpty()) {
			json.add("volume", volume.toJson());
		}

		JsonArray trackArray = new JsonArray();
		for (Track track : tracks) {
			if (track.frames.isEmpty()) {
				continue;
			}
			JsonObject one = new JsonObject();
			one.addProperty("u", track.uuid);
			one.addProperty("n", track.name);
			if (track.kind != 0) {
				one.addProperty("k", track.kind);
				one.addProperty("et", track.entityType);
				if (!track.entitySnbt.isEmpty()) {
					one.addProperty("en", track.entitySnbt);
				}
			}
			JsonArray frameArray = new JsonArray();
			for (Frame frame : track.frames) {
				JsonArray values = new JsonArray();
				values.add(frame.t);
				values.add(round(frame.x));
				values.add(round(frame.y));
				values.add(round(frame.z));
				values.add(round(frame.yaw));
				values.add(round(frame.pitch));
				values.add(frame.flags);
				frameArray.add(values);
			}
			one.add("f", frameArray);
			JsonArray gearArray = new JsonArray();
			for (Gear gear : track.gear) {
				JsonArray values = new JsonArray();
				values.add(gear.t);
				values.add(gear.main);
				values.add(gear.off);
				values.add(gear.head);
				values.add(gear.chest);
				values.add(gear.legs);
				values.add(gear.feet);
				gearArray.add(values);
			}
			one.add("g", gearArray);
			JsonArray actionArray = new JsonArray();
			for (Action action : track.actions) {
				JsonArray values = new JsonArray();
				values.add(action.t);
				values.add(action.type);
				values.add(action.hand);
				actionArray.add(values);
			}
			one.add("a", actionArray);
			trackArray.add(one);
		}
		if (trackArray.size() > 0) {
			json.add("tracks", trackArray);
		}
		return json;
	}

	public static MemorySegment fromJson(JsonObject json) {
		MemorySegment segment = new MemorySegment();
		segment.id = string(json, "id", segment.id);
		segment.version = integer(json, "v", 1);
		segment.owner = string(json, "owner", "");
		segment.dimension = string(json, "dim", "minecraft:overworld");
		segment.x = integer(json, "x", 0);
		segment.y = integer(json, "y", 64);
		segment.z = integer(json, "z", 0);
		segment.startTick = longValue(json, "start", 0L);
		segment.endTick = longValue(json, "end", 0L);
		segment.startEpoch = longValue(json, "epoch", System.currentTimeMillis());

		if (json.has("people") && json.get("people").isJsonArray()) {
			for (var element : json.getAsJsonArray("people")) {
				if (!element.isJsonObject()) {
					continue;
				}
				JsonObject one = element.getAsJsonObject();
				Participant participant = new Participant();
				participant.uuid = string(one, "u", "");
				participant.name = string(one, "n", "");
				participant.x = doubleValue(one, "x", 0);
				participant.y = doubleValue(one, "y", 0);
				participant.z = doubleValue(one, "z", 0);
				segment.participants.add(participant);
			}
		}

		if (json.has("events") && json.get("events").isJsonArray()) {
			for (var element : json.getAsJsonArray("events")) {
				if (element.isJsonPrimitive()) {
					segment.events.add(element.getAsString());
				}
			}
		}

		if (json.has("objects") && json.get("objects").isJsonArray()) {
			for (var element : json.getAsJsonArray("objects")) {
				if (!element.isJsonObject()) {
					continue;
				}
				JsonObject one = element.getAsJsonObject();
				StoredObject object = new StoredObject();
				object.causalId = string(one, "id", "");
				object.itemSnbt = string(one, "item", "");
				object.x = doubleValue(one, "x", 0);
				object.y = doubleValue(one, "y", 0);
				object.z = doubleValue(one, "z", 0);
				object.t = integer(one, "t", 0);
				object.removedAt = integer(one, "rt", 0);
				object.initialCount = integer(one, "ic", -1);
				object.remaining = integer(one, "rem", -1);
				object.targetRemoved = integer(one, "tr", 0);
				object.sourceSlot = integer(one, "ss", -1);
				object.source = string(one, "src", "ground");
				object.craftedInto = string(one, "ci", "");
				object.containerKey = string(one, "ck", "");
				if (one.has("owners") && one.get("owners").isJsonArray()) {
					for (var ownerElement : one.getAsJsonArray("owners")) {
						if (ownerElement.isJsonPrimitive()) {
							object.addOwner(ownerElement.getAsString());
						}
					}
				}
				if (one.has("ch") && one.get("ch").isJsonArray()) {
					for (var changeElement : one.getAsJsonArray("ch")) {
						if (!changeElement.isJsonArray()) {
							continue;
						}
						JsonArray values = changeElement.getAsJsonArray();
						if (values.size() < 2) {
							continue;
						}
						QuantityChange change = new QuantityChange();
						change.t = values.get(0).getAsInt();
						change.delta = values.get(1).getAsInt();
						object.changes.add(change);
					}
				}
				if (!object.causalId.isEmpty() && !object.itemSnbt.isEmpty()) {
					segment.objects.add(object);
				}
			}
		}
		if (json.has("terrain") && json.get("terrain").isJsonObject()) {
			segment.terrain = MemoryTerrain.fromJson(json.getAsJsonObject("terrain"));
		}
		if (json.has("volume") && json.get("volume").isJsonObject()) {
			segment.volume = MemoryVolume.fromJson(json.getAsJsonObject("volume"));
		}
		if (json.has("tracks") && json.get("tracks").isJsonArray()) {
			for (var element : json.getAsJsonArray("tracks")) {
				if (!element.isJsonObject()) {
					continue;
				}
				JsonObject one = element.getAsJsonObject();
				Track track = new Track();
				track.uuid = string(one, "u", "");
				track.name = string(one, "n", "");
				track.kind = integer(one, "k", 0);
				track.entityType = string(one, "et", "");
				track.entitySnbt = string(one, "en", "");
				if (track.uuid.isEmpty()) {
					continue;
				}
				if (one.has("f") && one.get("f").isJsonArray()) {
					for (var frameElement : one.getAsJsonArray("f")) {
						if (!frameElement.isJsonArray()) {
							continue;
						}
						JsonArray values = frameElement.getAsJsonArray();
						if (values.size() < 7) {
							continue;
						}
						Frame frame = new Frame();
						frame.t = values.get(0).getAsInt();
						frame.x = values.get(1).getAsFloat();
						frame.y = values.get(2).getAsFloat();
						frame.z = values.get(3).getAsFloat();
						frame.yaw = values.get(4).getAsFloat();
						frame.pitch = values.get(5).getAsFloat();
						frame.flags = values.get(6).getAsInt();
						track.frames.add(frame);
					}
				}
				if (one.has("g") && one.get("g").isJsonArray()) {
					for (var gearElement : one.getAsJsonArray("g")) {
						if (!gearElement.isJsonArray()) {
							continue;
						}
						JsonArray values = gearElement.getAsJsonArray();
						if (values.size() < 7) {
							continue;
						}
						Gear gear = new Gear();
						gear.t = values.get(0).getAsInt();
						gear.main = values.get(1).getAsString();
						gear.off = values.get(2).getAsString();
						gear.head = values.get(3).getAsString();
						gear.chest = values.get(4).getAsString();
						gear.legs = values.get(5).getAsString();
						gear.feet = values.get(6).getAsString();
						track.gear.add(gear);
					}
				}
				if (one.has("a") && one.get("a").isJsonArray()) {
					for (var actionElement : one.getAsJsonArray("a")) {
						if (!actionElement.isJsonArray()) {
							continue;
						}
						JsonArray values = actionElement.getAsJsonArray();
						if (values.size() < 3) {
							continue;
						}
						Action action = new Action();
						action.t = values.get(0).getAsInt();
						action.type = values.get(1).getAsInt();
						action.hand = values.get(2).getAsInt();
						track.actions.add(action);
					}
				}
				if (!track.frames.isEmpty()) {
					segment.tracks.add(track);
				}
			}
		}
		segment.inheritOwners();
		return segment;
	}

	private static String string(JsonObject json, String key, String fallback) {
		return json.has(key) && json.get(key).isJsonPrimitive()
				? json.get(key).getAsString() : fallback;
	}

	private static int integer(JsonObject json, String key, int fallback) {
		try {
			return json.has(key) ? json.get(key).getAsInt() : fallback;
		} catch (RuntimeException ignored) {
			return fallback;
		}
	}

	private static long longValue(JsonObject json, String key, long fallback) {
		try {
			return json.has(key) ? json.get(key).getAsLong() : fallback;
		} catch (RuntimeException ignored) {
			return fallback;
		}
	}

	private static double doubleValue(JsonObject json, String key, double fallback) {
		try {
			return json.has(key) ? json.get(key).getAsDouble() : fallback;
		} catch (RuntimeException ignored) {
			return fallback;
		}
	}

	private static double round(double value) {
		return Math.round(value * 1000.0D) / 1000.0D;
	}
}
