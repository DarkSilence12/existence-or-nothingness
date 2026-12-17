package he.skill.memory;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import he.ExistenceOrNothingness;
import he.player.ContainerBookCarrier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.LootableContainerBlockEntity;
import net.minecraft.inventory.DoubleInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 「摸过的容器」册子。
 *
 * <p>玩家右键打开过的箱子、桶、潜影盒、熔炉、末影箱都记一笔位置。
 * 追溯东西时只翻目标玩家这本册子，不做全图区块扫描。
 *
 * <p>册子按玩家 UUID 分表：最近 128 条同步进玩家 NBT（跟着角色走），
 * 世界数据里最多保留 512 条兜底；超过 72 分钟没再摸过的坐标会定时清掉。
 * 记录只存坐标，不存容器内容；内容在需要时现读。
 *
 * @author 长河
 * @license MIT
 */
public final class ContainerBook {

	/** 每人最多记 512 个容器；超过就丢最久没摸的。 */
	public static final int MAX = 512;

	/** 玩家 NBT 里只放最近 128 条，剩下的由世界数据兜底。 */
	public static final int NBT_MAX = 128;

	/** 只保留和时间线同一个窗口（64 分钟）再多 8 分钟余量的坐标。 */
	public static final long MAX_AGE_MS = 72L * 60L * 1000L;

	private static final String FILE_NAME = "eon_container_book.json";
	private static final String NBT_REFS = "refs";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static final Map<UUID, List<Ref>> BOOKS = new HashMap<>();
	/** 玩家当前打开的容器；关屏时用它补一次“拿走了什么”。 */
	private static final Map<UUID, OpenContainer> OPEN_CONTAINERS = new HashMap<>();
	/**
	 * 1.19.66：当前打开着末影箱的玩家集合。末影箱没有世界坐标 BlockEntity，不走
	 * {@link #OPEN_CONTAINERS}（那条只服务世界容器）；关屏时据此调 C 组
	 * {@code MemoryRecorder.onEnderChestClosed(player)} 写回 {@code ender:<slot>}，随后清标记。
	 * 与 OPEN_CONTAINERS 一样只在服务端主线程访问。
	 */
	private static final Set<UUID> ENDER_OPEN = new HashSet<>();

	/**
	 * N2 会话级物理槽位占用集合（A 组数据层，B 组在 take/destroy 前调用）。
	 *
	 * <p>key = {@code dimension|x|y|z|slot}（契约第六节），value = 占用该物理槽位的
	 * sessionId。同一 session 可重入；不同 session 占用同一物理槽位时
	 * {@link #tryOccupySlot} 返回 false，由 B 组拒绝并提示。
	 * 只存内存、不持久化（会话结束即释放）。
	 */
	private static final Map<String, String> SLOT_OWNER = new HashMap<>();
	/** sessionId -> 它占用的物理 key 集合，断线/结算时一次性释放。 */
	private static final Map<String, Set<String>> SESSION_SLOTS = new HashMap<>();

	private static final class OpenContainer {
		final ServerWorld world;
		final BlockPos pos;
		final Inventory inventory;
		/** N2：当前打开这个容器的记忆会话 id；空串表示未绑定会话。 */
		public String sessionId = "";

		OpenContainer(ServerWorld world, BlockPos pos, Inventory inventory) {
			this.world = world;
			this.pos = pos;
			this.inventory = inventory;
		}
	}

	/**
	 * 容器规范化视图（双箱 54 槽，较小坐标半箱在前：slot 0..26=第一半，27..53=第二半）。
	 *
	 * <p>{@link #keyPos} 是写进册子/causalId 的规范化坐标（双箱恒为较小坐标那一半），
	 * {@link #inventory} 是交给录制侧的整体 inventory（双箱为 54 槽 DoubleInventory，单箱为自身），
	 * {@link #primary} 是 keyPos 处的主方块实体（用于 markDirty/容器类型判断）。
	 * 开放给同包 C 组扫描枚举复用，避免 C 另写一套双箱合并口径。
	 */
	public static final class ContainerView {
		public final BlockPos keyPos;
		public final Inventory inventory;
		public final BlockEntity primary;

