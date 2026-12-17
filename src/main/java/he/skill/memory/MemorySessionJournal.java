package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkStatus;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 记忆入侵的会话日志（WAL）。
 *
 * <p>解决的是「入侵中崩服」这一档事故：入侵会给玩家写 {@code Invisible=1b}，并在现实里
 * 留下一具 {@code setPersistent()} 的本体壳，而会话表 {@code SESSIONS} 只在内存里。
 * 崩服重启后原版流程不会执行 finish，于是玩家永久隐身、出生点躺着打不死的自己、
 * 位置也丢了。
 *
 * <p>这里的做法是把「准备进入」这一步先落盘（含施术者、返回点、进入前隐身状态、
 * 本体壳 UUID），全部成功进入后再标 DONE。下次启动/上线时，凡是还停在 PREPARED 的
 * 会话都按固定剧本恢复：删壳 → 恢复隐身 → 清记忆副本 → 传送回返回点 → 标 RECOVERED。
 *
 * <p>写盘是 tmp + fsync + ATOMIC_MOVE，只有一条记录时也不会撕裂。文件损坏时整份丢弃，
 * 宁可多留一具壳（有日志可查），也不拿错的返回点乱传送。
 *
 * @author 长河
 * @license MIT
 */
public final class MemorySessionJournal {

	/** 会话日志文件名（世界存档根目录）。 */
	private static final String FILE_NAME = "eon_memory_sessions.json";

	/** 超过这个时间的 PREPARED 记录视为过期（一天），只清壳不传送。 */
	private static final long STALE_MS = 24L * 60L * 60L * 1000L;

	private static final Object LOCK = new Object();

	/** caster uuid → 会话记录。 */
	private static final Map<UUID, Entry> ENTRIES = new LinkedHashMap<>();

	private static Path file;

	private MemorySessionJournal() {
	}

