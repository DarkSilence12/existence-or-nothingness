package he.skill.memory;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.entity.GhostMasterEntity;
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
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.mob.AmbientEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.mob.WaterCreatureEntity;
import net.minecraft.entity.passive.PassiveEntity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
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
 *   <li><b>相处</b>：驾驭鬼母的玩家与合法宿主（<b>除灵异体外的一切有生命生物</b>：玩家 / 鬼主 / 村民 /
 *       动物 / 怪物 / 其它活物，Boss 也算；船、盔甲架、凋灵骷髅头等非活物与灵异体不算）在 8 格内
 *       连续相处 5 分钟（6000 tick），自动建一条线；离开 8 格、宿主死亡或消失、
 *       任一方换维度、玩家死亡都会把这一对的计时清零。</li>
 *   <li><b>强行植入</b>：成为存在异类且鬼母 10 级后按 N，对 8 格内目标瞬发建线，
 *       30 秒冷却，不要求目标同意。</li>
 * </ol>
 *
 * <p>相处计时只存在于内存（{@link #COMPANIONS}），<b>不落盘</b>：玩家重登、宿主下线后
 * 都按重新计时处理；线本身由 {@link MemoryLineState} 持久化。<b>线数量不设上限</b>：
 * 同一宿主可以有多条线、不去重，也不会因线多而被回收。
 * 宿主死亡（{@link ServerLivingEntityEvents#AFTER_DEATH}）或非玩家宿主消失
 * （despawn / discard，见 {@code MemoryLineHostRemoveMixin}）都会调用本类的
 * {@link #onHostRemoved}：断掉所有玩家关于该宿主的线，并通知在线的线主人自动刷新
 * 已打开的选线界面；玩家宿主下线则线保留（设计 §7.4）。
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

	/**
	 * 最近一次服务端 tick 的服务器引用：宿主消失断线时要拿它找在线的线主人推刷新包。
	 * 只在服务端主线程写，断线回调也在主线程读。
	 */
	private static volatile MinecraftServer lastServer;

	/** 停服中：停服阶段世界 / 实体批量清理触发的 setRemoved 不算宿主消失，不许断线。 */
	private static volatile boolean stopping;

	private MemoryLineManager() {
	}

	/** 当前服务端实例（未开服 / 已停服时为 {@code null}）。 */
	public static MinecraftServer currentServer() {
		return lastServer;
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
		ServerLifecycleEvents.SERVER_STARTING.register(server -> stopping = false);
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
				stopping = true;
				COMPANIONS.clear();
				lastServer = null;
			} catch (Throwable ignored) {
				// 停服清理不影响存档保存
			}
		});
		ExistenceOrNothingness.LOGGER.info("[{}] 鬼母记忆线管理器已挂载（全活物相处计时 / N 强植 / 宿主死亡或消失断线）",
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
	 * <p>记录的是<b>主人（复活者）当时的状态</b>：坐标、生命、饥饿、经验、状态效果，
	 * 以及当时身上拥有的物品快照（{@link #captureInventorySnbt} 等，只供选线界面查看，
	 * <b>不参与复活结算</b>）；宿主只作为「被记住的人」记录 UUID / 类型 / 名字。不记鬼槽 / 复苏度。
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
					captureInventorySnbt(owner),
					countCarriedStacks(owner),
					mainHandItemId(owner),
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
	 * 宿主类型分类（给线表存档与界面标签用）：
	 * <ul>
	 *   <li>村民 → {@link MemoryLineState#HOST_VILLAGER}</li>
	 *   <li>玩家 → 鬼主 {@link MemoryLineState#HOST_GHOST_MASTER} / 普通 {@link MemoryLineState#HOST_PLAYER}</li>
	 *   <li>敌对生物（含凋灵 / 监守者 / 末影人 / 僵尸类等）→ {@link MemoryLineState#HOST_MONSTER}</li>
	 *   <li>被动生物 / 水生生物 / 环境生物 → {@link MemoryLineState#HOST_ANIMAL}</li>
	 *   <li>其余活物（末影龙、铁傀儡、雪傀儡、悦灵、流浪商人等）→ {@link MemoryLineState#HOST_OTHER}</li>
	 * </ul>
	 *
	 * <p>灵异体（本模组鬼实体 / 鬼主 / 虚影 / 记忆回放体）与盔甲架返回 {@code null}——它们不算宿主。
	 * 注意：本方法只做类型分类，不做旁观 / 创造过滤；目标合法性见
	 * {@link #isLegalHost(LivingEntity)}。
	 */
	public static String hostTypeOf(LivingEntity entity) {
		if (entity == null) {
			return null;
		}
		if (entity instanceof ArmorStandEntity || isSpiritLike(entity)) {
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
		if (entity instanceof HostileEntity) {
			return MemoryLineState.HOST_MONSTER;
		}
		if (entity instanceof PassiveEntity || entity instanceof WaterCreatureEntity
				|| entity instanceof AmbientEntity) {
			return MemoryLineState.HOST_ANIMAL;
		}
		return MemoryLineState.HOST_OTHER;
	}

	/**
	 * 是否为灵异体 / 记忆回放体：鬼实体（含化相鬼、无念 / 无闻 / 无视 / 无我 / 无星等子类）、
	 * 鬼主（含张禾等 NPC）、记忆回放体（{@link EchoEntity} 及其子类、带 replay 标签的演出体、
	 * 虚无归零残影）。这些一律不能当记忆线宿主，也不能靠相处建线。
	 */
	public static boolean isSpiritLike(LivingEntity entity) {
		if (entity == null) {
			return false;
		}
		if (entity instanceof GhostEntity || entity instanceof GhostMasterEntity) {
			return true;
		}
		if (entity instanceof EchoEntity || EchoEntity.isMemoryReplay(entity)) {
			return true;
		}
		return false;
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
			lastServer = server;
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

	/** 宿主死亡：所有玩家关于该宿主的线一起断并刷新界面；玩家自己死亡同时清自己的相处计时。 */
	private static void onAfterDeath(LivingEntity entity, DamageSource source) {
		try {
			if (entity == null) {
				return;
			}
			if (entity instanceof ServerPlayerEntity player) {
				COMPANIONS.remove(player.getUuid());
			}
			// 能当宿主的活物死亡时断线（灵异体 / 盔甲架本就不是宿主，hostTypeOf 返回 null 跳过）
			if (hostTypeOf(entity) != null) {
				onHostRemoved(entity.getUuid());
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 宿主死亡断线处理异常：{}",
					ExistenceOrNothingness.MOD_ID,
					entity == null ? "?" : entity.getName().getString(), t);
		}
	}

	/**
	 * 宿主消失（死亡、despawn / discard）：断掉所有玩家关于这个宿主的线，并通知在线的线主人
	 * 立即刷新已打开的选线界面（服务端会按最新线表重发一份列表；列表清空时客户端自动清屏）。
	 *
	 * <p>可重复调用：线已不存在时本方法什么都不做，不会重复通知。
	 */
	public static void onHostRemoved(UUID hostId) {
		if (hostId == null || stopping) {
			return;
		}
		try {
			List<UUID> owners = MemoryLineState.ownersOfHost(hostId);
			int removed = MemoryLineState.removeByHost(hostId);
			if (removed <= 0) {
				return;
			}
			for (UUID owner : owners) {
				MemoryLineEvents.notifyLinesChanged(owner);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 宿主消失断线处理异常：{}",
					ExistenceOrNothingness.MOD_ID, hostId, t);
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

	/**
	 * 8 格内最合适的合法宿主；没有返回 {@code null}。
	 *
	 * <p>宿主放宽到全部活物后，脚边随手一堆鸡牛羊也都在合法名单里，纯「最近」会误选它们。
	 * 所以先看准星：8 格内、视线夹角约 18° 以内的合法宿主里取最贴近准星的那一只；
	 * 准星没对着任何合法宿主时再退回「最近」。
	 */
	private static LivingEntity pickNearestHost(ServerPlayerEntity player, ServerWorld world) {
		Box box = player.getBoundingBox().expand(HOST_RANGE);
		Vec3d eye = player.getEyePos();
		Vec3d look = player.getRotationVec(1.0F);
		LivingEntity aimed = null;
		double aimedDot = 0.95D; // cos(18°) 左右：只认准星明确指着的那只
		LivingEntity nearest = null;
		double nearestSquared = HOST_RANGE * HOST_RANGE;
		for (LivingEntity entity : world.getEntitiesByClass(LivingEntity.class, box,
				MemoryLineManager::isLegalHost)) {
			if (entity == player || entity.getUuid().equals(player.getUuid())) {
				continue;
			}
			double squared = player.squaredDistanceTo(entity);
			if (squared > HOST_RANGE * HOST_RANGE) {
				continue;
			}
			if (squared <= nearestSquared) {
				nearestSquared = squared;
				nearest = entity;
			}
			try {
				// 指向实体视线中心（眼睛高度）的方向与准星夹角
				Vec3d target = entity.getEyePos().subtract(eye);
				double length = target.length();
				if (length > 1.0E-4D) {
					double dot = look.dotProduct(target) / length;
					if (dot >= aimedDot) {
						aimedDot = dot;
						aimed = entity;
					}
				}
			} catch (Throwable ignored) {
				// 单个实体的瞄点异常不影响其它候选与最近兜底
			}
		}
		return aimed != null ? aimed : nearest;
	}

	/**
	 * 目标是否可被记住（记忆线宿主）：有生命、存活、非旁观、非创世玩家、
	 * 非盔甲架、非灵异体 / 记忆回放体。Boss（末影龙 / 凋灵 / 监守者等）允许。
	 */
	public static boolean isLegalHost(LivingEntity entity) {
		if (entity == null || !entity.isAlive() || entity.isSpectator()) {
			return false;
		}
		if (entity instanceof ArmorStandEntity || isSpiritLike(entity)) {
			return false;
		}
		if (entity instanceof PlayerEntity player) {
			return !player.isCreative();
		}
		return true;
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

	/**
	 * 抓主人当前背包 41 格（快捷栏 0–8 / 背包 9–35 / 护甲 36–39 / 副手 40）的快照，
	 * 直接复用原版 {@link PlayerInventory#writeNbt} 的 SNBT 文本；空背包返回空串。
	 *
	 * <p>快照只读展示用，不参与复活结算；失败按无快照处理，不影响建线本身。
	 */
	private static String captureInventorySnbt(ServerPlayerEntity owner) {
		try {
			NbtList list = owner.getInventory().writeNbt(new NbtList());
			return list.isEmpty() ? "" : list.toString();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线背包快照失败：{}",
					ExistenceOrNothingness.MOD_ID, owner.getName().getString(), t);
			return "";
		}
	}

	/** 数背包里有几堆非空物品（只给选线界面显示「当时携带 N 堆物品」用）。 */
	private static int countCarriedStacks(ServerPlayerEntity owner) {
		try {
			PlayerInventory inventory = owner.getInventory();
			int count = 0;
			for (int slot = 0; slot < inventory.size(); slot++) {
				ItemStack stack = inventory.getStack(slot);
				if (stack != null && !stack.isEmpty()) {
					count++;
				}
			}
			return count;
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 主手物品的注册表 id；空手返回空串。客户端按 id 用本地语言显示物品名。 */
	private static String mainHandItemId(ServerPlayerEntity owner) {
		try {
			ItemStack stack = owner.getMainHandStack();
			if (stack == null || stack.isEmpty()) {
				return "";
			}
			Identifier id = Registries.ITEM.getId(stack.getItem());
			return id == null ? "" : id.toString();
		} catch (Throwable t) {
			return "";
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
