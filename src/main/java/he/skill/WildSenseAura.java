package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.bell.BellMode;
import he.bell.BellSenses;
import he.compat.SmfsbudingInheritCompat;
import he.entity.WushiGhostEntity;
import he.entity.WuwenGhostEntity;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 野生无视鬼 / 无闻鬼的「感官侵蚀」光环。
 *
 * <h2>规则</h2>
 * <ul>
 *   <li>32 格内的野生鬼每秒侵蚀一次；</li>
 *   <li>继承了无视 / 无闻的鬼（神秘复苏补丁）同样算来源，范围取它自己的鬼域半径
 *       （至少 32 格，本体鬼域常见 48 / 64）；</li>
 *   <li>第一次接触立刻 1 级，之后每 <b>20 秒 +1 级</b>，<b>3 分钟正好 10 级</b>；</li>
 *   <li>玩家离开 30 秒后侵蚀等级清零，眼睛 / 耳朵的 buff 会自然过期；</li>
 *   <li>已经驾驭同种鬼的玩家、旁观、被沉寂或被钉死的鬼不算；</li>
 *   <li><b>创造模式照样算</b>：验收时在创造里召唤鬼必须能看见效果，
 *       只有旁观被排除。</li>
 * </ul>
 *
 * <h2>为什么不直接写 buff</h2>
 * 本模组的被动副作用、鬼域技能和这里的侵蚀共用同一条 {@code wushi_blindness} /
 * {@code wuwen_deafness}。这里把「侵蚀等级」作为第三个来源，由
 * {@link WushiSkillController} / {@link WuwenSkillController} 和被动一起取最高值，
 * 避免每秒互相覆盖导致画面 / 音量闪烁。继承来的宿主走的也是这一条。
 *
 * <h2>性能</h2>
 * 每秒一次；每个玩家两次 32 格实体查询，不做 0 tick 记录。
 *
 * @author 长河
 * @license MIT
 */
public final class WildSenseAura {

	/** 侵蚀半径，和无视 / 无闻鬼域一致。 */
	public static final double RADIUS = 32.0;

	/**
	 * 查询半径。
	 *
	 * <p>继承来的宿主用的是它<b>自己的</b>鬼域半径（本体一般是 32 / 48 / 64），
	 * 所以一次查大一点，再按每只鬼自己的域半径单独判距离。
	 */
	private static final double QUERY_RADIUS = 64.0;

	/** 每秒结算一次。 */
	private static final int TICK_INTERVAL = 20;

	/** 每 20 秒 +1 级：1 级起步，9 次提升正好 3 分钟到 10 级。 */
	private static final int ESCALATE_TICKS = 400;

	/** 离开 30 秒后清零；buff 本身 5 秒自然过期。 */
	private static final int FORGET_TICKS = 600;

	/** 供技能控制器判断「当前还在侵蚀中」的窗口（略大于 1 秒）。 */
	private static final int EXPOSED_TICKS = 40;

	private static final int MAX_LEVEL = SenseState.MAX_LEVEL;

	private static final Map<UUID, Exposure> VISION = new HashMap<>();
	private static final Map<UUID, Exposure> HEARING = new HashMap<>();

	private WildSenseAura() {
	}

