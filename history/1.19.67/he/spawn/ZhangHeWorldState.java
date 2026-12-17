package he.spawn;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 学校 ↔ 张和 ↔ 鬼相 的存档级状态。
 *
 * <p>只做一件事：保证每个学校只 roll 一次、张和只死一次、鬼相只从张和尸体位置出一次。
 * 旧存档已经生成过的学校不补；需要手动 {@code /changhe zhanghe spawn <x> <y> <z>}。
 *
 * <p>存世界存档根目录的 {@code eon_zhanghe_schools.json}，随服务器启停读写。
 *
 * @author 长河
 * @license MIT
 */
public final class ZhangHeWorldState {

	private static final String FILE_NAME = "eon_zhanghe_schools.json";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static final Map<String, SchoolEntry> SCHOOLS = new LinkedHashMap<>();
	private static Path file;

	private ZhangHeWorldState() {
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTING.register(ZhangHeWorldState::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
	}

	public static String key(ServerWorld world, BlockPos pos) {
		return world.getRegistryKey().getValue() + "@" + pos.asLong();
	}

	public static SchoolEntry getOrCreate(ServerWorld world, BlockPos schoolPos) {
		String key = key(world, schoolPos);
		SchoolEntry entry = SCHOOLS.computeIfAbsent(key, ignored -> new SchoolEntry());
		entry.key = key;
		entry.dimension = world.getRegistryKey().getValue().toString();
		entry.schoolPos = schoolPos.toImmutable();
		return entry;
	}

	public static SchoolEntry find(ServerWorld world, BlockPos schoolPos) {
		return SCHOOLS.get(key(world, schoolPos));
	}

	public static SchoolEntry findByZhangHeUuid(UUID uuid) {
		if (uuid == null) {
			return null;
		}
		String value = uuid.toString();
		for (SchoolEntry entry : SCHOOLS.values()) {
			if (value.equals(entry.zhangHeUuid)) {
				return entry;
			}
		}
		return null;
	}

	public static void markZhangHeSpawned(ServerWorld world, BlockPos schoolPos, UUID uuid, BlockPos pos) {
		SchoolEntry entry = getOrCreate(world, schoolPos);
		entry.zhangHeSpawned = true;
		entry.zhangHeUuid = uuid == null ? "" : uuid.toString();
		entry.zhangHePos = pos == null ? null : pos.toImmutable();
		save();
	}

	public static void markZhangHeDead(ServerWorld world, BlockPos schoolPos, UUID uuid, BlockPos pos) {
		SchoolEntry entry = getOrCreate(world, schoolPos);
		entry.zhangHeDead = true;
		entry.zhangHeUuid = uuid == null ? "" : uuid.toString();
		entry.zhangHePos = pos == null ? null : pos.toImmutable();
		save();
	}

	public static void markGhostSpawned(ServerWorld world, BlockPos schoolPos, UUID uuid, BlockPos pos) {
		SchoolEntry entry = getOrCreate(world, schoolPos);
		entry.ghostAlive = true;
		entry.ghostCaptured = false;
		entry.ghostUuid = uuid == null ? "" : uuid.toString();
		entry.ghostPos = pos == null ? null : pos.toImmutable();
		save();
	}

	public static void markGhostGone(ServerWorld world, BlockPos schoolPos) {
		markGhostGone(world, schoolPos, false);
	}

	public static void markGhostGone(ServerWorld world, BlockPos schoolPos, boolean captured) {
		SchoolEntry entry = find(world, schoolPos);
		if (entry == null) {
			return;
		}
		entry.ghostAlive = false;
		entry.ghostCaptured = captured;
		save();
	}

	public static void reset(ServerWorld world, BlockPos schoolPos) {
		SCHOOLS.remove(key(world, schoolPos));
		save();
	}

	public static int count() {
		return SCHOOLS.size();
	}

	/** 仅开发期自测用：确认 SERVER_STARTING 是否真的把 file 初始化了。 */
	public static Path debugFile() {
		return file;
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer server) {
		SCHOOLS.clear();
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
				JsonObject obj = root.getAsJsonObject();
				if (!obj.has("schools") || !obj.get("schools").isJsonArray()) {
					return;
				}
				JsonArray array = obj.getAsJsonArray("schools");
				for (JsonElement element : array) {
					if (element == null || !element.isJsonObject()) {
						continue;
					}
					SchoolEntry entry = SchoolEntry.fromJson(element.getAsJsonObject());
					if (entry.key != null && !entry.key.isBlank()) {
						SCHOOLS.put(entry.key, entry);
					}
				}
			}
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 张和学校状态载入：{} 所学校", ExistenceOrNothingness.MOD_ID, SCHOOLS.size());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 张和学校状态载入失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void save() {
		if (file == null) {
			return;
		}
		try {
			JsonObject root = new JsonObject();
			JsonArray array = new JsonArray();
			for (SchoolEntry entry : SCHOOLS.values()) {
				array.add(entry.toJson());
			}
			root.add("schools", array);
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(root, writer);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 张和学校状态保存失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static final class SchoolEntry {
		public String key = "";
		public String dimension = "";
		public BlockPos schoolPos;
		public boolean zhangHeSpawned;
		public boolean zhangHeDead;
		public String zhangHeUuid = "";
		public BlockPos zhangHePos;
		public boolean ghostAlive;
		public boolean ghostCaptured;
		public String ghostUuid = "";
		public BlockPos ghostPos;

		private JsonObject toJson() {
			JsonObject obj = new JsonObject();
			obj.addProperty("key", this.key);
			obj.addProperty("dimension", this.dimension);
			putPos(obj, "school", this.schoolPos);
			obj.addProperty("zhangHeSpawned", this.zhangHeSpawned);
			obj.addProperty("zhangHeDead", this.zhangHeDead);
			obj.addProperty("zhangHeUuid", this.zhangHeUuid == null ? "" : this.zhangHeUuid);
			putPos(obj, "zhangHe", this.zhangHePos);
			obj.addProperty("ghostAlive", this.ghostAlive);
			obj.addProperty("ghostCaptured", this.ghostCaptured);
			obj.addProperty("ghostUuid", this.ghostUuid == null ? "" : this.ghostUuid);
			putPos(obj, "ghost", this.ghostPos);
			return obj;
		}

		private static SchoolEntry fromJson(JsonObject obj) {
			SchoolEntry entry = new SchoolEntry();
			entry.key = getString(obj, "key");
			entry.dimension = getString(obj, "dimension");
			entry.schoolPos = getPos(obj, "school");
			entry.zhangHeSpawned = getBoolean(obj, "zhangHeSpawned");
			entry.zhangHeDead = getBoolean(obj, "zhangHeDead");
			entry.zhangHeUuid = getString(obj, "zhangHeUuid");
			entry.zhangHePos = getPos(obj, "zhangHe");
			entry.ghostAlive = getBoolean(obj, "ghostAlive");
			entry.ghostCaptured = getBoolean(obj, "ghostCaptured");
			entry.ghostUuid = getString(obj, "ghostUuid");
			entry.ghostPos = getPos(obj, "ghost");
			return entry;
		}

		private static void putPos(JsonObject obj, String prefix, BlockPos pos) {
			if (pos == null) {
				return;
			}
			obj.addProperty(prefix + "X", pos.getX());
			obj.addProperty(prefix + "Y", pos.getY());
			obj.addProperty(prefix + "Z", pos.getZ());
		}

		private static BlockPos getPos(JsonObject obj, String prefix) {
			String x = prefix + "X";
			String y = prefix + "Y";
			String z = prefix + "Z";
			if (!obj.has(x) || !obj.has(y) || !obj.has(z)) {
				return null;
			}
			return new BlockPos(obj.get(x).getAsInt(), obj.get(y).getAsInt(), obj.get(z).getAsInt());
		}

		private static String getString(JsonObject obj, String name) {
			return obj.has(name) ? obj.get(name).getAsString() : "";
		}

		private static boolean getBoolean(JsonObject obj, String name) {
			return obj.has(name) && obj.get(name).getAsBoolean();
		}
	}
}
