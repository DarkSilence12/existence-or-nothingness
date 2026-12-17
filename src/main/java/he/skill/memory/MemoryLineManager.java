package he.skill.memory;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.manager.GhostDomainManager;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.skill.GuimuRevival;
import he.skill.GuimuSkillController;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母记忆线（N · 记忆重启）的运行期管理器。
 *
 * <p>两条建线路径共用同一份 {@link MemoryLineState} 线表：
 * <ol>
 *   <li><b>相处</b>：驾驭鬼母的玩家与合法宿主（玩家 / 鬼主 / 村民）在 8 格内
 *       连续相处 5 分钟（6000 tick），自动建一条线；离开 8 格、宿主死亡、
 *       任一方换维度、玩家死亡都会把这一对的计时清零。</li>
 *   <li><b>强行植入</b>：成为存在异类且鬼母 10 级后按 N，对 8 格内目标瞬发建线，
 *       30 秒冷却，不要求目标同意。</li>
 * </ol>
 *
 * <p>相处计时只存在于内存（{@link #COMPANIONS}），<b>不落盘</b>：玩家重登、宿主下线后
 * 都按重新计时处理；线本身由 {@link MemoryLineState} 持久化。宿主死亡时通过
 * {@link ServerLivingEntityEvents#AFTER_DEATH} 调 {@link MemoryLineState#removeByHost}
 * 断开所有玩家关于该宿主的线；宿主下线则线保留（设计 §7.4）。
 *
 * <p>只在持久维度（主世界 / 下界 / 末地 / 鬼母记忆基地）记录；旧记忆入侵临时世界、
 * 记忆投影 / 战斗副本等临时维度不计时、不建线。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineManager {

	/** 相处与强植的有效距离：8 格。 */
	private static final double HOST_RANGE = 8.0D;

	/** 相处所需连续时长：5 分钟 = 6000 tick。 */
	private static final int COMPANION_TICKS = 6000;

	/** 一秒的 tick 数；相处扫描间隔与冷却秒数换算共用，避免散落的 20。 */
	private static final int TICKS_PER_SECOND = 20;

	/** 强植冷却：30 秒 = 600 tick（契约固定冷却键 eon_guimu_restart）。 */
	private static final int IMPLANT_COOLDOWN_TICKS = 600;

	/** 一天的 tick 数，用于把世界总时间换算成「第几天 / 当天时刻」。 */
	private static final long TICKS_PER_DAY = 24000L;

	/** N 技能冷却键，与契约 / 主控接线保持一致。 */
	private static final String CD_RESTART = "eon_guimu_restart";

	/**
	 * 相处计时表：主人 UUID →（宿主 UUID → 该对已连续相处的 tick 数与所在维度）。
	 * 纯运行期内存，不序列化；重登 / 停服即清空，重登按重新计时处理。
	 */
	private static final Map<UUID, Map<UUID, Companion>> COMPANIONS = new HashMap<>();

	private MemoryLineManager() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	/** 注册相处扫描、宿主死亡断线、下线清理与停服清理；由入口类统一调用。 */
	public static void init() {
		// 与 GuimuSkillController 内部调 GuimuDeadlockState.init() 同一惯例：
		// 管理器负责把自己的持久化状态一起挂上，入口只调管理器 init。
		MemoryLineState.init();
		ServerTickEvents.END_SERVER_TICK.register(MemoryLineManager::onServerTick);
		ServerLivingEntityEvents.AFTER_DEATH.register(MemoryLineManager::onAfterDeath);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			try {
				if (handler.player != null) {
					onPlayerDisconnect(handler.player.getUuid());
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线下线清理异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			try {
				COMPANIONS.clear();
			} catch (Throwable ignored) {
				// 停服清理不影响存档保存
			}
		});
		ExistenceOrNothingness.LOGGER.info("[{}] 鬼母记忆线管理器已挂载（相处计时 / N 强植 / 宿主死亡断线）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 对外入口
	// ------------------------------------------------------------------

	/**
	 * N · 记忆重启：强行植入一条记忆线。
	 *
	 * <p>判定顺序：玩家存活且在服务端世界 → 鬼母 10 级 → 存在异类 → 持久维度 →
	 * 冷却 → 目标（显式传入且合法则用它，否则在 8 格内挑最近的合法宿主）→ 建线 →
	 * 写冷却 / 复苏。任一前置不满足都给玩家中文提示并返回 {@code false}。
	 *
	 * @param player 施法玩家
	 * @param target 显式目标；{@code null} 时由本方法在 8 格内挑最近的合法目标
	 * @return 是否成功建线
	 */
	public static boolean implant(ServerPlayerEntity player, LivingEntity target) {
		try {
			if (player == null || !player.isAlive()
					|| !(player.getWorld() instanceof ServerWorld world)) {
				return false;
			}
			int level = GuimuSkillController.ghostLevel(player);
			if (level < GuimuSkillController.LV_RESTART) {
				player.sendMessage(Text.literal("记忆重启：鬼母等级不足，需要 "
						+ GuimuSkillController.LV_RESTART + " 级（当前 " + level + " 级）")
						.formatted(Formatting.GRAY), true);
				return false;
			}
			if (!MemoryAccess.isExistenceAnomaly(player)) {
				player.sendMessage(Text.literal("记忆重启只有存在异类才能使用")
						.formatted(Formatting.GRAY), true);
				return false;
			}
			if (!isPersistentDimension(world)) {
				player.sendMessage(Text.literal("当前维度的记忆无法留存")
						.formatted(Formatting.GRAY), true);
				return false;
			}
			if (GhostDomainManager.isSkillOnCooldown(player, CD_RESTART)) {
				long remaining = GhostDomainManager.getSkillCooldownRemaining(player, CD_RESTART);
				player.sendMessage(Text.literal("记忆重启冷却中：还需 "
						+ String.format("%.1f", remaining / (double) TICKS_PER_SECOND) + " 秒")
						.formatted(Formatting.GRAY), true);
				return false;
			}

			LivingEntity host = target;
			if (host != null) {
				if (host.getUuid().equals(player.getUuid())) {
					player.sendMessage(Text.literal("记忆重启：不能把自己记成宿主")
							.formatted(Formatting.GRAY), true);
					return false;
				}
				if (!isLegalHost(host) || host.getWorld() != world
						|| player.squaredDistanceTo(host) > HOST_RANGE * HOST_RANGE) {
					player.sendMessage(Text.literal("记忆重启：目标不在 8 格范围内或无法被记住")
							.formatted(Formatting.GRAY), true);
					return false;
				}
			} else {
				host = pickNearestHost(player, world);
				if (host == null) {
					player.sendMessage(Text.literal("记忆重启：8 格内没有可植入记忆的目标")
							.formatted(Formatting.GRAY), true);
					return false;
				}
			}

			if (!record(player, host)) {
				player.sendMessage(Text.literal("记忆重启：记忆植入失败，请稍后再试")
						.formatted(Formatting.GRAY), true);
				return false;
			}

			GhostDomainManager.setSkillCooldown(player, CD_RESTART, IMPLANT_COOLDOWN_TICKS);
			// 复苏走 GuimuRevival.addRestart（+40，设计 §7.2 强植口径）；
			// 复活那一步的 +100 是另一个入口 GuimuRevival.addRevive，两者不要混。
			GuimuRevival.addRestart(player);
			player.sendMessage(Text.literal("记忆重启：已强行记住 " + host.getName().getString())
					.formatted(Formatting.LIGHT_PURPLE), true);
			ExistenceOrNothingness.LOGGER.info("[{}] {} 强行植入记忆线 → {}（{}）",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(),
					host.getName().getString(), hostTypeOf(host));
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆重启植入异常：{}",
					ExistenceOrNothingness.MOD_ID,
					player == null ? "?" : player.getName().getString(), t);
			return false;
		}
	}

	/**
	 * 建一条记忆线（相处达标 / 强植成功内部共用）。
	 *
	 * <p>记录的是<b>主人（复活者）当时的状态</b>：坐标、生命、饥饿、经验、状态效果；
	 * 宿主只作为「被记住的人」记录 UUID / 类型 / 名字。不记背包、不记鬼槽 / 复苏度。
	 * 本方法只做身份 / 维度 / 驾驭门禁与落盘，<b>不做 8 格距离判定</b>——距离由调用方
	 * （相处扫描、{@link #implant}）保证。
	 *
	 * @param owner 线的主人
	 * @param host  被记住的宿主
	 * @return 是否成功落盘
	 */
	public static boolean record(ServerPlayerEntity owner, LivingEntity host) {
		try {
			if (owner == null || host == null || !owner.isAlive() || !host.isAlive()) {
				return false;
			}
			if (owner == host || owner.getUuid().equals(host.getUuid())) {
				return false;
			}
			// 没有鬼母就没有「记得你的人」系统；相处不要求存在异类
			if (!MemoryAccess.hasGuimu(owner)) {
				return false;
			}
			if (!(owner.getWorld() instanceof ServerWorld world)) {
				return false;
			}
			if (!isPersistentDimension(world) || host.getWorld() != world) {
				return false;
			}
			String hostType = hostTypeOf(host);
			if (hostType == null || !isLegalHost(host)) {
				return false;
			}
			MemoryLineState.Line line = new MemoryLineState.Line(
					owner.getUuid(),
					host.getUuid(),
					hostType,
					host.getName().getString(),
					world.getRegistryKey().getValue().toString(),
					owner.getX(), owner.getY(), owner.getZ(),
					owner.getHealth(),
					owner.getHungerManager().getFoodLevel(),
					owner.experienceLevel,
					owner.totalExperience,
					world.getTime() / TICKS_PER_DAY,
					world.getTime() % TICKS_PER_DAY,
					System.currentTimeMillis(),
					collectEffects(owner));
			return MemoryLineState.add(line);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线记录异常：{} → {}",
					ExistenceOrNothingness.MOD_ID,
					owner == null ? "?" : owner.getName().getString(),
					host == null ? "?" : host.getName().getString(), t);
			return false;
		}
	}

	/**
	 * 宿主类型分类：普通玩家 / 鬼主（驾驭着鬼的玩家）/ 村民；其它实体返回 {@code null}。
	 *
	 * <p>注意：本方法只做类型分类，不做旁观 / 创造 / 回放体过滤；目标合法性见
	 * {@link #isLegalHost(LivingEntity)}。
	 */
	public static String hostTypeOf(LivingEntity entity) {
		if (entity == null) {
			return null;
		}
		if (entity instanceof VillagerEntity) {
			return MemoryLineState.HOST_VILLAGER;
		}
		if (entity instanceof PlayerEntity player) {
			return isGhostMaster(player)
					? MemoryLineState.HOST_GHOST_MASTER
					: MemoryLineState.HOST_PLAYER;
		}
		return null;
	}

	/**
	 * 是否为允许记录的持久维度：主世界 / 下界 / 末地 / 鬼母记忆基地。
	 * 旧记忆入侵临时世界、记忆投影与战斗副本（guimu_mirror_*）都返回 {@code false}。
	 */
	public static boolean isPersistentDimension(ServerWorld world) {
		if (world == null) {
			return false;
		}
		RegistryKey<World> key = world.getRegistryKey();
		if (key.equals(World.OVERWORLD) || key.equals(World.NETHER) || key.equals(World.END)) {
			return true;
		}
		return key.equals(GuimuMemoryBase.KEY);
	}

	// ------------------------------------------------------------------
	// 相处计时
	// ------------------------------------------------------------------

	private static void onServerTick(MinecraftServer server) {
		try {
			if (server.getTicks() % TICKS_PER_SECOND != 0) {
				return;
			}
			for (ServerPlayerEntity owner : server.getPlayerManager().getPlayerList()) {
				try {
					scanOwner(owner);
				} catch (Throwable t) {
					// 单玩家扫描异常不拖垮整服与其它玩家
					ExistenceOrNothingness.LOGGER.warn("[{}] 相处计时扫描异常：{}",
							ExistenceOrNothingness.MOD_ID,
							owner == null ? "?" : owner.getName().getString(), t);
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线相处扫描 tick 异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 扫描单个玩家身边 8 格内的合法宿主，维护每对的连续相处计时。 */
	private static void scanOwner(ServerPlayerEntity owner) {
		if (owner == null) {
			return;
		}
		if (!owner.isAlive()) {
			// 玩家死亡：自己的相处计时清零（死亡若被 B 包取消，则由维度 / 位置变化自然重置）
			COMPANIONS.remove(owner.getUuid());
			return;
		}
		if (!MemoryAccess.hasGuimu(owner)) {
			COMPANIONS.remove(owner.getUuid());
			return;
		}
		if (!(owner.getWorld() instanceof ServerWorld world) || !isPersistentDimension(world)) {
			// 临时维度不计时；离开临时维度后旧计时也一并作废
			COMPANIONS.remove(owner.getUuid());
			return;
		}

		Map<UUID, Companion> timers =
				COMPANIONS.computeIfAbsent(owner.getUuid(), id -> new HashMap<>());
		Box box = owner.getBoundingBox().expand(HOST_RANGE);
		List<LivingEntity> nearby = world.getEntitiesByClass(LivingEntity.class, box,
				MemoryLineManager::isLegalHost);

		Set<UUID> present = new HashSet<>();
		for (LivingEntity host : nearby) {
			if (host == owner || host.getUuid().equals(owner.getUuid())) {
				// 主人自己不是自己的宿主，跳过以免给自身攒一条永远建不成的计时
				continue;
			}
			if (owner.squaredDistanceTo(host) > HOST_RANGE * HOST_RANGE) {
				continue;
			}
			UUID hostId = host.getUuid();
			present.add(hostId);

			Companion old = timers.get(hostId);
			if (old != null && !old.dimension().equals(world.getRegistryKey())) {
				// 任一方换维度：旧计时作废，从当前维度重新累计
				old = null;
			}
			int accumulated = (old == null ? 0 : old.ticks()) + TICKS_PER_SECOND;
			if (accumulated < COMPANION_TICKS) {
				timers.put(hostId, new Companion(world.getRegistryKey(), accumulated));
				continue;
			}

			// 连续相处满 5 分钟：建一条线。同宿主允许多线、不去重；建完重新计时，
			// 继续连续相处可再攒下一条。
			if (record(owner, host)) {
				timers.put(hostId, new Companion(world.getRegistryKey(), 0));
			} else {
				// 记录失败不吞计时：保持在阈值，下一轮重试，避免静默丢线
				timers.put(hostId, new Companion(world.getRegistryKey(), COMPANION_TICKS));
			}
		}

		// 本轮没扫到的宿主 = 离开 8 格 / 宿主下线 / 宿主死亡 / 换维度：该对计时重置
		timers.keySet().removeIf(hostId -> !present.contains(hostId));
		if (timers.isEmpty()) {
			COMPANIONS.remove(owner.getUuid());
		}
	}

	// ------------------------------------------------------------------
	// 事件
	// ------------------------------------------------------------------

	/** 宿主死亡：所有玩家关于该宿主的线一起断；玩家自己死亡同时清自己的相处计时。 */
	private static void onAfterDeath(LivingEntity entity, DamageSource source) {
		try {
			if (entity == null) {
				return;
			}
			if (entity instanceof ServerPlayerEntity player) {
				COMPANIONS.remove(player.getUuid());
			}
			// 只对玩家 / 村民 / 鬼主生效；动物、怪物等 hostTypeOf 为 null，跳过
			if (hostTypeOf(entity) != null) {
				MemoryLineState.removeByHost(entity.getUuid());
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 宿主死亡断线处理异常：{}",
					ExistenceOrNothingness.MOD_ID,
					entity == null ? "?" : entity.getName().getString(), t);
		}
	}

	/** 玩家下线：清掉他作为主人的计时，以及其它主人与他这对的计时（重登重新计时）。 */
	private static void onPlayerDisconnect(UUID playerId) {
		COMPANIONS.remove(playerId);
		for (Map<UUID, Companion> timers : COMPANIONS.values()) {
			timers.remove(playerId);
		}
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/** 8 格内最近的合法宿主；没有返回 {@code null}。 */
	private static LivingEntity pickNearestHost(ServerPlayerEntity player, ServerWorld world) {
		Box box = player.getBoundingBox().expand(HOST_RANGE);
		LivingEntity best = null;
		double bestSquared = HOST_RANGE * HOST_RANGE;
		for (LivingEntity entity : world.getEntitiesByClass(LivingEntity.class, box,
				MemoryLineManager::isLegalHost)) {
			if (entity == player || entity.getUuid().equals(player.getUuid())) {
				continue;
			}
			double squared = player.squaredDistanceTo(entity);
			if (squared <= bestSquared) {
				bestSquared = squared;
				best = entity;
			}
		}
		return best;
	}

	/**
	 * 目标是否可被记住：存活、非旁观、非创造玩家、非记忆回放体，且类型属于
	 * 玩家 / 鬼主 / 村民。
	 */
	private static boolean isLegalHost(LivingEntity entity) {
		if (entity == null || !entity.isAlive() || entity.isSpectator()) {
			return false;
		}
		if (EchoEntity.isMemoryReplay(entity)) {
			return false;
		}
		if (entity instanceof PlayerEntity player) {
			return !player.isCreative();
		}
		return entity instanceof VillagerEntity;
	}

	/**
	 * 玩家是否驾驭着至少一只鬼（鬼主）。
	 *
	 * <p>契约提到的 {@code hasTamedGhost(player, type)} 必须指定具体鬼类型，无法表达
	 * 「任意一只鬼」；这里用 {@code getTamedGhostCount(player) > 0}（与
	 * {@code GuiXiangState.tamedCount} 同口径）判定，API 不可用或异常时降级为普通玩家。
	 */
	private static boolean isGhostMaster(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.getTamedGhostCount(player) > 0;
		} catch (Throwable t) {
			return false;
		}
	}

	/** 收集主人当前的状态效果，id 用注册表字符串；查不到的效果跳过。 */
	private static List<MemoryLineState.Effect> collectEffects(ServerPlayerEntity owner) {
		List<MemoryLineState.Effect> effects = new ArrayList<>();
		for (StatusEffectInstance instance : owner.getStatusEffects()) {
			try {
				Identifier id = Registries.STATUS_EFFECT.getId(instance.getEffectType());
				if (id == null) {
					continue;
				}
				effects.add(new MemoryLineState.Effect(id.toString(),
						instance.getDuration(), instance.getAmplifier()));
			} catch (Throwable ignored) {
				// 单个效果读不出来不影响整条线
			}
		}
		return List.copyOf(effects);
	}

	/** 一对（主人, 宿主）当前连续相处的累计 tick 与所在维度。 */
	private record Companion(RegistryKey<World> dimension, int ticks) {
	}
}
