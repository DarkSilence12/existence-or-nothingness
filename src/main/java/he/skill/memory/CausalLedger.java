package he.skill.memory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.block.entity.BrewingStandBlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.inventory.DoubleInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 因果账本：每件唯一物「什么时候、变成过什么、现在在谁手里」。
 *
 * <p>鬼母的时间线记场景，账本记归属和形状：
 * <ul>
 *   <li>被合成掉了 → 记一条链，追溯时顺着链删最后的成品；</li>
 *   <li>放进箱子 → 按「摸过的容器」册子找；</li>
 *   <li>已经被驾驭成鬼 → 清对应鬼槽，等级跟着鬼走；</li>
 *   <li>找不到 → 不硬造，记忆里拿到的复制品收回。</li>
 * </ul>
 *
 * <p><b>不再往物品 NBT 里写随机 id。</b> 早先每件被记录的东西都会被打上
 * {@code eon_causal_id}，结果一叠石头拆成几十个互不相同、永远叠不起来的格子。
 * 现在物品的身份由「它现在在哪」决定：
 * <ul>
 *   <li>鬼眼：主人 + 鬼类型；</li>
 *   <li>容器里的普通物品：容器坐标 + 槽位 + 内容指纹；</li>
 *   <li>地上的普通物品：掉落物实体 UUID；</li>
 *   <li>记忆里的复制品：只在记忆期间带一个 {@code eon_memory_ref}，结算完就摘掉。</li>
 * </ul>
 * 普通物品该叠还是叠，追溯时按位置核对，对不上就收回复制品，不会刷物品。
 *
 * @author 长河
 * @license MIT
 */
public final class CausalLedger {

	/** 旧版本写在物品上的随机 id；只用于迁移和旧存档兜底。 */
	public static final String LEGACY_CAUSAL_KEY = "eon_causal_id";

	/** 记忆复制品标记：只在记忆里/结算前存在。 */
	public static final String MEMORY_TAG = "eon_memory_object";

	/** 记忆复制品对应的账本 id；结算后摘掉。 */
	public static final String MEMORY_REF = "eon_memory_ref";

	/**
	 * 新式记忆复制品的统一标记。
	 *
	 * <p>它只是一个固定布尔值，不写随机 id：同一叠石头仍然能叠，
	 * 但退出、掉线、崩溃重登时能把这批复制品认出来清掉。
	 */
	public static final String MEMORY_COPY = "eon_memory_copy";

	private static final String GHOST_PREFIX = "ghost:";
	private static final String GHOST_SLOT_PREFIX = "ghostslot:";
	private static final String CONTAINER_PREFIX = "container:";
	/** 容器计划键分隔符：sourceCausalId 和 kind 自身都含 '|'，必须用不会出现的控制字符。 */
	private static final String CONTAINER_PLAN_SEP = "\u0001";
	private static final String GROUND_PREFIX = "ground:";
	private static final String INVENTORY_PREFIX = "inventory:";
	/** 普通合成事件的 id：材料 → 成品按数量追溯。 */
	public static final String CRAFT_PREFIX = "craft:";
	/**
	 * v12：拾取续链批次前缀。{@code carried:ground:<dim>#<uuid>} 表示
	 * 「那条地面批次被某人捡进背包后的那 N 件」，结算只扣这个人本人的背包。
	 */
	public static final String CARRIED_PREFIX = "carried:";

	private static final String FILE_NAME = "eon_memory_ledger.json";

	/**
	 * 合成事件最多留这么多条；超了先扔最老的。
	 *
	 * <p>1.19.71：多级合成链需要父单据活到结算，512 条/80 分钟在大批量合成时会把
	 * 二级、三级的父单据提前逐出；提高到 2048 条 / 120 分钟（段窗口 64 分钟 + 余量）。
	 */
	private static final int MAX_CRAFTS = 2048;
	private static final long CRAFT_RETENTION_MS = 120L * 60L * 1000L;
	/** 合成链向下追溯的最大层数；防止坏数据/环状父子关系把结算拖死。 */
	private static final int MAX_CRAFT_DEPTH = 8;
	private static long CRAFT_SEQ;
	/**
	 * 单次 {@link #evictCrafts()} 最多批量淘汰的“零引用且最旧”单据数。
	 * 旧实现每次合成超上限都全量排序 + 每条多轮全表扫描；改成增量计数后，
	 * 每次最多清理 16 条，把单次合成的清理开销摊平。
	 */
	private static final int EVICT_BATCH = 16;
	/** 最近一次服务端 tick（由 MemoryRecorder 每 tick 调 {@link #onServerTick} 刷新），用于 LRU 排序。 */
	private static volatile long serverTick;

	/** 追溯鬼眼时最多翻多少个摸过的容器，防止一次结算卡住主线程。 */
	private static final int MAX_CONTAINER_LOOKUP = 128;

	/** 容器/地面记录保留窗口：时间线 64 分钟 + 余量；更老的段已经不可能再用到。 */
	private static final long CONTAINER_RETENTION_MS = 80L * 60L * 1000L;
	private static final long GROUND_RETENTION_MS = 80L * 60L * 1000L;