	/** 一条入侵会话的持久化记录。 */
	public static final class Entry {
		public String caster = "";
		public String target = "";
		public String dim = "minecraft:overworld";
		public double x;
		public double y;
		public double z;
		public float yaw;
		public float pitch;
		public boolean wasInvisible;
		public String body = "";
		/** PREPARED = 进去了但没正常结束；RECOVERED = 已恢复。 */
		public String state = "PREPARED";
		public long at;
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(MemorySessionJournal::load);
		// 进人即恢复：JOIN 时玩家还在「隐身 + 出生点」状态，这时改 NBT 会被随后保存写回。
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			if (handler.player != null) {
				recover(handler.player, server);
			}
		});
	}

	private static void load(MinecraftServer server) {
		synchronized (LOCK) {
			ENTRIES.clear();
		}
		try {
			file = server.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
			if (!Files.exists(file)) {
				return;
			}
			String text = Files.readString(file, StandardCharsets.UTF_8);
			JsonElement root = JsonParser.parseString(text);
			if (!root.isJsonObject()) {
				return;
			}
			JsonArray array = root.getAsJsonObject().getAsJsonArray("sessions");
			if (array == null) {
				return;
			}
			synchronized (LOCK) {
				for (JsonElement element : array) {
					if (!element.isJsonObject()) {
						continue;
					}
					JsonObject one = element.getAsJsonObject();
					Entry entry = new Entry();
					entry.caster = str(one, "caster");
					entry.target = str(one, "target");
					entry.dim = str(one, "dim", "minecraft:overworld");
					entry.x = num(one, "x");
					entry.y = num(one, "y");
					entry.z = num(one, "z");
					entry.yaw = (float) num(one, "yaw");
					entry.pitch = (float) num(one, "pitch");
					entry.wasInvisible = bool(one, "wasInvisible");
					entry.body = str(one, "body");
					entry.state = str(one, "state", "PREPARED");
					entry.at = (long) num(one, "at");
					if (entry.caster.isEmpty()) {
						continue;
					}
					try {
						ENTRIES.put(UUID.fromString(entry.caster), entry);
					} catch (RuntimeException ignored) {
						// 单条坏 uuid 跳过，不毁整份日志
					}
				}
			}
			int prepared = 0;
			synchronized (LOCK) {
				for (Entry entry : ENTRIES.values()) {
					if ("PREPARED".equals(entry.state)) {
						prepared++;
					}
				}
			}
			if (prepared > 0) {
				ExistenceOrNothingness.LOGGER.warn(
						"[记忆] 会话日志发现 {} 条未正常结束的入侵，等待玩家上线后恢复", prepared);
			}
		} catch (Throwable t) {
			synchronized (LOCK) {
				ENTRIES.clear();
			}
			ExistenceOrNothingness.LOGGER.warn("[记忆] 会话日志载入失败，按无日志处理", t);
		}
	}

	/** 进入前落盘：必须在传送/隐身/生壳之前调用。 */
	public static void begin(ServerPlayerEntity caster, UUID target, RegistryKey<World> dim,
			double x, double y, double z, float yaw, float pitch, boolean wasInvisible) {
		if (caster == null) {
			return;
		}
		synchronized (LOCK) {
			Entry entry = new Entry();
			entry.caster = caster.getUuid().toString();
			entry.target = target == null ? "" : target.toString();
			entry.dim = dim == null ? "minecraft:overworld" : dim.getValue().toString();
			entry.x = x;
			entry.y = y;
			entry.z = z;
			entry.yaw = yaw;
			entry.pitch = pitch;
			entry.wasInvisible = wasInvisible;
			entry.body = "";
			entry.state = "PREPARED";
			entry.at = System.currentTimeMillis();
			ENTRIES.put(caster.getUuid(), entry);
		}
		flush();
	}

	/** 本体壳生成后补 bodyId：仍早于传送，崩在这一步也能按 id 删壳。 */
	public static void setBody(UUID caster, UUID bodyId) {
		if (caster == null || bodyId == null) {
			return;
		}
		synchronized (LOCK) {
			Entry entry = ENTRIES.get(caster);
			if (entry == null) {
				return;
			}
			entry.body = bodyId.toString();
		}
		flush();
	}

	/** 正常收尾（finish / discard / 进入失败回滚）后清记录。 */
	public static void done(UUID caster) {
		if (caster == null) {
			return;
		}
		synchronized (LOCK) {
			if (ENTRIES.remove(caster) == null) {
				return;
			}
		}
		flush();
	}

	/** 该玩家是否有未收尾的记录（用于阻止重复进入）。 */
	public static boolean isPrepared(UUID caster) {
		if (caster == null) {
			return false;
		}
		synchronized (LOCK) {
			Entry entry = ENTRIES.get(caster);
			return entry != null && "PREPARED".equals(entry.state);
		}
	}

	/**
	 * 上线恢复：把玩家从「崩在记忆里」的状态拉回来。
	 *
	 * @return true 表示确实执行过恢复
	 */
	public static boolean recover(ServerPlayerEntity player, MinecraftServer server) {
		if (player == null || server == null) {
			return false;
		}
		Entry entry;
		synchronized (LOCK) {
			entry = ENTRIES.get(player.getUuid());
		}
		if (entry == null || !"PREPARED".equals(entry.state)) {
			return false;
		}
		boolean stale = entry.at > 0 && System.currentTimeMillis() - entry.at > STALE_MS;
		ServerWorld back = worldOf(server, entry.dim);
		// 1) 删壳（先删壳再传送：玩家回到原位置会加载壳所在区块，删得更干净）
		try {
			removeBody(back, player, entry);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 恢复时删本体壳失败 caster={}", entry.caster, t);
		}
		// 2) 恢复进入前的隐身状态
		try {
			player.setInvisible(entry.wasInvisible);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 恢复隐身状态失败 caster={}", entry.caster, t);
		}
		// 3) 清掉带不出去的记忆副本（背包 + 光标 + 末影箱）
		try {
			CausalLedger.purgeMemoryCopies(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 恢复时清背包副本失败 caster={}", entry.caster, t);
		}
		try {
			Inventory ender = player.getEnderChestInventory();
			for (int i = 0; i < ender.size(); i++) {
				ItemStack stack = ender.getStack(i);
				if (!stack.isEmpty() && CausalLedger.isMemoryCopy(stack)) {
					ender.setStack(i, ItemStack.EMPTY);
				}
			}
			ender.markDirty();
		} catch (Throwable ignored) {
			// 末影箱未就绪时忽略
		}
		// 4) 传送回返回点（过期记录只删壳，不乱传送）
		if (!stale && back != null) {
			try {
				player.teleport(back, entry.x, entry.y, entry.z, entry.yaw, entry.pitch);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 恢复传送失败 caster={} dim={}",
						entry.caster, entry.dim, t);
			}
		}
		// 5) 标 RECOVERED 并落盘
		synchronized (LOCK) {
			entry.state = "RECOVERED";
			ENTRIES.remove(player.getUuid());
		}
		flush();
		try {
			player.sendMessage(Text.literal(stale
					? "§7你身上残留了一次很久以前的记忆入侵，已清理残壳与复制品"
					: "§7上次的记忆入侵没有正常结束，已把你送回原处并清掉复制品"), false);
		} catch (Throwable ignored) {
			// 消息失败不影响恢复结果
		}
		ExistenceOrNothingness.LOGGER.warn(
				"[记忆] 崩溃恢复完成 caster={} dim={} pos={},{},{} invisible={} body={} stale={}",
				entry.caster, entry.dim, entry.x, entry.y, entry.z, entry.wasInvisible, entry.body, stale);
		return true;
	}

	/** 按 bodyId / 目标 uuid 找本体壳并 discard；含强制加载与范围扫描两级兜底。 */
	private static void removeBody(ServerWorld back, ServerPlayerEntity player, Entry entry) {
		if (back == null) {
			return;
		}
		UUID bodyId = null;
		if (entry.body != null && !entry.body.isEmpty()) {
			try {
				bodyId = UUID.fromString(entry.body);
			} catch (RuntimeException ignored) {
				bodyId = null;
			}
		}
		Entity body = null;
		if (bodyId != null) {
			try {
				body = back.getEntity(bodyId);
			} catch (Throwable ignored) {
				body = null;
			}
		}
		if (body == null) {
			// 区块没加载：强制加载返回点所在区块后再查一次。
			try {
				int chunkX = MathHelper.floor(entry.x) >> 4;
				int chunkZ = MathHelper.floor(entry.z) >> 4;
				back.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 恢复时加载本体壳区块失败 caster={}", entry.caster, t);
			}
			if (bodyId != null) {
				try {
					body = back.getEntity(bodyId);
				} catch (Throwable ignored) {
					body = null;
				}
			}
		}
		if (body == null) {
			// 最后兜底：返回点周围找「本体壳 + 目标是自己」的实体（bodyId 丢失/重建过也能清）。
			try {
				double r = 96.0D;
				Box box = new Box(entry.x - r, entry.y - r, entry.z - r,
						entry.x + r, entry.y + r, entry.z + r);
				List<EchoEntity> found = back.getEntitiesByClass(EchoEntity.class, box,
						echo -> echo != null && echo.isMemoryBody()
								&& player.getUuid().equals(echo.getTargetUuid()));
				for (EchoEntity echo : found) {
					try {
						echo.discard();
					} catch (Throwable ignored) {
						// 单只失败继续
					}
				}
				if (found.isEmpty()) {
					ExistenceOrNothingness.LOGGER.warn(
							"[记忆] 恢复时未找到本体壳（可能已被清理）bodyId={} caster={}", entry.body, entry.caster);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 恢复时范围扫描本体壳失败 caster={}", entry.caster, t);
			}
			return;
		}
		try {
			if (body instanceof EchoEntity echo) {
				echo.setMemoryBody(false);
			}
		} catch (Throwable ignored) {
			// 清标记失败也要继续 discard
		}
		try {
			body.discard();
		} catch (Throwable t) {
			try {
				body.remove(Entity.RemovalReason.DISCARDED);
			} catch (Throwable ignored) {
				ExistenceOrNothingness.LOGGER.warn("[记忆] 恢复时本体壳删除失败 bodyId={}", entry.body);
			}
		}
	}

	private static ServerWorld worldOf(MinecraftServer server, String dim) {
		try {
			Identifier id = new Identifier(dim == null ? "" : dim);
			ServerWorld world = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, id));
			return world == null ? server.getOverworld() : world;
		} catch (Throwable ignored) {
			return server.getOverworld();
		}
	}

	/** 落盘：只写 PREPARED 的记录；tmp + fsync + 原子替换。 */
	private static void flush() {
		Path target = file;
		if (target == null) {
			return;
		}
		List<Entry> snapshot = new ArrayList<>();
		synchronized (LOCK) {
			for (Entry entry : ENTRIES.values()) {
				if ("PREPARED".equals(entry.state)) {
					snapshot.add(entry);
				}
			}
		}
		JsonObject root = new JsonObject();
		JsonArray array = new JsonArray();
		for (Entry entry : snapshot) {
			JsonObject one = new JsonObject();
			one.addProperty("caster", entry.caster);
			one.addProperty("target", entry.target);
			one.addProperty("dim", entry.dim);
			one.addProperty("x", entry.x);
			one.addProperty("y", entry.y);
			one.addProperty("z", entry.z);
			one.addProperty("yaw", entry.yaw);
			one.addProperty("pitch", entry.pitch);
			one.addProperty("wasInvisible", entry.wasInvisible);
			one.addProperty("body", entry.body);
			one.addProperty("state", entry.state);
			one.addProperty("at", entry.at);
			array.add(one);
		}
		root.add("sessions", array);
		byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
		Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
		try {
			Files.createDirectories(target.getParent());
			try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE,
					StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
				channel.write(ByteBuffer.wrap(bytes));
				// fsync：崩服时也要保证「已进入」这条记录真的在盘上。
				channel.force(true);
			}
			try {
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING,
						StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException atomicFailed) {
				Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[记忆] 会话日志写入失败（本次入侵仍可进行，崩服恢复可能失效）", t);
		}
	}

	private static String str(JsonObject json, String key) {
		return str(json, key, "");
	}

	private static String str(JsonObject json, String key, String fallback) {
		try {
			return json.has(key) && json.get(key).isJsonPrimitive()
					? json.get(key).getAsString() : fallback;
		} catch (RuntimeException ignored) {
			return fallback;
		}
	}

	private static double num(JsonObject json, String key) {
		try {
			return json.has(key) ? json.get(key).getAsDouble() : 0.0D;
		} catch (RuntimeException ignored) {
			return 0.0D;
		}
	}

	private static boolean bool(JsonObject json, String key) {
		try {
			return json.has(key) && json.get(key).getAsBoolean();
		} catch (RuntimeException ignored) {
			return false;
		}
	}
}
