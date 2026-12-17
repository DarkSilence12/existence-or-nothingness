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
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.LootableContainerBlockEntity;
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

	private static final class OpenContainer {
		final ServerWorld world;
		final BlockPos pos;
		final Inventory inventory;

		OpenContainer(ServerWorld world, BlockPos pos, Inventory inventory) {
			this.world = world;
			this.pos = pos;
			this.inventory = inventory;
		}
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
				boolean ender = world.getBlockState(pos).isOf(Blocks.ENDER_CHEST);
				BlockEntity blockEntity = world.getBlockEntity(pos);
				if (ender) {
					// 旧版本把随机 id 写进了箱子里每一叠东西；开箱时顺手摘掉，恢复可叠加。
					CausalLedger.sanitizeInventory(serverPlayer.getEnderChestInventory());
					record(serverPlayer, pos, true);
				} else if (blockEntity instanceof Inventory inventory) {
					// 深清：箱子里如果放着精妙背包/潜影盒，里面的旧 id 也一起摘掉。
					boolean changed = CausalLedger.sanitizeInventory(inventory, true);
					if (changed && blockEntity instanceof LootableContainerBlockEntity) {
						// 只并普通储物容器；熔炉/酿造台这种槽位有功能含义，不能把燃料并进原料格。
						changed = CausalLedger.compactInventory(inventory) || changed;
					}
					if (changed) {
						blockEntity.markDirty();
					}
					record(serverPlayer, pos, false);
					// 在 GUI 打开、玩家开始拿东西之前，先把箱子里现有的东西记进正在录的段。
					MemoryRecorder.onContainerOpened(serverPlayer, pos, inventory);
					OPEN_CONTAINERS.put(serverPlayer.getUuid(), new OpenContainer(
							serverPlayer.getServerWorld(), pos.toImmutable(), inventory));
				}
			} catch (Throwable ignored) {
				// 摸容器不该拦住玩家
			}
			return ActionResult.PASS;
		});
	}

	/** 关屏时补一次快照：目标在界面里拿走的东西，立刻记下 removedAt。 */
	public static void onScreenClosed(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		OpenContainer open = OPEN_CONTAINERS.remove(player.getUuid());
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
