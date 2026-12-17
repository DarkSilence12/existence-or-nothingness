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

	private static final String FILE_NAME = "eon_memory_timeline.json";
	/** 内部数据文件，紧凑写，手机省一半空间和序列化时间。 */
	private static final Gson GSON = new Gson();

	private static final Map<UUID, List<MemorySegment>> TIMELINES = new HashMap<>();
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
		List<MemorySegment> list = TIMELINES.computeIfAbsent(owner, key -> new ArrayList<>());
		list.add(segment);
		while (list.size() > MAX_SEGMENTS) {
			list.remove(0);
		}
		synchronized (DIRTY_LOCK) {
			dirty = true;
			CHANGES.incrementAndGet();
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
