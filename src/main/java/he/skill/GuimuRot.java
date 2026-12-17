package he.skill;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.xie.smfs.effect.SpiritAttributes;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.world.World;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * 鬼母 J「腐朽之拥」的<b>腐朽层</b>。
 *
 * <p>设计口径（v1.7 §四）：每命中一层，目标最大灵异强度 -5% / -10% / -15%，
 * 最多 {@value #MAX_STACKS} 层，层间叠加（合计 -30%）；{@value #ROT_SECONDS} 秒后脱落。
 *
 * <ul>
 *   <li><b>对鬼</b>：直接改写 {@code setMaxSpiritualStrength}。基准值取第一层落下时的最大值，
 *       之后按「基准 × (1 - 累计比例)」重算，不做层层叠乘。到期还原基准值。</li>
 *   <li><b>对玩家</b>：只挂 {@code SpiritAttributes.MAX_SPIRIT} 上的乘法修饰符
 *       （{@code MULTIPLY_TOTAL}），不动本体写在属性 NBT 里的基准值；
 *       修饰符本身不落 NBT，重启即消失，不会留下永久减益。</li>
 * </ul>
 *
 * <p>鬼的最大值是<b>存档数据</b>，所以「削下去但没还原」会变成永久减益。为此：
 * 生效中的鬼状态写进存档根目录 {@code eon_guimu_rot.json}，服务器启动时读回来
 * 继续等还原；到期而目标未加载时状态不丢弃，每秒重试，直到把基准值还回去为止。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuRot {

	/** 最多几层腐朽（设计 §四：3 层）。 */
	public static final int MAX_STACKS = 3;

	/** 每层削减的比例：第 1 / 2 / 3 层。 */
	private static final float[] STACK_PENALTY = {0.05f, 0.10f, 0.15f};

	/** 腐朽层持续秒数。 */
	public static final int ROT_SECONDS = 10;

	/** 每秒 tick 数。 */
	private static final int TICKS_PER_SECOND = 20;

	/** 腐朽层持续 tick 数。 */
	private static final int ROT_TICKS = ROT_SECONDS * TICKS_PER_SECOND;

	/** 玩家侧修饰符名字（调试用）。 */
	private static final String MODIFIER_NAME = "guimu_rot";

	/** 存档文件名。 */
	private static final String FILE_NAME = "eon_guimu_rot.json";

	/** 存档字段名。 */
	private static final String KEY_ENTRIES = "entries";
	private static final String FIELD_ID = "id";
	private static final String FIELD_WORLD = "world";
	private static final String FIELD_BASE_MAX = "baseMax";

	/** 玩家侧固定 UUID（只用于精确移除自己的修饰符）。 */
	private static final UUID MODIFIER_ID =
			UUID.nameUUIDFromBytes("eon_guimu_rot".getBytes(StandardCharsets.UTF_8));

	/** 目标 UUID → 腐朽状态。 */
	private static final Map<UUID, State> STATES = new HashMap<>();

	private static MinecraftServer server;
	private static Path file;
	private static boolean loaded;

	private GuimuRot() {
	}

	/**
	 * 一条腐朽记录。
	 *
	 * @param worldKey 目标所在维度
	 * @param id       目标 UUID
	 * @param baseMax  第一层落下时的基准最大灵异强度（对鬼有效）
	 * @param stacks   层数
	 * @param until    到期时刻（服务端 tick）
	 * @param ghost    是否是鬼（只有鬼的状态需要存档）
	 */
	private record State(String worldKey, UUID id, int baseMax, int stacks, long until, boolean ghost) {
	}

	/** 注册生命周期：启动读档、停服存档、实体加载时补还原。 */
	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(GuimuRot::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(stopping -> save());
		ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
			if (!(entity instanceof GhostEntity ghost)) {
				return;
			}
			State state = STATES.get(ghost.getUuid());
			if (state == null) {
				return;
			}
			if (server != null && server.getTicks() >= state.until()) {
				restoreAndDrop(state);
			}
		});
	}

	/**
	 * 给目标叠一层腐朽。
	 *
	 * @return 叠完之后的层数（1..3）；目标为 null 返回 0
	 */
	public static int apply(LivingEntity target) {
		if (target == null) {
			return 0;
		}
		long now = now(target);
		State old = STATES.get(target.getUuid());
		int baseMax;
		int stacks;
		if (old == null || now >= old.until()) {
			baseMax = baseMaxOf(target);
			stacks = 1;
		} else {
			baseMax = old.baseMax();
			stacks = Math.min(MAX_STACKS, old.stacks() + 1);
		}
		boolean ghost = target instanceof GhostEntity;
		State state = new State(worldKeyOf(target), target.getUuid(), baseMax, stacks, now + ROT_TICKS, ghost);
		STATES.put(target.getUuid(), state);
		if (ghost) {
			save();
		}
		applyToTarget(target, baseMax, stacks);
		ExistenceOrNothingness.LOGGER.debug("[{}] 腐朽层 {} → {} 层（最大灵异强度 -{}%）",
				ExistenceOrNothingness.MOD_ID, target.getName().getString(), stacks,
				Math.round(cumulative(stacks) * 100f));
		return stacks;
	}

	/** 当前层数；没有或已到期返回 0。 */
	public static int stacks(LivingEntity target) {
		if (target == null) {
			return 0;
		}
		State state = STATES.get(target.getUuid());
		if (state == null) {
			return 0;
		}
		if (now(target) >= state.until()) {
			restoreAndDrop(state);
			return 0;
		}
		return state.stacks();
	}

	/** 目标当前灵异强度是否已低于最大值的比例门槛（成灰判定用）。 */
	public static boolean belowRatio(LivingEntity target, float ratio) {
		if (target instanceof GhostEntity ghost) {
			int max = Math.max(1, ghost.getMaxSpiritualStrength());
			return ghost.getSpiritualStrength() < max * ratio;
		}
		if (target instanceof PlayerEntity player) {
			try {
				float cur = com.xie.smfs.common.events.PlayerEvents.getCurrentSpirit(player);
				float max = Math.max(1.0F, com.xie.smfs.common.events.PlayerEvents.getMaxSpirit(player));
				return cur < max * ratio;
			} catch (Throwable t) {
				return false;
			}
		}
		return false;
	}

	/** 每秒推进：到期的收回，未加载的留到下次重试。 */
	public static void tick(MinecraftServer current) {
		if (current == null || STATES.isEmpty()) {
			return;
		}
		long now = current.getTicks();
		Iterator<State> iterator = STATES.values().iterator();
		while (iterator.hasNext()) {
			State state = iterator.next();
			if (now < state.until()) {
				continue;
			}
			if (restore(state)) {
				iterator.remove();
				save();
			}
		}
	}

	/** 目标死亡 / 退出时立刻收回。 */
	public static void release(LivingEntity target) {
		if (target == null) {
			return;
		}
		State state = STATES.get(target.getUuid());
		if (state != null) {
			restoreAndDrop(state);
		}
	}

	/** 停服前清空（先还原再清）。 */
	public static void clearAll() {
		if (STATES.isEmpty()) {
			return;
		}
		for (State state : STATES.values()) {
			restore(state);
		}
		STATES.clear();
		save();
	}

	// ------------------------------------------------------------------
	// 内部
	// ------------------------------------------------------------------

	/** 累计削减比例：0.05 / 0.15 / 0.30。 */
	private static float cumulative(int stacks) {
		float sum = 0f;
		for (int i = 0; i < Math.min(stacks, MAX_STACKS); i++) {
			sum += STACK_PENALTY[i];
		}
		return sum;
	}

	/** 目标的最大灵异强度基准值：鬼读自身，玩家读面板最大灵异强度。 */
	private static int baseMaxOf(LivingEntity target) {
		if (target instanceof GhostEntity ghost) {
			return Math.max(1, ghost.getMaxSpiritualStrength());
		}
		if (target instanceof PlayerEntity player) {
			try {
				return Math.max(1, Math.round(com.xie.smfs.common.events.PlayerEvents.getMaxSpirit(player)));
			} catch (Throwable t) {
				return 1;
			}
		}
		return 1;
	}

	/** 落到目标身上：鬼改最大值，玩家挂修饰符。 */
	private static void applyToTarget(LivingEntity target, int baseMax, int stacks) {
		float penalty = cumulative(stacks);
		if (target instanceof GhostEntity ghost) {
			int newMax = Math.max(1, Math.round(baseMax * (1f - penalty)));
			try {
				ghost.setMaxSpiritualStrength(newMax);
				if (ghost.getSpiritualStrength() > newMax) {
					ghost.setSpiritualStrength(newMax);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 腐朽层写入鬼最大灵异强度失败：{}",
						ExistenceOrNothingness.MOD_ID, ghost.getName().getString(), t);
			}
			return;
		}
		if (target instanceof PlayerEntity player) {
			applyPlayerPenalty(player, penalty);
		}
	}

	/** 玩家侧：挂一个按累计比例缩放的乘法修饰符。 */
	private static void applyPlayerPenalty(PlayerEntity player, float penalty) {
		try {
			EntityAttributeInstance instance = player.getAttributeInstance(SpiritAttributes.MAX_SPIRIT);
			if (instance == null) {
				return;
			}
			instance.removeModifier(MODIFIER_ID);
			if (penalty <= 0f) {
				return;
			}
			instance.addTemporaryModifier(new EntityAttributeModifier(
					MODIFIER_ID, MODIFIER_NAME, -penalty,
					EntityAttributeModifier.Operation.MULTIPLY_TOTAL));
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 腐朽层写入玩家最大灵异强度失败：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
		}
	}

	/** 尝试还原一条记录；成功返回 true。 */
	private static boolean restore(State state) {
		try {
			if (state.ghost()) {
				ServerWorld world = worldOf(state.worldKey());
				if (world == null) {
					// 维度已不存在（存档换过 mod 配置）：只能放弃，仍然把记录删掉
					return true;
				}
				Entity entity = world.getEntity(state.id());
				if (entity == null) {
					// 目标没加载：保留记录，下次再试
					return false;
				}
				if (entity instanceof GhostEntity ghost) {
					ghost.setMaxSpiritualStrength(Math.max(1, state.baseMax()));
					if (ghost.getSpiritualStrength() > ghost.getMaxSpiritualStrength()) {
						ghost.setSpiritualStrength(ghost.getMaxSpiritualStrength());
					}
				}
				return true;
			}
			PlayerEntity player = playerOf(state.id());
			if (player != null) {
				EntityAttributeInstance instance = player.getAttributeInstance(SpiritAttributes.MAX_SPIRIT);
				if (instance != null) {
					instance.removeModifier(MODIFIER_ID);
				}
			}
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 腐朽层还原异常（{}）",
					ExistenceOrNothingness.MOD_ID, state.id(), t);
			return true;
		}
	}

	private static void restoreAndDrop(State state) {
		if (restore(state)) {
			STATES.remove(state.id());
			if (state.ghost()) {
				save();
			}
		}
	}

	private static ServerWorld worldOf(String worldKey) {
		if (server == null || worldKey == null) {
			return null;
		}
		// 不重建 RegistryKey（版本间常量名有差异），直接在世界列表里按 id 字符串比一遍
		for (ServerWorld world : server.getWorlds()) {
			try {
				if (worldKey.equals(world.getRegistryKey().getValue().toString())) {
					return world;
				}
			} catch (Throwable ignored) {
				// 单个维度读取失败不影响其它维度
			}
		}
		return null;
	}

	private static PlayerEntity playerOf(UUID id) {
		if (server == null) {
			return null;
		}
		return server.getPlayerManager().getPlayer(id);
	}

	private static String worldKeyOf(LivingEntity target) {
		try {
			return target.getWorld().getRegistryKey().getValue().toString();
		} catch (Throwable t) {
			return "minecraft:overworld";
		}
	}

	/** 统一时基：优先服务端 tick。 */
	private static long now(LivingEntity target) {
		MinecraftServer current = target.getServer();
		if (current != null) {
			server = current;
			return current.getTicks();
		}
		return target.getWorld().getTime();
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer current) {
		server = current;
		file = current.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		STATES.clear();
		try {
			JsonObject obj = JsonFiles.readOrNull(file);
			if (obj != null && obj.has(KEY_ENTRIES) && obj.get(KEY_ENTRIES).isJsonArray()) {
				JsonArray array = obj.getAsJsonArray(KEY_ENTRIES);
				for (JsonElement element : array) {
					try {
						if (!element.isJsonObject()) {
							continue;
						}
						JsonObject entry = element.getAsJsonObject();
						UUID id = UUID.fromString(entry.get(FIELD_ID).getAsString());
						String worldKey = entry.get(FIELD_WORLD).getAsString();
						int baseMax = entry.get(FIELD_BASE_MAX).getAsInt();
						// 重启后服务端 tick 归零：直接标成已到期，交给 tick() 逐个还原
						STATES.put(id, new State(worldKey, id, baseMax, 0, 0L, true));
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过
					}
				}
			}
			loaded = true;
		} catch (Throwable t) {
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 腐朽层存档载入失败，本次不覆盖",
					ExistenceOrNothingness.MOD_ID, t);
		}
		if (loaded && !STATES.isEmpty()) {
			ExistenceOrNothingness.LOGGER.info("[{}] 腐朽层：上局留下 {} 条未还原记录，开始补还原",
					ExistenceOrNothingness.MOD_ID, STATES.size());
		}
	}

	private static void save() {
		if (file == null || !loaded) {
			return;
		}
		try {
			JsonObject obj = new JsonObject();
			JsonArray array = new JsonArray();
			for (State state : STATES.values()) {
				if (!state.ghost()) {
					continue;
				}
				JsonObject entry = new JsonObject();
				entry.addProperty(FIELD_ID, state.id().toString());
				entry.addProperty(FIELD_WORLD, state.worldKey());
				entry.addProperty(FIELD_BASE_MAX, state.baseMax());
				array.add(entry);
			}
			obj.add(KEY_ENTRIES, array);
			JsonFiles.writeAtomic(file, obj);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 腐朽层存档保存失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}