		ContainerView(BlockPos keyPos, Inventory inventory, BlockEntity primary) {
			this.keyPos = keyPos;
			this.inventory = inventory;
			this.primary = primary;
		}
	}

	/**
	 * 公开入口（供 C 组扫描枚举复用，避免两套双箱合并口径）。
	 *
	 * <p>pos 是双箱任一半的坐标时，返回合并 54 槽视图且 {@link ContainerView#keyPos} 恒为
	 * 较小坐标那一半；单箱/木桶/潜影盒/末影箱返回自身槽位视图且 keyPos=pos；pos 处不是
	 * 方块实体容器时返回 {@code null}。内部直接委托 {@link #resolveContainerView}，不另写合并逻辑。
	 */
	public static ContainerView resolveView(ServerWorld world, BlockPos pos) {
		return resolveContainerView(world, pos);
	}

	/**
	 * 解析右键位置对应的容器 inventory（契约第七节：双箱 54 槽整体建模）。
	 *
	 * <p>识别到双箱的一半（{@link ChestBlock#CHEST_TYPE} 为 LEFT/RIGHT）时，用
	 * {@link ChestBlock#getFacing(BlockState)} 找另一半（该方法对 LEFT 返回 FACING 顺时针、
	 * RIGHT 返回逆时针，即指向配对箱的方向）；两半都存在、都是 {@link ChestBlockEntity}
	 * 且 CHEST_TYPE 互为 opposite 时，按“坐标较小半箱在前”构造 {@link DoubleInventory}：
	 * 槽位 0..26=第一半（较小坐标），27..53=第二半，与 CausalLedger 结算侧重建顺序一致，
	 * causalId 槽位可复现。
	 *
	 * <p>单箱/木桶/潜影盒/末影箱，或找不到另一半/另一半不是箱子时，原样返回该坐标的
	 * 单容器 inventory（不造箱、不抛异常）。嵌套容器（潜影盒内含物）不递归展开，
	 * 只把外层 ItemStack 整体交给录制侧。
	 */
	private static ContainerView resolveContainerView(ServerWorld world, BlockPos pos) {
		BlockEntity blockEntity = world.getBlockEntity(pos);
		if (!(blockEntity instanceof Inventory inventory)) {
			return null;
		}
		BlockState state = world.getBlockState(pos);
		if (state.getBlock() instanceof ChestBlock && state.contains(ChestBlock.CHEST_TYPE)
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
					// 坐标较小的一半作为 DoubleInventory 第一参（槽位 0..26）。
					BlockPos firstPos = pos;
					BlockEntity firstEntity = blockEntity;
					Inventory firstInventory = inventory;
					Inventory secondInventory = otherInventory;
					if (compareBlockPos(otherPos, pos) < 0) {
						firstPos = otherPos;
						firstEntity = otherEntity;
						firstInventory = otherInventory;
						secondInventory = inventory;
					}
					DoubleInventory combined = new DoubleInventory(firstInventory, secondInventory);
					return new ContainerView(firstPos.toImmutable(), combined, firstEntity);
				}
			} catch (RuntimeException ignored) {
				// 双箱识别失败就退化为单箱，绝不影响正常开箱。
			}
		}
		return new ContainerView(pos.toImmutable(), inventory, blockEntity);
	}

	/** 字典序比较两个方块坐标；双箱两半只在一个水平轴上不同，较小者即规范第一半。 */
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

	private static Path file;

	private ContainerBook() {
	}

	public static final class Ref {
		public String dimension = "minecraft:overworld";
		public int x;
		public int y;
		public int z;
		public boolean ender;
		public long seen;

		public String key() {
			return dimension + "@" + x + "," + y + "," + z + (ender ? "#ender" : "");
		}
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(ContainerBook::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.player != null) {
				loadFromPlayer(handler.player);
			}
		});
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (world.isClient || hand != Hand.MAIN_HAND
					|| !(player instanceof ServerPlayerEntity serverPlayer)) {
				return ActionResult.PASS;
			}
			// 记忆世界是一次性的副本，里面的桶/箱子不该写进现实玩家的容器册子。
			if (MemoryInvasion.isInside(serverPlayer)) {
				return ActionResult.PASS;
			}
			try {
				BlockPos pos = hitResult.getBlockPos();
				ServerWorld serverWorld = serverPlayer.getServerWorld();
				boolean ender = world.getBlockState(pos).isOf(Blocks.ENDER_CHEST);
				if (ender) {
					// 旧版本把随机 id 写进了箱子里每一叠东西；开箱时顺手摘掉，恢复可叠加。
					CausalLedger.sanitizeInventory(serverPlayer.getEnderChestInventory());
					record(serverPlayer, pos, true);
					// 1.19.66：末影箱不进 OPEN_CONTAINERS，只打“已打开末影箱”标记，
					// 供 onScreenClosed 关屏时走 MemoryRecorder.onEnderChestClosed 写回迁移位置。
					ENDER_OPEN.add(serverPlayer.getUuid());
				} else {
					// 双箱合并成 54 槽整体（契约第七节）；单箱/木桶/潜影盒/末影箱走原单容器路径。
					ContainerView view = resolveContainerView(serverWorld, pos);
					if (view != null) {
						Inventory inventory = view.inventory;
						// 深清：箱子里如果放着精妙背包/潜影盒，里面的旧 id 也一起摘掉。
						boolean changed = CausalLedger.sanitizeInventory(inventory, true);
						if (changed && view.primary instanceof LootableContainerBlockEntity) {
							// 只并普通储物容器；熔炉/酿造台这种槽位有功能含义，不能把燃料并进原料格。
							changed = CausalLedger.compactInventory(inventory) || changed;
						}
						if (changed) {
							// DoubleInventory.markDirty 会同时标脏两半；单箱时就是方块实体自己。
							inventory.markDirty();
						}
						// 册子 key 与录制坐标统一用规范化的“较小半箱”，双箱只记一条。
						record(serverPlayer, view.keyPos, false);
						// 在 GUI 打开、玩家开始拿东西之前，先把箱子里现有的东西记进正在录的段。
						MemoryRecorder.onContainerOpened(serverPlayer, view.keyPos, inventory);
						OPEN_CONTAINERS.put(serverPlayer.getUuid(), new OpenContainer(
								serverWorld, view.keyPos, inventory));
					}
				}
			} catch (Throwable ignored) {
				// 摸容器不该拦住玩家
			}
			return ActionResult.PASS;
		});
	}

	/**
	 * 关屏时补一次快照：目标在界面里拿走的东西，立刻记下 removedAt。
	 *
	 * <p>1.19.66：先查末影箱标记 {@link #ENDER_OPEN}，命中则调 C 组
	 * {@code MemoryRecorder.onEnderChestClosed(player)}（遍历 pendingPickupRecords 写回
	 * {@code ender:<slot>}）并清标记；随后世界容器路径原样走 OPEN_CONTAINERS / onContainerClosed，
	 * 两条路径互不影响（末影箱开箱不写 OPEN_CONTAINERS，世界容器开箱不打 ENDER_OPEN）。
	 */
	public static void onScreenClosed(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		UUID playerId = player.getUuid();
		if (ENDER_OPEN.remove(playerId)) {
			try {
				MemoryRecorder.onEnderChestClosed(player);
			} catch (Throwable ignored) {
				// 关屏回调不能影响正常关界面；C 组方法异常时静默，标记已清，不重复触发。
			}
		}
		OpenContainer open = OPEN_CONTAINERS.remove(playerId);
		if (open == null) {
			return;
		}
		MemoryRecorder.onContainerClosed(player, open.world, open.pos, open.inventory);
	}

	private static void record(ServerPlayerEntity player, BlockPos pos, boolean ender) {
		List<Ref> list = BOOKS.computeIfAbsent(player.getUuid(), key -> new ArrayList<>());
		String dimension = player.getWorld().getRegistryKey().getValue().toString();
		for (Ref ref : list) {
			if (ref.x == pos.getX() && ref.y == pos.getY() && ref.z == pos.getZ()
					&& ref.dimension.equals(dimension) && ref.ender == ender) {
				ref.seen = System.currentTimeMillis();
				return;
			}
		}
		Ref ref = new Ref();
		ref.dimension = dimension;
		ref.x = pos.getX();
		ref.y = pos.getY();
		ref.z = pos.getZ();
		ref.ender = ender;
		ref.seen = System.currentTimeMillis();
		list.add(ref);
		prune(list);
		syncNbt(player, list);
	}

	/** 清掉太久没摸的坐标，再按 512 条上限截断。 */
	private static void prune(List<Ref> list) {
		long cutoff = System.currentTimeMillis() - MAX_AGE_MS;
		list.removeIf(ref -> ref.seen > 0 && ref.seen < cutoff);
		while (list.size() > MAX) {
			list.remove(0);
		}
	}

	/** 每个存档周期（5 分钟）清一次，别让册子无限长；在线的玩家顺手把 NBT 也刷新。 */
	public static void pruneAll(MinecraftServer server) {
		for (Map.Entry<UUID, List<Ref>> entry : BOOKS.entrySet()) {
			prune(entry.getValue());
		}
		if (server != null) {
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				syncNbt(player, BOOKS.getOrDefault(player.getUuid(), List.of()));
			}
		}
	}

	/** 上线时把玩家 NBT 里的最近 128 条并进世界数据；NBT 为空时反过来把世界数据写进去。 */
	private static void loadFromPlayer(ServerPlayerEntity player) {
		List<Ref> list = BOOKS.computeIfAbsent(player.getUuid(), key -> new ArrayList<>());
		if (!(player instanceof ContainerBookCarrier carrier)) {
			return;
		}
		NbtCompound data = carrier.eon$getContainerBookData();
		if (!data.contains(NBT_REFS, NbtElement.LIST_TYPE)) {
			syncNbt(player, list);
			return;
		}
		List<Ref> fromNbt = new ArrayList<>();
		NbtList refs = data.getList(NBT_REFS, NbtElement.COMPOUND_TYPE);
		for (int i = 0; i < refs.size(); i++) {
			Ref ref = readNbtRef(refs.getCompound(i));
			if (ref != null) {
				fromNbt.add(ref);
			}
		}
		if (fromNbt.isEmpty()) {
			syncNbt(player, list);
			return;
		}
		List<Ref> merged = new ArrayList<>(fromNbt);
		Set<String> keys = new HashSet<>();
		for (Ref ref : fromNbt) {
			keys.add(ref.key());
		}
		for (Ref ref : list) {
			if (keys.add(ref.key())) {
				merged.add(ref);
			}
		}
		prune(merged);
		BOOKS.put(player.getUuid(), merged);
	}

	private static void syncNbt(ServerPlayerEntity player, List<Ref> list) {
		if (!(player instanceof ContainerBookCarrier carrier)) {
			return;
		}
		NbtCompound data = carrier.eon$getContainerBookData();
		NbtList refs = new NbtList();
		int start = Math.max(0, list.size() - NBT_MAX);
		for (int i = start; i < list.size(); i++) {
			refs.add(writeNbtRef(list.get(i)));
		}
		data.put(NBT_REFS, refs);
		carrier.eon$setContainerBookData(data);
	}

	private static NbtCompound writeNbtRef(Ref ref) {
		NbtCompound one = new NbtCompound();
		one.putString("dim", ref.dimension);
		one.putInt("x", ref.x);
		one.putInt("y", ref.y);
		one.putInt("z", ref.z);
		one.putBoolean("ender", ref.ender);
		one.putLong("seen", ref.seen);
		return one;
	}

	private static Ref readNbtRef(NbtCompound one) {
		try {
			Ref ref = new Ref();
			ref.dimension = one.getString("dim");
			if (ref.dimension.isEmpty()) {
				ref.dimension = "minecraft:overworld";
			}
			ref.x = one.getInt("x");
			ref.y = one.getInt("y");
			ref.z = one.getInt("z");
			ref.ender = one.getBoolean("ender");
			ref.seen = one.getLong("seen");
			return ref;
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	public static List<Ref> list(UUID owner) {
		return BOOKS.getOrDefault(owner, List.of());
	}

	// ------------------------------------------------------------------
	// N2 会话级物理槽位占用集合（A 组数据层；拒绝/提示逻辑由 B 组在结算侧实现）
	// ------------------------------------------------------------------

	/** 物理槽位占用 key：dimension|x|y|z|slot（契约第六节）。 */
	public static String physicalKey(String dimension, int x, int y, int z, int slot) {
		return (dimension == null || dimension.isEmpty() ? "minecraft:overworld" : dimension)
				+ "|" + x + "|" + y + "|" + z + "|" + slot;
	}

	/**
	 * 尝试占用一个物理槽位。
	 *
	 * @return true=占用成功（空闲，或同一 session 重入）；false=已被<b>其他</b> session 占用
	 */
	public static synchronized boolean tryOccupySlot(String sessionId, String dimension,
			int x, int y, int z, int slot) {
		if (sessionId == null || sessionId.isEmpty()) {
			// 没有会话上下文时不拦截，保持旧行为。
			return true;
		}
		String key = physicalKey(dimension, x, y, z, slot);
		String owner = SLOT_OWNER.get(key);
		if (owner != null && !owner.equals(sessionId)) {
			return false;
		}
		SLOT_OWNER.put(key, sessionId);
		SESSION_SLOTS.computeIfAbsent(sessionId, ignored -> new HashSet<>()).add(key);
		return true;
	}

	/** 该物理槽位是否正被“别的” session 占用（B 组下单前预检用）。 */
	public static synchronized boolean isSlotOccupiedByOther(String sessionId, String dimension,
			int x, int y, int z, int slot) {
		String owner = SLOT_OWNER.get(physicalKey(dimension, x, y, z, slot));
		return owner != null && !owner.equals(sessionId);
	}

	/** 释放单个物理槽位（仅当占用者是该 session 时才释放，避免误放别人的锁）。 */
	public static synchronized void releaseSlot(String sessionId, String dimension,
			int x, int y, int z, int slot) {
		String key = physicalKey(dimension, x, y, z, slot);
		String owner = SLOT_OWNER.get(key);
		if (owner == null) {
			return;
		}
		if (sessionId != null && !sessionId.isEmpty() && !owner.equals(sessionId)) {
			return;
		}
		SLOT_OWNER.remove(key);
		Set<String> keys = SESSION_SLOTS.get(owner);
		if (keys != null) {
			keys.remove(key);
			if (keys.isEmpty()) {
				SESSION_SLOTS.remove(owner);
			}
		}
	}

	/** 释放一个 session 占用的全部物理槽位（finish/discard/断线清理时调用）。 */
	public static synchronized void releaseSession(String sessionId) {
		if (sessionId == null || sessionId.isEmpty()) {
			return;
		}
		Set<String> keys = SESSION_SLOTS.remove(sessionId);
		if (keys != null) {
			for (String key : keys) {
				SLOT_OWNER.remove(key);
			}
		}
	}

	/** 查一个 session 当前占用的全部物理 key（副本）。 */
	public static synchronized Set<String> sessionSlots(String sessionId) {
		Set<String> keys = SESSION_SLOTS.get(sessionId);
		return keys == null ? Set.of() : new HashSet<>(keys);
	}

	/** 清空全部占用（服务器停止/测试复位用）。 */
	public static synchronized void clearOccupancy() {
		SLOT_OWNER.clear();
		SESSION_SLOTS.clear();
	}

	/** 把当前打开的容器绑定到某个记忆会话（OPEN_CONTAINERS.sessionId）。 */
	public static synchronized void bindOpenSession(UUID player, String sessionId) {
		if (player == null) {
			return;
		}
		OpenContainer open = OPEN_CONTAINERS.get(player);
		if (open != null) {
			open.sessionId = sessionId == null ? "" : sessionId;
		}
	}

	/** 查玩家当前打开容器绑定的会话 id；没开容器返回空串。 */
	public static synchronized String openSession(UUID player) {
		if (player == null) {
			return "";
		}
		OpenContainer open = OPEN_CONTAINERS.get(player);
		return open == null ? "" : open.sessionId;
	}

	/**
	 * 断线/强制清理：移除玩家的 OPEN_CONTAINERS 条目，返回其绑定的 sessionId（无则空串）。
	 * B 组在断线事件里拿到返回值后应再调 {@link #releaseSession(String)} 释放物理槽位占用。
	 */
	public static synchronized String clearOpenContainer(UUID player) {
		if (player == null) {
			return "";
		}
		// 1.19.66：断线/强制清理时一并摘掉末影箱标记，避免残留到下次关屏误触发 onEnderChestClosed。
		ENDER_OPEN.remove(player);
		OpenContainer open = OPEN_CONTAINERS.remove(player);
		return open == null || open.sessionId == null ? "" : open.sessionId;
	}

	private static void load(MinecraftServer server) {
		BOOKS.clear();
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
				JsonObject players = root.getAsJsonObject().getAsJsonObject("players");
				if (players == null) {
					return;
				}
				for (String key : players.keySet()) {
					try {
						UUID owner = UUID.fromString(key);
						JsonArray array = players.getAsJsonArray(key);
						List<Ref> list = new ArrayList<>();
						for (var element : array) {
							if (!element.isJsonObject()) {
								continue;
							}
							JsonObject one = element.getAsJsonObject();
							Ref ref = new Ref();
							ref.dimension = one.has("dim") ? one.get("dim").getAsString() : "minecraft:overworld";
							ref.x = one.has("x") ? one.get("x").getAsInt() : 0;
							ref.y = one.has("y") ? one.get("y").getAsInt() : 0;
							ref.z = one.has("z") ? one.get("z").getAsInt() : 0;
							ref.ender = one.has("ender") && one.get("ender").getAsBoolean();
							ref.seen = one.has("seen") ? one.get("seen").getAsLong() : 0L;
							list.add(ref);
						}
						prune(list);
						BOOKS.put(owner, list);
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 容器册子载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void save() {
		if (file == null) {
			return;
		}
		try {
			JsonObject root = new JsonObject();
			JsonObject players = new JsonObject();
			for (Map.Entry<UUID, List<Ref>> entry : BOOKS.entrySet()) {
				JsonArray array = new JsonArray();
				for (Ref ref : entry.getValue()) {
					JsonObject one = new JsonObject();
					one.addProperty("dim", ref.dimension);
					one.addProperty("x", ref.x);
					one.addProperty("y", ref.y);
					one.addProperty("z", ref.z);
					one.addProperty("ender", ref.ender);
					one.addProperty("seen", ref.seen);
					array.add(one);
				}
				players.add(entry.getKey().toString(), array);
			}
			root.add("players", players);
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(root, writer);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 容器册子保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
