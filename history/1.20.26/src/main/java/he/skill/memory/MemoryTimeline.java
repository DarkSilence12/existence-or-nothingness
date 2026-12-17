package he.skill.memory;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * 每个玩家一条「鬼母记忆时间线」。
 *
 * <p>时间线只属于鬼母的主人：谁驾驭她，她就记谁走过的路。
 * 每 60 秒封一段，只保留最近 {@link #MAX_SEGMENTS} 段，更早的丢掉。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryTimeline {

	/** 每个玩家保留的段数（约 64 分钟）。 */
	public static final int MAX_SEGMENTS = 64;

	/**
	 * 时间线玩家数硬上限（LRU 容量）。
	 *
	 * <p>按玩家 UUID 维度淘汰：{@link #TIMELINES} 是 access-order 的 {@link LinkedHashMap}，
	 * 仅写入路径 {@link #add}（get/put）会把该玩家挪到队尾（最近封口）；{@link #list}/
	 * {@link #get}/{@link #size} 是只读查询，经 {@link #peekList} 不刷新访问序（读不算访问）。
	 * 超过本上限时从队首淘汰“最久未访问”的玩家整条时间线，并优先跳过当前在线玩家（L2）。取 32：与同服同时在线/近期
	 * 活跃的记忆主人规模匹配，避免无上限累积导致全量快照与落盘膨胀；被淘汰玩家的段数据
	 * 直接从内存移除，并由既有的整表原子写（tmp + ATOMIC_MOVE）在下一次保存时持久化“删除”，
	 * 不另造持久化通道。
	 */
	public static final int MAX_PLAYERS = 32;

	private static final String FILE_NAME = "eon_memory_timeline.json";
	/** 内部数据文件，紧凑写，手机省一半空间和序列化时间。 */
	private static final Gson GSON = new Gson();

	/**
	 * 玩家时间线表。accessOrder=true：{@link #add} 写入时的 get/put 会把该玩家移到队尾，
	 * 队首即最久未访问，供 {@link #evictPlayersLocked()} 做 LRU 淘汰；只读查询走
	 * {@link #peekList}，不刷新访问序。仅服务端主线程写，后台保存线程在
	 * {@link #DIRTY_LOCK} 内做浅拷贝快照。
	 */
	private static final Map<UUID, List<MemorySegment>> TIMELINES =
			new LinkedHashMap<>(16, 0.75f, true);
	private static final Object DIRTY_LOCK = new Object();
	private static final AtomicLong CHANGES = new AtomicLong();
	private static final AtomicBoolean SAVING = new AtomicBoolean();
	private static final ExecutorService SAVE_POOL = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "eon-timeline-save");
		thread.setDaemon(true);
		return thread;
	});
	private static volatile Future<?> pendingSave;
	private static volatile boolean dirty;
	private static Path file;
	/**
	 * 被 LRU 挤掉整条时间线的玩家 → 待告知的消息（玩家上线时发一次）。
	 *
	 * <p>容量淘汰本身是设计（上限 {@link #MAX_PLAYERS}），但以前是静默删档：
	 * 离线玩家下次上线发现记忆全空，只会当成丢档 bug 报上来。留着这条消息，
	 * 至少让人知道「是被更活跃的主人挤掉了」，而不是数据坏了。
	 */
	private static final Map<UUID, String> NOTICES = new HashMap<>();
	/** 最近一次 SERVER_STARTING 载入时拿到的服务端引用，供 LRU 淘汰时判在线（L2）。 */
	private static volatile MinecraftServer server;

	private MemoryTimeline() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(MemoryTimeline::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
		// 被容量淘汰过的玩家上线时告知一次，避免“记忆凭空没了”被当成丢档。
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.player == null) {
				return;
			}
			String notice;
			synchronized (DIRTY_LOCK) {
				notice = NOTICES.remove(handler.player.getUuid());
				if (notice != null) {
					dirty = true;
					CHANGES.incrementAndGet();
				}
			}
			if (notice != null) {
				handler.player.sendMessage(Text.literal("§7" + notice), false);
			}
		});
	}

	public static void add(UUID owner, MemorySegment segment) {
		if (owner == null || segment == null) {
			return;
		}
		synchronized (DIRTY_LOCK) {
			// 显式 get/put：access-order LinkedHashMap 上 get 会把已有玩家挪到队尾（最近访问）。
			List<MemorySegment> list = TIMELINES.get(owner);
			if (list == null) {
				list = new ArrayList<>();
				TIMELINES.put(owner, list);
			}
			list.add(segment);
			while (list.size() > MAX_SEGMENTS) {
				list.remove(0);
			}
			// 玩家数超上限：淘汰最久未访问的玩家整条时间线（在同一把锁内，避免与快照并发改表）。
			evictPlayersLocked();
			dirty = true;
			CHANGES.incrementAndGet();
		}
	}

	/**
	 * 调用方必须已持有 {@link #DIRTY_LOCK}。当玩家数超过 {@link #MAX_PLAYERS} 时，
	 * 从 access-order 队首（最久未访问）逐个移除整条时间线。
	 *
	 * <p>L2 在线保护：候选优先跳过当前在线玩家，避免 33+ 活跃玩家服把在线玩家已封口的
	 * 历史段删掉；若所有玩家都在线、没有离线候选可跳过，才退化为按 LRU 队首强制淘汰以
	 * 保证容量收敛。淘汰本身不置 dirty，由调用方决定是否标记（{@link #add} 随后必置；
	 * {@link #load} 按实际删除数决定，见其注释）。
	 *
	 * @return 实际淘汰的玩家条数
	 */
	private static int evictPlayersLocked() {
		int removedPlayers = 0;
		while (TIMELINES.size() > MAX_PLAYERS) {
			UUID eldest = null;
			// keySet 按 access-order 从队首（最久未访问）遍历：取第一个离线玩家作为候选。
			for (UUID candidate : TIMELINES.keySet()) {
				if (!isPlayerOnline(candidate)) {
					eldest = candidate;
					break;
				}
			}
			// 全部在线、无法靠跳过在线玩家收敛时，退化为原 LRU 队首淘汰。
			if (eldest == null) {
				eldest = TIMELINES.keySet().iterator().next();
			}
			List<MemorySegment> removed = TIMELINES.remove(eldest);
			int segments = removed == null ? 0 : removed.size();
			removedPlayers++;
			NOTICES.put(eldest, "你的第 " + segments + " 段鬼母记忆已被服务器上更长久没有出现的记忆主人挤掉"
					+ "（上限 " + MAX_PLAYERS + " 人）；新的经历会重新开始记录");
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 记忆时间线玩家数超过上限 {}，LRU 淘汰最久未访问玩家 {}（{} 段，下次整表保存时落盘删除）",
					ExistenceOrNothingness.MOD_ID, MAX_PLAYERS, eldest, segments);
		}
		return removedPlayers;
	}

	/** 该玩家当前是否在线（L2 淘汰保护用）；服务端引用/玩家管理器缺失或 uuid 为空时按离线处理。 */
	private static boolean isPlayerOnline(UUID uuid) {
		MinecraftServer current = server;
		if (current == null || current.getPlayerManager() == null || uuid == null) {
			return false;
		}
		return current.getPlayerManager().getPlayer(uuid) != null;
	}

	public static List<MemorySegment> list(UUID owner) {
		List<MemorySegment> list = peekList(owner);
		return list == null ? List.of() : list;
	}

	public static MemorySegment get(UUID owner, int index) {
		List<MemorySegment> list = peekList(owner);
		if (list == null || index < 0 || index >= list.size()) {
			return null;
		}
		return list.get(index);
	}

	public static int size(UUID owner) {
		List<MemorySegment> list = peekList(owner);
		return list == null ? 0 : list.size();
	}

	/**
	 * 不刷新 LRU 访问序的只读查找：access-order 的 {@link LinkedHashMap#get} /
	 * {@code getOrDefault} 会把该玩家挪到队尾，读操作不该影响淘汰顺序（计数口径修复）。
	 * 表上限 {@link #MAX_PLAYERS}=32，直接遍历 entrySet 按键匹配，O(32) 可忽略；
	 * 现有调用方均在服务端主线程，与 add/evict 同线程，无需额外加锁。
	 */
	private static List<MemorySegment> peekList(UUID owner) {
		if (owner == null) {
			return null;
		}
		for (Map.Entry<UUID, List<MemorySegment>> entry : TIMELINES.entrySet()) {
			if (owner.equals(entry.getKey())) {
				return entry.getValue();
			}
		}
		return null;
	}

	/** 账本淘汰/过期时清理所有已封段时间线里的同成品 craftLinks。 */
	public static int dropCraftLink(String productCausalId) {
		if (productCausalId == null || productCausalId.isEmpty()) {
			return 0;
		}
		int cleared = 0;
		for (List<MemorySegment> list : TIMELINES.values()) {
			for (MemorySegment segment : list) {
				if (segment != null) {
					cleared += segment.dropCraftLink(productCausalId);
				}
			}
		}
		if (cleared > 0) {
			synchronized (DIRTY_LOCK) {
				dirty = true;
				CHANGES.incrementAndGet();
			}
		}
		return cleared;
	}

	private static void load(MinecraftServer server) {
		MemoryTimeline.server = server;
		TIMELINES.clear();
		dirty = false;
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
				// 上次被容量淘汰、还没告知的玩家。
				JsonObject notices = root.getAsJsonObject().getAsJsonObject("notices");
				if (notices != null) {
					synchronized (DIRTY_LOCK) {
						for (String key : notices.keySet()) {
							try {
								NOTICES.put(UUID.fromString(key), notices.get(key).getAsString());
							} catch (RuntimeException ignored) {
								// 单条坏数据跳过
							}
						}
					}
				}
				for (String key : players.keySet()) {
					try {
						UUID owner = UUID.fromString(key);
						JsonArray array = players.getAsJsonArray(key);
						List<MemorySegment> list = new ArrayList<>();
						for (var element : array) {
							if (element.isJsonObject()) {
								MemorySegment segment = MemorySegment.fromJson(element.getAsJsonObject());
								if (segment.owner.isEmpty()) {
									segment.owner = owner.toString();
								}
								segment.inheritOwners();
								list.add(segment);
							}
						}
						TIMELINES.put(owner, list);
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆时间线载入失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		// 老档可能超过 MAX_PLAYERS：载入后按 LRU 收敛到上限。若本次确实淘汰了玩家，
		// 必须保持 dirty 并推进版本号（L3），否则短会话/启动后很快崩溃、且没有任何
		// add/dropCraftLink 触发 dirty 时，淘汰结果不落盘，磁盘文件长期超上限、每次启动
		// 重复加载重复淘汰。
		int evicted = 0;
		synchronized (DIRTY_LOCK) {
			evicted = evictPlayersLocked();
			if (evicted > 0) {
				dirty = true;
				CHANGES.incrementAndGet();
			}
		}
		// 未发生淘汰时，load 开头已把 dirty 置 false，维持载入后的干净态。
	}

	/** 5 分钟一次：只做列表浅拷贝，段的 JSON 序列化和写盘都在后台线程。 */
	public static void saveIfDirty() {
		if (!dirty || file == null || !SAVING.compareAndSet(false, true)) {
			return;
		}
		long version;
		Map<UUID, List<MemorySegment>> snapshot;
		synchronized (DIRTY_LOCK) {
			version = CHANGES.get();
			snapshot = snapshot();
		}
		try {
			pendingSave = SAVE_POOL.submit(() -> {
				try {
					write(snapshot, file);
					synchronized (DIRTY_LOCK) {
						if (CHANGES.get() == version) {
							dirty = false;
						}
					}
				} catch (Throwable t) {
					dirty = true;
					ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆时间线保存失败",
							ExistenceOrNothingness.MOD_ID, t);
				} finally {
					SAVING.set(false);
				}
			});
		} catch (Throwable t) {
			SAVING.set(false);
			dirty = true;
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆时间线保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 关服时同步落盘。 */
	public static void save() {
		if (file == null) {
			return;
		}
		if (!awaitPending()) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母时间线后台保存未结束，跳过本次同步写入",
					ExistenceOrNothingness.MOD_ID);
			return;
		}
		if (!dirty) {
			return;
		}
		SAVING.set(true);
		try {
			long version;
			Map<UUID, List<MemorySegment>> snapshot;
			synchronized (DIRTY_LOCK) {
				version = CHANGES.get();
				snapshot = snapshot();
			}
			write(snapshot, file);
			synchronized (DIRTY_LOCK) {
				if (CHANGES.get() == version) {
					dirty = false;
				}
			}
		} catch (Throwable t) {
			dirty = true;
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆时间线保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		} finally {
			SAVING.set(false);
		}
	}

	/**
	 * 落盘快照：玩家表与段列表新建，段本身也做结构快照（{@link MemorySegment#copyForSave()}）。
	 *
	 * <p>以前这里只拷外层 List，段对象仍与主线程共享：后台线程序列化时主线程正在
	 * {@link #dropCraftLink} 剪链或给物件打 missing，会抛 CME（这一次保存直接作废）
	 * 或写出半新半旧的 JSON。现在段内集合全部是副本，并发窗口从结构上关掉；
	 * 三维体积是封段后只读的大数组，仍共享引用，不翻倍占内存。
	 */
	private static Map<UUID, List<MemorySegment>> snapshot() {
		Map<UUID, List<MemorySegment>> copy = new HashMap<>();
		for (Map.Entry<UUID, List<MemorySegment>> entry : TIMELINES.entrySet()) {
			List<MemorySegment> segments = new ArrayList<>(entry.getValue().size());
			for (MemorySegment segment : entry.getValue()) {
				segments.add(segment == null ? null : segment.copyForSave());
			}
			copy.put(entry.getKey(), segments);
		}
		return copy;
	}

	private static boolean awaitPending() {
		Future<?> future = pendingSave;
		if (future == null) {
			return true;
		}
		try {
			future.get(60, TimeUnit.SECONDS);
			return true;
		} catch (Throwable ignored) {
			// 超时就跳过同步写入，避免两个线程同时写同一个文件
			return false;
		}
	}

	private static void write(Map<UUID, List<MemorySegment>> snapshot, Path target) throws IOException {
		Files.createDirectories(target.getParent());
		Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
		// 一段一段流式写：峰值只保留当前段的 JSON，不把 64 段同时堆在内存里。
		try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8);
				JsonWriter json = new JsonWriter(writer)) {
			json.beginObject();
			json.name("players").beginObject();
			for (Map.Entry<UUID, List<MemorySegment>> entry : snapshot.entrySet()) {
				json.name(entry.getKey().toString()).beginArray();
				for (MemorySegment segment : entry.getValue()) {
					if (segment == null) {
						continue;
					}
					GSON.toJson(segment.toJson(), json);
				}
				json.endArray();
			}
			json.endObject();
			// 待告知的容量淘汰消息（跟着时间线一起原子写）。
			json.name("notices").beginObject();
			synchronized (DIRTY_LOCK) {
				for (Map.Entry<UUID, String> notice : NOTICES.entrySet()) {
					json.name(notice.getKey().toString()).value(notice.getValue());
				}
			}
			json.endObject();
			json.endObject();
		}
		try {
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING,
					StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException ignored) {
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}
}
