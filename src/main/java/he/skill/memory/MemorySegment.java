package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import he.ExistenceOrNothingness;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.StringNbtReader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
	public static final int FLAG_SLEEP = 128;
	public static final int FLAG_INVISIBLE = 256;

	public String id = UUID.randomUUID().toString();
	/**
	 * 记录格式版本：1 = 只记地面/容器；2 = 连鬼眼和鬼槽一起记；3 = 每件东西带归属玩家；
	 * 4 = 玩家轨迹；5 = 三维方块 + 普通背包；6 = 每件东西带出现时间；7 = 不再记录整包背包快照；
	 * 8 = 容器/鬼槽/合成补全；9 = 容器槽位与数量变化；10 = 拾取归属(pk*)、missing、材料→成品 craftLinks(cl)；
	 * 11 = 地面鬼物类型(gt)/原丢出者(go)/拾取槽位(ps)；
	 * 12 = 合并归并(ma)/拾取续链来源(oc)/方块增量轨道(bc)。
	 * 旧 v9/v10/v11 段缺省可读，不迁移写回。
	 */
	public int version = 12;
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

	/**
	 * v12：开段之后发生的方块变更（放置/破坏/活塞等），按段内 tick 顺序回放。
	 *
	 * <p>体积快照只在开段采一次，之后放的方块以前完全看不到；这条轨道补上增量。
	 * 坐标是相对段原点的整数偏移，state 是 {@link MemoryVolume#stateKey} 的稳定键。
	 */
	public final List<BlockChange> blockChanges = new ArrayList<>();

	/** 这一段里已经查过的容器，避免反复翻箱（只在记录期使用，不存档）。 */
	public final transient Set<String> scannedContainers = new HashSet<>();
	/** 记录期间已经做过“打开前快照”的容器；只用于录制，不写进段。 */
	public final transient Set<String> openedContainers = new HashSet<>();

	/**
	 * v10 合成链的段内索引：productCausalId → 共享的 {@link CraftLink}。
	 * 只用于录制期把同一成品的多种材料归并到同一条链；不单独序列化，
	 * 链本身随各材料对象的 {@code cl} 字段落盘，读档后由 linkCraft 按需重建。
	 */
	private final Map<String, CraftLink> craftLinkIndex = new HashMap<>();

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

		/** 落盘快照用的浅拷贝：轨迹帧/装备/动作列表新建，元素共享（只读）。 */
		public Track copyForSave() {
			Track copy = new Track();
			copy.uuid = uuid;
			copy.name = name;
			copy.kind = kind;
			copy.entityType = entityType;
			copy.entitySnbt = entitySnbt;
			copy.frames.addAll(frames);
			copy.gear.addAll(gear);
			copy.actions.addAll(actions);
			return copy;
		}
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
		/** 从哪个容器摸到的；只用于调试和排查，不参与结算。 */
		public String containerKey = "";
		/** 1.19.87：这件成品本次命中的配方 id；非合成物为空串。 */
		public String recipeId = "";

		/** v10：段内被谁拿走（拾取者 UUID 字符串）；空串表示没被拿。 */
		public String pickedBy = "";
		/**
		 * v12：这只地面掉落物已被原版 tryMerge 合并进 {@link #mergedInto}，本体不再存在。
		 *
		 * <p>合并只是「换了个实体装同一批货」，不是「东西离开了世界」：
		 * 回放不铺、可见性不参与、也不计入 targetRemoved，数量与归属统一由合并目标承载。
		 * 旧段没有该字段，按 false 读（行为与 1.19.99 一致）。
		 */
		public boolean mergedAway;
		/**
		 * v12：拾取续链来源。source="carried" 的批次写它来自哪条 ground 批次 id。
		 *
		 * <p>地面批次被捡走后 countAt 归零，合成时 pickBatch 选不中它，
		 * 因果链就在「地面→背包」这个交接点断掉。carried 批次接上这一段：
		 * 它代表「某人背包里那 N 件」，参与备料、挂 craftLinks、结算时按本人背包扣。
		 */
		public String originCausalId = "";
		/** v10：拿走发生的段内 tick；-1 表示没被拿。 */
		public int pickedAt = -1;
		/** v10：累计被拿走的数量；0 表示没被拿。 */
		public int pickedCount = 0;
		/** v10：快照/建模失败（超出录制半径、原容器不存在等）；回放不显示，也不静默补位。 */
		public boolean missing = false;
		/**
		 * v10：材料→成品多对多合成链。
		 *
		 * <p>同一成品多次合成 = 多条 {@link CraftLink}（productCausalId 不同）。
		 * 1.19.71 起这是唯一权威链；v9 的 {@code craftedInto}（ci）字段已删除，
		 * 旧段只有 ci 时按“没有链”处理，不迁移、不猜。
		 */
		public final List<CraftLink> craftLinks = new ArrayList<>();

		/** v11：地面鬼物的鬼类型（{@code CausalLedger.ghostTypeOf(stack)}）；普通物为空串。 */
		public String ghostType = "";
		/** v11：地面鬼物的原丢出者 UUID；仅溯源/显示用，不参与归属判定。 */
		public String ghostOrigin = "";
		/**
		 * v12（1.19.77）：这只地面掉落物被合并进了哪只实体（{@code ground:<dim>#<uuid>}）。
		 *
		 * <p>同一叠东西合并后原实体消失，退出时按原 UUID 已扣不到；有了这条链，
		 * 结算可以顺着合并后的实体/拾取槽把数量追回来，不再一律记“地面物已不存在”。
		 */
		public String mergedInto = "";
		/** v11：拾取事件发生时，拾取者背包内该批落到的槽位；-1 = 未记录。 */
		public int pickedSlot = -1;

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

		/**
		 * v12：这一批在整段里曾经达到过的最大件数（沿 changes 走一遍取峰值）。
		 *
		 * <p>可拿取上限必须用它，不能用 initialCount：地面 4 只原木被原版合并成 1 只后，
		 * initialCount 仍是 1，而真实件数是 4（+2/+1 记在 changes 里）。
		 * 用 initialCount 封顶就会出现「丢四个只出一个」。
		 */
		public int peakCount() {
			int count = initialCount >= 0 ? initialCount : remaining;
			if (count < 0) {
				try {
					ItemStack stack = ItemStack.fromNbt(StringNbtReader.parse(itemSnbt));
					count = stack.isEmpty() ? 0 : stack.getCount();
				} catch (Exception ignored) {
					count = 0;
				}
			}
			count = Math.max(0, count);
			int peak = count;
			List<QuantityChange> ordered = new ArrayList<>(changes);
			ordered.sort((left, right) -> Integer.compare(left.t, right.t));
			for (QuantityChange change : ordered) {
				count = Math.max(0, count + change.delta);
				if (count > peak) {
					peak = count;
				}
			}
			return peak;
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

		/** 落盘快照用的浅拷贝：标量照抄，三个可变集合新建（见 {@link MemorySegment#copyForSave()}）。 */
		public StoredObject copyForSave() {
			StoredObject copy = new StoredObject();
			copy.causalId = causalId;
			copy.itemSnbt = itemSnbt;
			copy.x = x;
			copy.y = y;
			copy.z = z;
			copy.t = t;
			copy.removedAt = removedAt;
			copy.initialCount = initialCount;
			copy.remaining = remaining;
			copy.targetRemoved = targetRemoved;
			copy.sourceSlot = sourceSlot;
			for (QuantityChange change : changes) {
				if (change != null) {
					QuantityChange one = new QuantityChange();
					one.t = change.t;
					one.delta = change.delta;
					copy.changes.add(one);
				}
			}
			copy.owners.addAll(owners);
			copy.source = source;
			copy.containerKey = containerKey;
			copy.recipeId = recipeId;
			copy.pickedBy = pickedBy;
			copy.pickedAt = pickedAt;
			copy.pickedCount = pickedCount;
			copy.missing = missing;
			for (CraftLink link : craftLinks) {
				if (link == null) {
					continue;
				}
				CraftLink one = new CraftLink(link.productCausalId);
				for (PartRef part : link.parts) {
					if (part != null) {
						one.parts.add(new PartRef(part.materialCausalId, part.materialKind,
								part.count, part.itemSnbt));
					}
				}
				copy.craftLinks.add(one);
			}
			copy.ghostType = ghostType;
			copy.ghostOrigin = ghostOrigin;
			copy.mergedInto = mergedInto;
			copy.pickedSlot = pickedSlot;
			copy.mergedAway = mergedAway;
			copy.originCausalId = originCausalId;
			return copy;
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

	/**
	 * v10 一条「材料 → 成品」合成链。
	 *
	 * <p>{@code productCausalId} 是 {@code CausalLedger.CRAFT_PREFIX} 合成单据 id；
	 * {@code parts} 是这一次合成消耗的全部材料（多材料、真实实测数量）。
	 * 同一成品多次合成会产生多条链（productCausalId 不同）。
	 */
	public static final class CraftLink {
		public String productCausalId = "";
		public final List<PartRef> parts = new ArrayList<>();

		public CraftLink() {
		}

		public CraftLink(String productCausalId) {
			this.productCausalId = productCausalId == null ? "" : productCausalId;
		}
	}

	/** v10 合成链里的一种材料引用：因果 id + 种类 + 实测消耗数量 + 1 件装物品 NBT。 */
	public static final class PartRef {
		public String materialCausalId = "";
		public String materialKind = "";
		public int count;
		public String itemSnbt = "";

		public PartRef() {
		}

		public PartRef(String materialCausalId, String materialKind, int count, String itemSnbt) {
			this.materialCausalId = materialCausalId == null ? "" : materialCausalId;
			this.materialKind = materialKind == null ? "" : materialKind;
			this.count = count;
			this.itemSnbt = itemSnbt == null ? "" : itemSnbt;
		}
	}

	/** 一件东西在现实里被目标拿走/放回的数量变化。 */
	public static final class QuantityChange {
		public int t;
		public int delta;
	}

	/**
	 * 落盘用的结构快照：集合全部新建，元素做浅拷贝，体积/地形共享引用。
	 *
	 * <p>为什么需要它：封段之后主线程仍会改段内结构——账本淘汰时
	 * {@link #dropCraftLink} 会从物件的 {@code craftLinks} 里删链，进记忆时会改
	 * {@code missing}。后台保存线程拿到的是同一个段对象，边序列化边删链会抛
	 * ConcurrentModificationException（被兜住 = 这一次保存白丢），严重时写出半新半旧的 JSON。
	 *
	 * <p>这里不去深拷贝三维体积（一段 2.8 MB，64 段全拷等于翻倍内存），
	 * 只保证「集合结构」不再被并发修改；体积在封段后本来就只读。
	 */
	public MemorySegment copyForSave() {
		MemorySegment copy = new MemorySegment();
		copy.id = id;
		copy.version = version;
		copy.owner = owner;
		copy.dimension = dimension;
		copy.x = x;
		copy.y = y;
		copy.z = z;
		copy.startTick = startTick;
		copy.endTick = endTick;
		copy.startEpoch = startEpoch;
		copy.participants.addAll(participants);
		copy.events.addAll(events);
		for (StoredObject object : objects) {
			if (object != null) {
				copy.objects.add(object.copyForSave());
			}
		}
		for (Track track : tracks) {
			if (track != null) {
				copy.tracks.add(track.copyForSave());
			}
		}
		copy.terrain = terrain;
		copy.volume = volume;
		for (BlockChange change : blockChanges) {
			if (change != null) {
				copy.blockChanges.add(new BlockChange(change.t, change.x, change.y, change.z, change.state));
			}
		}
		return copy;
	}

	public boolean hasParticipant(UUID uuid) {		if (uuid == null) {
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

	/**
	 * v12：一次方块变更。t 是段内 tick，x/y/z 是相对段原点的整数偏移，
	 * state 是 {@code minecraft:id[prop=value,...]} 稳定键（与体积快照同一套编码）。
	 */
	public static final class BlockChange {
		public int t;
		public int x;
		public int y;
		public int z;
		public String state = "";

		public BlockChange() {
		}

		public BlockChange(int t, int x, int y, int z, String state) {
			this.t = t;
			this.x = x;
			this.y = y;
			this.z = z;
			this.state = state == null ? "" : state;
		}
	}

	/** 方块增量轨道上限：超出后丢弃最早的，保证单段 JSON 不会被刷方块刷爆。 */
	public static final int MAX_BLOCK_CHANGES = 4096;

	/**
	 * 记一次方块变更。同一 tick 同一坐标只保留最后一次（一次放置引发的连写不必全存）。
	 * 超过上限时丢弃最早的一条，保持轨道有界。
	 */
	public void addBlockChange(int when, int dx, int dy, int dz, String stateKey) {
		if (stateKey == null || stateKey.isEmpty()) {
			return;
		}
		for (int i = blockChanges.size() - 1; i >= 0; i--) {
			BlockChange old = blockChanges.get(i);
			if (old.t != when) {
				break;
			}
			if (old.x == dx && old.y == dy && old.z == dz) {
				old.state = stateKey;
				return;
			}
		}
		if (blockChanges.size() >= MAX_BLOCK_CHANGES) {
			blockChanges.remove(0);
		}
		blockChanges.add(new BlockChange(when, dx, dy, dz, stateKey));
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

	/**
	 * F05 拾取事件（旧四参签名，未记录背包槽）：委托五参版，slot 传 -1。
	 *
	 * <p>1.19.65 起三参/四参旧调用同样会补 {@code addOwner(who)}，
	 * 保证“别人丢、目标捡”的地面物归属拾取者。
	 */
	public StoredObject recordPickup(String causalId, UUID who, int t, int count) {
		return recordPickup(causalId, who, t, count, -1);
	}

	/**
	 * F05 拾取事件：把某件东西被谁、在哪个段内 tick、拿走多少、落到哪个背包槽记到段对象上。
	 *
	 * <p>只在拾取事件点由 PickupMixin 调用，不做每 tick 全容器扫描。
	 * 找不到对应 causalId 的对象时返回 {@code null}（调用方按“未记录的掉落物”处理，
	 * 不在这里硬造对象）。同一对象多次拾取时累计 pickedCount、刷新 pickedAt，
	 * pickedBy 以最后一次拾取者为准（同一批通常只有一个拾取者）。
	 *
	 * <p>1.19.65：{@code who != null} 时除写 pickedBy 外还 {@link StoredObject#addOwner(UUID)}，
	 * 这是“别人丢、目标捡”的地面物能被目标在记忆里看见（enter 可见性）、
	 * 能挂合成链（consumeBatch 的 owns 判定）的关键；{@code slot >= 0} 时写 pickedSlot（ps），
	 * 供结算按拾取槽精确扣减，{@code slot < 0} 保留旧槽位不覆盖。
	 */
	public StoredObject recordPickup(String causalId, UUID who, int t, int count, int slot) {
		if (causalId == null || causalId.isEmpty() || count <= 0) {
			return null;
		}
		StoredObject object = object(causalId);
		if (object == null) {
			return null;
		}
		if (who != null) {
			object.pickedBy = who.toString();
			// 别人丢、目标捡：拾取者必须进 owners，否则 enter 过滤与合成 owns 判定都不成立。
			object.addOwner(who);
		}
		object.pickedAt = Math.max(0, t);
		object.pickedCount = Math.max(0, object.pickedCount + count);
		if (slot >= 0) {
			object.pickedSlot = slot;
		}
		return object;
	}

	/**
	 * 合成链：把一对「材料 → 成品」关系挂到材料对象的 {@link StoredObject#craftLinks} 上。
	 *
	 * <p>同一成品（productCausalId 相同）的多种材料共享同一条 {@link CraftLink}，
	 * 一次合成的全部材料挂完后，每条材料对象上的链都带完整 parts。
	 * 材料对象不存在时静默忽略（不硬造）。1.19.71 起不再同步 v9 的 ci 单链。
	 */
	public void linkCraft(String productCausalId, String materialCausalId, String materialKind,
			int count, String itemSnbt) {
		if (productCausalId == null || productCausalId.isEmpty()
				|| materialCausalId == null || materialCausalId.isEmpty() || count <= 0) {
			return;
		}
		StoredObject material = object(materialCausalId);
		if (material == null) {
			return;
		}
		CraftLink link = craftLinkIndex.get(productCausalId);
		if (link == null) {
			// 段可能是从 v10 JSON 读回来的：段内索引没重建，先在已有对象里找同成品的链共享。
			for (StoredObject existing : objects) {
				for (CraftLink candidate : existing.craftLinks) {
					if (productCausalId.equals(candidate.productCausalId)) {
						link = candidate;
						break;
					}
				}
				if (link != null) {
					break;
				}
			}
			if (link == null) {
				link = new CraftLink(productCausalId);
			}
			craftLinkIndex.put(productCausalId, link);
		}
		PartRef ref = null;
		for (PartRef part : link.parts) {
			if (materialCausalId.equals(part.materialCausalId)) {
				ref = part;
				break;
			}
		}
		if (ref == null) {
			ref = new PartRef();
			ref.materialCausalId = materialCausalId;
			link.parts.add(ref);
		}
		ref.materialKind = materialKind == null ? "" : materialKind;
		ref.count = count;
		ref.itemSnbt = itemSnbt == null ? "" : itemSnbt;
		if (!material.craftLinks.contains(link)) {
			material.craftLinks.add(link);
		}
	}

	/**
	 * 账本单据被淘汰/过期后，清掉段内所有指向该成品 id 的 craftLinks。
	 *
	 * <p>1.19.71 清理补丁：同时清段内索引与每个材料对象的 {@code craftLinks}，
	 * 避免回放还拿着一条 productCausalId 已经查不到 Craft 的坏链。
	 *
	 * @return 实际清掉的链引用数（按对象上的 craftLinks 条目计）
	 */
	public int dropCraftLink(String productCausalId) {
		if (productCausalId == null || productCausalId.isEmpty()) {
			return 0;
		}
		craftLinkIndex.remove(productCausalId);
		int cleared = 0;
		for (StoredObject object : objects) {
			if (object == null || object.craftLinks.isEmpty()) {
				continue;
			}
			int before = object.craftLinks.size();
			object.craftLinks.removeIf(link -> link != null
					&& productCausalId.equals(link.productCausalId));
			cleared += before - object.craftLinks.size();
		}
		return cleared;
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
			if (!object.recipeId.isEmpty()) {
				one.addProperty("rc", object.recipeId);
			}
			if (!object.containerKey.isEmpty()) {
				one.addProperty("ck", object.containerKey);
			}
			// v10 拾取归属：仅非默认值才写，控制段落盘体积。
			if (!object.pickedBy.isEmpty()) {
				one.addProperty("pk", object.pickedBy);
			}
			if (object.pickedAt >= 0) {
				one.addProperty("pkT", object.pickedAt);
			}
			if (object.pickedCount > 0) {
				one.addProperty("pkC", object.pickedCount);
			}
			// v11：地面鬼物类型/原丢出者/拾取槽位，仅非默认值才写盘，控制段落盘体积。
			if (!object.ghostType.isEmpty()) {
				one.addProperty("gt", object.ghostType);
			}
			if (!object.ghostOrigin.isEmpty()) {
				one.addProperty("go", object.ghostOrigin);
			}
			if (!object.mergedInto.isEmpty()) {
				one.addProperty("mg", object.mergedInto);
			}
			if (object.pickedSlot >= 0) {
				one.addProperty("ps", object.pickedSlot);
			}
			if (object.missing) {
				one.addProperty("mi", true);
			}
			if (object.mergedAway) {
				one.addProperty("ma", true);
			}
			if (object.originCausalId != null && !object.originCausalId.isEmpty()) {
				one.addProperty("oc", object.originCausalId);
			}
			if (!object.craftLinks.isEmpty()) {
				JsonArray links = new JsonArray();
				for (CraftLink link : object.craftLinks) {
					JsonObject linkJson = new JsonObject();
					linkJson.addProperty("p", link.productCausalId);
					JsonArray parts = new JsonArray();
					for (PartRef ref : link.parts) {
						JsonObject partJson = new JsonObject();
						partJson.addProperty("m", ref.materialCausalId);
						partJson.addProperty("k", ref.materialKind);
						partJson.addProperty("n", ref.count);
						partJson.addProperty("s", ref.itemSnbt);
						parts.add(partJson);
					}
					linkJson.add("parts", parts);
					links.add(linkJson);
				}
				one.add("cl", links);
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
		if (!blockChanges.isEmpty()) {
			JsonArray blockArray = new JsonArray();
			for (BlockChange change : blockChanges) {
				if (change == null || change.state == null || change.state.isEmpty()) {
					continue;
				}
				JsonArray row = new JsonArray();
				row.add(change.t);
				row.add(change.x);
				row.add(change.y);
				row.add(change.z);
				row.add(change.state);
				blockArray.add(row);
			}
			if (blockArray.size() > 0) {
				json.add("bc", blockArray);
			}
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
				object.recipeId = string(one, "rc", "");
				object.containerKey = string(one, "ck", "");
				// v10 新字段：v9 段全部走默认值，缺省可读、不报“旧格式”、不迁移写回。
				object.pickedBy = string(one, "pk", "");
				object.pickedAt = integer(one, "pkT", -1);
				object.pickedCount = integer(one, "pkC", 0);
				// v11 新字段：v9/v10 段缺省走默认值（"" / "" / -1），不报错、不迁移写回。
				object.ghostType = string(one, "gt", "");
				object.ghostOrigin = string(one, "go", "");
				object.mergedInto = string(one, "mg", "");
				object.pickedSlot = integer(one, "ps", -1);
				object.missing = booleanValue(one, "mi", false);
				object.mergedAway = booleanValue(one, "ma", false);
				object.originCausalId = string(one, "oc", "");
				if (one.has("cl") && one.get("cl").isJsonArray()) {
					for (var linkElement : one.getAsJsonArray("cl")) {
						if (!linkElement.isJsonObject()) {
							continue;
						}
						JsonObject linkJson = linkElement.getAsJsonObject();
						CraftLink link = new CraftLink();
						link.productCausalId = string(linkJson, "p", "");
						if (linkJson.has("parts") && linkJson.get("parts").isJsonArray()) {
							for (var partElement : linkJson.getAsJsonArray("parts")) {
								if (!partElement.isJsonObject()) {
									continue;
								}
								JsonObject partJson = partElement.getAsJsonObject();
								PartRef ref = new PartRef();
								ref.materialCausalId = string(partJson, "m", "");
								ref.materialKind = string(partJson, "k", "");
								ref.count = integer(partJson, "n", 0);
								ref.itemSnbt = string(partJson, "s", "");
								link.parts.add(ref);
							}
						}
						if (!link.productCausalId.isEmpty()) {
							object.craftLinks.add(link);
						}
					}
				}
				// 1.19.71：v9 的 ci 单链不再读取/补齐；旧段只认 craftLinks，没有就按无链处理。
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
						try {
							QuantityChange change = new QuantityChange();
							change.t = values.get(0).getAsInt();
							change.delta = values.get(1).getAsInt();
							object.changes.add(change);
						} catch (RuntimeException bad) {
							// 单条数量变化损坏只跳过这一条，不能让整段/整个玩家时间线加载失败
							ExistenceOrNothingness.LOGGER.warn("[{}] 记忆段 {} 跳过损坏的数量变化条目: {}",
									ExistenceOrNothingness.MOD_ID, segment.id, changeElement, bad);
						}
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
		if (json.has("bc") && json.get("bc").isJsonArray()) {
			for (var element : json.getAsJsonArray("bc")) {
				if (!element.isJsonArray()) {
					continue;
				}
				JsonArray row = element.getAsJsonArray();
				if (row.size() < 5) {
					continue;
				}
				try {
					String key = row.get(4).getAsString();
					if (key == null || key.isEmpty()) {
						continue;
					}
					segment.blockChanges.add(new BlockChange(row.get(0).getAsInt(),
							row.get(1).getAsInt(), row.get(2).getAsInt(), row.get(3).getAsInt(), key));
				} catch (RuntimeException ignored) {
					// 单条坏数据跳过，不影响整段可读
				}
			}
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
						try {
							Frame frame = new Frame();
							frame.t = values.get(0).getAsInt();
							frame.x = values.get(1).getAsFloat();
							frame.y = values.get(2).getAsFloat();
							frame.z = values.get(3).getAsFloat();
							frame.yaw = values.get(4).getAsFloat();
							frame.pitch = values.get(5).getAsFloat();
							frame.flags = values.get(6).getAsInt();
							track.frames.add(frame);
						} catch (RuntimeException bad) {
							// 单条轨迹帧损坏只跳过这一帧，不能让整段/整个玩家时间线加载失败
							ExistenceOrNothingness.LOGGER.warn("[{}] 记忆段 {} 跳过损坏的轨迹帧: {}",
									ExistenceOrNothingness.MOD_ID, segment.id, frameElement, bad);
						}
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
						try {
							Gear gear = new Gear();
							gear.t = values.get(0).getAsInt();
							gear.main = values.get(1).getAsString();
							gear.off = values.get(2).getAsString();
							gear.head = values.get(3).getAsString();
							gear.chest = values.get(4).getAsString();
							gear.legs = values.get(5).getAsString();
							gear.feet = values.get(6).getAsString();
							track.gear.add(gear);
						} catch (RuntimeException bad) {
							// 单条装备条目损坏只跳过这一条，不能让整段/整个玩家时间线加载失败
							ExistenceOrNothingness.LOGGER.warn("[{}] 记忆段 {} 跳过损坏的装备条目: {}",
									ExistenceOrNothingness.MOD_ID, segment.id, gearElement, bad);
						}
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
						try {
							Action action = new Action();
							action.t = values.get(0).getAsInt();
							action.type = values.get(1).getAsInt();
							action.hand = values.get(2).getAsInt();
							track.actions.add(action);
						} catch (RuntimeException bad) {
							// 单条动作条目损坏只跳过这一条，不能让整段/整个玩家时间线加载失败
							ExistenceOrNothingness.LOGGER.warn("[{}] 记忆段 {} 跳过损坏的动作条目: {}",
									ExistenceOrNothingness.MOD_ID, segment.id, actionElement, bad);
						}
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

	private static boolean booleanValue(JsonObject json, String key, boolean fallback) {
		try {
			return json.has(key) && json.get(key).isJsonPrimitive()
					? json.get(key).getAsBoolean() : fallback;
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
