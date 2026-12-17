package he.skill.memory;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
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
	 * 每次 {@link #add}/{@link #list}/{@link #get} 都会把该玩家挪到队尾（最近访问），
	 * 超过本上限时从队首淘汰“最久未访问”的玩家整条时间线。取 32：与同服同时在线/近期
	 * 活跃的记忆主人规模匹配，避免无上限累积导致全量快照与落盘膨胀；被淘汰玩家的段数据
	 * 直接从内存移除，并由既有的整表原子写（tmp + ATOMIC_MOVE）在下一次保存时持久化“删除”，
	 * 不另造持久化通道。
	 */
	public static final int MAX_PLAYERS = 32;

	private static final String FILE_NAME = "eon_memory_timeline.json";
	/** 内部数据文件，紧凑写，手机省一半空间和序列化时间。 */
	private static final Gson GSON = new Gson();

	/**
	 * 玩家时间线表。accessOrder=true：get/put 会把被访问玩家移到队尾，队首即最久未访问，
	 * 供 {@link #evictPlayersLocked()} 做 LRU 淘汰。仅服务端主线程写，后台保存线程在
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

	private MemoryTimeline() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(MemoryTimeline::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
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
	 * 从 access-order 队首（最久未访问）逐个移除整条时间线，并标记 dirty，让下一次
	 * 既有整表原子写把“删除”落盘。淘汰策略：内存丢弃 + 跟随原有的整表落盘，不新增持久化。
	 */
	private static void evictPlayersLocked() {
		while (TIMELINES.size() > MAX_PLAYERS) {
			UUID eldest = TIMELINES.keySet().iterator().next();
			List<MemorySegment> removed = TIMELINES.remove(eldest);
			int segments = removed == null ? 0 : removed.size();
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 记忆时间线玩家数超过上限 {}，LRU 淘汰最久未访问玩家 {}（{} 段，下次整表保存时落盘删除）",
					ExistenceOrNothingness.MOD_ID, MAX_PLAYERS, eldest, segments);
		}
	}

	public static List<MemorySegment> list(UUID owner) {
		return TIMELINES.getOrDefault(owner, List.of());
	}

	public static MemorySegment get(UUID owner, int index) {
		List<MemorySegment> list = TIMELINES.get(owner);
		if (list == null || index < 0 || index >= list.size()) {
			return null;
		}
		return list.get(index);
	}

	public static int size(UUID owner) {
		List<MemorySegment> list = TIMELINES.get(owner);
		return list == null ? 0 : list.size();
	}

	/** 统计所有已封存时间线里对某成品 id 的对象/链引用（供淘汰前日志）。 */
	public static int countCraftLinkRefs(String productCausalId) {
		if (productCausalId == null || productCausalId.isEmpty()) {
			return 0;
		}
		int refs = 0;
		for (List<MemorySegment> list : TIMELINES.values()) {
			for (MemorySegment segment : list) {
				if (segment != null) {
					refs += segment.countCraftLinkRefs(productCausalId);
				}
			}
		}
		return refs;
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
		// 老档可能超过 MAX_PLAYERS：载入后按 LRU 静默收敛到上限（不额外标 dirty，
		// 下次自然保存时整表原子写会把被淘汰玩家一并移除）。
		synchronized (DIRTY_LOCK) {
			evictPlayersLocked();
		}
		dirty = false;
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

	private static Map<UUID, List<MemorySegment>> snapshot() {
		Map<UUID, List<MemorySegment>> copy = new HashMap<>();
		for (Map.Entry<UUID, List<MemorySegment>> entry : TIMELINES.entrySet()) {
			copy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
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
					GSON.toJson(segment.toJson(), json);
				}
				json.endArray();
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