	public static void init() {
		ServerTickEvents.END_WORLD_TICK.register(WildSenseAura::onWorldTick);
		// 单个 JVM 里切换存档 / 重开服务器时，旧世界的 tick 时间不能带进新世界
		ServerLifecycleEvents.SERVER_STARTED.register(server -> clearAll());
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> clearAll());
		ExistenceOrNothingness.LOGGER.info("[{}] 野生鬼感官侵蚀已挂载（3 分钟到 10 级）",
				ExistenceOrNothingness.MOD_ID);
	}

	private static void clearAll() {
		VISION.clear();
		HEARING.clear();
	}

	// ------------------------------------------------------------------
	// 每秒结算
	// ------------------------------------------------------------------

	private static void onWorldTick(ServerWorld world) {
		if (world.getTime() % TICK_INTERVAL != 0L) {
			return;
		}
		var players = world.getPlayers();
		if (players.isEmpty()) {
			return;
		}
		long now = world.getTime();
		for (ServerPlayerEntity player : players) {
			try {
				tickPlayer(world, player, now);
			} catch (Throwable t) {
				// 单个玩家出错不能影响其他人
				ExistenceOrNothingness.LOGGER.warn("[{}] 感官侵蚀 tick 异常: {}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
			}
		}
	}

	private static void tickPlayer(ServerWorld world, ServerPlayerEntity player, long now) {
		// 只排除旁观：旁观者的客户端根本不该被黑幕 / 静音接管。
		// 创造模式**要**吃侵蚀 —— 以前这里把创造一并排除，作者在创造里
		// /summon 一只无视 / 无闻站进鬼域，屏幕和音量永远没反应，
		// 表现就是「鬼不给失明了 / 断听失效了」。而鬼域技能（失明 / 断听）
		// 本来就照打创造玩家，两条来源现在口径一致。
		// 神域白名单庇护：白名单玩家在神域内整条跳过野生/继承鬼实体的感官光环。
		boolean normal = !player.isSpectator()
				&& !he.god.domain.DomainServer.isSanctuaryPlayer(player);
		SenseSources sources = normal ? findSources(world, player) : SenseSources.NONE;

		boolean vision = normal
				&& sources.vision()
				&& !isTamer(player, ExistenceOrNothingness.WUSHI_GHOST)
				&& !BellSenses.isSenseOverridden(player, BellMode.VISION);
		boolean hearing = normal
				&& sources.hearing()
				&& !isTamer(player, ExistenceOrNothingness.WUWEN_GHOST)
				&& !BellSenses.isSenseOverridden(player, BellMode.HEARING);

		tickOne(player, VISION, vision, now, true);
		tickOne(player, HEARING, hearing, now, false);
	}

	private static void tickOne(ServerPlayerEntity player, Map<UUID, Exposure> map,
								boolean active, long now, boolean vision) {
		UUID id = player.getUuid();
		RegistryKey<World> dimension = player.getWorld().getRegistryKey();
		Exposure exposure = map.get(id);

		if (exposure != null && exposure.dimension != null
				&& !exposure.dimension.equals(dimension)) {
			// 换维度后旧世界的 tick 时间没有意义：直接重新从 1 级开始
			exposure.level = 0;
			exposure.nextEscalate = 0L;
			exposure.lastSeen = now;
			exposure.dimension = dimension;
		}

		if (!active) {
			// 离开后不清 buff：让它自然过期；等级保留 30 秒，方便玩家回头继续
			if (exposure != null && now - exposure.lastSeen > FORGET_TICKS) {
				exposure.level = 0;
				exposure.nextEscalate = 0L;
			}
			return;
		}

		if (exposure == null) {
			exposure = new Exposure();
			exposure.level = 1;
			exposure.nextEscalate = now + ESCALATE_TICKS;
			exposure.lastSeen = now;
			exposure.dimension = dimension;
			map.put(id, exposure);
			notifyStart(player, vision);
		} else {
			if (exposure.level <= 0) {
				exposure.level = 1;
				exposure.nextEscalate = now + ESCALATE_TICKS;
				notifyStart(player, vision);
			} else if (exposure.level < MAX_LEVEL && now >= exposure.nextEscalate) {
				exposure.level = Math.min(MAX_LEVEL, exposure.level + 1);
				exposure.nextEscalate = now + ESCALATE_TICKS;
				if (exposure.level >= MAX_LEVEL) {
					notifyMax(player, vision);
				}
			}
			exposure.lastSeen = now;
			exposure.dimension = dimension;
		}

		apply(player, exposure.level, vision);
	}

	/**
	 * 写侵蚀等级。
	 *
	 * <p>取「当前 buff 等级」和「侵蚀等级」的较大值：不能把别的来源
	 * （被动、鬼域技能、铃的强制丧失）已经压到更高等级的 buff 降下来。
	 */
	private static void apply(ServerPlayerEntity player, int level, boolean vision) {
		if (level <= 0) {
			return;
		}
		// 野生 / 继承鬼实体只登记自己的来源键，绝不拿 current 硬压别人；
		// 与驾驭物被动、鬼域技能、仪式、神域按最高等级仲裁。
		if (vision) {
			SenseState.applyVisionSource(player, SenseState.SOURCE_WUSHI_WILD, level, true);
		} else {
			SenseState.applyHearingSource(player, SenseState.SOURCE_WUWEN_WILD, level, true);
		}
	}

	// ------------------------------------------------------------------
	// 查询（技能控制器共用）
	// ------------------------------------------------------------------

	/** 当前仍在侵蚀中的视力等级；0 = 没被野生无视鬼影响。 */
	public static int visionLevel(PlayerEntity player) {
		return level(VISION, player);
	}

	/** 当前仍在侵蚀中的听力等级；0 = 没被野生无闻鬼影响。 */
	public static int hearingLevel(PlayerEntity player) {
		return level(HEARING, player);
	}

	private static int level(Map<UUID, Exposure> map, PlayerEntity player) {
		if (player == null) {
			return 0;
		}
		Exposure exposure = map.get(player.getUuid());
		if (exposure == null || exposure.level <= 0) {
			return 0;
		}
		if (exposure.dimension != null
				&& !exposure.dimension.equals(player.getWorld().getRegistryKey())) {
			return 0;
		}
		long now = player.getWorld().getTime();
		return now - exposure.lastSeen <= EXPOSED_TICKS ? exposure.level : 0;
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/**
	 * 找玩家附近的「感官源」。
	 *
	 * <p>两类：
	 * <ul>
	 *   <li>本模组自己的野生鬼实体（{@code WushiGhostEntity} / {@code WuwenGhostEntity}）；</li>
	 *   <li><b>继承了无视 / 无闻的宿主</b>——神秘复苏补丁把继承来的类型记在
	 *       {@code GhostEntity} 的 ledger 里，这里靠
	 *       {@link SmfsbudingInheritCompat#carries} 认出来。
	 *       不认的话，基础鬼继承了无视/无闻只会涨数值，玩家站在它的鬼域里
	 *       却既不瞎也不聋。</li>
	 * </ul>
	 *
	 * <p>距离按每只鬼自己的鬼域半径判：野生鬼是 32，继承宿主可能是 48 / 64。
	 * 被沉寂 / 被钉死的鬼不算（和以前一样）。
	 */
	private static SenseSources findSources(ServerWorld world, ServerPlayerEntity player) {
		boolean vision = false;
		boolean hearing = false;
		Box box = player.getBoundingBox().expand(QUERY_RADIUS);
		List<GhostEntity> ghosts = world.getEntitiesByClass(GhostEntity.class, box,
				g -> g != null && g.isAlive() && !g.isSuppressed() && !g.isDeadlocked());
		for (GhostEntity ghost : ghosts) {
			double reach = reachOf(ghost);
			if (ghost.squaredDistanceTo(player) > reach * reach) {
				continue;
			}
			if (!vision && isVisionSource(ghost)) {
				vision = true;
			}
			if (!hearing && isHearingSource(ghost)) {
				hearing = true;
			}
			if (vision && hearing) {
				break;
			}
		}
		return new SenseSources(vision, hearing);
	}

	private static boolean isVisionSource(GhostEntity ghost) {
		return ghost instanceof WushiGhostEntity
				|| isInheritedSource(ghost, ExistenceOrNothingness.WUSHI_GHOST);
	}

	private static boolean isHearingSource(GhostEntity ghost) {
		return ghost instanceof WuwenGhostEntity
				|| isInheritedSource(ghost, ExistenceOrNothingness.WUWEN_GHOST);
	}

	/**
	 * 继承来的无视 / 无闻：只有宿主自己开着鬼域才算数。
	 *
	 * <p>补丁在继承时会把鬼域合并进宿主（至少 2 层 / 32 格），所以正常情况下
	 * 这里都是 true；被收起的域不该继续侵蚀玩家。
	 */
	private static boolean isInheritedSource(GhostEntity ghost, String type) {
		return ghost.hasGhostDomain()
				&& ghost.isGhostDomainEnabled()
				&& SmfsbudingInheritCompat.carries(ghost, type);
	}

	/** 这只鬼的「域」能覆盖多远；野生鬼就是 32，宿主取它自己的鬼域半径。 */
	private static double reachOf(GhostEntity ghost) {
		double radius = ghost.getGhostDomainRadius();
		if (radius <= 0.0) {
			return RADIUS;
		}
		return Math.max(RADIUS, Math.min(QUERY_RADIUS, radius));
	}

	/** 一次查询的结果，避免同一秒里查两遍实体。 */
	private record SenseSources(boolean vision, boolean hearing) {
		private static final SenseSources NONE = new SenseSources(false, false);
	}

	private static boolean isTamer(PlayerEntity player, String type) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, type);
		} catch (Throwable t) {
			return false;
		}
	}

	private static void notifyStart(ServerPlayerEntity player, boolean vision) {
		player.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID
								+ (vision ? ".aura.blind" : ".aura.deaf"))
				.formatted(Formatting.DARK_PURPLE), true);
	}

	private static void notifyMax(ServerPlayerEntity player, boolean vision) {
		player.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID
								+ (vision ? ".aura.blind_max" : ".aura.deaf_max"))
				.formatted(Formatting.DARK_RED), true);
	}

	/** 调试用：当前侵蚀等级。 */
	public static String describe(PlayerEntity player) {
		if (player == null) {
			return "（无玩家）";
		}
		return String.format("视力侵蚀=%d 听力侵蚀=%d（半径 %.0f 格，20 秒 +1 级）",
				visionLevel(player), hearingLevel(player), RADIUS);
	}

	private static final class Exposure {
		private int level;
		private long nextEscalate;
		private long lastSeen;
		private RegistryKey<World> dimension;
	}
}