	private static final Map<String, Record> RECORDS = new HashMap<>();
	/** 合成事件：一次合成消耗了哪些材料、产出了什么，数量都要留住。 */
	private static final Map<String, Craft> CRAFTS = new HashMap<>();
	/**
	 * 缺口账本（F07）：结算时按“有来源证据”的方式扣完仍没追回的数量，
	 * 按 causalId 聚合数量与原因，落盘 eon_memory_ledger.json 的 shortfalls 节点，
	 * 供 B 组在退出消息里显示；未追回不阻断退出。
	 */
	private static final Map<String, Shortfall> SHORTFALLS = new HashMap<>();
	private static final Object DIRTY_LOCK = new Object();
	private static final AtomicLong CHANGES = new AtomicLong();
	private static final AtomicBoolean SAVING = new AtomicBoolean();
	private static final ExecutorService SAVE_POOL = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "eon-ledger-save");
		thread.setDaemon(true);
		return thread;
	});
	private static volatile Future<?> pendingSave;
	private static volatile boolean dirty;
	private static Path file;

	private CausalLedger() {
	}

	public static final class Record {
		public String causalId = "";
		public String itemId = "";
		public String ghostType = "";
		public String ownerUuid = "";
		public String ownerName = "";
		public String dimension = "minecraft:overworld";
		public long epoch;
		/** 最后一次在游戏里看到它的时间，用来淘汰过期记录。 */
		public long lastSeen;
		public double x;
		public double y;
		public double z;
		public boolean claimed;
		/** 记录时这一批大概有多少件；用于按数量分批结算，不再一扣就整批封死。 */
		public int amount;
		/** 已经从这个 causalId 扣掉了多少件。 */
		public int claimedAmount;
		/** 被合成成了什么。 */
		public String consumedInto = "";
		/** 由什么合成而来。 */
		public String derivedFrom = "";
		public boolean consumed;
		/** v11 拾取证据：最后一次拾取者 UUID 字符串；空串=没有拾取记录。 */
		public String pickedBy = "";
		/** v11 累计拾取数量；同一 causalId 多次拾取累加。 */
		public int pickedCount;
		/** v11 最后一次拾取落到的背包槽；-1=未记录槽位。 */
		public int pickedSlot = -1;
		/** v12 拾取时该批的内容 kind（{@link #kindOf}，去本模组标签后的物品+NBT）；""=无拾取证据。 */
		public String pickedKind = "";
		/**
		 * v12 目标把该批转移到的位置：""=未知（仍在本人身上/未写回）；
		 * {@code ender:<slot>}=末影箱某槽；{@code container:<dim>@x,y,z#slot}=某世界容器某槽。
		 */
		public String movedWhere = "";
		/** v13（1.19.77）：地面掉落物合并进的新实体 causalId；空串=未合并。 */
		public String mergedInto = "";
		/** v14（1.20.0）：carried 批次的来源地面批次 causalId；空串=不是随身续链批次。 */
		public String originCausalId = "";

		/** 保存时给工作线程用的快照，避免边写边改。 */
		public Record copy() {
			Record copy = new Record();
			copy.causalId = causalId;
			copy.itemId = itemId;
			copy.ghostType = ghostType;
			copy.ownerUuid = ownerUuid;
			copy.ownerName = ownerName;
			copy.dimension = dimension;
			copy.epoch = epoch;
			copy.lastSeen = lastSeen;
			copy.x = x;
			copy.y = y;
			copy.z = z;
			copy.claimed = claimed;
			copy.amount = amount;
			copy.claimedAmount = claimedAmount;
			copy.consumedInto = consumedInto;
			copy.derivedFrom = derivedFrom;
			copy.consumed = consumed;
			copy.pickedBy = pickedBy;
			copy.pickedCount = pickedCount;
			copy.pickedSlot = pickedSlot;
			copy.pickedKind = pickedKind;
			copy.movedWhere = movedWhere;
			copy.mergedInto = mergedInto;
			copy.originCausalId = originCausalId;
			return copy;
		}
	}

	/** 一件被合成消耗掉的材料：种类 + 当次消耗数量 + 原样 NBT（回溯时按种类扣）。 */
	public static final class Part {
		public String kind = "";
		public String itemSnbt = "";
		public int amount;
		/**
		 * 1.19.71：这块材料本身是哪张合成单据的产物（{@code craft:...}）。
		 *
		 * <p>空串 = 这张单据记录时它来自容器/地面/背包原始物，链到此为止；
		 * 非空 = 它也是合成出来的，结算回扣不足时沿这条父边继续向下追。
		 */
		public String parentCraftId = "";
		/**
		 * 1.19.95：这张单据记录时该材料实际扣的是哪个段内批次。
		 *
		 * <p>与 {@link #parentCraftId} 不同，它可以指向 container/ground/station 等非合成来源；
		 * 结算时如果父合成链是空的，会沿这个批次继续回扣，避免“原木来自箱子→木板”这种链
		 * 在进入记忆后退化成 no-parent。空串=记录时没有选中任何批次。
		 */
		public String sourceCausalId = "";

		public Part copy() {
			Part copy = new Part();
			copy.kind = kind;
			copy.itemSnbt = itemSnbt;
			copy.amount = amount;
			copy.parentCraftId = parentCraftId;
			copy.sourceCausalId = sourceCausalId;
			return copy;
		}
	}

	/** 造一件单体材料模板（供合成/站点录制共用）；空栈返回 null。 */
	public static Part partOf(ItemStack stack, int amount) {
		if (stack == null || stack.isEmpty() || amount <= 0) {
			return null;
		}
		Part part = new Part();
		part.kind = kindOf(stack);
		ItemStack one = stack.copy();
		one.setCount(1);
		part.itemSnbt = one.writeNbt(new NbtCompound()).toString();
		part.amount = amount;
		return part;
	}

	/**
	 * 一次普通合成：输入若干材料，输出一件成品。
	 *
	 * <p>材料被吃进成品以后，现实里已经找不到那些材料了；施术者在记忆里拿走成品、
	 * 而目标现实中已经没有成品时，只能顺着这张单据回扣材料。数量按
	 * {@code 成品数量 : 材料数量} 等比换算，不允许整叠乱扣。
	 */
	public static final class Craft {
		public String id = "";
		public String kind = "";
		public String itemId = "";
		public int amount;
		/** 1.19.87：本次合成命中的配方 id（如 minecraft:oak_fence）；空串=未匹配到配方。 */
		public String recipeId = "";
		public String crafter = "";
		public String dimension = "minecraft:overworld";
		public long epoch;
		public double x;
		public double y;
		public double z;
		public final List<Part> parts = new ArrayList<>();
		/**
		 * 被引用计数（运行时增量维护，不写存档）：指向本单据的 Part.parentCraftId 边数
		 * 与 Record.derivedFrom 边数之和。淘汰只选 {@code refCount<=0} 的单据；
		 * 载入后由 {@link #rebuildCraftRefCounts()} 全量重建。
		 */
		public transient int refCount;
		/** 最后触碰的服务端 tick（{@link #craft(String)} 查询或创建时刷新），LRU 淘汰排序用；不写存档。 */
		public transient long lastTouchTick;

		public Craft copy() {
			Craft copy = new Craft();
			copy.id = id;
			copy.kind = kind;
			copy.itemId = itemId;
			copy.amount = amount;
			copy.recipeId = recipeId;
			copy.crafter = crafter;
			copy.dimension = dimension;
			copy.epoch = epoch;
			copy.x = x;
			copy.y = y;
			copy.z = z;
			copy.refCount = refCount;
			copy.lastTouchTick = lastTouchTick;
			for (Part part : parts) {
				Part one = new Part();
				one.kind = part.kind;
				one.itemSnbt = part.itemSnbt;
				one.amount = part.amount;
				one.parentCraftId = part.parentCraftId;
				one.sourceCausalId = part.sourceCausalId;
				copy.parts.add(one);
			}
			return copy;
		}
	}

	/**
	 * 一笔未追回缺口（F07 缺口账本）。
	 *
	 * <p>同一 causalId 的多次缺口聚合到同一个 {@code Shortfall}：amount 累加，
	 * reasons 去重保留最近若干条。B 组退出消息直接遍历 {@link #shortfalls()}。
	 */
	public static final class Shortfall {
		public String causalId = "";
		public int amount;
		public final List<String> reasons = new ArrayList<>();
		public long epoch;

		public Shortfall() {
		}

		public Shortfall(String causalId, int amount, String reason, long epoch) {
			this.causalId = causalId == null ? "" : causalId;
			this.amount = amount;
			this.epoch = epoch;
			if (reason != null && !reason.isEmpty()) {
				this.reasons.add(reason);
			}
		}

		public Shortfall copy() {
			Shortfall copy = new Shortfall();
			copy.causalId = causalId;
			copy.amount = amount;
			copy.epoch = epoch;
			copy.reasons.addAll(reasons);
			return copy;
		}
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(CausalLedger::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			ServerPlayerEntity player = handler.player;
			if (player == null) {
				return;
			}
			// 旧版本把随机 id 写进了物品；上线先摘掉，再清掉残留的记忆复制品。
			boolean changed = purgeMemoryCopies(player) > 0;
			changed |= sanitizeInventory(player.getInventory(), true);
			if (changed) {
				compactInventory(player.getInventory());
			}
			if (sanitizeInventory(player.getEnderChestInventory(), true)) {
				compactInventory(player.getEnderChestInventory());
				changed = true;
			}
			if (changed) {
				syncInventory(player);
			}
		});
	}

	// ------------------------------------------------------------------
	// 身份
	// ------------------------------------------------------------------

	public static String ghostTypeOf(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BaseGhostEyeItem ghost)) {
			return "";
		}
		return ghost.getGhostType() == null ? "" : ghost.getGhostType();
	}

	/** 一件鬼眼的身份：主人 + 鬼类型。同一种鬼眼不管有几只，都是同一类东西。 */
	public static String ghostId(UUID owner, String ghostType) {
		if (owner == null || ghostType == null || ghostType.isEmpty()) {
			return "";
		}
		return GHOST_PREFIX + owner + ":" + ghostType;
	}

	/**
	 * 鬼槽里的鬼是 NBT 里的一件物品，每次读出来都是新副本，不能往上写随机 id。
	 * 用「主人 + 槽位 + 鬼类型」算一个稳定 id，重登、重读都不变。
	 */
	public static String ghostSlotId(UUID owner, int slot, String ghostType) {
		return GHOST_SLOT_PREFIX + (owner == null ? "" : owner) + ":" + slot + ":"
				+ (ghostType == null ? "" : ghostType);
	}
	public static boolean isUniqueGhostItem(ItemStack stack) {
		return stack != null && !stack.isEmpty() && stack.getItem() instanceof BaseGhostEyeItem;
	}

	/** 容器里的普通物品：容器坐标 + 槽位 + 物品种类；数量单独记，部分拿取不会换 id。 */
	public static String containerId(String dimension, BlockPos pos, int slot, ItemStack stack) {
		if (dimension == null || pos == null || stack == null || stack.isEmpty() || slot < 0) {
			return "";
		}
		return CONTAINER_PREFIX + dimension + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
				+ "#" + slot + "#" + kindOf(stack);
	}

	/** 地上的普通物品：维度 + 掉落物实体 UUID；实体被捡走/合并后就对不上。 */
	public static String groundId(String dimension, ItemEntity entity) {
		if (dimension == null || entity == null) {
			return "";
		}
		return GROUND_PREFIX + dimension + "#" + entity.getUuid();
	}
	/**
	 * 内容指纹：物品 id + 数量 + 去掉本模组几个键之后的 NBT 哈希。
	 * 只用来核对“这个槽里还是不是当初那叠东西”，不写进物品。
	 */
	public static String fingerprint(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "0";
		}
		NbtCompound nbt = stack.getNbt() == null ? new NbtCompound() : stack.getNbt().copy();
		nbt.remove(LEGACY_CAUSAL_KEY);
		nbt.remove(MEMORY_TAG);
		nbt.remove(MEMORY_REF);
		nbt.remove(MEMORY_COPY);
		String snbt = nbt.isEmpty() ? "" : nbt.toString();
		String base = Registries.ITEM.getId(stack.getItem()) + "|" + stack.getCount() + "|" + snbt;
		return Integer.toHexString(base.hashCode());
	}

	public static boolean isMemoryCopy(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.hasNbt()) {
			return false;
		}
		NbtCompound nbt = stack.getNbt();
		return nbt.getBoolean(MEMORY_TAG) || nbt.getBoolean(MEMORY_COPY);
	}

	/** 结算成功后把一件记忆复制品变成真品：只摘统一标记，不碰物品原有 NBT。 */
	public static void stripMemoryCopy(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.hasNbt()) {
			return;
		}
		NbtCompound nbt = stack.getNbt();
		nbt.remove(MEMORY_TAG);
		nbt.remove(MEMORY_REF);
		nbt.remove(MEMORY_COPY);
		if (nbt.isEmpty()) {
			stack.setNbt(null);
		}
	}
	/** 旧版本写在物品上的随机 id。 */
	public static String legacyCausalId(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.hasNbt()) {
			return "";
		}
		return stack.getNbt().getString(LEGACY_CAUSAL_KEY);
	}

	// ------------------------------------------------------------------
	// 迁移：把旧版本写进物品的随机 id 摘掉
	// ------------------------------------------------------------------

	/**
	 * 摘掉旧版本写在单件物品上的 {@code eon_causal_id}。
	 * 记忆复制品不动（它们靠「拿取订单 + 种类」结算，与物品上的 id 无关）。
	 *
	 * @return 是否改动过
	 */
	public static boolean sanitizeStack(ItemStack stack) {
		return sanitizeStack(stack, false);
	}

	/**
	 * @param deep 是否连背包/潜影盒里嵌套的物品 NBT 一起清；
	 *             上线和开箱时用 true，每秒扫描用 false，避免反复走整棵 NBT。
	 */
	public static boolean sanitizeStack(ItemStack stack, boolean deep) {
		if (stack == null || stack.isEmpty() || !stack.hasNbt() || isMemoryCopy(stack)) {
			return false;
		}
		NbtCompound nbt = stack.getNbt();
		boolean changed = stripOwnKeys(nbt);
		if (deep && !nbt.isEmpty()) {
			changed |= stripKeysDeep(nbt, 0);
		}
		if (nbt.isEmpty()) {
			stack.setNbt(null);
		}
		return changed;
	}

	private static boolean stripOwnKeys(NbtCompound nbt) {
		boolean changed = false;
		if (nbt.contains(LEGACY_CAUSAL_KEY)) {
			nbt.remove(LEGACY_CAUSAL_KEY);
			changed = true;
		}
		if (nbt.contains(MEMORY_REF)) {
			nbt.remove(MEMORY_REF);
			changed = true;
		}
		return changed;
	}

	/**
	 * 递归清掉背包/潜影盒里嵌套物品上的旧 id。
	 * 带 {@code eon_memory_object} 的复制品整棵跳过，免得把结算引用也摘掉。
	 */
	private static boolean stripKeysDeep(NbtElement element, int depth) {
		if (element == null || depth > 6) {
			return false;
		}
		boolean changed = false;
		if (element instanceof NbtCompound compound) {
			if (compound.getBoolean(MEMORY_TAG)) {
				return false;
			}
			changed = stripOwnKeys(compound);
			for (String key : new ArrayList<>(compound.getKeys())) {
				changed |= stripKeysDeep(compound.get(key), depth + 1);
			}
		} else if (element instanceof NbtList list) {
			for (int i = 0; i < list.size(); i++) {
				changed |= stripKeysDeep(list.get(i), depth + 1);
			}
		}
		return changed;
	}

	/** 把一个容器/背包里的旧标签全部摘掉（只清顶层）。 */
	public static boolean sanitizeInventory(Inventory inventory) {
		return sanitizeInventory(inventory, false);
	}

	/** @param deep 是否连嵌套的背包/潜影盒内容一起清。 */
	public static boolean sanitizeInventory(Inventory inventory, boolean deep) {
		if (inventory == null) {
			return false;
		}
		boolean changed = false;
		for (int i = 0; i < inventory.size(); i++) {
			if (sanitizeStack(inventory.getStack(i), deep)) {
				changed = true;
			}
		}
		return changed;
	}

	/**
	 * 把背包里因为旧标签被拆开的同类物品重新并回去。
	 *
	 * <p>只做「往后找完全相同的叠」这一件事，不移动物品、不改变槽位顺序，
	 * 装不下的部分留在原格；护甲/工具这种最大堆叠为 1 的不会被并。
	 *
	 * @return 是否改动过
	 */
	public static boolean compactInventory(Inventory inventory) {
		if (inventory == null) {
			return false;
		}
		// 玩家背包只并主背包 36 格：别把副手/护甲里的东西吸进主背包。
		int size = inventory instanceof net.minecraft.entity.player.PlayerInventory
				? 36 : inventory.size();
		boolean changed = false;
		for (int i = 0; i < size; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack)) {
				continue;
			}
			int max = stack.getMaxCount();
			if (stack.getCount() >= max) {
				continue;
			}
			for (int j = i + 1; j < size && stack.getCount() < max; j++) {
				ItemStack other = inventory.getStack(j);
				if (other.isEmpty() || isMemoryCopy(other)
						|| !ItemStack.canCombine(stack, other)) {
					continue;
				}
				int move = Math.min(max - stack.getCount(), other.getCount());
				if (move <= 0) {
					continue;
				}
				stack.increment(move);
				other.decrement(move);
				if (other.isEmpty()) {
					inventory.setStack(j, ItemStack.EMPTY);
				}
				changed = true;
			}
		}
		return changed;
	}

	// ------------------------------------------------------------------
	// 记录
	// ------------------------------------------------------------------

	/** 服务端直接改背包后，把结果推给客户端，免得看起来没变。 */
	private static void syncInventory(ServerPlayerEntity player) {
		try {
			player.playerScreenHandler.sendContentUpdates();
		} catch (Throwable ignored) {
			// 界面还没建好时忽略
		}
	}

	/** 每秒扫一遍所有在线玩家的背包，只认鬼眼；普通物品不再发 id。 */
	public static void scanInventories(MinecraftServer server) {
		if (server == null) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			var inventory = player.getInventory();
			if (sanitizeInventory(inventory)) {
				compactInventory(inventory);
				syncInventory(player);
			}
			String dimension = player.getWorld().getRegistryKey().getValue().toString();
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (stack.isEmpty() || isMemoryCopy(stack)) {
					continue;
				}
				String type = ghostTypeOf(stack);
				if (type.isEmpty()) {
					continue;
				}
				observe(player, ghostId(player.getUuid(), type), stack, dimension,
						player.getX(), player.getY(), player.getZ());
			}
		}
	}

	/** 记录一件东西现在在谁手里、在什么位置。 */
	public static void observe(ServerPlayerEntity player, String causalId, ItemStack stack,
			String dimension, double x, double y, double z) {
		if (player == null || causalId == null || causalId.isEmpty()
				|| stack == null || stack.isEmpty()) {
			return;
		}
		Record record = RECORDS.get(causalId);
		String owner = player.getUuid().toString();
		String itemId = Registries.ITEM.getId(stack.getItem()).toString();
		String ghostType = ghostTypeOf(stack);
		if (record == null) {
			record = new Record();
			record.causalId = causalId;
			record.itemId = itemId;
			record.ghostType = ghostType;
			record.ownerUuid = owner;
			record.ownerName = player.getName().getString();
			record.dimension = dimension;
			record.epoch = System.currentTimeMillis();
			record.lastSeen = record.epoch;
			record.x = x;
			record.y = y;
			record.z = z;
			record.amount = stack.getCount();
			RECORDS.put(causalId, record);
			markDirty();
			return;
		}
		long now = System.currentTimeMillis();
		boolean seen = false;
		if (now - record.lastSeen > 60_000L) {
			// 一分钟才刷一次时间戳并落脏，保证活跃记录重启后不会被当成过期数据裁掉。
			record.lastSeen = now;
			seen = true;
		}
		boolean changed = false;
		if (!owner.equals(record.ownerUuid)) {
			record.ownerUuid = owner;
			record.ownerName = player.getName().getString();
			record.epoch = now;
			changed = true;
		}
		if (!dimension.equals(record.dimension)
				|| Math.abs(record.x - x) > 0.01 || Math.abs(record.y - y) > 0.01
				|| Math.abs(record.z - z) > 0.01) {
			record.dimension = dimension;
			record.x = x;
			record.y = y;
			record.z = z;
			changed = true;
		}
		if (record.itemId.isEmpty()) {
			record.itemId = itemId;
			changed = true;
		}
		if (record.ghostType.isEmpty() && !ghostType.isEmpty()) {
			record.ghostType = ghostType;
			changed = true;
		}
		if (stack.getCount() > record.amount) {
			record.amount = stack.getCount();
			changed = true;
		}
		if (changed || seen) {
			markDirty();
		}
	}

	/** pendingPickupRecords 单次最多返回的待处理拾取记录条数（按 lastSeen 倒序截断）。 */
	private static final int PENDING_PICKUP_LIMIT = 32;

	/**
	 * 1.19.66：五参主干，把一次拾取证据记到账本 {@link Record} 上（C 组 onPickup 转调），
	 * 额外落拾取时该批的内容 kind（{@code pickedKind}，用于受限回退的种类校验）。
	 *
	 * <p>与段对象 {@code MemorySegment.recordPickup} 互补：账本记录随
	 * {@code eon_memory_ledger.json} 落盘，{@link #removeAmountFromPresent} 直接读
	 * {@code record.pickedSlot/pickedCount/pickedKind} 做精确扣减，不依赖段对象、重启后仍可追溯。
	 *
	 * <p>同一 causalId 多次拾取：{@code pickedCount} 累加，{@code pickedBy} 与
	 * {@code pickedSlot} 以最后一次为准（{@code slot<0} 表示本次未记录槽位，仍按最后一次写入）；
	 * {@code pickedKind} 每次覆盖为最新的<b>非空</b>值，本次读不到 kind（空串）时保留已有值，
	 * 避免一次 kind 解析失败把先前证据抹掉。{@code who==null} 或 {@code count<=0} 时忽略。
	 * 账本里还没有该 causalId 时补一条最小记录，保证拾取证据不依赖 observe 建账时序而丢失。
	 */
	public static void notePickup(String causalId, UUID who, int count, int slot, String pickedKind) {
		if (causalId == null || causalId.isEmpty() || who == null || count <= 0) {
			return;
		}
		Record record = RECORDS.get(causalId);
		if (record == null) {
			record = new Record();
			record.causalId = causalId;
			long now = System.currentTimeMillis();
			record.epoch = now;
			record.lastSeen = now;
			RECORDS.put(causalId, record);
		}
		record.pickedBy = who.toString();
		record.pickedCount += count;
		record.pickedSlot = slot;
		if (pickedKind != null && !pickedKind.isEmpty()) {
			record.pickedKind = pickedKind;
		}
		markDirty();
	}

	/**
	 * v14（1.20.0）：地面实体的实际件数变多时（原版 tryMerge 把旁边同类并了进来），
	 * 把账本的记录总量抬到新值。只增不减，且不低于已扣量，避免把已结算的部分回退。
	 *
	 * <p>不修这里就会出现「记忆里丢四个只出一个」：段对象靠 changes 记到了 4，
	 * 账本 record.amount 还停在 1，{@code removeAmountFromPresent} 一开头就按
	 * {@code claimedAmount >= amount} 把整单封死。
	 */
	public static void noteGroundCount(String causalId, int count) {
		if (causalId == null || causalId.isEmpty() || count <= 0) {
			return;
		}
		Record record = RECORDS.get(causalId);
		if (record == null) {
			return;
		}
		int wanted = Math.max(count, record.claimedAmount);
		if (wanted > record.amount) {
			record.amount = wanted;
			record.lastSeen = System.currentTimeMillis();
			markDirty();
		}
	}

	/**
	 * v14（1.20.0）：登记一条拾取续链（carried）批次的账本记录。
	 *
	 * <p>语义：{@code who} 这个人从 {@code originCausalId} 那条地面批次里捡了 {@code count} 件
	 * 进背包，落在 {@code slot} 槽。结算只认这个人本人的持有面，绝不跨玩家。
	 * 同一 carried id 多次拾取累加 amount 与 pickedCount。
	 */
	public static void noteCarried(String carriedId, String originCausalId, UUID who, int count,
			int slot, String kind, String dimension) {
		if (carriedId == null || carriedId.isEmpty() || who == null || count <= 0) {
			return;
		}
		Record record = RECORDS.get(carriedId);
		long now = System.currentTimeMillis();
		if (record == null) {
			record = new Record();
			record.causalId = carriedId;
			record.epoch = now;
			RECORDS.put(carriedId, record);
		}
		record.lastSeen = now;
		record.originCausalId = originCausalId == null ? "" : originCausalId;
		record.ownerUuid = who.toString();
		record.dimension = dimension == null || dimension.isEmpty() ? record.dimension : dimension;
		record.pickedBy = who.toString();
		record.pickedCount += count;
		record.amount += count;
		if (slot >= 0) {
			record.pickedSlot = slot;
		}
		if (kind != null && !kind.isEmpty()) {
			record.pickedKind = kind;
			record.itemId = kind;
		}
		Record origin = RECORDS.get(record.originCausalId);
		if (origin != null) {
			record.ghostType = origin.ghostType;
			record.x = origin.x;
			record.y = origin.y;
			record.z = origin.z;
		}
		markDirty();
	}

	/** 1.19.65 四参兼容重载：kind 未知，委托五参版传空串（不覆盖已有 pickedKind）。 */
	public static void notePickup(String causalId, UUID who, int count, int slot) {
		notePickup(causalId, who, count, slot, "");
	}

	/**
	 * 1.19.66：写回目标把该批拾取物转移到的位置 {@code movedWhere}（C 组只在开/关界面事件点调用，
	 * 不做每 tick 扫描）。
	 *
	 * <p>格式：{@code ender:<slot>}（末影箱某槽）或
	 * {@code container:<dim>@x,y,z#slot}（某世界容器某槽）；传空串表示清空（如该批已离开记录位置）。
	 * {@code causalId} 为空或账本里<b>不存在</b>该 Record 时直接忽略，<b>不硬造</b>记录
	 * （与 {@link #notePickup} 缺账补最小记录的口径不同：迁移写回必须先有拾取/观察证据）。
	 */
	public static void noteMoved(String causalId, String where) {
		if (causalId == null || causalId.isEmpty()) {
			return;
		}
		Record record = RECORDS.get(causalId);
		if (record == null) {
			return;
		}
		record.movedWhere = where == null ? "" : where;
		markDirty();
	}

	/**
	 * 1.19.77：记录「这只地面掉落物被合并进了哪只新实体」。
	 *
	 * <p>只写已有 Record，不硬造；合并链只在原实体已经消失时由录制侧写入。
	 */
	public static void markMerged(String causalId, String mergedInto) {
		if (causalId == null || causalId.isEmpty()
				|| mergedInto == null || mergedInto.isEmpty()) {
			return;
		}
		Record record = RECORDS.get(causalId);
		if (record == null) {
			return;
		}
		record.mergedInto = mergedInto;
		markDirty();
	}

	/**
	 * 1.19.66：列出某玩家「已拾取、但尚未写回迁移位置」的待处理记录副本，供 C 组关屏写回遍历。
	 *
	 * <p>条件（契约第三节逐字）：{@code pickedBy == who.toString()} 且 {@code pickedKind} 非空
	 * 且 {@code movedWhere} 为空。返回的是 {@link Record#copy()} 副本，调用方遍历/改字段都不会
	 * 影响账本；按 {@code lastSeen} 倒序（最近的在前），最多 {@value #PENDING_PICKUP_LIMIT} 条。
	 * 已写回 movedWhere 的记录不再返回，避免每次关屏都把同一批反复扫描、误改写位置。
	 */
	public static List<Record> pendingPickupRecords(UUID who) {
		List<Record> out = new ArrayList<>();
		if (who == null) {
			return out;
		}
		String whoId = who.toString();
		for (Record record : RECORDS.values()) {
			if (record == null || !whoId.equals(record.pickedBy)) {
				continue;
			}
			if (record.pickedKind == null || record.pickedKind.isEmpty()) {
				continue;
			}
			if (record.movedWhere != null && !record.movedWhere.isEmpty()) {
				continue;
			}
			out.add(record.copy());
		}
		out.sort((a, b) -> Long.compare(b.lastSeen, a.lastSeen));
		if (out.size() > PENDING_PICKUP_LIMIT) {
			return new ArrayList<>(out.subList(0, PENDING_PICKUP_LIMIT));
		}
		return out;
	}

	/**
	 * 合成时把输入和输出接上因果链。
	 *
	 * <p>分两套：
	 * <ul>
	 *   <li>鬼眼仍走旧的「唯一物派生链」，鬼槽/鬼眼身份靠这条；</li>
	 *   <li>普通物品写一张带数量的合成单据，材料被成品吃掉以后仍能按比例追回来。
	 *       普通物品不写唯一 NBT，一叠木板还是能叠。</li>
	 * </ul>
	 */
	public static void recordCraft(ServerPlayerEntity player, Inventory input, ItemStack output) {
		// 兼容重载：无实测消耗数组时委托四参版传 null，材料 amount 保持 collectParts 既有语义（每格 1）。
		recordCraft(player, input, output, null);
	}

	/**
	 * 合成单据的<b>唯一账本入口</b>（T11，C 组 MemoryRecorder 转调），返回本次单据 id。
	 *
	 * <p>流程：{@link #collectParts} 收集材料 → 若 {@code consumed} 与 parts 同长，按同序把
	 * 实测消耗量写入 {@link Part#amount}（差值 &lt;=0 的格子不进 parts）→ {@link #recordCraftParts}
	 * 落一条 Craft（父链由调用方按段内批次给出）→ 再执行鬼眼 derivedFrom/consumedInto/observe 父链。
	 * 全程只落一条 Craft；同一成品多次合成 = 多条单据（每次调用一个新 id）。
	 *
	 * <p>1.19.71 起，普通物品的父链不再靠 {@code consumedInto} 猜，而是由
	 * {@link Part#parentCraftId} 显式记录；本入口没有段上下文时父链留空。
	 */
	public static String recordCraft(ServerPlayerEntity player, Inventory input, ItemStack output,
			int[] consumed) {
		if (player == null || input == null || output == null || output.isEmpty()) {
			return "";
		}
		// 普通成品：先立一张带数量的合成单据（唯一 Craft 入口）。
		List<Part> parts = collectParts(input);
		if (consumed != null && consumed.length == parts.size()) {
			// 实测差值>0 才保留，<=0 的格子不进 parts。按原始下标 i 对齐。
			List<Part> measured = new ArrayList<>();
			for (int i = 0; i < parts.size(); i++) {
				int used = consumed[i];
				if (used > 0) {
					Part part = parts.get(i);
					part.amount = used;
					measured.add(part);
				}
			}
			parts = measured;
		}
		String craftId = recordCraftParts(player, parts, output, null);
		String outType = ghostTypeOf(output);
		if (outType.isEmpty()) {
			return craftId;
		}
		List<String> parents = new ArrayList<>();
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack)) {
				continue;
			}
			String type = ghostTypeOf(stack);
			if (!type.isEmpty()) {
				parents.add(ghostId(player.getUuid(), type));
				continue;
			}
			String legacy = legacyCausalId(stack);
			if (!legacy.isEmpty()) {
				parents.add(legacy);
			}
		}
		if (parents.isEmpty()) {
			return craftId;
		}
		String outId = ghostId(player.getUuid(), outType);
		if (outId.isEmpty()) {
			return craftId;
		}
		observe(player, outId, output, player.getWorld().getRegistryKey().getValue().toString(),
				player.getX(), player.getY(), player.getZ());
		Record out = RECORDS.get(outId);
		if (out == null) {
			out = new Record();
			out.causalId = outId;
			out.itemId = Registries.ITEM.getId(output.getItem()).toString();
			out.ghostType = outType;
			out.ownerUuid = player.getUuid().toString();
			out.ownerName = player.getName().getString();
			out.dimension = player.getWorld().getRegistryKey().getValue().toString();
			out.epoch = System.currentTimeMillis();
			out.lastSeen = out.epoch;
			RECORDS.put(outId, out);
		}
		// 走统一 helper：若 parent 恰好是存活 craft id 会同步维护引用计数，否则对 craft 表无影响。
		setRecordDerivedFrom(out, parents.get(0));
		for (String parent : parents) {
			Record record = RECORDS.get(parent);
			if (record != null) {
				record.consumedInto = outId;
				record.consumed = true;
			}
		}
		markDirty();
		return craftId;
	}

	/**
	 * 1.19.71：直接按材料清单落一条合成单据（站点/通用入口）。
	 *
	 * <p>与 {@link #recordCraft} 的输入格版本共用 {@link #recordCraftEvent}，区别只在于材料已经
	 * 由调用方按实测消耗算好，且可以显式传入「每个材料种类由哪张父单据产出」。
	 * 父链缺失就留空，结算时按缺口如实上报，不做任何按种类/就近猜测。
	 *
	 * @param parentCraftByKind kind → 产出该材料批次的 craft id；null 表示父链全部未知
	 */
	/** 把材料清单压成一行日志：kind×amount@parent。 */
	static String traceParts(List<Part> parts) {
		if (parts == null) {
			return "null";
		}
		StringBuilder builder = new StringBuilder();
		for (Part part : parts) {
			if (builder.length() > 0) {
				builder.append(", ");
			}
			builder.append(part == null ? "null"
					: part.kind + "x" + part.amount + "@" + part.parentCraftId
							+ (part.sourceCausalId == null || part.sourceCausalId.isEmpty()
									? "" : "~" + part.sourceCausalId));
		}
		return builder.toString();
	}

	/** 把 kind→父单据 映射压成一行日志。 */
	static String traceParents(Map<String, String> parents) {
		if (parents == null) {
			return "null";
		}
		StringBuilder builder = new StringBuilder();
		for (Map.Entry<String, String> entry : parents.entrySet()) {
			if (builder.length() > 0) {
				builder.append(", ");
			}
			builder.append(entry.getKey()).append("->").append(entry.getValue());
		}
		return builder.toString();
	}

	public static String recordCraftParts(ServerPlayerEntity player, List<Part> parts, ItemStack output,
			Map<String, String> parentCraftByKind) {
		return recordCraftParts(player, parts, output, parentCraftByKind,
				player == null ? 0.0 : player.getX(), player == null ? 0.0 : player.getY(),
				player == null ? 0.0 : player.getZ());
	}

	/**
	 * 带站点坐标的合成单据。普通工作台/玩家合成走无坐标重载（玩家脚下）；
	 * 炉子/酿造台/切石机/锻造台必须传入真实方块中心，否则单据的 x/y/z 只等于玩家位置，
	 * 退出追溯时找不到输出槽，成品会留在站点里永远回扣失败。
	 */
	public static String recordCraftParts(ServerPlayerEntity player, List<Part> parts, ItemStack output,
			Map<String, String> parentCraftByKind, double x, double y, double z) {
		return recordCraftParts(player, parts, output, parentCraftByKind, "", x, y, z);
	}

	/**
	 * 带配方 id 的合成单据。recipeId 只做溯源证据，不参与扣减；空串表示没有匹配到配方。
	 */
	public static String recordCraftParts(ServerPlayerEntity player, List<Part> parts, ItemStack output,
			Map<String, String> parentCraftByKind, String recipeId, double x, double y, double z) {
		return recordCraftParts(player, parts, output, parentCraftByKind, null, recipeId, x, y, z);
	}

	/**
	 * 1.19.95：带“实际扣到的来源批次”的合成单据。
	 *
	 * <p>sourceByKind 可以给 container/ground 等非合成批次 id；这些来源没有父合成单据，
	 * 但结算时必须能从对应容器/地面继续回扣，否则 from-container 的木板会在 ensure 处断成
	 * {@code reason=no-parent}。URL 只存批次 id，不改变材料消耗量。
	 */
	public static String recordCraftParts(ServerPlayerEntity player, List<Part> parts, ItemStack output,
			Map<String, String> parentCraftByKind, Map<String, String> sourceByKind,
			String recipeId, double x, double y, double z) {
		TraceLog.log("recordCraftParts entry player=%s output=%s recipe=%s x%d parts=[%s] parentByKind=%s",
				player == null ? "null" : player.getName().getString(),
				output == null ? "null" : kindOf(output) + "x" + output.getCount(),
				recipeId == null || recipeId.isEmpty() ? "-" : recipeId,
				output == null ? 0 : output.getCount(), traceParts(parts), parentCraftByKind);
		if (player == null || parts == null || parts.isEmpty()
				|| output == null || output.isEmpty()) {
			TraceLog.log("recordCraftParts skip reason=null-or-empty player=%s parts=%d outputEmpty=%s",
					player == null ? "null" : player.getName().getString(),
					parts == null ? -1 : parts.size(), output == null || output.isEmpty());
			return "";
		}
		if (parentCraftByKind != null) {
			for (Part part : parts) {
				if (part == null || part.kind == null || part.kind.isEmpty()) {
					continue;
				}
				String parent = parentCraftByKind.get(part.kind);
				// 契约：map 缺失该 kind 就是“父链未知”，必须显式清空，不能沿用调用方残留的旧值。
				// 另外父单据可能已被 2048/120 分钟淘汰；此时写回去会重新生成坏链，必须置空。
				if (parent == null || parent.isEmpty()) {
					part.parentCraftId = "";
					continue;
				}
				if (CRAFTS.get(parent) == null) {
					TraceLog.log("recordCraftParts parent-missing kind=%s parentCraftId=%s amount=%d reason=evicted-or-ttl",
							part.kind, parent, part.amount);
					part.parentCraftId = "";
					continue;
				}
				part.parentCraftId = parent;
			}
		}
		if (sourceByKind != null) {
			for (Part part : parts) {
				if (part == null || part.kind == null || part.kind.isEmpty()) {
					continue;
				}
				String source = sourceByKind.get(part.kind);
				part.sourceCausalId = source == null ? "" : source;
			}
		}
		TraceLog.log("recordCraftParts source player=%s sourceByKind=%s parts=[%s]",
				player == null ? "null" : player.getName().getString(),
				traceParents(sourceByKind), traceParts(parts));
		String craftId = recordCraftEvent(player, parts, output, null, recipeId, x, y, z);
		TraceLog.log("recordCraftParts done player=%s craftId=%s parts=[%s]",
				player.getName().getString(), craftId, traceParts(parts));
		return craftId;
	}

	/** 把合成输入格里还在的物品收集成材料清单；每个格子一次合成固定消耗 1 件。 */
	private static List<Part> collectParts(Inventory input) {
		List<Part> parts = new ArrayList<>();
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack)) {
				continue;
			}
			Part part = new Part();
			part.kind = kindOf(stack);
			ItemStack one = stack.copy();
			one.setCount(1);
			part.itemSnbt = one.writeNbt(new NbtCompound()).toString();
			part.amount = 1;
			parts.add(part);
		}
		return parts;
	}

	/**
	 * 记一条合成事件（兼容旧调用），返回成品在记忆/结算里用的 id。
	 *
	 * <p>没有实测消耗数组时，每个材料按其 {@link Part#amount} 落盘；
	 * 旧调用方把 amount 硬编码成 1 时仍按 1 处理，保证 C 组旧调用不炸。
	 */
	public static String recordCraftEvent(ServerPlayerEntity player, List<Part> parts, ItemStack output) {
		return recordCraftEvent(player, parts, output, null);
	}

	/**
	 * 记一条合成事件（T11 实测消耗量版本），返回成品在记忆/结算里用的 id。
	 *
	 * <p>同时给这件成品立一条账本记录，避免同一段记忆重复进入时把材料扣两遍。
	 * 每次合成都新建一条单据：同一成品多次合成 = 多条 Craft（id 含时间戳+自增序列）。
	 *
	 * @param consumed 每格实测消耗量，<b>与 {@code parts} 同序、同长</b>
	 *                 （C 组按输入格遍历、跳过空格/记忆副本格后，parts 与 consumed 一一对应）；
	 *                 传 {@code null} 或长度与 parts 不一致时，退回每个 Part 自带 amount（缺省 1）。
	 */
	public static String recordCraftEvent(ServerPlayerEntity player, List<Part> parts, ItemStack output,
			int[] consumed) {
		return recordCraftEvent(player, parts, output, consumed,
				player == null ? 0.0 : player.getX(), player == null ? 0.0 : player.getY(),
				player == null ? 0.0 : player.getZ());
	}

	/**
	 * 带站点坐标的合成事件：炉子/酿造台/切石机/锻造台传方块中心，
	 * 工作台/玩家合成传玩家位置。坐标只用于退出追溯时回访站点输出槽。
	 */
	public static String recordCraftEvent(ServerPlayerEntity player, List<Part> parts, ItemStack output,
			int[] consumed, double x, double y, double z) {
		return recordCraftEvent(player, parts, output, consumed, "", x, y, z);
	}

	/**
	 * 带配方 id 的合成事件。配方只作为溯源证据落账，不参与材料扣减。
	 */
	public static String recordCraftEvent(ServerPlayerEntity player, List<Part> parts, ItemStack output,
			int[] consumed, String recipeId, double x, double y, double z) {
		if (player == null || parts == null || parts.isEmpty()
				|| output == null || output.isEmpty()) {
			return "";
		}
		String kind = kindOf(output);
		if ("0".equals(kind)) {
			return "";
		}
		long now = System.currentTimeMillis();
		String id = CRAFT_PREFIX + player.getUuid() + ":" + now + ":" + (++CRAFT_SEQ);
		Craft craft = new Craft();
		craft.id = id;
		craft.kind = kind;
		craft.itemId = Registries.ITEM.getId(output.getItem()).toString();
		craft.amount = Math.max(1, output.getCount());
		craft.recipeId = recipeId == null ? "" : recipeId;
		craft.crafter = player.getUuid().toString();
		craft.dimension = player.getWorld().getRegistryKey().getValue().toString();
		craft.epoch = now;
		craft.lastTouchTick = serverTick;
		craft.x = x;
		craft.y = y;
		craft.z = z;
		// 实测消耗优先：仅当 consumed 与 parts 同长时按同序对齐，避免错位误扣。
		boolean parallel = consumed != null && consumed.length == parts.size();
		// 1.19.71：同一种类合并成一条 Part。配方里两个格子放同一种木板时，分开记会让
		// 比例换算按“每格”而不是“总消耗”算，递归回扣也会把同一种材料算两遍。
		Map<String, Part> byKind = new LinkedHashMap<>();
		for (int i = 0; i < parts.size(); i++) {
			Part part = parts.get(i);
			if (part == null || part.kind == null || part.kind.isEmpty()) {
				continue;
			}
			int amount = part.amount;
			if (parallel && consumed[i] > 0) {
				amount = consumed[i];
			}
			if (amount <= 0) {
				amount = 1;
			}
			Part merged = byKind.get(part.kind);
			if (merged == null) {
				merged = part.copy();
				merged.amount = amount;
				byKind.put(part.kind, merged);
			} else {
				merged.amount += amount;
			}
		}
		craft.parts.addAll(byKind.values());
		if (craft.parts.isEmpty()) {
			TraceLog.log("recordCraftEvent skip player=%s kind=%s reason=no-valid-parts",
					player.getName().getString(), craft.kind);
			return "";
		}
		CRAFTS.put(id, craft);
		TraceLog.log("recordCraftEvent craftId=%s kind=%s amount=%d recipe=%s parts=[%s] crafts=%d",
				id, craft.kind, craft.amount,
				craft.recipeId.isEmpty() ? "-" : craft.recipeId,
				traceParts(craft.parts), CRAFTS.size());
		evictCrafts();
		// 成品也进账本，结算时才知道这件东西已经认领过。
		Record record = RECORDS.get(id);
		if (record == null) {
			record = new Record();
			record.causalId = id;
			record.itemId = craft.itemId;
			record.ownerUuid = craft.crafter;
			record.ownerName = player.getName().getString();
			record.dimension = craft.dimension;
			record.epoch = now;
			record.amount = craft.amount;
			RECORDS.put(id, record);
		}
		record.lastSeen = now;
		record.x = craft.x;
		record.y = craft.y;
		record.z = craft.z;
		// 1.19.71：derivedFrom 只写“可解析的父单据 id”，不再写材料种类。
		// 没有父单据就留空；普通物品的链以 Craft.parts[i].parentCraftId 为权威。
		String derivedParent = "";
		for (Part part : craft.parts) {
			if (part.parentCraftId == null || part.parentCraftId.isEmpty()) {
				continue;
			}
			// 只写仍存在的父单据；已被淘汰/过期的 id 写进去就是新的坏链。
			if (CRAFTS.get(part.parentCraftId) == null) {
				TraceLog.log("recordCraftEvent parent-missing craftId=%s kind=%s parentCraftId=%s reason=evicted-or-ttl",
						id, part.kind, part.parentCraftId);
				continue;
			}
			derivedParent = part.parentCraftId;
			break;
		}
		setRecordDerivedFrom(record, derivedParent);
		// 增量维护父单据被引用计数。必须放在 evictCrafts()/clearCraftReferences() 之后：
		// 若某个父单据在本次 evictCrafts 中被淘汰，clearCraftReferences 已把本 craft 的对应边清空，
		// 这里只统计最终仍非空的边，避免给已删除的父单据计数。
		for (Part part : craft.parts) {
			if (part.parentCraftId != null && !part.parentCraftId.isEmpty()) {
				incrementCraftRef(part.parentCraftId);
			}
		}
		markDirty();
		return id;
	}

	/** 查一条合成单据；查询即“触碰”，刷新最后访问 tick（LRU 淘汰排序用）。 */
	public static Craft craft(String id) {
		if (id == null) {
			return null;
		}
		Craft craft = CRAFTS.get(id);
		if (craft != null) {
			craft.lastTouchTick = serverTick;
		}
		return craft;
	}

	/** 由 MemoryRecorder 每服务端 tick 调用，刷新最后触碰 tick。 */
	public static void onServerTick(long tick) {
		serverTick = tick;
	}

	/** 给指定 craft 的被引用计数 +1（id 不存在时静默忽略）。 */
	private static void incrementCraftRef(String craftId) {
		if (craftId == null || craftId.isEmpty()) {
			return;
		}
		Craft craft = CRAFTS.get(craftId);
		if (craft != null) {
			craft.refCount++;
		}
	}

	/** 给指定 craft 的被引用计数 -1（下限 0，id 不存在时静默忽略）。 */
	private static void decrementCraftRef(String craftId) {
		if (craftId == null || craftId.isEmpty()) {
			return;
		}
		Craft craft = CRAFTS.get(craftId);
		if (craft != null && craft.refCount > 0) {
			craft.refCount--;
		}
	}

	/** 统一写 Record.derivedFrom，并同步维护新旧父 craft 的引用计数。 */
	private static void setRecordDerivedFrom(Record record, String newDerived) {
		if (record == null) {
			return;
		}
		String old = record.derivedFrom;
		if (old != null && !old.isEmpty()) {
			decrementCraftRef(old);
		}
		record.derivedFrom = newDerived == null ? "" : newDerived;
		if (newDerived != null && !newDerived.isEmpty()) {
			incrementCraftRef(newDerived);
		}
	}

	/**
	 * 删除 craft 前释放它自身 outgoing 边对父单据的引用计数：
	 * 每条 Part.parentCraftId 边 + 同 id 产品 Record 的 derivedFrom 边。
	 * 注意：这是“被删 craft 指向别人”的边，递减的是父单据计数；指向被删 craft 的
	 * incoming 边由 {@link #clearCraftReferences} 清理，不影响存活单据的计数。
	 */
	private static void releaseOutgoingCraftRefs(Craft removed) {
		if (removed == null) {
			return;
		}
		for (Part part : removed.parts) {
			if (part != null && part.parentCraftId != null && !part.parentCraftId.isEmpty()) {
				decrementCraftRef(part.parentCraftId);
			}
		}
		Record product = RECORDS.get(removed.id);
		if (product != null && product.derivedFrom != null && !product.derivedFrom.isEmpty()) {
			decrementCraftRef(product.derivedFrom);
		}
	}

	/** 载入存档后全量重建运行时引用计数（refCount/lastTouchTick 不写盘）。 */
	private static void rebuildCraftRefCounts() {
		for (Craft craft : CRAFTS.values()) {
			craft.refCount = 0;
			craft.lastTouchTick = serverTick;
		}
		for (Craft craft : CRAFTS.values()) {
			for (Part part : craft.parts) {
				if (part != null && part.parentCraftId != null && !part.parentCraftId.isEmpty()
						&& CRAFTS.containsKey(part.parentCraftId)) {
					Craft parent = CRAFTS.get(part.parentCraftId);
					if (parent != null) {
						parent.refCount++;
					}
				}
			}
		}
		for (Record record : RECORDS.values()) {
			if (record != null && record.derivedFrom != null && !record.derivedFrom.isEmpty()
					&& CRAFTS.containsKey(record.derivedFrom)) {
				Craft parent = CRAFTS.get(record.derivedFrom);
				if (parent != null) {
					parent.refCount++;
				}
			}
		}
	}

	/**
	 * 超上限淘汰：只在“零引用”单据里按最后触碰 tick（LRU）/epoch/id 做一次有界选择，
	 * 单次最多淘汰 {@link #EVICT_BATCH} 条，不再每次合成全量排序 + 多轮全表扫描。
	 * 被淘汰条目仍走 {@link #removeCraftAndClean} → {@link #clearCraftReferences} 的原有清理语义。
	 * 若零引用候选不足（链上单据都还被引用），本轮不硬删被引用单据，等下一次合成或 TTL prune 兜底。
	 */
	private static void evictCrafts() {
		if (CRAFTS.size() <= MAX_CRAFTS) {
			return;
		}
		List<Craft> candidates = new ArrayList<>();
		for (Craft craft : CRAFTS.values()) {
			if (craft != null && craft.refCount <= 0) {
				candidates.add(craft);
			}
		}
		candidates.sort(Comparator
				.comparingLong((Craft c) -> c.lastTouchTick)
				.thenComparingLong(c -> c.epoch)
				.thenComparing(c -> c.id));
		int budget = Math.min(EVICT_BATCH, CRAFTS.size() - MAX_CRAFTS);
		int removed = 0;
		for (Craft candidate : candidates) {
			if (removed >= budget) {
				break;
			}
			// 选择与删除都在服务端线程、无并发；二次确认仍在表中且仍零引用，避免误删。
			Craft current = CRAFTS.get(candidate.id);
			if (current != candidate || current.refCount > 0) {
				continue;
			}
			removeCraftAndClean(candidate.id, "MAX_CRAFTS",
					System.currentTimeMillis() - candidate.epoch);
			removed++;
		}
	}

	/** 淘汰/过期一条 Craft 的统一入口：摘表 → 释放 outgoing 计数 → 走原有引用清理。 */
	private static void removeCraftAndClean(String removedId, String reason, long ageMs) {
		Craft removed = CRAFTS.remove(removedId);
		if (removed == null) {
			return;
		}
		releaseOutgoingCraftRefs(removed);
		int ledgerRefsBefore = removed.refCount;
		TraceLog.log("removeCraft craftId=%s ageMs=%d ledgerRefs=%d reason=%s",
				removedId, ageMs, ledgerRefsBefore, reason);
		clearCraftReferences(removedId, ledgerRefsBefore);
	}

	/**
	 * 删除一条 Craft 后统一清理引用：账本 Part.parentCraftId、Record.derivedFrom、
	 * 段内/时间线 CraftLink，并同步删掉同 id 的产品 Record。
	 *
	 * <p>这是“针对被淘汰的这几条”的清理扫描（每条一次），保留原有语义；
	 * 调用方传入的 ledgerRefsBefore 来自增量计数，仅用于日志，不再为此额外全表统计。
	 */
	private static void clearCraftReferences(String craftId, int ledgerRefsBefore) {
		if (craftId == null || craftId.isEmpty()) {
			return;
		}
		int clearedParts = 0;
		for (Craft craft : CRAFTS.values()) {
			for (Part part : craft.parts) {
				if (part != null && craftId.equals(part.parentCraftId)) {
					part.parentCraftId = "";
					clearedParts++;
				}
			}
		}
		int clearedDerived = 0;
		for (Record record : RECORDS.values()) {
			if (record != null && craftId.equals(record.derivedFrom)) {
				record.derivedFrom = "";
				clearedDerived++;
			}
		}
		int clearedLinks = MemoryRecorder.dropCraftLinks(craftId);
		boolean productRecordRemoved = RECORDS.remove(craftId) != null;
		TraceLog.log("clearCraftReferences craftId=%s ledgerRefsBefore=%d clearedParts=%d clearedDerived=%d clearedLinks=%d productRecordRemoved=%s",
				craftId, ledgerRefsBefore, clearedParts, clearedDerived, clearedLinks,
				productRecordRemoved);
		markDirty();
	}

	// ------------------------------------------------------------------
	// 缺口账本（F07）：没追回的数量按 causalId 聚合，供退出消息显示
	// ------------------------------------------------------------------

	/**
	 * 记一笔缺口：结算按“有来源证据”的方式扣完仍没追回的数量。
	 *
	 * <p>同一 causalId 多次调用会累加 amount，原因去重保留最近 8 条；
	 * 落盘到 eon_memory_ledger.json 的 {@code shortfalls} 节点。
	 * 缺口只记录与提示，不阻断退出。
	 */
	public static void markShortfall(String causalId, int amount, String reason) {
		if (causalId == null || causalId.isEmpty() || amount <= 0) {
			return;
		}
		if (forwardProbe) {
			// v13：正在做多级正向追溯的试扣。候选成品是故意按向上取整超额请求的，
			// 「要 3 个箱子只拿到 1 个」是探测过程，不是真缺口，不能写进退出提示。
			return;
		}
		synchronized (SHORTFALLS) {
			Shortfall sf = SHORTFALLS.get(causalId);
			if (sf == null) {
				sf = new Shortfall();
				sf.causalId = causalId;
				SHORTFALLS.put(causalId, sf);
			}
			sf.amount += amount;
			sf.epoch = System.currentTimeMillis();
			if (reason != null && !reason.isEmpty() && !sf.reasons.contains(reason)) {
				sf.reasons.add(reason);
				while (sf.reasons.size() > 8) {
					sf.reasons.remove(0);
				}
			}
		}
		markDirty();
	}

	/**
	 * v13：多级正向追溯把先前记下的缺口补回来了，按覆盖量冲销缺口账本；
	 * 减到 0 就整条移除，避免退出消息里还挂着一条其实已经追回来的「缺口」。
	 */
	public static void resolveShortfall(String causalId, int covered) {
		if (causalId == null || causalId.isEmpty() || covered <= 0) {
			return;
		}
		synchronized (SHORTFALLS) {
			Shortfall sf = SHORTFALLS.get(causalId);
			if (sf == null) {
				return;
			}
			sf.amount -= covered;
			if (sf.amount <= 0) {
				SHORTFALLS.remove(causalId);
			}
		}
		markDirty();
	}

	/**
	 * v13 正向追溯试扣开关。结算全部跑在服务端主线程，且试扣区间不嵌套，
	 * 用普通静态布尔即可；调用方必须 try/finally 成对使用。
	 */
	private static boolean forwardProbe;

	public static void beginForwardProbe() {
		forwardProbe = true;
	}

	public static void endForwardProbe() {
		forwardProbe = false;
	}

	/** 缺口快照（按 causalId 聚合），B 组退出消息直接遍历；返回的是副本，改它不影响账本。 */
	public static List<Shortfall> shortfalls() {
		synchronized (SHORTFALLS) {
			List<Shortfall> list = new ArrayList<>(SHORTFALLS.size());
			for (Shortfall sf : SHORTFALLS.values()) {
				list.add(sf.copy());
			}
			return list;
		}
	}

	/** 全部缺口数量合计。 */
	public static int sumShortfalls() {
		synchronized (SHORTFALLS) {
			int total = 0;
			for (Shortfall sf : SHORTFALLS.values()) {
				total += sf.amount;
			}
			return total;
		}
	}

	/** 指定 causalId 的缺口数量；没有记录返回 0。 */
	public static int sumShortfalls(String causalId) {
		if (causalId == null || causalId.isEmpty()) {
			return 0;
		}
		synchronized (SHORTFALLS) {
			Shortfall sf = SHORTFALLS.get(causalId);
			return sf == null ? 0 : sf.amount;
		}
	}

	/** 退出消息展示后清空缺口账本（内存 + 标记落盘），避免下次退出重复提示。 */
	public static void clearShortfalls() {
		synchronized (SHORTFALLS) {
			SHORTFALLS.clear();
		}
		markDirty();
	}

	private static List<Shortfall> shortfallSnapshot() {
		synchronized (SHORTFALLS) {
			List<Shortfall> list = new ArrayList<>(SHORTFALLS.size());
			for (Shortfall sf : SHORTFALLS.values()) {
				list.add(sf.copy());
			}
			return list;
		}
	}
	// ------------------------------------------------------------------
	// 结算
	// ------------------------------------------------------------------

	/**
	 * 把一件东西从现实里拿掉，只作用于这段记忆的<b>目标玩家</b>。
	 *
	 * <p>鬼眼按类型找（背包、鬼槽、末影箱、摸过的容器、附近地面）；
	 * 容器里的普通物品回到原槽位核对内容；地上的回到原实体。
	 * 目标离线时无法确认他的随身物品，直接按「对不上」处理。
	 *
	 * @return 被拿掉的鬼等级；{@code 0} 表示拿走了一件物品；
	 *         {@code -1} 表示目标现实里找不到，调用方应收回记忆复制品
	 */
	public static int removeFromPresent(ServerPlayerEntity caster, UUID targetUuid, String causalId) {
		if (caster == null || targetUuid == null || causalId == null || causalId.isEmpty()) {
			return -1;
		}
		MinecraftServer server = caster.getServer();
		if (server == null) {
			return -1;
		}
		ServerPlayerEntity target = server.getPlayerManager().getPlayer(targetUuid);
		if (target == null) {
			// 离线玩家的 playerdata 不在这里读：没有他的实时背包，贸然改存档更危险。
			return -1;
		}
		Record record = RECORDS.get(causalId);

		if (causalId.startsWith(GHOST_SLOT_PREFIX)) {
			int level = removeGhostSlot(target, causalId);
			if (level >= 0) {
				markClaimed(causalId);
			}
			return level;
		}
		if (causalId.startsWith(GHOST_PREFIX)) {
			int level = removeGhost(target, causalId, record, server);
			if (level >= 0) {
				markClaimed(causalId);
			}
			return level;
		}
		if (causalId.startsWith(CONTAINER_PREFIX)) {
			// 位置型 id：同一叠东西被多个时间段记过，只能改写一次，防止把同一个槽刷两遍。
			if (record != null && record.claimed) {
				return -1;
			}
			if (removeContainer(server, causalId)) {
				markClaimed(causalId);
				return 0;
			}
			return -1;
		}
		if (causalId.startsWith(GROUND_PREFIX)) {
			if (record != null && record.claimed) {
				return -1;
			}
			if (removeGround(server, record, causalId)) {
				markClaimed(causalId);
				return 0;
			}
			return -1;
		}
		if (causalId.startsWith(INVENTORY_PREFIX)) {
			if (record != null && record.claimed) {
				return -1;
			}
			if (removeInventory(target, causalId)) {
				markClaimed(causalId);
				return 0;
			}
			return -1;
		}
		// 旧存档里的随机 UUID：还按老办法在物品 NBT 上找。
		if (record != null && record.claimed) {
			return -1;
		}
		return removeLegacy(caster, target, causalId, record, server);
	}

	/** 兼容旧调用：只结算施术者自己，绝不跨玩家。 */
	public static int removeFromPresent(ServerPlayerEntity caster, String causalId) {
		return caster == null ? -1 : removeFromPresent(caster, caster.getUuid(), causalId);
	}

	/**
	 * 带物品模板的结算：先按原位置/原实体找，找不到就按内容指纹去目标背包里找。
	 *
	 * <p>这是“提前拿掉”的另一半：目标在现实里已经把箱子里的东西拿进背包时，
	 * 原容器槽位已经空了；这时按指纹从目标身上剥，才不会再报“对不上”。
	 */
	public static int removeFromPresent(ServerPlayerEntity caster, UUID targetUuid,
			String causalId, ItemStack template) {
		if (caster == null || targetUuid == null || causalId == null || causalId.isEmpty()) {
			return -1;
		}
		Record record = RECORDS.get(causalId);
		if (record != null && record.claimed) {
			return -1;
		}
		int result = removeFromPresent(caster, targetUuid, causalId);
		if (result >= 0) {
			return result;
		}
		if (template == null || template.isEmpty()) {
			return -1;
		}
		MinecraftServer server = caster.getServer();
		if (server == null) {
			return -1;
		}
		ServerPlayerEntity target = server.getPlayerManager().getPlayer(targetUuid);
		if (target == null) {
			return -1;
		}
		// 目标还没把东西从现实箱子里拿走，但堆数变了（比如 3 个面包并成了 5 个）：
		// 先按种类在原容器里扣，别直接判“对不上”。
		if (causalId.startsWith(CONTAINER_PREFIX)
				&& removeContainerKind(server, causalId, template)) {
			markClaimed(causalId);
			return 0;
		}
		// 箱子里的驾驭物被目标拿进背包/鬼槽后，容器槽位已经空了；
		// 它和普通物品不同，还要按鬼类型去背包、鬼槽、别的容器里找一次。
		String ghostType = ghostTypeOf(template);
		if (!ghostType.isEmpty() && causalId.startsWith(CONTAINER_PREFIX)) {
			int level = removeGhost(target, ghostId(targetUuid, ghostType),
					record, server);
			if (level >= 0) {
				markClaimed(causalId);
				return level;
			}
		}
		if (removeFingerprint(target, template)) {
			markClaimed(causalId);
			return 0;
		}
		// F07：这里原本还有 removeFingerprintKind 按“种类”扫目标背包+光标的兜底，
		// 会误扣目标原有同类物，已删除。数量型精确扣减统一走
		// removeAmountFromPresent → removeSlotFromTarget（按记录槽位）。
		return -1;
	}

	private static boolean removeFingerprint(ServerPlayerEntity player, ItemStack template) {
		if (player == null || template == null || template.isEmpty()) {
			return false;
		}
		String fp = fingerprint(template);
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && fingerprint(stack).equals(fp)) {
				inventory.removeStack(i);
				syncInventory(player);
				return true;
			}
		}
		try {
			var handler = player.currentScreenHandler;
			if (handler != null) {
				ItemStack cursor = handler.getCursorStack();
				if (cursor != null && !cursor.isEmpty()
						&& fingerprint(cursor).equals(fp)) {
					handler.setCursorStack(ItemStack.EMPTY);
					return true;
				}
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		return false;
	}

	/** 物品 id + 去本模组标签后的 NBT，不含数量。 */
	public static String kindOf(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "0";
		}
		NbtCompound nbt = stack.getNbt() == null ? new NbtCompound() : stack.getNbt().copy();
		nbt.remove(LEGACY_CAUSAL_KEY);
		nbt.remove(MEMORY_TAG);
		nbt.remove(MEMORY_REF);
		nbt.remove(MEMORY_COPY);
		return Registries.ITEM.getId(stack.getItem()) + "|" + (nbt.isEmpty() ? "" : nbt);
	}

	/**
	 * 按数量从现实里扣除，返回实际扣掉的数量。
	 *
	 * <p>F07 修复后只按“有来源证据”的位置扣：容器只扣 causalId 指定的那一个容器
	 * （原槽位优先）、地面先按账本拾取证据（pickedBy=目标本人且 pickedSlot&gt;=0）精确扣该槽、
	 * 不足再扣 causalId 指定的掉落物实体 UUID、背包只扣记录槽位（槽位种类一致才扣）、
	 * 合成单走单据比例回扣。扣不够的部分<b>不再跨背包/末影箱/其他容器按种类 spill</b>，
	 * 而是写缺口账本 {@link #markShortfall}，由 B 组在退出消息里提示。
	 *
	 * <p>1.19.65：鬼物回退统一走 {@link #stripGhostOfType}（鬼槽→背包→末影箱，
	 * 同类型多只等价、直接挑一只），claimed 打在 causalId 自己的 Record 上，不再借 ghostId 类型级记录。
	 */
	public static int removeAmountFromPresent(ServerPlayerEntity caster, UUID targetUuid,
			String causalId, ItemStack template, int amount) {
		if (caster == null || targetUuid == null || causalId == null || causalId.isEmpty()
				|| template == null || template.isEmpty() || amount <= 0) {
			return 0;
		}
		Record record = RECORDS.get(causalId);
		if (record != null && record.amount > 0 && record.claimedAmount >= record.amount) {
			return 0;
		}
		if (record != null && record.claimed && record.amount <= 0) {
			return 0;
		}
		MinecraftServer server = caster.getServer();
		if (server == null) {
			return 0;
		}
		ServerPlayerEntity target = server.getPlayerManager().getPlayer(targetUuid);
		if (target == null) {
			return 0;
		}
		int wanted = amount;
		int removed = 0;
		String sourceKind;
		if (causalId.startsWith(CONTAINER_PREFIX)) {
			sourceKind = "container";
			// F07：只扣 causalId 指定坐标的那一个容器，原槽位优先；不足就原样返回，
			// 不扫末影箱、不扫其他容器，也不再 spill 到目标背包按种类兜底。
			removed = removeContainerAmount(server, causalId, template, wanted);
		} else if (causalId.startsWith(GROUND_PREFIX)) {
			sourceKind = "ground";
			// 鬼物（鬼眼模板）不走下面②③的宽口径 kind 扫描：契约第三节末段与验收#6 要求
			// 鬼物换位仍由未改动的 stripGhostOfType 覆盖（鬼槽→背包→末影箱，同类型多只
			// 直接挑一只；ghostCount 还计入摸过的容器）。②是跨槽按 kind 取第一叠、
			// ③是按 movedWhere 精确槽，都可能在多只同类型鬼时绕过该守卫，故对鬼物关闭；
			// ①记录槽精确扣与④地面实体 UUID 扣是 1.19.65 既有精确证据，鬼物照常走。
			boolean groundGhost = !ghostTypeOf(template).isEmpty();
			// 1.19.66 GROUND 四步受限回退（严格三重约束，F07 按种类全局扫不复活）：
			// 仅当 record 存在、pickedBy 就是目标本人、且累计拾取量 pickedCount>0 时，
			// 才启用「拾取后位置改变」的受限回退；回退总量以 cap=min(wanted,pickedCount) 封顶，
			// 每一步内部都做 kind 校验（removeSlotFromTarget / removeOwnCarryByKind /
			// removeAtMovedLocation 均比对 kindOf，且跳过记忆复制品）。
			boolean pickupEvidence = record != null
					&& targetUuid.toString().equals(record.pickedBy)
					&& record.pickedCount > 0;
			if (pickupEvidence) {
				int cap = Math.min(wanted, record.pickedCount);
				// ① 拾取事件记录的原槽位精确扣：槽位越界/为空/记忆副本/种类不符一律 0。
				// 进入本分支时 removed=0，按契约直接以 cap 为上限。
				if (record.pickedSlot >= 0 && removed < cap) {
					removed += removeSlotFromTarget(target, template,
							cap, record.pickedSlot, server);
				}
				// ② 仍不足（仅普通物品；鬼物交给尾部 stripGhostOfType 守卫路径）：
				// 只在目标本人身上（PlayerInventory=主背包+盔甲+副手，size≈41）
				// 与当前界面光标上按 kind 扣，覆盖换槽/排序堆/副手/盔甲/拿在光标；
				// 不扫末影箱、不扫世界容器、不扫其他玩家。
				if (!groundGhost && removed < cap) {
					removed += removeOwnCarryByKind(target, kindOf(template), cap - removed);
				}
				// ③ 仍不足且记录了迁移位置 movedWhere（仅普通物品；鬼物换位由 strip 覆盖）：
				// 只扣该精确位置（ender:<slot> 末影箱指定槽；container:<dim>@x,y,z#slot 世界容器指定槽）。
				if (!groundGhost && removed < cap
						&& record.movedWhere != null && !record.movedWhere.isEmpty()) {
					removed += removeAtMovedLocation(server, target, record, template, cap - removed);
				}
			}
			// ④ 无论有无拾取证据都保留原地面实体 UUID 精确扣：实体还在（目标没捡/只捡走一部分）
			// 时行为与 1.19.65 完全一致；实体已被捡走/消失则返回 0。这是实体级证据，
			// 不受 pickedCount 封顶，也不做任何按种类扫描。
			if (removed < wanted) {
				removed += removeGroundAmount(server, record, causalId, wanted - removed);
			}
			// ⑤ 1.19.77：原实体已经被合并进旁边同类掉落物时，原 UUID 扣不到，
			// 顺着 mergedInto 追到合并后的实体/它的拾取槽，把这一段还回来。
			if (removed < wanted && record != null
					&& record.mergedInto != null && !record.mergedInto.isEmpty()) {
				int cap = wanted - removed;
				int before = removed;
				Record merged = RECORDS.get(record.mergedInto);
				if (merged != null && targetUuid.toString().equals(merged.pickedBy)
						&& merged.pickedCount > 0) {
					if (merged.pickedSlot >= 0 && removed < wanted) {
						removed += removeSlotFromTarget(target, template,
								Math.min(cap, merged.pickedCount), merged.pickedSlot, server);
					}
					if (removed < wanted && merged.movedWhere != null
							&& !merged.movedWhere.isEmpty()) {
						removed += removeAtMovedLocation(server, target, merged, template,
								cap - (removed - before));
					}
					if (removed < wanted) {
						removed += removeGroundAmount(server, merged, record.mergedInto,
								cap - (removed - before));
					}
					TraceLog.log("ground merged settle id=%s mergedInto=%s cap=%d removed=%d",
							causalId, record.mergedInto, cap, removed - before);
				} else {
					TraceLog.log("ground merged settle skip id=%s mergedInto=%s reason=%s",
							causalId, record.mergedInto,
							merged == null ? "no-merged-record"
									: !targetUuid.toString().equals(merged.pickedBy)
											? "not-picked-by-target" : "no-pickup-count");
				}
			}
		} else if (causalId.startsWith(CARRIED_PREFIX)) {
			sourceKind = "carried";
			// v12：随身批次 = 「记录里这个人从那条地面批次捡进背包的 N 件」。
			// 只扣目标本人（record.pickedBy 必须就是目标），先按记录槽精确扣，
			// 再按 kind 在本人持有面补，最后按 movedWhere 精确位置补；
			// 不扫其他玩家、不扫世界容器，与前缀语义一致。
			boolean mine = record != null && targetUuid.toString().equals(record.pickedBy);
			if (mine) {
				int cap = record.pickedCount > 0 ? Math.min(wanted, record.pickedCount) : wanted;
				if (record.pickedSlot >= 0) {
					removed += removeSlotFromTarget(target, template, cap, record.pickedSlot, server);
				}
				if (removed < cap && ghostTypeOf(template).isEmpty()) {
					removed += removeOwnCarryByKind(target, kindOf(template), cap - removed);
				}
				if (removed < cap && ghostTypeOf(template).isEmpty()
						&& record.movedWhere != null && !record.movedWhere.isEmpty()) {
					removed += removeAtMovedLocation(server, target, record, template, cap - removed);
				}
				TraceLog.log("carried settle id=%s who=%s slot=%d cap=%d removed=%d",
						causalId, record.pickedBy, record.pickedSlot, cap, removed);
			} else {
				TraceLog.log("carried settle skip id=%s reason=%s", causalId,
						record == null ? "no-record" : "not-owned-by-target");
			}
			// 随身批次扣不到时，退回它来源的地面批次证据链（实体可能又被丢回地上）。
			if (removed < wanted && record != null
					&& record.originCausalId != null && !record.originCausalId.isEmpty()) {
				Record origin = RECORDS.get(record.originCausalId);
				if (origin != null) {
					removed += removeGroundAmount(server, origin, record.originCausalId, wanted - removed);
				}
			}
		} else if (causalId.startsWith(CRAFT_PREFIX)) {
			sourceKind = "craft";
			removed = removeCraftAmount(server, target, CRAFTS.get(causalId), template, wanted);
		} else if (causalId.startsWith(INVENTORY_PREFIX)) {
			sourceKind = "inventory";
			// 背包来源：只扣记录时编码在 causalId 里的那个槽位；该槽当前种类与记录一致才扣，
			// 不扫其他槽、不扫末影箱/光标/摸过的容器。
			int slot = parseInventorySlot(causalId);
			removed = removeSlotFromTarget(target, template, wanted, slot, server);
		} else {
			sourceKind = "other";
		}
		int left = wanted - removed;
		if (left > 0) {
			String ghostType = ghostTypeOf(template);
			if (!ghostType.isEmpty()) {
				// 1.19.65：鬼物回退统一走 stripGhostOfType——不再有 ghostCount==1 唯一守卫，
				// 同类型多只等价、直接挑一只，按 鬼槽→主背包→末影箱 删 1 只。地面鬼物现在是
				// ground:<dim>#<entityUUID> 主键（per-实体），不再用 ghostId(target,类型)
				// 借用“丢出者+类型”的全局类型级 Record；这里把 causalId 自己的 Record 传进去，
				// 剥离成功由 stripGhostOfType 自己 markClaimed，尾部 claimedAmount 累加保持一致。
				int level = stripGhostOfType(target, ghostType, server, causalId);
				if (level >= 0) {
					removed++;
				}
			}
			// F07 修复：这里原本的 else 分支会把不足部分转 removeKindFromTarget，
			// 跨目标背包/末影箱/光标/全部摸过容器按种类兜底扣减，会误扣目标原有同类物，
			// 已按契约第三节彻底删除。普通物品扣不够只记缺口，不做无证据兜底。
		}
		if (removed > 0) {
			if (record != null) {
				record.claimedAmount = Math.min(
						Math.max(record.claimedAmount, 0) + removed,
						record.amount > 0 ? record.amount : Integer.MAX_VALUE);
				if (record.amount > 0 && record.claimedAmount >= record.amount) {
					record.claimed = true;
				}
			}
			markDirty();
		}
		int unmet = wanted - removed;
		if (unmet > 0) {
			// 缺口账本：没追回的数量落盘，B 组退出消息里提示；不阻断退出。
			// GROUND 按拾取证据/迁移位置分层给可读中文原因（含槽位/坐标），其余来源沿用旧文案。
			String reason = "ground".equals(sourceKind)
					? groundShortfallReason(record)
					: shortfallReason(sourceKind);
			markShortfall(causalId, unmet, reason);
		}
		return removed;
	}

	/** 从 inventory:&lt;owner&gt;:&lt;slot&gt;:&lt;fingerprint&gt; 里解析记录槽位；坏数据返回 -1。 */
	private static int parseInventorySlot(String causalId) {
		try {
			String rest = causalId.substring(INVENTORY_PREFIX.length());
			int first = rest.indexOf(':');
			int second = rest.indexOf(':', first + 1);
			if (first < 0 || second < 0) {
				return -1;
			}
			return Integer.parseInt(rest.substring(first + 1, second));
		} catch (RuntimeException ignored) {
			return -1;
		}
	}

	/** 缺口原因文案：按来源区分，方便 B 组退出消息直接展示。 */
	private static String shortfallReason(String sourceKind) {
		switch (sourceKind) {
			case "container":
				return "原容器/记录槽位不足，未跨容器或背包兜底扣减";
			case "ground":
				// 1.19.66 起 GROUND 改走 {@link #groundShortfallReason(Record)} 分层文案；
				// 此分支保留给可能的旧调用方，正常结算不再走到。
				return "指定地面掉落物实体已不存在，未按种类回退";
			case "craft":
				return "合成单据的成品/材料在目标背包不足，按单据回扣未覆盖";
			case "inventory":
				return "记录槽位当前为空或种类不符，未跨槽兜底扣减";
			case "carried":
				return "这批已被目标合成或转移，本人背包与来源地面实体都不足";
			default:
				return "目标现实中未找到对应数量，未做无证据兜底扣减";
		}
	}

	/**
	 * 1.19.66：GROUND 缺口原因分层（契约第三节第 5 条），全部为可读中文，
	 * 末影箱/容器原因带槽位或坐标，B 组 {@code MemoryUi.shortfallReasonText} 原文展示。
	 *
	 * <ol>
	 *   <li>无拾取证据（record 缺失 / pickedBy 不是目标本人 / pickedCount=0）：
	 *       「没有拾取事件记录，无法追溯」；</li>
	 *   <li>有拾取证据但 movedWhere 为空（换槽后仍未定位/转给第三方/丢给别的玩家）：
	 *       「目标拾取后位置改变/已转移，未能定位新位置」；</li>
	 *   <li>movedWhere 非空但精确位置扣不到：
	 *       「记录的新位置（末影箱第 N 槽/容器 维度 坐标 第 N 槽）已无该物」。</li>
	 * </ol>
	 */
	private static String groundShortfallReason(Record record) {
		boolean hasPickupEvidence = record != null
				&& record.pickedBy != null && !record.pickedBy.isEmpty()
				&& record.pickedCount > 0;
		if (!hasPickupEvidence) {
			return "没有拾取事件记录，无法追溯";
		}
		String where = record.movedWhere == null ? "" : record.movedWhere;
		if (where.isEmpty()) {
			return "目标拾取后位置改变/已转移，未能定位新位置";
		}
		return "记录的新位置（" + movedLocationText(where) + "）已无该物";
	}

	/**
	 * 把 movedWhere 机器串渲染成带槽位/坐标的中文位置描述；解析失败时原样返回，不吞信息。
	 *
	 * <p>注意：本串内部<b>不要再出现括号</b>（中英文括号都不行）——B 组 MemoryUi 用正则抓
	 * groundShortfallReason 最外层括号里的位置片段，嵌套括号会让正则在第一个内层括号处截断、
	 * 丢掉「末影箱/容器 + 第 N 槽」主体。外层那一对括号由 {@link #groundShortfallReason} 统一加。
	 */
	private static String movedLocationText(String where) {
		if (where.startsWith("ender:")) {
			int slot = parseTrailingInt(where.substring("ender:".length()));
			if (slot >= 0) {
				// 账本槽位是 0 基索引，展示给玩家用 1 基「第 N 槽」，逗号后保留原始索引便于核对。
				return "末影箱第 " + (slot + 1) + " 槽，记录槽位索引 " + slot;
			}
			return "末影箱，记录位置 " + where;
		}
		if (where.startsWith("container:")) {
			String rest = where.substring("container:".length());
			int at = rest.indexOf('@');
			int hash = rest.lastIndexOf('#');
			if (at > 0 && hash > at) {
				String dim = rest.substring(0, at);
				String xyz = rest.substring(at + 1, hash);
				String slotText = rest.substring(hash + 1);
				int slot = parseTrailingInt(slotText);
				if (slot >= 0) {
					return "容器 " + dim + " 坐标 " + xyz + " 第 " + (slot + 1)
							+ " 槽，记录槽位索引 " + slot;
				}
				return "容器 " + dim + " 坐标 " + xyz + "，记录槽位 " + slotText;
			}
		}
		return where;
	}

	/** 解析字符串末尾的非负整数；空串/坏数据返回 -1。 */
	private static int parseTrailingInt(String text) {
		if (text == null || text.isEmpty()) {
			return -1;
		}
		try {
			return Integer.parseInt(text.trim());
		} catch (RuntimeException ignored) {
			return -1;
		}
	}

	/**
	 * 从 causalId 指定坐标的<b>那一个容器</b>里按种类扣数量。
	 *
	 * <p>F07 契约：只打开 {@code ref} 解析出的维度/坐标容器，原记录槽位优先，
	 * 再在<b>同一个容器内</b>按记录里存在过的种类补扣；不扫末影箱、不扫其他容器，
	 * 扣不够时原样返回实际扣掉的数量（调用方记 shortfall），<b>不做跨位置 spill</b>。
	 */
	private static int removeContainerAmount(MinecraftServer server, String causalId,
			ItemStack template, int amount) {
		ContainerRef ref = parseContainer(causalId);
		if (ref == null || template == null || template.isEmpty() || amount <= 0) {
			return 0;
		}
		ServerWorld world = worldOf(server, ref.dimension);
		if (world == null) {
			return 0;
		}
		if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
			try {
				world.getChunk(ref.x >> 4, ref.z >> 4);
			} catch (RuntimeException ignored) {
				return 0;
			}
		}
		Inventory inventory = openContainerAt(world, new BlockPos(ref.x, ref.y, ref.z));
		if (inventory == null) {
			TraceLog.log("container remove id=%s slot=%d kind=%s result=no-inventory",
					causalId, ref.slot, CausalLedger.kindOf(template));
			return 0;
		}
		String kind = kindOf(template);
		int total = countKind(inventory, kind);
		if (total <= 0) {
			TraceLog.log("container remove id=%s slot=%d kind=%s result=empty total=0",
					causalId, ref.slot, kind);
			return 0;
		}
		int remove = Math.min(amount, total);
		int left = remove;
		// 先扣记录槽位，再在同一个容器的其他槽补扣；只按种类和数量，不要求整叠指纹相等。
		// 注意：循环范围始终是这一个 inventory（双箱时为 54 槽 DoubleInventory），
		// 绝不外扩到末影箱或 ContainerBook 里的其他容器。slot>=27 由合并视图覆盖第二半；
		// 若双箱已退化为单箱（另一半缺失），size=27，越界槽位被下面的判断跳过、只扫第一半，不崩。
		if (ref.slot >= 0 && ref.slot < inventory.size()) {
			left -= removeKindFromInventorySlot(inventory, ref.slot, kind, left);
		}
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			if (i == ref.slot) {
				continue;
			}
			left -= removeKindFromInventorySlot(inventory, i, kind, left);
		}
		if (left < remove) {
			// DoubleInventory.markDirty 会同时标脏两半；单箱时就是方块实体自己。
			inventory.markDirty();
		}
		TraceLog.log("container remove id=%s slot=%d kind=%s wanted=%d total=%d removed=%d",
				causalId, ref.slot, kind, amount, total, remove - left);
		return remove - left;
	}

	/**
	 * 地面掉落物扣减（F07）：只扣 causalId 里编码的那个掉落物实体 UUID，
	 * 实体已被捡走/消失就返回 0，不按种类回退到目标背包。
	 */
	private static int removeGroundAmount(MinecraftServer server, Record record,
			String causalId, int amount) {
		String rest = causalId.substring(GROUND_PREFIX.length());
		int hash = rest.lastIndexOf('#');
		if (hash <= 0 || amount <= 0) {
			return 0;
		}
		UUID entityId;
		try {
			entityId = UUID.fromString(rest.substring(hash + 1));
		} catch (RuntimeException ignored) {
			return 0;
		}
		ServerWorld world = worldOf(server, rest.substring(0, hash));
		if (world == null) {
			return 0;
		}
		if (record != null) {
			int chunkX = Math.floorDiv((int) Math.floor(record.x), 16);
			int chunkZ = Math.floorDiv((int) Math.floor(record.z), 16);
			if (!world.isChunkLoaded(chunkX, chunkZ)) {
				try {
					world.getChunk(chunkX, chunkZ);
				} catch (RuntimeException ignored) {
					return 0;
				}
			}
		}
		Entity entity = world.getEntity(entityId);
		if (!(entity instanceof ItemEntity item) || item.getStack().isEmpty()) {
			TraceLog.log("ground remove id=%s entity=%s wanted=%d result=entity-missing kind=%s",
					causalId, entityId, amount, itemKindOrEmpty(record));
			return 0;
		}
		int remove = Math.min(amount, item.getStack().getCount());
		item.getStack().decrement(remove);
		if (item.getStack().isEmpty()) {
			item.discard();
		}
		TraceLog.log("ground remove id=%s entity=%s wanted=%d removed=%d leftInEntity=%d",
				causalId, entityId, amount, remove, item.getStack().getCount());
		return remove;
	}

	/** 日志用：从记录里尽量取一个可读 kind；取不到给空串，不影响结算。 */
	private static String itemKindOrEmpty(Record record) {
		return record == null || record.itemId == null ? "" : record.itemId;
	}

	/**
	 * 按单据回扣目标主背包里的成品/材料。
	 *
	 * <p>两段式：先用 {@link CraftPlan} 做一次只读模拟（不改背包）求出最多能覆盖多少件，
	 * 再按同一模型重新规划并一次性扣减；模拟阶段用“虚拟产出”表示父单据现场做出来的中间物，
	 * 因此同一条原木可以同时供给「木板」和「木棍」两个分支，不会被重复计数，也不会出现
	 * 前一个分支扣完、后一个分支才发现材料已经没了的情况。
	 *
	 * <p>约束：深度 ≤ {@value #MAX_CRAFT_DEPTH}；父单据缺失/成环立即停；多材料取最小覆盖；
	 * 只扣目标主背包；找不到父单据如实返回已扣数，不做任何按种类/就近的猜测。
	 *
	 * @return 按成品件数计的实际扣掉数量
	 */
	/**
	 * v14（1.20.0）：合成成品结算 = 单据链优先 + 成品兜底。
	 *
	 * <p>原实现只走单据链：先扣成品、再按配方回扣材料，材料覆盖不了就整单返回 0。
	 * 但「材料早已被继续合成掉」是常态——目标把原木做成木板、木板做成木镐之后，
	 * 原木/木板都不在了，单据链必然 no-capacity，于是记忆里拿走成品永远判缺口。
	 * 这就是用户实测的「东西根本就没有追溯成功」。
	 *
	 * <p>这里保持单据链为第一优先（成功时行为与 1.19.99 完全一致，不改既有口径），
	 * 只在它一件都扣不到时，退回「目标背包里确实还有这件成品就直接按件扣」。
	 * 纯增量兜底：不会让任何原本成功的结算变得不同，也不放宽防刷不变量
	 * （仍然只扣目标本人背包里真实存在的成品，转真数 = 现实扣除数）。
	 */
	private static int removeCraftAmount(MinecraftServer server, ServerPlayerEntity target,
			Craft craft, ItemStack template, int amount) {
		int byPlan = removeCraftAmountByPlan(server, target, craft, template, amount);
		if (byPlan > 0) {
			return byPlan;
		}
		if (target == null || template == null || template.isEmpty() || amount <= 0) {
			return 0;
		}
		int available = countCraftOutput(target, template);
		int want = Math.min(amount, available);
		if (want <= 0) {
			TraceLog.log("removeCraftAmount fallback stop craftId=%s reason=no-output available=%d",
					craft == null ? "null" : craft.id, available);
			return 0;
		}
		int taken = takeCraftOutput(target, template, want);
		if (taken <= 0) {
			return 0;
		}
		syncInventory(target);
		TraceLog.log("removeCraftAmount output-fallback craftId=%s requested=%d available=%d taken=%d",
				craft == null ? "null" : craft.id, amount, available, taken);
		return Math.min(amount, taken);
	}

	private static int removeCraftAmountByPlan(MinecraftServer server, ServerPlayerEntity target,
			Craft craft, ItemStack template, int amount) {
		if (target == null || template == null || template.isEmpty() || amount <= 0) {
			TraceLog.log("removeCraftAmount skip target=%s templateEmpty=%s amount=%d reason=invalid-args",
					target == null ? "null" : target.getName().getString(),
					template == null || template.isEmpty(), amount);
			return 0;
		}
		// 先看目标主背包里到底有多少成品；这里不先扣，避免“材料只够 1 件、成品却被扣 3 件”。
		// 匹配不锁死到记录里的那份 NBT：同名物品即可，优先精确种类，再按物品 id 兜底。
		int exactAvailable = countCraftFromInventory(target, template);
		int outputAvailable = countCraftOutput(target, template);
		int targetUnits = Math.min(amount, outputAvailable);
		TraceLog.log("removeCraftAmount output target=%s craftId=%s kind=%s requested=%d exact=%d available=%d targetUnits=%d",
				target.getName().getString(), craft == null ? "null" : craft.id, kindOf(template),
				amount, exactAvailable, outputAvailable, targetUnits);
		if (targetUnits <= 0 || craft == null || craft.amount <= 0 || craft.parts.isEmpty()) {
			TraceLog.log("removeCraftAmount stop craftId=%s left=%d reason=%s", craft == null ? "null" : craft.id,
					amount, targetUnits <= 0 ? "no-output" : craft.amount <= 0 ? "craft-zero-amount" : "craft-no-parts");
			return 0;
		}
		// 第一遍只读模拟：算出这条单据最多还能覆盖多少件。
		Set<String> visited = new HashSet<>();
		visited.add(craft.id);
		CraftPlan probe = new CraftPlan(target, server);
		int capacity = probe.planCraft(craft, targetUnits, 0, visited);
		TraceLog.log("removeCraftAmount capacity craftId=%s targetUnits=%d capacity=%d planned=%s virtual=%s containers=%s",
				craft.id, targetUnits, capacity, new java.util.TreeMap<>(probe.planned), probe.virtual,
				new java.util.TreeMap<>(probe.containerPlanned));
		if (capacity <= 0) {
			TraceLog.log("removeCraftAmount stop craftId=%s targetUnits=%d reason=no-capacity",
					craft.id, targetUnits);
			return 0;
		}
		// 第二遍按材料实际能覆盖的数量重新规划并扣减；成品也只扣这个数量，绝不超过材料覆盖。
		int unitTarget = Math.min(targetUnits, capacity);
		CraftPlan plan = null;
		int covered = 0;
		for (int attempt = 0; attempt < 4 && unitTarget > 0; attempt++) {
			visited = new HashSet<>();
			visited.add(craft.id);
			plan = new CraftPlan(target, server);
			covered = plan.planCraft(craft, unitTarget, 0, visited);
			if (covered >= unitTarget) {
				break;
			}
			unitTarget = covered;
		}
		if (plan == null || covered <= 0 || covered < unitTarget) {
			TraceLog.log("removeCraftAmount stop craftId=%s covered=%d target=%d reason=plan-not-covered",
					craft.id, covered, unitTarget);
			return 0;
		}
		if (!plan.canApply()) {
			TraceLog.log("removeCraftAmount abort craftId=%s reason=inventory-changed-before-apply planned=%s",
					craft.id, new java.util.TreeMap<>(plan.planned));
			return 0;
		}
		// 成品数量严格以 unitTarget 为准；先确认还在，再扣成品，最后扣材料。
		if (countCraftOutput(target, template) < unitTarget) {
			TraceLog.log("removeCraftAmount stop craftId=%s unitTarget=%d reason=output-changed-before-apply",
					craft.id, unitTarget);
			return 0;
		}
		int outputRemoved = takeCraftOutput(target, template, unitTarget);
		if (outputRemoved <= 0) {
			TraceLog.log("removeCraftAmount stop craftId=%s unitTarget=%d reason=output-remove-zero",
					craft.id, unitTarget);
			return 0;
		}
		TraceLog.log("removeCraftAmount final craftId=%s covered=%d outputRemoved=%d planned=%s virtual=%s containers=%s",
				craft.id, covered, outputRemoved, new java.util.TreeMap<>(plan.planned), new java.util.TreeMap<>(plan.virtual),
				new java.util.TreeMap<>(plan.containerPlanned));
		plan.apply();
		// 容器来源必须在背包 apply 之后单独扣；容器里的原木不是目标背包物品。
		plan.applyContainers();
		syncInventory(target);
		TraceLog.log("removeCraftAmount done craftId=%s covered=%d totalRemoved=%d",
				craft.id, covered, Math.min(amount, outputRemoved));
		return Math.min(amount, outputRemoved);
	}

	/**
	 * 从合成单据坐标对应的站点方块实体里扣成品。
	 *
	 * <p>只处理炉子（熔炉/烟熏/高炉，输出槽 2）和酿造台（药水槽 0..2）。切石机/锻造台的
	 * 输入和结果都在 ScreenHandler 里，没有可回访的方块实体存储，仍由背包回扣处理。
	 * 只扣与成品 kind 相同的槽，不按位置/种类跨站点猜。
	 *
	 * @return 实际扣掉的成品件数
	 */
	private static int removeCraftFromStation(MinecraftServer server, Craft craft, ItemStack template,
			int amount) {
		if (server == null || craft == null || template == null || template.isEmpty()
				|| amount <= 0 || craft.dimension == null || craft.dimension.isEmpty()) {
			return 0;
		}
		ServerWorld world = worldOf(server, craft.dimension);
		if (world == null) {
			return 0;
		}
		BlockPos pos = new BlockPos((int) Math.floor(craft.x), (int) Math.floor(craft.y),
				(int) Math.floor(craft.z));
		// 目标可能已经离开站点区块；结算时按单据坐标加载一次，否则 getBlockEntity 返回 null，
		// 炉子/酿造台的成品会被误判为“背包里没有”。
		world.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
		BlockEntity blockEntity = world.getBlockEntity(pos);
		if (!(blockEntity instanceof Inventory inventory)) {
			return 0;
		}
		int removed = 0;
		if (blockEntity instanceof AbstractFurnaceBlockEntity) {
			removed = takeMatchingSlot(inventory, 2, template, amount);
		} else if (blockEntity instanceof BrewingStandBlockEntity) {
			for (int slot = 0; slot < 3 && removed < amount; slot++) {
				removed += takeMatchingSlot(inventory, slot, template, amount - removed);
			}
		}
		if (removed > 0) {
			blockEntity.markDirty();
		}
		return removed;
	}

	private static int takeMatchingSlot(Inventory inventory, int slot, ItemStack template, int amount) {
		if (inventory == null || template == null || template.isEmpty() || amount <= 0
				|| slot < 0 || slot >= inventory.size()) {
			return 0;
		}
		ItemStack stack = inventory.getStack(slot);
		if (stack.isEmpty() || !kindOf(stack).equals(kindOf(template))) {
			return 0;
		}
		int take = Math.min(amount, stack.getCount());
		if (take <= 0) {
			return 0;
		}
		stack.decrement(take);
		inventory.setStack(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
		TraceLog.log("removeCraftFromStation slot=%d kind=%s take=%d left=%d",
				slot, kindOf(template), take, stack.isEmpty() ? 0 : stack.getCount());
		return take;
	}

	/**
	 * 一次回扣的可重放计划：虚拟产出、真实背包影子数量、待扣清单。
	 *
	 * <p>模拟阶段只改影子数量与虚拟库存，不碰真实背包；{@link #apply()} 才按影子清单扣真实物品。
	 * 虚拟产出让“同一批原材料供给多个分支”可以正确共享，避免跨分支重复计数/重复扣减。
	 */
	private static final class CraftPlan {
		private final ServerPlayerEntity target;
		private final MinecraftServer server;
		/** kind → 已由父单据现场产出、尚未被消耗的中间物数量。 */
		private final Map<String, Integer> virtual = new HashMap<>();
		/** kind → 真实背包里尚未被本次计划占用的数量（影子）。 */
		private final Map<String, Integer> realLeft = new HashMap<>();
		/** kind → 本次计划要真实扣减的数量。 */
		private final Map<String, Integer> planned = new LinkedHashMap<>();
		/** kind → 该种类的 1 件模板，apply 时按 kind 精确扣减。 */
		private final Map<String, ItemStack> templates = new HashMap<>();
		/** sourceCausalId|kind → 本次计划从容器扣的数量。 */
		private final Map<String, Integer> containerPlanned = new LinkedHashMap<>();
		private final Map<String, ItemStack> containerTemplates = new HashMap<>();
		private final Map<String, Integer> containerAvailable = new HashMap<>();

		CraftPlan(ServerPlayerEntity target) {
			this(target, target == null ? null : target.getServer());
		}

		CraftPlan(ServerPlayerEntity target, MinecraftServer server) {
			this.target = target;
			this.server = server;
		}

		/** 从虚拟库存里拿，返回实际拿到数。 */
		private int takeVirtual(String kind, int need) {
			if (need <= 0) {
				return 0;
			}
			int have = virtual.getOrDefault(kind, 0);
			int take = Math.min(have, need);
			if (take > 0) {
				virtual.put(kind, have - take);
			}
			return take;
		}

		/** 从真实背包影子数量里占额度，返回实际占到的数量；不改背包。 */
		private int planReal(String kind, int need, ItemStack template) {
			if (need <= 0) {
				return 0;
			}
			int have = realLeft.computeIfAbsent(kind, ignored -> countCraftFromInventory(target, template));
			int take = Math.min(have, need);
			if (take > 0) {
				realLeft.put(kind, have - take);
				planned.merge(kind, take, Integer::sum);
				templates.putIfAbsent(kind, template);
			}
			return take;
		}

		/**
		 * 备齐 need 件某种材料：虚拟库存 → 真实背包 → 沿父单据现场产出。
		 * 返回 0..need；父单据缺失或成环时如实返回已备到的数量。
		 */
		private int ensure(Part part, int need, int depth, Set<String> visited) {
			if (part == null || part.amount <= 0 || need <= 0) {
				TraceLog.log("ensure skip reason=invalid-args partNull=%s amount=%d need=%d depth=%d",
						part == null, part == null ? 0 : part.amount, need, depth);
				return 0;
			}
			ItemStack template = parseSnbt(part.itemSnbt);
			if (template.isEmpty()) {
				TraceLog.log("ensure stop kind=%s reason=empty-template depth=%d", part.kind, depth);
				return 0;
			}
			String kind = kindOf(template);
			int want = need;
			TraceLog.log("ensure entry kind=%s need=%d depth=%d parent=%s inv=%d virtual=%d",
					kind, need, depth, part.parentCraftId, countCraftFromInventory(target, template),
					virtual.getOrDefault(kind, 0));
			int got = takeVirtual(kind, need);
			need -= got;
			if (need > 0) {
				int real = planReal(kind, need, template);
				got += real;
				need -= real;
			}
			TraceLog.log("ensure stock kind=%s got=%d needLeft=%d depth=%d", kind, got, need, depth);
			if (need <= 0) {
				return Math.min(want, got);
			}
			// 1.19.95：非合成来源（容器）没有 parentCraftId，但 Part.sourceCausalId 记录了
			// 这次实际扣的容器批次；沿它从现实容器补料，避免原木→木板链在 no-parent 处断掉。
			String sourceId = part.sourceCausalId;
			if (sourceId != null && sourceId.startsWith(CONTAINER_PREFIX)) {
				int fromContainer = planContainer(sourceId, kind, need, template);
				if (fromContainer > 0) {
					got += fromContainer;
					need -= fromContainer;
					TraceLog.log("ensure source kind=%s source=%s got=%d needLeft=%d depth=%d",
							kind, sourceId, fromContainer, need, depth);
					if (need <= 0) {
						return Math.min(want, got);
					}
				}
			}
			String parentId = part.parentCraftId;
			if (depth >= MAX_CRAFT_DEPTH || parentId == null || parentId.isEmpty()
					|| visited.contains(parentId)) {
				TraceLog.log("ensure stop kind=%s depth=%d parent=%s source=%s reason=%s", kind, depth,
						parentId == null ? "null" : parentId,
						sourceId == null || sourceId.isEmpty() ? "-" : sourceId,
						depth >= MAX_CRAFT_DEPTH ? "max-depth"
								: parentId == null || parentId.isEmpty() ? "no-parent" : "cycle");
				return Math.min(want, got);
			}
			Craft parent = CRAFTS.get(parentId);
			if (parent == null || parent.amount <= 0 || parent.parts.isEmpty()) {
				TraceLog.log("ensure stop kind=%s parentId=%s reason=%s", kind, parentId,
						parent == null ? "parent-evicted-or-ttl"
								: parent.amount <= 0 ? "parent-zero-amount" : "parent-no-parts");
				return Math.min(want, got);
			}
			visited.add(parentId);
			// 单位严格分开：wantBatches/madeBatches 是“批数”，madeUnits/supportedUnits 是“件数”。
			int wantBatches = ceilDiv(need, parent.amount);
			TraceLog.log("ensure parent kind=%s parentId=%s need=%d parentAmount=%d wantBatches=%d depth=%d",
					kind, parentId, need, parent.amount, wantBatches, depth);
			// 先在副本上试算父单据实际能出多少件，避免为“最终没做出来”的材料占用真实额度。
			CraftPlan probe = copy();
			Set<String> probeVisited = new HashSet<>(visited);
			int madeUnits = need;
			for (Part parentPart : parent.parts) {
				if (parentPart == null || parentPart.amount <= 0) {
					continue;
				}
				// 每批消耗的是 parentPart.amount，wantBatches 批就是 amount * wantBatches。
				int needPart = parentPart.amount * wantBatches;
				int gotPart = probe.ensure(parentPart, needPart, depth + 1, probeVisited);
				int supportedBatches = gotPart / parentPart.amount;
				int supportedUnits = supportedBatches * parent.amount;
				TraceLog.log("ensure probePart kind=%s needPart=%d gotPart=%d supportedBatches=%d supportedUnits=%d depth=%d",
						parentPart.kind, needPart, gotPart, supportedBatches, supportedUnits, depth + 1);
				madeUnits = Math.min(madeUnits, supportedUnits);
				if (madeUnits <= 0) {
					break;
				}
			}
			int madeBatches = madeUnits <= 0 ? 0 : ceilDiv(madeUnits, parent.amount);
			TraceLog.log("ensure decided kind=%s madeUnits=%d madeBatches=%d depth=%d", kind, madeUnits,
					madeBatches, depth);
			if (madeBatches > 0) {
				// 按确定下来的批数正式备料，保证模拟与扣减一一对应。
				for (Part parentPart : parent.parts) {
					if (parentPart == null || parentPart.amount <= 0) {
						continue;
					}
					ensure(parentPart, parentPart.amount * madeBatches, depth + 1, visited);
				}
				virtual.merge(kind, madeBatches * parent.amount, Integer::sum);
				int produced = takeVirtual(kind, need);
				got += produced;
				TraceLog.log("ensure produced kind=%s virtualAdd=%d produced=%d virtualLeft=%d got=%d",
						kind, madeBatches * parent.amount, produced, virtual.getOrDefault(kind, 0), got);
			}
			visited.remove(parentId);
			TraceLog.log("ensure done kind=%s got=%d want=%d depth=%d", kind, Math.min(want, got), want, depth);
			return Math.min(want, got);
		}

		/**
		 * 从现实容器的记录批次里备料；只登记计划，不在这里动容器。
		 *
		 * <p>这是 1.19.95 对 “原木放在箱子里，合成木板后进入记忆” 的补充：原始材料没有
		 * 父合成单据，但 Part.sourceCausalId 指向 container:...，必须能从那个容器回扣。
		 */
		private int planContainer(String sourceId, String kind, int need, ItemStack template) {
			if (server == null || sourceId == null || !sourceId.startsWith(CONTAINER_PREFIX)
					|| kind == null || kind.isEmpty() || need <= 0 || template == null || template.isEmpty()) {
				return 0;
			}
			String key = sourceId + CONTAINER_PLAN_SEP + kind;
			int available = containerAvailable.computeIfAbsent(key,
					ignored -> countContainerKind(server, sourceId, kind));
			int used = containerPlanned.getOrDefault(key, 0);
			int take = Math.min(need, Math.max(0, available - used));
			if (take <= 0) {
				TraceLog.log("ensure container skip source=%s kind=%s need=%d available=%d used=%d",
						sourceId, kind, need, available, used);
				return 0;
			}
			containerPlanned.merge(key, take, Integer::sum);
			containerTemplates.putIfAbsent(key, template.copy());
			TraceLog.log("ensure container plan source=%s kind=%s take=%d planned=%d available=%d",
					sourceId, kind, take, containerPlanned.get(key), available);
			return take;
		}

		private boolean canApplyContainers() {
			for (Map.Entry<String, Integer> entry : containerPlanned.entrySet()) {
				int split = entry.getKey().indexOf(CONTAINER_PLAN_SEP);
				if (split <= 0) {
					return false;
				}
				String sourceId = entry.getKey().substring(0, split);
				String kind = entry.getKey().substring(split + CONTAINER_PLAN_SEP.length());
				if (countContainerKind(server, sourceId, kind) < entry.getValue()) {
					return false;
				}
			}
			return true;
		}

		private void applyContainers() {
			for (Map.Entry<String, Integer> entry : containerPlanned.entrySet()) {
				int split = entry.getKey().indexOf(CONTAINER_PLAN_SEP);
				if (split <= 0) {
					continue;
				}
				String sourceId = entry.getKey().substring(0, split);
				String kind = entry.getKey().substring(split + 1);
				int actual = removeContainerKindAmount(server, sourceId, kind, entry.getValue());
				TraceLog.log("applyContainers source=%s kind=%s planned=%d actual=%d",
						sourceId, kind, entry.getValue(), actual);
			}
		}

		/** 深拷贝一份计划，用于“先试算、后正式备料”的只读探针。 */
		private CraftPlan copy() {
			CraftPlan copy = new CraftPlan(target, server);
			copy.virtual.putAll(virtual);
			copy.realLeft.putAll(realLeft);
			copy.planned.putAll(planned);
			copy.templates.putAll(templates);
			copy.containerPlanned.putAll(containerPlanned);
			copy.containerTemplates.putAll(containerTemplates);
			copy.containerAvailable.putAll(containerAvailable);
			return copy;
		}

		/** 规划 craft 的 units 件成品，返回 0..units 的最大覆盖（只改影子/虚拟，不改背包）。 */
		private int planCraft(Craft craft, int units, int depth, Set<String> visited) {
			if (craft == null || craft.amount <= 0 || units <= 0 || craft.parts.isEmpty()) {
				TraceLog.log("planCraft skip craftId=%s units=%d amount=%d parts=%d",
						craft == null ? "null" : craft.id, units, craft == null ? 0 : craft.amount,
						craft == null ? 0 : craft.parts.size());
				return 0;
			}
			TraceLog.log("planCraft entry craftId=%s units=%d depth=%d parts=[%s]", craft.id, units, depth,
					traceParts(craft.parts));
			int cover = units;
			for (Part part : craft.parts) {
				if (part == null || part.amount <= 0) {
					continue;
				}
				int need = ceilDiv((long) part.amount * units, craft.amount);
				int got = ensure(part, need, depth, visited);
				int supported = (int) ((long) got * craft.amount / part.amount);
				cover = Math.min(cover, supported);
				TraceLog.log("planCraft part kind=%s need=%d got=%d supported=%d cover=%d depth=%d",
						part.kind, need, got, supported, cover, depth);
				if (cover <= 0) {
					TraceLog.log("planCraft done craftId=%s cover=0 reason=part-short", craft.id);
					return 0;
				}
			}
			TraceLog.log("planCraft done craftId=%s units=%d cover=%d", craft.id, units, cover);
			return cover;
		}

		/** apply 前复核：真实背包仍够所有 planned 数量；不够就整单不扣，避免半扣。 */
		private boolean canApply() {
			for (Map.Entry<String, Integer> entry : planned.entrySet()) {
				ItemStack template = templates.get(entry.getKey());
				if (countCraftFromInventory(target, template) < entry.getValue()) {
					return false;
				}
			}
			return canApplyContainers();
		}

		/** 按计划真实扣减；由 {@link #removeCraftAmount} 末尾统一同步背包。 */
		private void apply() {
			for (Map.Entry<String, Integer> entry : planned.entrySet()) {
				ItemStack template = templates.get(entry.getKey());
				int before = countCraftFromInventory(target, template);
				int actual = takeCraftFromInventory(target, template, entry.getValue());
				int after = countCraftFromInventory(target, template);
				TraceLog.log("apply kind=%s planned=%d before=%d actual=%d after=%d",
						entry.getKey(), entry.getValue(), before, actual, after);
			}
		}
	}

	/** 向上取整的整数除法；除数为 0 时返回 0。 */
	private static int ceilDiv(long value, long divisor) {
		if (divisor <= 0 || value <= 0) {
			return 0;
		}
		return (int) ((value + divisor - 1) / divisor);
	}

	/** 目标主背包内按种类还能拿出多少件（只数真实物品，跳过记忆复制品）。 */
	private static int countCraftFromInventory(ServerPlayerEntity target, ItemStack template) {
		if (target == null || template == null || template.isEmpty()) {
			return 0;
		}
		String kind = kindOf(template);
		int total = 0;
		var inventory = target.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && !isMemoryCopy(stack) && kind.equals(kindOf(stack))) {
				total += stack.getCount();
			}
		}
		return total;
	}

	/**
	 * 合成单据回扣专用：只在目标<b>主背包</b>（{@code player.getInventory()}）内按种类扣，
	 * 跳过记忆复制品；不扫末影箱、光标、ContainerBook 摸过的容器。
	 *
	 * <p>这是 T11 合成链的证据型回扣（有 Craft 单据），不是 F07 禁止的无证据跨位置兜底；
	 * 若 B 组后续把合成结算改成按记录槽位调用 {@link #removeSlotFromTarget}，可移除本助手。
	 */
	private static int removeCraftFromInventory(ServerPlayerEntity target, ItemStack template, int amount) {
		int got = takeCraftFromInventory(target, template, amount);
		if (got > 0) {
			syncInventory(target);
		}
		return got;
	}

	/**
	 * 合成单据回扣专用的纯扣减（不立即同步客户端）；递归路径在一个单据里会调用多次，
	 * 由 {@link #removeCraftAmount} 末尾统一同步，避免每层都刷一次背包。
	 */
	private static int takeCraftFromInventory(ServerPlayerEntity target, ItemStack template, int amount) {
		if (target == null || template == null || template.isEmpty() || amount <= 0) {
			return 0;
		}
		var inventory = target.getInventory();
		String kind = kindOf(template);
		int left = amount;
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack) || !kind.equals(kindOf(stack))) {
				continue;
			}
			int take = Math.min(left, stack.getCount());
			stack.decrement(take);
			if (stack.isEmpty()) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
			left -= take;
		}
		return amount - left;
	}

	/**
	 * 同名兜底护栏（P2-4）：附魔 / 自定义名的堆不参与「同 id 补扣」。
	 *
	 * <p>合成一把普通铁镐，清理时按同 id 兜底可能扣到背包里的附魔铁镐或改名纪念品，
	 * 这是玩家最不能接受的误扣。普通工具用旧了只是 Damage 变化，不在此列，仍按同名计入。
	 */
	private static boolean fallbackBarred(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return true;
		}
		if (stack.hasEnchantments()) {
			return true;
		}
		return stack.hasCustomName();
	}

	/**
	 * 成品计数：先按完整种类（含 NBT）算，再允许同名物品作为结果兜底。
	 *
	 * <p>合成追溯只要求“最终删对了数量”，不要求锁定到合成时那一份 NBT。工具用旧了会改
	 * Damage、附魔/自定义名也可能变，但仍是同一个物品；这里把它们计入可清理数量。
	 */
	private static int countCraftOutput(ServerPlayerEntity target, ItemStack template) {
		if (target == null || template == null || template.isEmpty()) {
			return 0;
		}
		String itemId = Registries.ITEM.getId(template.getItem()).toString();
		String kind = kindOf(template);
		int count = 0;
		var inventory = target.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack)) {
				continue;
			}
			// 精确同种类（含 NBT）无条件计入——记录时就是附魔/改名物品也必须能追回。
			if (kind.equals(kindOf(stack))) {
				count += stack.getCount();
				continue;
			}
			// 只有“同 id 兜底”这一段才受附魔/改名护栏限制。
			if (itemId.equals(Registries.ITEM.getId(stack.getItem()).toString())
					&& !fallbackBarred(stack)) {
				count += stack.getCount();
			}
		}
		return count;
	}

	/**
	 * 成品扣减：先扣精确 NBT 的那一份；不足时再按同名物品补扣，仍然只动目标主背包。
	 * 不按槽位/批次锁定，避免“东西还在、只是 NBT 变了”导致整单清理失败。
	 */
	private static int takeCraftOutput(ServerPlayerEntity target, ItemStack template, int amount) {
		if (target == null || template == null || template.isEmpty() || amount <= 0) {
			return 0;
		}
		int got = takeCraftFromInventory(target, template, amount);
		if (got >= amount) {
			return got;
		}
		String itemId = Registries.ITEM.getId(template.getItem()).toString();
		int left = amount - got;
		var inventory = target.getInventory();
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack)
					|| !itemId.equals(Registries.ITEM.getId(stack.getItem()).toString())) {
				continue;
			}
			// P2-4 护栏：附魔/自定义名不参与同名补扣（精确同种类那一步在上面已经处理过）。
			if (fallbackBarred(stack)) {
				continue;
			}
			int take = Math.min(left, stack.getCount());
			stack.decrement(take);
			if (stack.isEmpty()) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
			left -= take;
		}
		int removed = amount - left;
		TraceLog.log("removeCraftAmount output fallback target=%s kind=%s exact=%d removed=%d amount=%d",
				target.getName().getString(), kindOf(template), got, removed, amount);
		return removed;
	}

	/** 从 NBT 字符串还原一个 1 件装的模板；坏数据返回空。 */
	private static ItemStack parseSnbt(String snbt) {
		if (snbt == null || snbt.isEmpty()) {
			return ItemStack.EMPTY;
		}
		try {
			ItemStack stack = ItemStack.fromNbt(net.minecraft.nbt.StringNbtReader.parse(snbt));
			return stack == null ? ItemStack.EMPTY : stack;
		} catch (Throwable ignored) {
			return ItemStack.EMPTY;
		}
	}

	/**
	 * 精确槽位扣减（F07 修复后的唯一背包扣减入口，供 B 组结算直接调用）。
	 *
	 * <p>只扣目标主背包 {@code slot} 这一个槽：槽位越界、为空、是记忆复制品、
	 * 或当前种类与记录模板不一致时一律返回 0。<b>不扫其他槽、不扫末影箱、不扫光标、
	 * 不扫摸过的容器</b>，因此不会误扣目标原有的同类物品。槽位不符的缺口由调用方
	 * （{@link #removeAmountFromPresent} 或 B 组）写 {@link #markShortfall}。
	 *
	 * @param slot     记录时的背包槽位（inventory: 因果 id 里编码的那个）；&lt;0 直接返回 0
	 * @param server   保留参数，与契约签名一致；纯背包槽位扣减不需要访问世界
	 * @return 实际扣掉的数量（0 表示该槽对不上，未扣任何东西）
	 */
	public static int removeSlotFromTarget(ServerPlayerEntity target, ItemStack template,
			int amount, int slot, MinecraftServer server) {
		if (target == null || template == null || template.isEmpty() || amount <= 0 || slot < 0) {
			return 0;
		}
		var inventory = target.getInventory();
		if (slot >= inventory.size()) {
			return 0;
		}
		String kind = kindOf(template);
		int taken = removeKindFromInventorySlot(inventory, slot, kind, amount);
		if (taken > 0) {
			syncInventory(target);
		}
		return taken;
	}

	private static int countKind(Inventory inventory, String kind) {
		if (inventory == null || kind == null) {
			return 0;
		}
		int total = 0;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && !isMemoryCopy(stack) && kind.equals(kindOf(stack))) {
				total += stack.getCount();
			}
		}
		return total;
	}

	private static int removeKindFromInventorySlot(Inventory inventory, int slot, String kind, int amount) {
		if (inventory == null || slot < 0 || slot >= inventory.size() || amount <= 0) {
			return 0;
		}
		ItemStack stack = inventory.getStack(slot);
		if (stack.isEmpty() || isMemoryCopy(stack) || !kind.equals(kindOf(stack))) {
			return 0;
		}
		int take = Math.min(amount, stack.getCount());
		stack.decrement(take);
		if (stack.isEmpty()) {
			inventory.setStack(slot, ItemStack.EMPTY);
		}
		return take;
	}

	/**
	 * 1.19.66：只在<b>目标本人身上</b>按 kind 扣减（GROUND 四步第②步）。
	 *
	 * <p>扫描范围严格限定为 {@code target.getInventory()}（PlayerInventory = 主背包 36 +
	 * 盔甲 4 + 副手 1，size≈41）与 {@code currentScreenHandler.getCursorStack()}（try/catch），
	 * 覆盖目标捡起后换槽/排序自动堆/放副手/穿盔甲/拿在光标的情况。<b>不扫末影箱、不扫世界容器、
	 * 不扫其他玩家</b>——那些只能由 {@link #removeAtMovedLocation} 的精确位置或地面实体 UUID 证据触发。
	 * 每个槽跳过空槽/记忆复制品/kind 不符；扣完同步客户端。返回实际扣减量（≤amount）。
	 * 本方法不做归属判断：调用方必须先用「pickedBy=目标本人 + pickedCount 封顶」三重约束收口。
	 */
	public static int removeOwnCarryByKind(ServerPlayerEntity target, String kind, int amount) {
		if (target == null || kind == null || kind.isEmpty() || amount <= 0) {
			return 0;
		}
		int left = amount;
		var inventory = target.getInventory();
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			left -= removeKindFromInventorySlot(inventory, i, kind, left);
		}
		boolean cursorTouched = false;
		if (left > 0) {
			// 光标栈：只在当前打开的界面里；界面未建好/取栈异常时安静跳过，不影响已扣的背包部分。
			try {
				var handler = target.currentScreenHandler;
				if (handler != null) {
					ItemStack cursor = handler.getCursorStack();
					if (cursor != null && !cursor.isEmpty() && !isMemoryCopy(cursor)
							&& kind.equals(kindOf(cursor))) {
						int take = Math.min(left, cursor.getCount());
						cursor.decrement(take);
						if (cursor.isEmpty()) {
							handler.setCursorStack(ItemStack.EMPTY);
						}
						left -= take;
						cursorTouched = true;
					}
				}
			} catch (Throwable ignored) {
				// 界面状态异常时忽略光标，背包扣减结果保留。
			}
		}
		int removed = amount - left;
		if (removed > 0) {
			syncInventory(target);
		}
		if (cursorTouched) {
			try {
				target.currentScreenHandler.sendContentUpdates();
			} catch (Throwable ignored) {
				// 光标同步失败不影响服务端已扣结果。
			}
		}
		return removed;
	}

	/**
	 * 1.19.66：GROUND 四步第③步——按 {@code record.movedWhere} 记录的精确位置扣减。
	 *
	 * <p>只扣记录里那一个位置的那一个槽，不扫同容器其他槽、不扫别的容器：
	 * <ul>
	 *   <li>{@code ender:<slot>}：只扣目标本人末影箱该槽；kind 不符/越界/记忆副本 → 0；</li>
	 *   <li>{@code container:<dim>@x,y,z#slot}：只扣该世界该坐标 BlockEntity（双箱按
	 *       {@link #openContainerAt} 重建 54 槽视图）的该槽；kind 不符、坐标/槽位解析失败、
	 *       区块未加载一律返回 0（结算时不主动加载区块）。</li>
	 * </ul>
	 * 调用方已用 pickedBy=目标 + pickedCount 封顶；本方法只做位置与 kind 校验，不做归属猜测。
	 */
	private static int removeAtMovedLocation(MinecraftServer server, ServerPlayerEntity target,
			Record record, ItemStack template, int amount) {
		if (server == null || target == null || record == null || template == null
				|| template.isEmpty() || amount <= 0
				|| record.movedWhere == null || record.movedWhere.isEmpty()) {
			return 0;
		}
		String where = record.movedWhere;
		String kind = kindOf(template);
		if (where.startsWith("ender:")) {
			int slot = parseTrailingInt(where.substring("ender:".length()));
			if (slot < 0) {
				return 0;
			}
			Inventory ender = target.getEnderChestInventory();
			if (ender == null || slot >= ender.size()) {
				return 0;
			}
			int taken = removeKindFromInventorySlot(ender, slot, kind, amount);
			if (taken > 0) {
				ender.markDirty();
			}
			return taken;
		}
		if (where.startsWith("container:")) {
			String rest = where.substring("container:".length());
			int at = rest.indexOf('@');
			int hash = rest.lastIndexOf('#');
			if (at <= 0 || hash <= at) {
				return 0;
			}
			String dimension = rest.substring(0, at);
			String[] xyz = rest.substring(at + 1, hash).split(",");
			if (xyz.length != 3) {
				return 0;
			}
			int x = 0;
			int y = 0;
			int z = 0;
			int slot = -1;
			try {
				x = Integer.parseInt(xyz[0].trim());
				y = Integer.parseInt(xyz[1].trim());
				z = Integer.parseInt(xyz[2].trim());
				slot = Integer.parseInt(rest.substring(hash + 1).trim());
			} catch (RuntimeException ignored) {
				return 0;
			}
			ServerWorld world = worldOf(server, dimension);
			if (world == null) {
				return 0;
			}
			// 区块未加载直接 0：结算不主动加载区块，避免退出结算时触发同步区块加载。
			if (!world.isChunkLoaded(x >> 4, z >> 4)) {
				return 0;
			}
			BlockPos pos = new BlockPos(x, y, z);
			if (!(world.getBlockEntity(pos) instanceof Inventory)) {
				return 0;
			}
			// 双箱复用既有重建口径（较小半箱在前的 54 槽 DoubleInventory），保证 slot 与录制侧对齐。
			Inventory container = openContainerAt(world, pos);
			if (container == null || slot < 0 || slot >= container.size()) {
				return 0;
			}
			int taken = removeKindFromInventorySlot(container, slot, kind, amount);
			if (taken > 0) {
				container.markDirty();
			}
			return taken;
		}
		return 0;
	}

	/** 目标身上同类型鬼的总数；用于避免“按类型回退”误删另一只。 */
	private static int ghostCount(ServerPlayerEntity target, String ghostType, MinecraftServer server) {
		if (target == null || ghostType == null || ghostType.isEmpty()) {
			return 0;
		}
		int count = countGhostInInventory(target.getInventory(), ghostType);
		count += countGhostInInventory(target.getEnderChestInventory(), ghostType);
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api != null) {
			for (int slot = 0; slot < 10; slot++) {
				try {
					if (ghostType.equals(api.getGhostTypeInSlot(target, slot))) {
						count++;
					}
				} catch (Throwable ignored) {
					// 未解锁槽位
				}
			}
		}
		for (ContainerBook.Ref ref : ContainerBook.list(target.getUuid())) {
			if (ref.ender) {
				continue;
			}
			ServerWorld world = worldOf(server, ref.dimension);
			if (world == null || !world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
				continue;
			}
			BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
			if (blockEntity instanceof Inventory inventory) {
				count += countGhostInInventory(inventory, ghostType);
			}
		}
		return count;
	}

	private static int countGhostInInventory(Inventory inventory, String ghostType) {
		if (inventory == null) {
			return 0;
		}
		int count = 0;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && !isMemoryCopy(stack) && ghostType.equals(ghostTypeOf(stack))) {
				count += stack.getCount();
			}
		}
		return count;
	}

	/**
	 * 1.19.65：按鬼类型从目标身上精确剥离 1 只鬼（不写 claimed 的兼容重载）。
	 *
	 * <p>等价于 {@link #stripGhostOfType(ServerPlayerEntity, String, MinecraftServer, String)}
	 * 传 {@code causalIdForClaim=null}：只剥离、不碰任何 Record.claimed，供不需要记账的调用方使用。
	 */
	public static int stripGhostOfType(ServerPlayerEntity target, String ghostType,
			MinecraftServer server) {
		return stripGhostOfType(target, ghostType, server, null);
	}

	/**
	 * 1.19.65：按鬼类型从目标身上精确剥离 1 只鬼，并在成功时把 claimed 打在指定 causalId 的 Record 上。
	 *
	 * <p>流程：
	 * <ol>
	 *   <li>早退守卫：{@code causalIdForClaim} 非空且其 Record 已 {@code claimed}
	 *       （或 {@code claimedAmount>=amount}）时直接返回 -1，口径同 removeFromPresent 早退，
	 *       避免同一段记忆第二次入侵重复剥离同一只鬼；</li>
	 *   <li>不再要求同类型总数恰好 1 只：同类型多只视为等价，直接挑一只剥离；</li>
	 *   <li>按「鬼槽（身上，按类型找槽，复用 {@link #findGhostSlot}/{@link #clearGhost} 语义）
	 *       → 主背包 → 末影箱」顺序删 1 只；鬼槽剥离成功返回该槽等级（≥1），
	 *       背包/末影箱删成返回 0，三处都没有返回 -1；</li>
	 *   <li>剥离成功（返回 ≥0）且 {@code causalIdForClaim} 非空时，调 {@link #markClaimed}
	 *       把该 causalId 自己的 Record 标足（claimed=true、amount&gt;0 时 claimedAmount=amount）；
	 *       失败返回 -1 时不动任何 flagged 状态。</li>
	 * </ol>
	 *
	 * <p>不翻摸过的容器/附近地面（那是旧 {@link #removeGhost} 的宽口径）；地面鬼物改走
	 * {@code ground:} 主键后，B 组专用结算分支与 {@link #removeAmountFromPresent} 鬼物回退
	 * 都应传本次 ground causalId，claimed 落在 per-实体的地面记录上，不再借用类型级全局记录。
	 */
	public static int stripGhostOfType(ServerPlayerEntity target, String ghostType,
			MinecraftServer server, String causalIdForClaim) {
		if (target == null || ghostType == null || ghostType.isEmpty() || server == null) {
			return -1;
		}
		// 1) 已结算早退：该 causalId 自己的 Record 已 claimed/扣足，不重复剥离。
		if (causalIdForClaim != null && !causalIdForClaim.isEmpty()) {
			Record existing = RECORDS.get(causalIdForClaim);
			if (existing != null && (existing.claimed
					|| (existing.amount > 0 && existing.claimedAmount >= existing.amount))) {
				return -1;
			}
		}
		// 2) 同类型多只不再拒绝：类型等价，直接挑一只；优先身上鬼槽，其次主背包，最后末影箱。
		int level = -1;
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api != null) {
			level = clearGhost(api, target, ghostType);
		}
		// 3a) 鬼槽没有（或没有驾驭接口）时，从主背包删 1 只同类型鬼眼，返回 0。
		if (level < 0 && removeGhostEye(target.getInventory(), ghostType)) {
			level = 0;
		}
		// 3b) 最后从末影箱删 1 只，返回 0。
		if (level < 0 && removeGhostEye(target.getEnderChestInventory(), ghostType)) {
			level = 0;
		}
		// 4) 成功才标 claimed；失败（-1）不动任何 flagged 状态。
		if (level >= 0) {
			TraceLog.log("ghost strip target=%s type=%s level=%d id=%s",
					target.getName().getString(), ghostType, level,
					causalIdForClaim == null ? "" : causalIdForClaim);
		}
		if (level >= 0 && causalIdForClaim != null && !causalIdForClaim.isEmpty()) {
			markClaimed(causalIdForClaim);
		}
		return level;
	}

	private static int removeGhostSlot(ServerPlayerEntity target, String causalId) {
		String rest = causalId.substring(GHOST_SLOT_PREFIX.length());
		int first = rest.indexOf(':');
		int second = rest.indexOf(':', first + 1);
		if (first < 0 || second < 0) {
			return -1;
		}
		int slot;
		try {
			slot = Integer.parseInt(rest.substring(first + 1, second));
		} catch (RuntimeException ignored) {
			return -1;
		}
		String type = stripSegmentSuffix(rest.substring(second + 1));
		if (slot < 0 || type.isEmpty()) {
			return -1;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return -1;
		}
		int level = clearGhostSlot(api, target, slot, type);
		if (level >= 0) {
			TraceLog.log("ghostslot remove target=%s id=%s slot=%d type=%s result=slot level=%d",
					target.getName().getString(), causalId, slot, type, level);
			return level;
		}
		// 记下的是旧槽位，后来挪过槽：按类型再找一次。
		level = clearGhost(api, target, type);
		if (level >= 0) {
			TraceLog.log("ghostslot remove target=%s id=%s slot=%d type=%s result=slot-by-type level=%d",
					target.getName().getString(), causalId, slot, type, level);
			return level;
		}
		// 1.19.77：鬼槽里已经没有了，但目标可能把驾驭物挪回了主背包/末影箱。
		// 1.19.81：同类型多只不再拒绝，按类型直接挑一只；优先主背包，再末影箱。
		MinecraftServer server = target.getServer();
		if (removeGhostEye(target.getInventory(), type)) {
			TraceLog.log("ghostslot remove target=%s id=%s slot=%d type=%s result=inventory",
					target.getName().getString(), causalId, slot, type);
			return 0;
		}
		if (removeGhostEye(target.getEnderChestInventory(), type)) {
			TraceLog.log("ghostslot remove target=%s id=%s slot=%d type=%s result=ender-chest",
					target.getName().getString(), causalId, slot, type);
			return 0;
		}
		if (server != null) {
			TraceLog.log("ghostslot remove target=%s id=%s slot=%d type=%s result=missing ghostCount=%d",
					target.getName().getString(), causalId, slot, type, ghostCount(target, type, server));
		}
		return -1;
	}

	/**
	 * 鬼眼：先看背包，再看有没有被驾驭进鬼槽，再末影箱、摸过的容器、附近地面。
	 * 只要现实里真的少了一只，就算追溯成功。
	 */
	private static int removeGhost(ServerPlayerEntity target, String causalId,
			Record record, MinecraftServer server) {
		String rest = causalId.substring(GHOST_PREFIX.length());
		int colon = rest.indexOf(':');
		if (colon < 0) {
			return -1;
		}
		String type = stripSegmentSuffix(rest.substring(colon + 1));
		if (type.isEmpty()) {
			return -1;
		}
		// 优先身上鬼槽；同类型多只视为等价，随便挑一只。
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api != null) {
			int level = clearGhost(api, target, type);
			if (level >= 0) {
				return level;
			}
		}
		if (removeGhostEye(target.getInventory(), type)) {
			return 0;
		}
		if (removeGhostEye(target.getEnderChestInventory(), type)) {
			return 0;
		}
		if (removeGhostEyeFromContainers(target, type, server)) {
			return 0;
		}
		if (removeGhostEyeFromGround(target, type, record, server)) {
			return 0;
		}
		return -1;
	}

	private static boolean removeGhostEye(Inventory inventory, String ghostType) {
		if (inventory == null || ghostType == null || ghostType.isEmpty()) {
			return false;
		}
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack)) {
				continue;
			}
			if (!ghostType.equals(ghostTypeOf(stack))) {
				continue;
			}
			stack.decrement(1);
			if (stack.isEmpty()) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
			return true;
		}
		return false;
	}

	private static boolean removeGhostEyeFromContainers(ServerPlayerEntity target, String ghostType,
			MinecraftServer server) {
		int checked = 0;
		// 只翻目标玩家自己摸过的容器；别人摸过的箱子不在这段记忆的因果里。
		for (ContainerBook.Ref ref : ContainerBook.list(target.getUuid())) {
			if (ref.ender) {
				continue;
			}
			if (++checked > MAX_CONTAINER_LOOKUP) {
				break;
			}
			ServerWorld world = worldOf(server, ref.dimension);
			if (world == null || !world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
				continue;
			}
			BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
			if (!(blockEntity instanceof Inventory inventory)) {
				continue;
			}
			if (removeGhostEye(inventory, ghostType)) {
				blockEntity.markDirty();
				return true;
			}
		}
		return false;
	}

	private static boolean removeGhostEyeFromGround(ServerPlayerEntity target, String ghostType,
			Record record, MinecraftServer server) {
		if (record == null) {
			return false;
		}
		ServerWorld world = worldOf(server, record.dimension);
		if (world == null) {
			return false;
		}
		try {
			Box box = new Box(record.x - 16, record.y - 16, record.z - 16,
					record.x + 16, record.y + 16, record.z + 16);
			for (ItemEntity entity : world.getEntitiesByClass(ItemEntity.class, box,
					item -> ghostType.equals(ghostTypeOf(item.getStack())))) {
				var ownerEntity = entity.getOwner();
				if (ownerEntity != null && !ownerEntity.getUuid().equals(target.getUuid())) {
					continue;
				}
				entity.discard();
				return true;
			}
		} catch (Throwable ignored) {
			// 维度没加载，按找不到处理
		}
		return false;
	}

	private static boolean removeInventory(ServerPlayerEntity target, String causalId) {
		if (target == null || causalId == null) {
			return false;
		}
		String rest = causalId.substring(INVENTORY_PREFIX.length());
		int first = rest.indexOf(':');
		int second = rest.indexOf(':', first + 1);
		if (first < 0 || second < 0) {
			return false;
		}
		UUID owner;
		int slot;
		try {
			owner = UUID.fromString(rest.substring(0, first));
			slot = Integer.parseInt(rest.substring(first + 1, second));
		} catch (RuntimeException ignored) {
			return false;
		}
		if (!owner.equals(target.getUuid())) {
			return false;
		}
		String fingerprint = rest.substring(second + 1);
		var inventory = target.getInventory();
		if (slot >= 0 && slot < inventory.size()
				&& !isMemoryCopy(inventory.getStack(slot))
				&& fingerprint(inventory.getStack(slot)).equals(fingerprint)) {
			inventory.setStack(slot, ItemStack.EMPTY);
			syncInventory(target);
			return true;
		}
		// 目标把东西挪到别的槽：只在全背包里恰好找到一叠同指纹时才动手，避免误删。
		int found = -1;
		int matches = 0;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (isMemoryCopy(stack) || !fingerprint(stack).equals(fingerprint)) {
				continue;
			}
			found = i;
			matches++;
		}
		if (matches == 1) {
			inventory.setStack(found, ItemStack.EMPTY);
			syncInventory(target);
			return true;
		}
		return false;
	}

	/** 从现实容器里抹掉这件东西（记忆里被拿走时调用）。 */
	private static boolean removeContainer(MinecraftServer server, String causalId) {
		ContainerRef ref = parseContainer(causalId);
		if (ref == null) {
			return false;
		}		ServerWorld world = worldOf(server, ref.dimension);
		if (world == null) {
			return false;
		}
		if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
			// 施术者在记忆里时，现实容器所在区块可能已经卸载；
			// 结算要把它读回来再扣，否则会出现“目标身上剥了、自己也没拿到”。
			try {
				world.getChunk(ref.x >> 4, ref.z >> 4);
			} catch (RuntimeException ignored) {
				return false;
			}
		}
		Inventory inventory = openContainerAt(world, new BlockPos(ref.x, ref.y, ref.z));
		if (inventory == null) {
			return false;
		}
		if (ref.slot >= 0 && ref.slot < inventory.size()) {
			ItemStack stack = inventory.getStack(ref.slot);
			if (!stack.isEmpty() && fingerprint(stack).equals(ref.fingerprint)) {
				inventory.removeStack(ref.slot);
				inventory.markDirty();
				return true;
			}
		}
		// 原槽位越界（双箱变单箱、槽位数变化）只代表“原格子读不到”，
		// 不能因此跳过全容器指纹搜索，否则明明还在别格也判对不上。
		for (int i = 0; i < inventory.size(); i++) {
			if (i == ref.slot) {
				continue;
			}
			ItemStack other = inventory.getStack(i);
			if (!other.isEmpty() && fingerprint(other).equals(ref.fingerprint)) {
				inventory.removeStack(i);
				inventory.markDirty();
				return true;
			}
		}
		return false;
	}

	/** 容器里按种类数还能拿多少件；给 ensure 做只读试算，不修改容器。 */
	private static int countContainerKind(MinecraftServer server, String causalId, String kind) {
		ContainerRef ref = parseContainer(causalId);
		if (server == null || ref == null || kind == null || kind.isEmpty()) {
			return 0;
		}
		ServerWorld world = worldOf(server, ref.dimension);
		if (world == null) {
			return 0;
		}
		if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
			try {
				world.getChunk(ref.x >> 4, ref.z >> 4);
			} catch (RuntimeException ignored) {
				return 0;
			}
		}
		Inventory inventory = openContainerAt(world, new BlockPos(ref.x, ref.y, ref.z));
		if (inventory == null) {
			return 0;
		}
		int total = 0;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && !isMemoryCopy(stack) && kind.equals(kindOf(stack))) {
				total += stack.getCount();
			}
		}
		return total;
	}

	/** 从现实容器按种类精确扣 amount 件；不足则尽量扣，返回实际扣数。 */
	private static int removeContainerKindAmount(MinecraftServer server, String causalId, String kind, int amount) {
		ContainerRef ref = parseContainer(causalId);
		if (server == null || ref == null || kind == null || kind.isEmpty() || amount <= 0) {
			return 0;
		}
		ServerWorld world = worldOf(server, ref.dimension);
		if (world == null) {
			return 0;
		}
		if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
			try {
				world.getChunk(ref.x >> 4, ref.z >> 4);
			} catch (RuntimeException ignored) {
				return 0;
			}
		}
		Inventory inventory = openContainerAt(world, new BlockPos(ref.x, ref.y, ref.z));
		if (inventory == null) {
			return 0;
		}
		int left = amount;
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack) || !kind.equals(kindOf(stack))) {
				continue;
			}
			int take = Math.min(left, stack.getCount());
			stack.decrement(take);
			if (stack.isEmpty()) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
			left -= take;
		}
		if (left < amount) {
			inventory.markDirty();
		}
		return amount - left;
	}

	/** 容器里按种类扣数量；处理“3 个面包并成 5 个”这种数量变了的情况。 */
	private static boolean removeContainerKind(MinecraftServer server, String causalId, ItemStack template) {
		ContainerRef ref = parseContainer(causalId);
		if (ref == null || template == null || template.isEmpty()) {
			return false;
		}
		ServerWorld world = worldOf(server, ref.dimension);
		if (world == null) {
			return false;
		}
		if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
			try {
				world.getChunk(ref.x >> 4, ref.z >> 4);
			} catch (RuntimeException ignored) {
				return false;
			}
		}
		Inventory inventory = openContainerAt(world, new BlockPos(ref.x, ref.y, ref.z));
		if (inventory == null) {
			return false;
		}
		String kind = kindOf(template);
		int need = template.getCount();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (stack.isEmpty() || isMemoryCopy(stack)) {
				continue;
			}
			if (kindOf(stack).equals(kind) && stack.getCount() >= need) {
				stack.decrement(need);
				if (stack.isEmpty()) {
					inventory.setStack(i, ItemStack.EMPTY);
				}
				inventory.markDirty();
				return true;
			}
		}
		return false;
	}

	private static boolean removeGround(MinecraftServer server, Record record, String causalId) {
		String rest = causalId.substring(GROUND_PREFIX.length());
		int hash = rest.lastIndexOf('#');
		if (hash <= 0) {
			return false;
		}
		UUID entityId;
		try {
			entityId = UUID.fromString(rest.substring(hash + 1));
		} catch (RuntimeException ignored) {
			return false;
		}
		ServerWorld world = worldOf(server, rest.substring(0, hash));
		if (world == null) {
			return false;
		}
		if (record != null) {
			int chunkX = Math.floorDiv((int) Math.floor(record.x), 16);
			int chunkZ = Math.floorDiv((int) Math.floor(record.z), 16);
			if (!world.isChunkLoaded(chunkX, chunkZ)) {
				return false;
			}
		}
		Entity entity = world.getEntity(entityId);
		if (!(entity instanceof ItemEntity item) || item.getStack().isEmpty()) {
			return false;
		}
		item.discard();
		return true;
	}

	/** 旧存档：按物品上的随机 id 找。 */
	private static int removeLegacy(ServerPlayerEntity caster, ServerPlayerEntity target,
			String causalId, Record record, MinecraftServer server) {
		// 1. 目标玩家的背包。
		if (removeFromInventory(target, causalId)) {
			markClaimed(causalId);
			return 0;
		}

		// 2. 目标玩家身上已经驾驭成鬼的同类。
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		String ghostType = record == null ? "" : record.ghostType;
		if (api != null && !ghostType.isEmpty()) {
			boolean sameOwner = record == null || record.ownerUuid.isEmpty()
					|| record.ownerUuid.equals(target.getUuid().toString())
					|| causalId.startsWith("ghostslot:" + target.getUuid() + ":");
			if (sameOwner) {
				int level = clearGhost(api, target, ghostType);
				if (level >= 0) {
					markClaimed(causalId);
					return level;
				}
			}
		}

		// 3. 目标玩家摸过的容器 + 他的末影箱。
		if (removeFromContainers(target, causalId, server)) {
			markClaimed(causalId);
			return 0;
		}

		// 4. 账本位置上还掉在地上、而且确实是目标丢的。
		try {
			ServerWorld world = worldOf(server, record == null
					? "minecraft:overworld" : record.dimension);
			if (world != null && record != null) {
				Box box = new Box(record.x - 16, record.y - 16, record.z - 16,
						record.x + 16, record.y + 16, record.z + 16);
				boolean removed = false;
				for (ItemEntity entity : world.getEntitiesByClass(ItemEntity.class, box,
						item -> causalId.equals(legacyCausalId(item.getStack())))) {
					var ownerEntity = entity.getOwner();
					if (ownerEntity != null && !ownerEntity.getUuid().equals(target.getUuid())) {
						continue;
					}
					entity.discard();
					removed = true;
				}
				if (removed) {
					markClaimed(causalId);
					return 0;
				}
			}
		} catch (Throwable ignored) {
			// 维度没加载，按找不到处理
		}

		return -1;
	}

	/**
	 * 从背包里拿走旧标签对应的东西。
	 *
	 * <p>整叠拿走，不是只拿 1 个：旧版本整叠共用一个因果 id，
	 * 拆成几叠也还是同一件，只拿 1 个会留下复制品。
	 */
	private static boolean removeFromInventory(ServerPlayerEntity player, String causalId) {
		var inventory = player.getInventory();
		boolean removed = false;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!causalId.equals(legacyCausalId(stack)) || isMemoryCopy(stack)) {
				continue;
			}
			inventory.removeStack(i);
			removed = true;
		}
		return removed;
	}

	private static boolean removeFromContainers(ServerPlayerEntity target, String causalId,
			MinecraftServer server) {
		boolean removed = false;
		var ender = target.getEnderChestInventory();
		for (int i = 0; i < ender.size(); i++) {
			ItemStack stack = ender.getStack(i);
			if (causalId.equals(legacyCausalId(stack)) && !isMemoryCopy(stack)) {
				ender.removeStack(i);
				removed = true;
			}
		}

		// 只翻目标玩家自己摸过的容器；别人摸过的箱子不在这段记忆的因果里。
		for (ContainerBook.Ref ref : ContainerBook.list(target.getUuid())) {
			if (ref.ender) {
				continue;
			}
			ServerWorld world = worldOf(server, ref.dimension);
			if (world == null || !world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
				continue;
			}
			BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
			if (!(blockEntity instanceof Inventory inventory)) {
				continue;
			}
			boolean touched = false;
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (causalId.equals(legacyCausalId(stack)) && !isMemoryCopy(stack)) {
					inventory.removeStack(i);
					touched = true;
					removed = true;
				}
			}
			if (touched) {
				blockEntity.markDirty();
			}
		}
		return removed;
	}
	/** 清掉所有没结算的记忆复制品，防止中途异常把记忆物品带回现实。 */
	public static int purgeMemoryCopies(ServerPlayerEntity caster) {
		if (caster == null) {
			return 0;
		}
		var inventory = caster.getInventory();
		int removed = 0;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (isMemoryCopy(stack)) {
				inventory.removeStack(i);
				removed++;
			}
		}
		// 鼠标上正拿着的那一格也要清，否则结算时能把它带出去。
		try {
			var handler = caster.currentScreenHandler;
			if (isMemoryCopy(handler.getCursorStack())) {
				handler.setCursorStack(ItemStack.EMPTY);
				removed++;
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		return removed;
	}
	// ------------------------------------------------------------------
	// 鬼槽
	// ------------------------------------------------------------------

	private static int findGhostSlot(TameableItemAPI api, ServerPlayerEntity player, String ghostType) {
		for (int slot = 0; slot < 10; slot++) {
			try {
				if (ghostType.equals(api.getGhostTypeInSlot(player, slot))) {
					return slot;
				}
			} catch (Throwable ignored) {
				// 未解锁槽位
			}
		}
		return -1;
	}

	/** @return 被清掉的鬼等级；{@code -1} 表示这个人身上没有这个鬼 */
	private static int clearGhost(TameableItemAPI api, ServerPlayerEntity player, String ghostType) {
		try {
			if (!api.hasTamedGhost(player, ghostType)) {
				return -1;
			}
			int slot = findGhostSlot(api, player, ghostType);
			if (slot < 0) {
				return -1;
			}
			return clearGhostSlot(api, player, slot, ghostType);
		} catch (Throwable ignored) {
			return -1;
		}
	}

	private static int clearGhostSlot(TameableItemAPI api, ServerPlayerEntity player, int slot,
			String ghostType) {
		try {
			if (!ghostType.equals(api.getGhostTypeInSlot(player, slot))) {
				return -1;
			}
			int level = api.getGhostSlotLevel(player, slot);
			PlayerEvents.clearGhostSlot(player, slot);
			PlayerEvents.recalculateAllSpiritAttributesFromSlots(player);
			return Math.max(1, level);
		} catch (Throwable ignored) {
			return -1;
		}
	}

	// ------------------------------------------------------------------
	// 杂项
	// ------------------------------------------------------------------

	public static Record record(String causalId) {
		return RECORDS.get(causalId);
	}

	public static Collection<Record> all() {
		return RECORDS.values();
	}

	private static void markClaimed(String causalId) {
		Record record = RECORDS.get(causalId);
		if (record != null) {
			record.claimed = true;
			if (record.amount > 0) {
				record.claimedAmount = record.amount;
			}
			markDirty();
		}
	}

	private static String stripSegmentSuffix(String value) {
		int hash = value.lastIndexOf('#');
		return hash > 0 ? value.substring(0, hash) : value;
	}

	private static ServerWorld worldOf(MinecraftServer server, String dimension) {
		try {
			RegistryKey<World> key = RegistryKey.of(RegistryKeys.WORLD, new Identifier(dimension));
			return server.getWorld(key);
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	/**
	 * 按 causalId 坐标打开容器并返回可操作 inventory（契约第七节：双箱 54 槽）。
	 *
	 * <p>双箱时按与 {@link ContainerBook#resolveContainerView} 完全相同的规则重建
	 * DoubleInventory：{@link ChestBlock#getFacing(BlockState)} 找另一半，坐标较小半箱在前，
	 * 保证录制侧 slot 0..53 与结算侧一一对应。另一半缺失/不是箱子时退化为该坐标的单箱
	 * inventory（size=27），调用方既有的 {@code ref.slot < inventory.size()} 越界判断会跳过
	 * 27..53 槽位、只扫第一半，绝不抛越界异常。返回 null 表示该坐标没有任何 inventory。
	 */
	private static Inventory openContainerAt(ServerWorld world, BlockPos pos) {
		BlockEntity blockEntity = world.getBlockEntity(pos);
		if (!(blockEntity instanceof Inventory inventory)) {
			return null;
		}
		BlockState state = world.getBlockState(pos);
		if (state.getBlock() instanceof ChestBlock
				&& state.contains(ChestBlock.CHEST_TYPE)
				&& state.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
			try {
				BlockPos otherPos = pos.offset(ChestBlock.getFacing(state));
				BlockState otherState = world.getBlockState(otherPos);
				BlockEntity otherEntity = world.getBlockEntity(otherPos);
				if (otherEntity instanceof ChestBlockEntity
						&& otherState.getBlock() instanceof ChestBlock
						&& otherState.contains(ChestBlock.CHEST_TYPE)
						&& otherState.get(ChestBlock.CHEST_TYPE) == state.get(ChestBlock.CHEST_TYPE).getOpposite()
						&& otherEntity instanceof Inventory otherInventory) {
					Inventory firstInventory = inventory;
					Inventory secondInventory = otherInventory;
					if (compareBlockPos(otherPos, pos) < 0) {
						// 坐标较小的是另一半：交换，保证 DoubleInventory 第一参=较小半箱（slot 0..26）。
						firstInventory = otherInventory;
						secondInventory = inventory;
					}
					return new DoubleInventory(firstInventory, secondInventory);
				}
			} catch (RuntimeException ignored) {
				// 双箱识别失败就退化为单箱视图，由调用方的槽位越界判断兜底。
			}
		}
		return inventory;
	}

	/** 字典序比较坐标；双箱两半只在一个水平轴上不同，较小者为规范第一半。 */
	private static int compareBlockPos(BlockPos a, BlockPos b) {
		int byX = Integer.compare(a.getX(), b.getX());
		if (byX != 0) {
			return byX;
		}
		int byY = Integer.compare(a.getY(), b.getY());
		if (byY != 0) {
			return byY;
		}
		return Integer.compare(a.getZ(), b.getZ());
	}

	private static final class ContainerRef {
		String dimension = "minecraft:overworld";
		int x;
		int y;
		int z;
		int slot = -1;
		String fingerprint = "";
	}

	private static ContainerRef parseContainer(String causalId) {
		try {
			String rest = causalId.substring(CONTAINER_PREFIX.length());
			int at = rest.indexOf('@');
			int slotSep = rest.indexOf('#', at + 1);
			int kindSep = rest.indexOf('#', slotSep + 1);
			if (at <= 0 || slotSep <= at || kindSep <= slotSep) {
				return null;
			}
			String[] xyz = rest.substring(at + 1, slotSep).split(",");
			if (xyz.length != 3) {
				return null;
			}
			ContainerRef ref = new ContainerRef();
			ref.dimension = rest.substring(0, at);
			ref.x = Integer.parseInt(xyz[0]);
			ref.y = Integer.parseInt(xyz[1]);
			ref.z = Integer.parseInt(xyz[2]);
			ref.slot = Integer.parseInt(rest.substring(slotSep + 1, kindSep));
			ref.fingerprint = rest.substring(kindSep + 1);
			return ref;
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		RECORDS.clear();
		CRAFTS.clear();
		SHORTFALLS.clear();
		try {
			file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
			if (!Files.exists(file)) {
				return;
			}
			try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				JsonElement root = JsonParser.parseReader(reader);
				if (!root.isJsonObject()) {
					return;
				}
				JsonObject records = root.getAsJsonObject().getAsJsonObject("records");
				if (records != null) {
					for (String key : records.keySet()) {
						if (!records.get(key).isJsonObject()) {
							continue;
						}
						JsonObject one = records.getAsJsonObject(key);
						Record record = new Record();
						record.causalId = key;
						record.itemId = string(one, "item", "");
						record.ghostType = string(one, "ghost", "");
						record.ownerUuid = string(one, "owner", "");
						record.ownerName = string(one, "name", "");
						record.dimension = string(one, "dim", "minecraft:overworld");
						record.epoch = one.has("epoch") ? one.get("epoch").getAsLong() : 0L;
						record.lastSeen = one.has("lastSeen")
								? one.get("lastSeen").getAsLong() : record.epoch;
						record.x = one.has("x") ? one.get("x").getAsDouble() : 0;
						record.y = one.has("y") ? one.get("y").getAsDouble() : 0;
						record.z = one.has("z") ? one.get("z").getAsDouble() : 0;
						record.claimed = one.has("claimed") && one.get("claimed").getAsBoolean();
						record.amount = one.has("amount") ? one.get("amount").getAsInt() : 0;
						record.claimedAmount = one.has("claimedAmount")
								? one.get("claimedAmount").getAsInt() : 0;
						record.consumedInto = string(one, "into", "");
						record.derivedFrom = string(one, "from", "");
						record.consumed = one.has("consumed") && one.get("consumed").getAsBoolean();
						// v11 拾取证据：旧账本缺键走默认值（"" / 0 / -1），不报错。
						record.pickedBy = string(one, "pickedBy", "");
						record.pickedCount = one.has("pickedCount")
								? one.get("pickedCount").getAsInt() : 0;
						record.pickedSlot = one.has("pickedSlot")
								? one.get("pickedSlot").getAsInt() : -1;
						// v12 拾取种类/迁移位置：旧账本缺键走默认值（""），不报错。
						record.pickedKind = string(one, "pickedKind", "");
						record.movedWhere = string(one, "movedWhere", "");
						record.mergedInto = string(one, "mergedInto", "");
						record.originCausalId = string(one, "originCausalId", "");
						RECORDS.put(key, record);
					}
				}
				JsonObject crafts = root.getAsJsonObject().getAsJsonObject("crafts");
				if (crafts != null) {
					for (String key : crafts.keySet()) {
						if (!crafts.get(key).isJsonObject()) {
							continue;
						}
						JsonObject one = crafts.getAsJsonObject(key);
						Craft craft = new Craft();
						craft.id = key;
						craft.kind = string(one, "kind", "");
						craft.itemId = string(one, "item", "");
						craft.amount = one.has("amount") ? one.get("amount").getAsInt() : 1;
						craft.recipeId = string(one, "recipe", "");
						craft.crafter = string(one, "crafter", "");
						craft.dimension = string(one, "dim", "minecraft:overworld");
						craft.epoch = one.has("epoch") ? one.get("epoch").getAsLong() : 0L;
						craft.x = one.has("x") ? one.get("x").getAsDouble() : 0;
						craft.y = one.has("y") ? one.get("y").getAsDouble() : 0;
						craft.z = one.has("z") ? one.get("z").getAsDouble() : 0;
						if (one.has("parts") && one.get("parts").isJsonArray()) {
							for (var element : one.getAsJsonArray("parts")) {
								if (!element.isJsonObject()) {
									continue;
								}
								JsonObject partJson = element.getAsJsonObject();
								Part part = new Part();
								part.kind = string(partJson, "kind", "");
								part.itemSnbt = string(partJson, "nbt", "");
								part.amount = partJson.has("n") ? partJson.get("n").getAsInt() : 1;
								// 1.19.71：旧账本没有 pc，按空处理（链到此为止，不迁移、不猜）。
								part.parentCraftId = string(partJson, "pc", "");
								// 1.19.95：非合成来源批次（container/ground/...），旧账本没有按空处理。
								part.sourceCausalId = string(partJson, "src", "");
								if (!part.kind.isEmpty() && part.amount > 0) {
									craft.parts.add(part);
								}
							}
						}
						if (!craft.kind.isEmpty()) {
							CRAFTS.put(key, craft);
						}
					}
				}
				JsonElement shortfallsElement = root.getAsJsonObject().get("shortfalls");
				JsonObject shortfalls = shortfallsElement != null && shortfallsElement.isJsonObject()
						? shortfallsElement.getAsJsonObject() : null;
				if (shortfalls != null) {
					for (String key : shortfalls.keySet()) {
						if (!shortfalls.get(key).isJsonObject()) {
							continue;
						}
						JsonObject one = shortfalls.getAsJsonObject(key);
						Shortfall sf = new Shortfall();
						sf.causalId = key;
						sf.amount = one.has("amount") ? one.get("amount").getAsInt() : 0;
						sf.epoch = one.has("epoch") ? one.get("epoch").getAsLong() : 0L;
						if (one.has("reasons") && one.get("reasons").isJsonArray()) {
							for (var reasonElement : one.getAsJsonArray("reasons")) {
								if (reasonElement.isJsonPrimitive()) {
									sf.reasons.add(reasonElement.getAsString());
								}
							}
						}
						if (sf.amount > 0) {
							SHORTFALLS.put(key, sf);
						}
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 因果账本载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		// 运行时引用计数/触碰 tick 不写存档：载入后先全量重建，再让 prune 按窗口清理。
		rebuildCraftRefCounts();
		// 旧账本可能积了很多已经不可能再追溯的记录，进游戏先按窗口清一遍。
		dirty = false;
		prune();
	}

	/** 只清「时间线窗口外、已经不可能再查到」的容器/地面记录；鬼眼和鬼槽永远保留。 */
	public static void prune() {
		long now = System.currentTimeMillis();
		boolean changed = false;
		Iterator<Map.Entry<String, Record>> iterator = RECORDS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<String, Record> entry = iterator.next();
			if (isPermanent(entry.getKey())) {
				continue;
			}
			long ttl;
			if (entry.getKey().startsWith(CRAFT_PREFIX)) {
				// 合成产品 Record 必须和 Craft 单据同窗口；原来落到 GROUND 80 分钟会先于 Craft 120 分钟过期。
				ttl = CRAFT_RETENTION_MS;
			} else if (entry.getKey().startsWith(CONTAINER_PREFIX)) {
				ttl = CONTAINER_RETENTION_MS;
			} else {
				ttl = GROUND_RETENTION_MS;
			}
			Record record = entry.getValue();
			if (now - Math.max(record.lastSeen, record.epoch) > ttl) {
				// 记录过期：若它的 derivedFrom 指向存活 craft，释放该 craft 的引用计数。
				if (record.derivedFrom != null && !record.derivedFrom.isEmpty()) {
					decrementCraftRef(record.derivedFrom);
				}
				iterator.remove();
				changed = true;
			}
		}
		if (changed) {
			markDirty();
		}
		long craftNow = System.currentTimeMillis();
		// 先收集过期 craft id，迭代结束后再统一删除：clearCraftReferences 会遍历 CRAFTS，
		// 不能在 entrySet 迭代过程中结构性删除，避免 CME。
		List<String> expiredCrafts = new ArrayList<>();
		for (Map.Entry<String, Craft> entry : CRAFTS.entrySet()) {
			if (craftNow - entry.getValue().epoch > CRAFT_RETENTION_MS) {
				expiredCrafts.add(entry.getKey());
			}
		}
		boolean craftChanged = false;
		for (String removedId : expiredCrafts) {
			Craft removed = CRAFTS.get(removedId);
			long age = removed == null ? 0L : craftNow - removed.epoch;
			removeCraftAndClean(removedId, "TTL", age);
			craftChanged = true;
		}
		if (craftChanged) {
			markDirty();
		}
	}

	private static boolean isPermanent(String causalId) {
		return causalId.startsWith(GHOST_PREFIX) || causalId.startsWith(GHOST_SLOT_PREFIX);
	}

	private static void markDirty() {
		synchronized (DIRTY_LOCK) {
			dirty = true;
			CHANGES.incrementAndGet();
		}
	}

	private static List<Record> snapshot() {
		List<Record> list = new ArrayList<>(RECORDS.size());
		for (Record record : RECORDS.values()) {
			list.add(record.copy());
		}
		return list;
	}

	private static List<Craft> craftSnapshot() {
		List<Craft> list = new ArrayList<>(CRAFTS.size());
		for (Craft craft : CRAFTS.values()) {
			list.add(craft.copy());
		}
		return list;
	}

	/** 5 分钟一次：只拿快照，真正的 JSON 序列化和写盘交给后台线程。 */
	public static void saveIfDirty() {
		if (!dirty || file == null || !SAVING.compareAndSet(false, true)) {
			return;
		}
		long version;
		List<Record> snapshot;
		List<Craft> crafts;
		List<Shortfall> shortfalls = shortfallSnapshot();
		synchronized (DIRTY_LOCK) {
			version = CHANGES.get();
			snapshot = snapshot();
			crafts = craftSnapshot();
		}
		try {
			pendingSave = SAVE_POOL.submit(() -> {
				try {
					write(snapshot, crafts, shortfalls, file);
					synchronized (DIRTY_LOCK) {
						if (CHANGES.get() == version) {
							dirty = false;
						}
					}
				} catch (Throwable t) {
					dirty = true;
					ExistenceOrNothingness.LOGGER.warn("[{}] 因果账本保存失败",
							ExistenceOrNothingness.MOD_ID, t);
				} finally {
					SAVING.set(false);
				}
			});
		} catch (Throwable t) {
			SAVING.set(false);
			dirty = true;
			ExistenceOrNothingness.LOGGER.warn("[{}] 因果账本保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 关服时同步落盘，保证最后一秒的记录不丢。 */
	public static void save() {
		if (file == null) {
			return;
		}
		if (!awaitPending()) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 因果账本后台保存未结束，跳过本次同步写入",
					ExistenceOrNothingness.MOD_ID);
			return;
		}
		if (!dirty) {
			return;
		}
		SAVING.set(true);
		try {
			long version;
			List<Record> snapshot;
			List<Craft> crafts;
			List<Shortfall> shortfalls = shortfallSnapshot();
			synchronized (DIRTY_LOCK) {
				version = CHANGES.get();
				snapshot = snapshot();
				crafts = craftSnapshot();
			}
			write(snapshot, crafts, shortfalls, file);
			synchronized (DIRTY_LOCK) {
				if (CHANGES.get() == version) {
					dirty = false;
				}
			}
		} catch (Throwable t) {
			dirty = true;
			ExistenceOrNothingness.LOGGER.warn("[{}] 因果账本保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		} finally {
			SAVING.set(false);
		}
	}

	private static boolean awaitPending() {
		Future<?> future = pendingSave;
		if (future == null) {
			return true;
		}
		try {
			future.get(30, TimeUnit.SECONDS);
			return true;
		} catch (Throwable ignored) {
			// 超时或已被取消：交给调用方决定是否跳过，避免两个线程同时写同一个文件
			return false;
		}
	}

	private static void write(List<Record> snapshot, List<Craft> crafts,
			List<Shortfall> shortfalls, Path target) throws IOException {
		Files.createDirectories(target.getParent());
		Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
		// 直接流式写，不把几万条记录先堆成一棵 JsonObject 树，手机 GC 压力小很多。
		try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8);
				JsonWriter json = new JsonWriter(writer)) {
			json.beginObject();
			json.name("records").beginObject();
			for (Record record : snapshot) {
				json.name(record.causalId).beginObject();
				json.name("item").value(record.itemId);
				json.name("ghost").value(record.ghostType);
				json.name("owner").value(record.ownerUuid);
				json.name("name").value(record.ownerName);
				json.name("dim").value(record.dimension);
				json.name("epoch").value(record.epoch);
				json.name("lastSeen").value(record.lastSeen);
				json.name("x").value(record.x);
				json.name("y").value(record.y);
				json.name("z").value(record.z);
				json.name("claimed").value(record.claimed);
				json.name("amount").value(record.amount);
				json.name("claimedAmount").value(record.claimedAmount);
				json.name("into").value(record.consumedInto);
				json.name("from").value(record.derivedFrom);
				json.name("consumed").value(record.consumed);
				// v11 拾取证据随账本落盘：拾取者/累计数量/最后槽位，重启后结算仍可精确扣槽。
				json.name("pickedBy").value(record.pickedBy);
				json.name("pickedCount").value(record.pickedCount);
				json.name("pickedSlot").value(record.pickedSlot);
				// v12 拾取种类与迁移位置随账本落盘，重启后 GROUND 四步扣减仍可定位。
				json.name("pickedKind").value(record.pickedKind);
				json.name("movedWhere").value(record.movedWhere);
				json.name("mergedInto").value(record.mergedInto);
				json.name("originCausalId").value(record.originCausalId);
				json.endObject();
			}
			json.endObject();
			json.name("crafts").beginObject();
			for (Craft craft : crafts) {
				json.name(craft.id).beginObject();
				json.name("kind").value(craft.kind);
				json.name("item").value(craft.itemId);
				json.name("amount").value(craft.amount);
				if (craft.recipeId != null && !craft.recipeId.isEmpty()) {
					json.name("recipe").value(craft.recipeId);
				}
				json.name("crafter").value(craft.crafter);
				json.name("dim").value(craft.dimension);
				json.name("epoch").value(craft.epoch);
				json.name("x").value(craft.x);
				json.name("y").value(craft.y);
				json.name("z").value(craft.z);
				json.name("parts").beginArray();
				for (Part part : craft.parts) {
					json.beginObject();
					json.name("kind").value(part.kind);
					json.name("nbt").value(part.itemSnbt);
					json.name("n").value(part.amount);
					// 1.19.71：父单据 id，空串不写，旧账本缺键读成空。
					if (part.parentCraftId != null && !part.parentCraftId.isEmpty()) {
						json.name("pc").value(part.parentCraftId);
					}
					// 1.19.95：非合成来源批次 id，空串不写。
					if (part.sourceCausalId != null && !part.sourceCausalId.isEmpty()) {
						json.name("src").value(part.sourceCausalId);
					}
					json.endObject();
				}
				json.endArray();
				json.endObject();
			}
			json.endObject();
			// 缺口账本（F07）：按 causalId 聚合数量与原因，供 B 组退出消息显示。
			json.name("shortfalls").beginObject();
			for (Shortfall sf : shortfalls) {
				json.name(sf.causalId).beginObject();
				json.name("amount").value(sf.amount);
				json.name("epoch").value(sf.epoch);
				json.name("reasons").beginArray();
				for (String reason : sf.reasons) {
					json.value(reason);
				}
				json.endArray();
				json.endObject();
			}
			json.endObject();
			json.endObject();
		}
		moveIntoPlace(tmp, target);
	}

	private static void moveIntoPlace(Path tmp, Path target) throws IOException {
		try {
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException ignored) {
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static String string(JsonObject json, String key, String fallback) {
		return json.has(key) && json.get(key).isJsonPrimitive()
				? json.get(key).getAsString() : fallback;
	}
}
