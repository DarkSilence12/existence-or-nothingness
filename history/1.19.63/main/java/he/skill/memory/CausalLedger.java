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
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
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
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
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
	private static final String GROUND_PREFIX = "ground:";
	private static final String INVENTORY_PREFIX = "inventory:";
	/** 普通合成事件的 id：材料 → 成品按数量追溯。 */
	public static final String CRAFT_PREFIX = "craft:";

	private static final String FILE_NAME = "eon_memory_ledger.json";

	/** 合成事件最多留这么多条；超了先扔最老的，合成链只服务最近一段记忆。 */
	private static final int MAX_CRAFTS = 512;
	private static final long CRAFT_RETENTION_MS = 80L * 60L * 1000L;
	private static long CRAFT_SEQ;

	/** 追溯鬼眼时最多翻多少个摸过的容器，防止一次结算卡住主线程。 */
	private static final int MAX_CONTAINER_LOOKUP = 128;

	/** 容器/地面记录保留窗口：时间线 64 分钟 + 余量；更老的段已经不可能再用到。 */
	private static final long CONTAINER_RETENTION_MS = 80L * 60L * 1000L;
	private static final long GROUND_RETENTION_MS = 80L * 60L * 1000L;

	private static final Map<String, Record> RECORDS = new HashMap<>();
	/** 合成事件：一次合成消耗了哪些材料、产出了什么，数量都要留住。 */
	private static final Map<String, Craft> CRAFTS = new HashMap<>();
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
			return copy;
		}
	}

	/** 一件被合成消耗掉的材料：种类 + 当次消耗数量 + 原样 NBT（回溯时按种类扣）。 */
	public static final class Part {
		public String kind = "";
		public String itemSnbt = "";
		public int amount;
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
		public String crafter = "";
		public String dimension = "minecraft:overworld";
		public long epoch;
		public double x;
		public double y;
		public double z;
		public final List<Part> parts = new ArrayList<>();

		public Craft copy() {
			Craft copy = new Craft();
			copy.id = id;
			copy.kind = kind;
			copy.itemId = itemId;
			copy.amount = amount;
			copy.crafter = crafter;
			copy.dimension = dimension;
			copy.epoch = epoch;
			copy.x = x;
			copy.y = y;
			copy.z = z;
			for (Part part : parts) {
				Part one = new Part();
				one.kind = part.kind;
				one.itemSnbt = part.itemSnbt;
				one.amount = part.amount;
				copy.parts.add(one);
			}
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

	/** 这个因果 id 是不是某个玩家自己鬼槽里的鬼。 */
	public static boolean isGhostSlotOf(String causalId, UUID owner) {
		return causalId != null && owner != null
				&& causalId.startsWith(GHOST_SLOT_PREFIX + owner + ":");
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

	/** 玩家背包里的普通物品：玩家 + 槽位 + 内容指纹；和容器一样不往物品上写标签。 */
	public static String inventoryId(UUID owner, int slot, ItemStack stack) {
		if (owner == null || stack == null || stack.isEmpty() || slot < 0) {
			return "";
		}
		return INVENTORY_PREFIX + owner + ":" + slot + ":" + fingerprint(stack);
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

	public static String memoryRef(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !stack.hasNbt()) {
			return "";
		}
		return stack.getNbt().getString(MEMORY_REF);
	}

	/** 这件复制品是不是对应的账本 id（新旧格式都认）。 */
	public static boolean isMemoryRef(ItemStack stack, String causalId) {
		if (stack == null || stack.isEmpty() || causalId == null || causalId.isEmpty()
				|| !isMemoryCopy(stack)) {
			return false;
		}
		return causalId.equals(memoryRef(stack)) || causalId.equals(legacyCausalId(stack));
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
	 * 记忆复制品不动（它们靠 MEMORY_TAG / MEMORY_REF 结算）。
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
		if (player == null || input == null || output == null || output.isEmpty()) {
			return;
		}
		// 普通成品：先立一张带数量的合成单据。
		List<Part> parts = collectParts(input);
		if (!parts.isEmpty()) {
			recordCraftEvent(player, parts, output);
		}
		String outType = ghostTypeOf(output);
		if (outType.isEmpty()) {
			return;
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
			return;
		}
		String outId = ghostId(player.getUuid(), outType);
		if (outId.isEmpty()) {
			return;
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
		out.derivedFrom = parents.get(0);
		for (String parent : parents) {
			Record record = RECORDS.get(parent);
			if (record != null) {
				record.consumedInto = outId;
				record.consumed = true;
			}
		}
		markDirty();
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
	 * 记一条合成事件，返回成品在记忆/结算里用的 id。
	 *
	 * <p>同时给这件成品立一条账本记录，避免同一段记忆重复进入时把材料扣两遍。
	 */
	public static String recordCraftEvent(ServerPlayerEntity player, List<Part> parts, ItemStack output) {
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
		craft.crafter = player.getUuid().toString();
		craft.dimension = player.getWorld().getRegistryKey().getValue().toString();
		craft.epoch = now;
		craft.x = player.getX();
		craft.y = player.getY();
		craft.z = player.getZ();
		for (Part part : parts) {
			craft.parts.add(part);
		}
		CRAFTS.put(id, craft);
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
		record.derivedFrom = parts.get(0).kind;
		markDirty();
		return id;
	}

	/** 查一条合成单据。 */
	public static Craft craft(String id) {
		return id == null ? null : CRAFTS.get(id);
	}

	private static void evictCrafts() {
		if (CRAFTS.size() <= MAX_CRAFTS) {
			return;
		}
		List<Map.Entry<String, Craft>> list = new ArrayList<>(CRAFTS.entrySet());
		list.sort((a, b) -> Long.compare(a.getValue().epoch, b.getValue().epoch));
		int remove = CRAFTS.size() - MAX_CRAFTS;
		for (int i = 0; i < remove && i < list.size(); i++) {
			CRAFTS.remove(list.get(i).getKey());
		}
	}

	/** 顺着合成链找到它现在是什么。 */
	public static String resolveCurrent(String causalId) {
		String current = causalId;
		for (int i = 0; i < 16; i++) {
			Record record = RECORDS.get(current);
			if (record == null || record.consumedInto == null || record.consumedInto.isEmpty()) {
				return current;
			}
			current = record.consumedInto;
		}
		return current;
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
		// 面包、木板这种可堆叠物：目标可能把记忆里那叠并进了自己的同类堆，
		// 数量对不上但种类对得上；只要他身上的同类足够，就按记忆里的数量扣。
		if (removeFingerprintKind(target, template)) {
			markClaimed(causalId);
			return 0;
		}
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

	/**
	 * 按“种类”而不是“整堆指纹”扣数量。
	 *
	 * <p>专门处理面包、木板这类可堆叠物：记忆里是 3 个，目标现实里可能把
	 * 它们并进了原来那叠，变成 5 个；指纹（含数量）对不上，但种类对得上。
	 * 只有目标身上的同类数量不少于记忆数量时才扣，避免扣成负数或凭空多给。
	 */
	private static boolean removeFingerprintKind(ServerPlayerEntity player, ItemStack template) {
		if (player == null || template == null || template.isEmpty()) {
			return false;
		}
		String kind = kindOf(template);
		int need = template.getCount();
		var inventory = player.getInventory();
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
				syncInventory(player);
				return true;
			}
		}
		try {
			var handler = player.currentScreenHandler;
			if (handler != null) {
				ItemStack cursor = handler.getCursorStack();
				if (cursor != null && !cursor.isEmpty()
						&& !isMemoryCopy(cursor)
						&& kindOf(cursor).equals(kind) && cursor.getCount() >= need) {
					cursor.decrement(need);
					if (cursor.isEmpty()) {
						handler.setCursorStack(ItemStack.EMPTY);
					}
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
	 * <p>这是新结算的核心：容器、地面、背包都按“物品种类 + 数量”扣，
	 * 不再要求整叠指纹完全相等，也不会因为目标把东西挪到别的格子而直接失败。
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
		if (causalId.startsWith(CONTAINER_PREFIX)) {
			removed = removeContainerAmount(server, causalId, template, wanted);
		} else if (causalId.startsWith(GROUND_PREFIX)) {
			removed = removeGroundAmount(server, record, causalId, wanted);
		} else if (causalId.startsWith(CRAFT_PREFIX)) {
			removed = removeCraftAmount(server, target, CRAFTS.get(causalId), template, wanted);
		} else if (causalId.startsWith(INVENTORY_PREFIX)) {
			removed = removeKindFromTarget(target, template, wanted, server);
		}
		int left = wanted - removed;
		if (left > 0) {
			String ghostType = ghostTypeOf(template);
			if (!ghostType.isEmpty()) {
				// 容器里的驾驭物被目标拿进背包/鬼槽后，只有目标身上确实只有这一只时
				// 才按类型回退，避免把另一只同名鬼误删。
				if (ghostCount(target, ghostType, server) == 1) {
					int level = removeGhost(target, ghostId(target.getUuid(), ghostType), record, server);
					if (level >= 0) {
						removed++;
					}
				}
			} else {
				removed += removeKindFromTarget(target, template, left, server);
			}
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
		return removed;
	}

	/** 从容器里按种类扣数量；原槽位没了就扫整个容器，不再提前 return。 */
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
		BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
		if (!(blockEntity instanceof Inventory inventory)) {
			return 0;
		}
		String kind = kindOf(template);
		int total = countKind(inventory, kind);
		if (total <= 0) {
			return 0;
		}
		int remove = Math.min(amount, total);
		int left = remove;
		// 先扣原槽位，再扫其他槽；只按种类和数量，不要求整叠指纹相等。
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
			blockEntity.markDirty();
		}
		return remove - left;
	}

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
			return 0;
		}
		int remove = Math.min(amount, item.getStack().getCount());
		item.getStack().decrement(remove);
		if (item.getStack().isEmpty()) {
			item.discard();
		}
		return remove;
	}

	/**
	 * 合成成品按数量追溯：先扣成品本身，成品不足的部分按配方比例回扣材料。
	 *
	 * <p>例：3 个木板合成 4 根木棍，施术者拿走 2 根而目标身上没有木棍，
	 * 就回扣 ceil(3×2/4)=2 个木板。材料也可能已经被再次合成，这里只回退一层，
	 * 再深的链交给下一次合成单据，不在这里无限猜。
	 *
	 * @return 按成品件数计的实际扣掉数量
	 */
	private static int removeCraftAmount(MinecraftServer server, ServerPlayerEntity target,
			Craft craft, ItemStack template, int amount) {
		if (target == null || template == null || template.isEmpty() || amount <= 0) {
			return 0;
		}
		int removed = removeKindFromTarget(target, template, amount, server);
		int left = amount - removed;
		if (left <= 0 || craft == null || craft.amount <= 0) {
			return removed;
		}
		for (Part part : craft.parts) {
			if (left <= 0) {
				break;
			}
			ItemStack partStack = parseSnbt(part.itemSnbt);
			if (partStack.isEmpty() || part.amount <= 0) {
				continue;
			}
			int need = (int) Math.ceil(part.amount * (double) left / craft.amount);
			if (need <= 0) {
				continue;
			}
			int got = removeKindFromTarget(target, partStack, need, server);
			if (got > 0) {
				// 扣到材料也算这一单成品被追溯了：按比例折算回成品件数。
				int cover = (int) Math.ceil(got * (double) craft.amount / part.amount);
				removed = Math.min(amount, removed + Math.max(1, cover));
				left = amount - removed;
			}
		}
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

	/** 从目标背包、光标、末影箱和他摸过的容器里按种类扣数量。 */
	private static int removeKindFromTarget(ServerPlayerEntity target, ItemStack template,
			int amount, MinecraftServer server) {
		if (target == null || template == null || template.isEmpty() || amount <= 0) {
			return 0;
		}
		String kind = kindOf(template);
		int total = countKind(target.getInventory(), kind);
		total += countKind(target.getEnderChestInventory(), kind);
		try {
			ItemStack cursor = target.currentScreenHandler.getCursorStack();
			if (cursor != null && !cursor.isEmpty() && !isMemoryCopy(cursor)
					&& kind.equals(kindOf(cursor))) {
				total += cursor.getCount();
			}
		} catch (Throwable ignored) {
			// 界面还没建好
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
				total += countKind(inventory, kind);
			}
		}
		if (total <= 0) {
			return 0;
		}
		int remove = Math.min(amount, total);
		int left = remove;
		left -= removeKindFromInventory(target.getInventory(), kind, left);
		left -= removeKindFromInventory(target.getEnderChestInventory(), kind, left);
		try {
			ItemStack cursor = target.currentScreenHandler.getCursorStack();
			if (left > 0 && cursor != null && !cursor.isEmpty() && !isMemoryCopy(cursor)
					&& kind.equals(kindOf(cursor))) {
				int take = Math.min(left, cursor.getCount());
				cursor.decrement(take);
				left -= take;
				if (cursor.isEmpty()) {
					target.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
				}
			}
		} catch (Throwable ignored) {
			// 界面还没建好
		}
		for (ContainerBook.Ref ref : ContainerBook.list(target.getUuid())) {
			if (left <= 0) {
				break;
			}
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
			int before = left;
			left -= removeKindFromInventory(inventory, kind, left);
			if (left != before) {
				blockEntity.markDirty();
			}
		}
		syncInventory(target);
		return remove - left;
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

	private static int removeKindFromInventory(Inventory inventory, String kind, int amount) {
		if (inventory == null || amount <= 0) {
			return 0;
		}
		int left = amount;
		for (int i = 0; i < inventory.size() && left > 0; i++) {
			left -= removeKindFromInventorySlot(inventory, i, kind, left);
		}
		return amount - left;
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
		if (level < 0) {
			// 记下的是旧槽位，后来挪过槽：按类型再找一次。
			level = clearGhost(api, target, type);
		}
		return level;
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
		if (removeGhostEye(target.getInventory(), type)) {
			return 0;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api != null) {
			int level = clearGhost(api, target, type);
			if (level >= 0) {
				return level;
			}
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

	/**
	 * 现实容器里现在还有没有这件东西。
	 *
	 * <p>记忆只该展示「到现在还没被拿走」的物品：录像里影子打开箱子拿走的，
	 * 现实容器里已经空了，就不该再在记忆里刷一份。查不到容器/区块没加载时
	 * 返回 true，宁可保留也不误删。
	 */
	public static boolean containerHasNow(ServerWorld world, String causalId) {
		if (world == null) {
			return true;
		}
		ContainerRef ref = parseContainer(causalId);
		if (ref == null) {
			return true;
		}
		if (!world.getRegistryKey().getValue().toString().equals(ref.dimension)) {
			return true;
		}
		if (!world.isChunkLoaded(ref.x >> 4, ref.z >> 4)) {
			// 玩家进了记忆后现实那边可能没人加载这块；为了核对“还在不在”，
			// 主动把这一块读出来。读不出来就按“还在”处理。
			try {
				world.getChunk(ref.x >> 4, ref.z >> 4);
			} catch (RuntimeException ignored) {
				return true;
			}
		}
		BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
		if (!(blockEntity instanceof Inventory inventory)) {
			return false;
		}
		if (ref.slot < 0 || ref.slot >= inventory.size()) {
			return false;
		}
		ItemStack stack = inventory.getStack(ref.slot);
		return !stack.isEmpty() && fingerprint(stack).equals(ref.fingerprint);
	}

	private static boolean removeContainer(MinecraftServer server, String causalId) {		ContainerRef ref = parseContainer(causalId);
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
		BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
		if (!(blockEntity instanceof Inventory inventory)) {
			return false;
		}
		if (ref.slot >= 0 && ref.slot < inventory.size()) {
			ItemStack stack = inventory.getStack(ref.slot);
			if (!stack.isEmpty() && fingerprint(stack).equals(ref.fingerprint)) {
				inventory.removeStack(ref.slot);
				blockEntity.markDirty();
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
				blockEntity.markDirty();
				return true;
			}
		}
		return false;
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
		BlockEntity blockEntity = world.getBlockEntity(new BlockPos(ref.x, ref.y, ref.z));
		if (!(blockEntity instanceof Inventory inventory)) {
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
				blockEntity.markDirty();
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

	// ------------------------------------------------------------------
	// 记忆复制品
	// ------------------------------------------------------------------

	/** 从施术者包里收回「记忆里拿到的复制品」。 */
	public static boolean removeMemoryCopy(ServerPlayerEntity caster, String causalId) {
		if (caster == null || causalId == null || causalId.isEmpty()) {
			return false;
		}
		var inventory = caster.getInventory();
		boolean removed = false;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!isMemoryRef(stack, causalId)) {
				continue;
			}
			inventory.removeStack(i);
			removed = true;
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

	/** 结算成功：把复制品变成真品，等级写回去，主人改成施术者。 */
	public static void acceptMemoryCopy(ServerPlayerEntity caster, String causalId, int level) {
		if (caster == null || causalId == null || causalId.isEmpty()) {
			return;
		}
		var inventory = caster.getInventory();
		boolean accepted = false;
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!isMemoryRef(stack, causalId)) {
				continue;
			}
			NbtCompound nbt = stack.getOrCreateNbt();
			nbt.remove(MEMORY_TAG);
			nbt.remove(MEMORY_REF);
			nbt.remove(LEGACY_CAUSAL_KEY);
			if (level > 0) {
				nbt.putInt("StoredLevel", level);
			}
			if (nbt.isEmpty()) {
				stack.setNbt(null);
			}
			accepted = true;
		}
		if (accepted) {
			acceptRecord(caster, causalId);
		}
	}

	/**
	 * 新版结算：记忆复制品不带唯一 NBT，不能再靠物品上的 ref 找。
	 * 这里只更新账本归属；物品本身保持原样，方便正常叠加。
	 */
	public static void acceptMemoryRecord(ServerPlayerEntity caster, String causalId,
			int level, ItemStack stack) {
		if (caster == null || causalId == null || causalId.isEmpty()) {
			return;
		}
		if (stack != null && !stack.isEmpty() && level > 0) {
			// 鬼槽等级必须留在物品上；普通物品 level=0，不会多出 NBT。
			stack.getOrCreateNbt().putInt("StoredLevel", level);
		}
		acceptRecord(caster, causalId);
	}

	private static void acceptRecord(ServerPlayerEntity caster, String causalId) {
		Record record = RECORDS.get(causalId);
		if (record != null) {
			record.ownerUuid = caster.getUuid().toString();
			record.ownerName = caster.getName().getString();
			record.dimension = caster.getWorld().getRegistryKey().getValue().toString();
			record.epoch = System.currentTimeMillis();
			record.lastSeen = record.epoch;
			record.x = caster.getX();
			record.y = caster.getY();
			record.z = caster.getZ();
			record.claimed = true;
		}
		markDirty();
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
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 因果账本载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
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
			long ttl = entry.getKey().startsWith(CONTAINER_PREFIX)
					? CONTAINER_RETENTION_MS : GROUND_RETENTION_MS;
			Record record = entry.getValue();
			if (now - Math.max(record.lastSeen, record.epoch) > ttl) {
				iterator.remove();
				changed = true;
			}
		}
		if (changed) {
			markDirty();
		}
		long craftNow = System.currentTimeMillis();
		Iterator<Map.Entry<String, Craft>> craftIterator = CRAFTS.entrySet().iterator();
		boolean craftChanged = false;
		while (craftIterator.hasNext()) {
			Map.Entry<String, Craft> entry = craftIterator.next();
			if (craftNow - entry.getValue().epoch > CRAFT_RETENTION_MS) {
				craftIterator.remove();
				craftChanged = true;
			}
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
		synchronized (DIRTY_LOCK) {
			version = CHANGES.get();
			snapshot = snapshot();
			crafts = craftSnapshot();
		}
		try {
			pendingSave = SAVE_POOL.submit(() -> {
				try {
					write(snapshot, crafts, file);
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
			synchronized (DIRTY_LOCK) {
				version = CHANGES.get();
				snapshot = snapshot();
				crafts = craftSnapshot();
			}
			write(snapshot, crafts, file);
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

	private static void write(List<Record> snapshot, List<Craft> crafts, Path target) throws IOException {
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
				json.endObject();
			}
			json.endObject();
			json.name("crafts").beginObject();
			for (Craft craft : crafts) {
				json.name(craft.id).beginObject();
				json.name("kind").value(craft.kind);
				json.name("item").value(craft.itemId);
				json.name("amount").value(craft.amount);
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
					json.endObject();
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
