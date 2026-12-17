package he.diag;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.bell.BellMode;
import he.bell.BellSenses;
import he.god.GodImmunity;
import he.registry.ModEffects;
import he.registry.ModEntities;
import he.registry.ModItemGroups;
import he.registry.ModItems;
import he.skill.SenseState;
import he.skill.WildSenseAura;
import he.skill.WushiSkillController;
import he.skill.WuwenHearing;
import he.skill.WuwenSkillController;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;

import java.util.List;

/**
 * 感官（视力 / 听力损失）链路的一次性探针 —— 只在 {@code -Deon.senseProbe=true} 时启用。
 *
 * <h2>为什么要有它</h2>
 * 「无闻不给断听 / 无视不给失明」可能断在四个地方：
 * <ol>
 *   <li>服务端根本没写 buff（{@link SenseState} 没被调用）；</li>
 *   <li>写了但等级是 0（{@link WushiSkillController#ghostLevel} 读不到鬼槽）；</li>
 *   <li>野生侵蚀被三道门挡住（{@link WildSenseAura} 的 tamer / 铃 / 距离）；</li>
 *   <li>服务端有 buff，客户端渲染或音量没反应。</li>
 * </ol>
 * 每 20 tick 打一行，把这四段的实际取值全部摊开，避免靠读代码下结论。
 *
 * <p>不带 flag 时 {@link #init()} 立刻返回，运行时零开销；正式产物里保留也无害。
 *
 * @author 长河
 * @license MIT
 */
public final class SenseProbe {

	private static final String PREFIX = "[EON-PROBE]";

	private static boolean spawned;
	private static long firstTick = -1L;
	private static int SUMMONED;

	/** 已经被探针切过创造模式的玩家（只切一次）。 */
	private static final java.util.Set<java.util.UUID> FORCED = new java.util.HashSet<>();

	/** 已经被探针清过无视鬼槽的玩家（只清一次）。 */
	private static final java.util.Set<java.util.UUID> CLEARED = new java.util.HashSet<>();

	/** 已经被探针试过刷怪蛋的玩家（只试一次）。 */
	private static final java.util.Set<java.util.UUID> EGGED = new java.util.HashSet<>();

	/** 已经被探针试过抹除护栏的玩家（只试一次）。 */
	private static final java.util.Set<java.util.UUID> ERASED = new java.util.HashSet<>();

	/** 创造栏检查只在客户端打一次。 */
	private static boolean groupLogged;

	private SenseProbe() {
	}

	public static void init() {
		if (!Boolean.getBoolean("eon.senseProbe")) {
			return;
		}
		ServerTickEvents.END_WORLD_TICK.register(SenseProbe::tick);
		ExistenceOrNothingness.LOGGER.info("[{}] 感官探针已启用（spawn={}）",
				ExistenceOrNothingness.MOD_ID,
				Boolean.getBoolean("eon.senseProbeSpawn"));
	}

	private static void tick(ServerWorld world) {
		long now = world.getTime();
		if (now % 20L != 0L) {
			return;
		}
		List<ServerPlayerEntity> players = world.getPlayers();
		if (players.isEmpty()) {
			return;
		}
		if (firstTick < 0L) {
			firstTick = now;
		}
		// 进世界 3 秒后在玩家身边摆一只无视鬼、一只无闻鬼，制造「野生侵蚀」现场
		if (Boolean.getBoolean("eon.senseProbeSpawn") && !spawned && now - firstTick >= 60L) {
			spawned = true;
			for (ServerPlayerEntity player : players) {
				summon(world, player, ModEntities.WUSHI_GHOST);
				summon(world, player, ModEntities.WUWEN_GHOST);
				var wunian = summon(world, player, ModEntities.WUNIAN_GHOST);
				summon(world, player, ModEntities.WUXING_GHOST);
				var wuwo = summon(world, player, ModEntities.WUWO_GHOST);
				// 无念 / 无我的招牌效果在「命中」里，靠 AI 自己走过去太慢、还会被
				// 鬼相的绿域压成死机，所以这里直接走一次真实的 tryAttack（和近战同一条代码）。
				hitTest(player, wunian, "无念·断念");
				hitTest(player, wuwo, "无我·意识空白");
			}
			ExistenceOrNothingness.LOGGER.info("{} 已在玩家身边召唤五只厉鬼", PREFIX);
		}
		for (ServerPlayerEntity player : players) {
			try {
				forceCreative(world, player);
				clearWushi(player);
				testEggs(world, player);
				testEraseGuard(player);
				ExistenceOrNothingness.LOGGER.info(line(world, player));
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("{} 采样异常", PREFIX, t);
			}
		}
	}

	/**
	 * -Deon.senseProbeEggs：把六枚刷怪蛋依次放进主手、走真正的
	 * {@code Item.useOnBlock}（和右键地面同一条路径），然后铺一遍附近实体的注册 id。
	 */
	private static void testEggs(ServerWorld world, ServerPlayerEntity player) {
		if (!Boolean.getBoolean("eon.senseProbeEggs") || !EGGED.add(player.getUuid())) {
			return;
		}
		var eggs = List.of(
				ModItems.WUSHI_GHOST_SPAWN_EGG,
				ModItems.WUWEN_GHOST_SPAWN_EGG,
				ModItems.WUNIAN_GHOST_SPAWN_EGG,
				ModItems.WUXING_GHOST_SPAWN_EGG,
				ModItems.WUWO_GHOST_SPAWN_EGG,
				ModItems.ZHANG_HE_SPAWN_EGG);
		for (net.minecraft.item.Item egg : eggs) {
			try {
				player.setStackInHand(net.minecraft.util.Hand.MAIN_HAND,
						new net.minecraft.item.ItemStack(egg));
				var hit = new net.minecraft.util.hit.BlockHitResult(
						player.getPos().add(0, -1, 0),
						net.minecraft.util.math.Direction.UP,
						net.minecraft.util.math.BlockPos.ofFloored(player.getX(), player.getY() - 1.0, player.getZ()),
						false);
				var ctx = new net.minecraft.item.ItemUsageContext(
						player, net.minecraft.util.Hand.MAIN_HAND, hit);
				var result = egg.useOnBlock(ctx);
				ExistenceOrNothingness.LOGGER.info("{} 刷怪蛋 {} 主手使用结果 {}", PREFIX,
						net.minecraft.registry.Registries.ITEM.getId(egg), result);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("{} 刷怪蛋 {} 使用失败", PREFIX,
						net.minecraft.registry.Registries.ITEM.getId(egg), t);
			}
		}
		player.setStackInHand(net.minecraft.util.Hand.MAIN_HAND, net.minecraft.item.ItemStack.EMPTY);
		// 先按原版客户端的方式装配一次创造栏，否则 displayStacks 还是一条空表 —— 那不是「栏里没有」。
		try {
			net.minecraft.item.ItemGroups.updateDisplayContext(
					world.getEnabledFeatures(), true, world.getRegistryManager());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} 装配创造栏失败", PREFIX, t);
		}
		ExistenceOrNothingness.LOGGER.info("{} 创造栏含蛋={}；附近实体={}", PREFIX,
				groupEggs(), nearbyEntities(world, player));
	}

	/** 创造栏里这 6 个蛋是否真的排进去了（反射调 getDisplayStacks，避免版本差异编译失败）。 */
	private static String groupEggs() {
		try {
			var method = net.minecraft.item.ItemGroup.class.getMethod("getDisplayStacks");
			Object value = method.invoke(ModItemGroups.MAIN);
			if (!(value instanceof java.util.Collection<?> stacks)) {
				return "n/a";
			}
			int total = 0;
			int found = 0;
			for (Object stack : stacks) {
				if (stack instanceof net.minecraft.item.ItemStack s) {
					total++;
					if (s.getItem() instanceof net.minecraft.item.SpawnEggItem) {
						found++;
					}
				}
			}
			return found + "/6（栏内共 " + total + " 项）";
		} catch (Throwable t) {
			return "n/a";
		}
	}

	/**
	 * 客户端线程的一次性检查：创造栏（{@link ModItemGroups#MAIN}）实际收集到的堆叠。
	 *
	 * <p>创造栏的展示堆叠只在客户端资源就绪后才装配，服务端线程读到的是空表，
	 * 所以这一条必须挂在 {@code END_CLIENT_TICK} 上，才等于「打开 E 看到的东西」。
	 */
	public static void clientGroupCheck() {
		if (groupLogged || !Boolean.getBoolean("eon.senseProbeEggs")) {
			return;
		}
		var mc = net.minecraft.client.MinecraftClient.getInstance();
		// 进世界之前 registry 还没同步，这时读创造栏只会读到空表：等真进了世界再打一次。
		if (mc.world == null || mc.player == null || mc.getNetworkHandler() == null) {
			return;
		}
		groupLogged = true;
		try {
			net.minecraft.item.ItemGroups.updateDisplayContext(
					mc.world.getEnabledFeatures(), true, mc.world.getRegistryManager());
			var method = net.minecraft.item.ItemGroup.class.getMethod("getDisplayStacks");
			Object value = method.invoke(ModItemGroups.MAIN);
			if (!(value instanceof java.util.Collection<?> stacks)) {
				ExistenceOrNothingness.LOGGER.info("{} 客户端创造栏读取不到 getDisplayStacks", PREFIX);
				return;
			}
			int total = 0;
			var eggs = new StringBuilder();
			for (Object stack : stacks) {
				if (stack instanceof net.minecraft.item.ItemStack s) {
					total++;
					if (s.getItem() instanceof net.minecraft.item.SpawnEggItem) {
						if (eggs.length() > 0) {
							eggs.append(' ');
						}
						eggs.append(net.minecraft.registry.Registries.ITEM.getId(s.getItem()));
					}
				}
			}
			ExistenceOrNothingness.LOGGER.info("{} 客户端创造栏：共 {} 项，刷怪蛋=[{}]",
					PREFIX, total, eggs);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} 客户端创造栏检查失败", PREFIX, t);
		}
	}

	private static String nearbyEntities(ServerWorld world, ServerPlayerEntity player) {
		var list = world.getEntitiesByClass(net.minecraft.entity.Entity.class,
				player.getBoundingBox().expand(24.0),
				e -> !(e instanceof ServerPlayerEntity));
		var sb = new StringBuilder("[");
		for (var entity : list) {
			if (sb.length() > 1) {
				sb.append(' ');
			}
			sb.append(net.minecraft.registry.Registries.ENTITY_TYPE.getId(entity.getType()))
					.append('@').append(Math.round(Math.sqrt(entity.squaredDistanceTo(player))));
		}
		return sb.append(']').toString();
	}

	/**
	 * -Deon.senseProbeEraseGuard：让创造玩家当「抹除目标」，
	 * 验证安全规则真的拦住了断连 + 欠死亡。
	 */
	private static void testEraseGuard(ServerPlayerEntity player) {
		if (!Boolean.getBoolean("eon.senseProbeEraseGuard") || !ERASED.add(player.getUuid())) {
			return;
		}
		try {
			boolean erased = he.skill.WuxingErasure.cast(player, player);
			ExistenceOrNothingness.LOGGER.info("{} 抹除自测：cast={}，玩家仍在={}，欠死亡标记={}",
					PREFIX, erased, !player.isRemoved(), he.player.PlayerFlags.isErased(player.getUuid()));
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} 抹除自测异常", PREFIX, t);
		}
	}

	/**
	 * -Deon.senseProbeClearWushi：把测试玩家身上的无视鬼槽清空，
	 * 造出「没驾驭无视鬼」的干净现场，验野生无视鬼的失明光环。
	 */
	private static void clearWushi(ServerPlayerEntity player) {
		if (!Boolean.getBoolean("eon.senseProbeClearWushi") || !CLEARED.add(player.getUuid())) {
			return;
		}
		var api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (ExistenceOrNothingness.WUSHI_GHOST.equals(api.getGhostTypeInSlot(player, i))) {
					api.clearGhostSlot(player, i);
					ExistenceOrNothingness.LOGGER.info("{} 已清空 {} 的槽{}（无视鬼）", PREFIX,
							player.getName().getString(), i);
				}
			} catch (Throwable ignored) {
				// 未解锁 / 空槽
			}
		}
	}

	/** -Deon.senseProbeCreative：把测试玩家切成创造，验「创造模式也该瞎该聋」。 */
	private static void forceCreative(ServerWorld world, ServerPlayerEntity player) {
		if (!Boolean.getBoolean("eon.senseProbeCreative")
				|| player.isCreative() || player.isSpectator()
				|| !FORCED.add(player.getUuid())) {
			return;
		}
		try {
			world.getServer().getCommandManager()
					.executeWithPrefix(player.getCommandSource(), "gamemode creative");
			ExistenceOrNothingness.LOGGER.info("{} 已把 {} 切成创造模式", PREFIX,
					player.getName().getString());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} 切换创造失败", PREFIX, t);
		}
	}

	private static String line(ServerWorld world, ServerPlayerEntity player) {
		StringBuilder sb = new StringBuilder(PREFIX).append(' ');
		sb.append("player=").append(player.getName().getString());
		sb.append(" god=").append(GodImmunity.active(player));
		sb.append(" creative=").append(player.isCreative());
		sb.append(" spectator=").append(player.isSpectator());
		sb.append(" src=").append(sources(world, player));
		sb.append(" visionLv=").append(SenseState.visionLevel(player));
		sb.append(" hearingLv=").append(SenseState.hearingLevel(player));
		sb.append(" effects=").append(effects(player));
		sb.append(" slotWushi=").append(safeLevel(player, true));
		sb.append(" slotWuwen=").append(safeLevel(player, false));
		sb.append(" tamerWushi=").append(tamer(player, ExistenceOrNothingness.WUSHI_GHOST));
		sb.append(" tamerWuwen=").append(tamer(player, ExistenceOrNothingness.WUWEN_GHOST));
		sb.append(" auraV=").append(WildSenseAura.visionLevel(player));
		sb.append(" auraH=").append(WildSenseAura.hearingLevel(player));
		sb.append(" bellV=").append(BellSenses.isSenseOverridden(player, BellMode.VISION));
		sb.append(" bellH=").append(BellSenses.isSenseOverridden(player, BellMode.HEARING));
		sb.append(" soundOff=").append(WuwenHearing.isSoundOff(player));
		sb.append(" ghosts=").append(ghosts(world, player));
		return sb.toString();
	}

	private static String effects(ServerPlayerEntity player) {
		// 只打本模组的三条 + 原版失明，避免被本体的一堆 buff 淹掉。
		StringBuilder sb = new StringBuilder("[");
		boolean first = true;
		for (StatusEffectInstance instance : player.getStatusEffects()) {
			var type = instance.getEffectType();
			if (type != ModEffects.WUSHI_BLINDNESS && type != ModEffects.WUWEN_DEAFNESS
					&& type != ModEffects.WUNIAN_THOUGHT_SEVERED
					&& type != ModEffects.WUXING_ERASURE
					&& type != ModEffects.WUWO_BLANK
					&& type != StatusEffects.BLINDNESS) {
				continue;
			}
			if (!first) {
				sb.append(' ');
			}
			first = false;
			sb.append(type.getTranslationKey().substring(type.getTranslationKey().lastIndexOf('.') + 1))
					.append(":amp=").append(instance.getAmplifier())
					.append(":dur=").append(instance.getDuration());
		}
		return sb.append(']').toString();
	}

	private static int safeLevel(ServerPlayerEntity player, boolean wushi) {
		try {
			return wushi
					? WushiSkillController.ghostLevel(player)
					: WuwenSkillController.ghostLevel(player);
		} catch (Throwable t) {
			return -99;
		}
	}

	private static boolean tamer(ServerPlayerEntity player, String type) {
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, type);
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * 复刻 {@code WildSenseAura#findSources} 的「有没有感官源」判定，
	 * 用来把「没有任何鬼在范围内」和「有鬼但被别的门挡住」区分开。
	 */
	private static String sources(ServerWorld world, ServerPlayerEntity player) {
		boolean vision = false;
		boolean hearing = false;
		Box box = player.getBoundingBox().expand(64.0);
		List<GhostEntity> list = world.getEntitiesByClass(GhostEntity.class, box,
				g -> g != null && g.isAlive() && !g.isSuppressed() && !g.isDeadlocked());
		for (GhostEntity ghost : list) {
			double reach = Math.max(32.0, Math.min(64.0, ghost.getGhostDomainRadius()));
			if (ghost.squaredDistanceTo(player) > reach * reach) {
				continue;
			}
			if (ghost instanceof he.entity.WushiGhostEntity) {
				vision = true;
			}
			if (ghost instanceof he.entity.WuwenGhostEntity) {
				hearing = true;
			}
		}
		return "V=" + vision + ",H=" + hearing;
	}

	/** 64 格内的厉鬼：类名 / 距离 / 域开关 / 沉寂 / 钉死 / 半径。 */	private static String ghosts(ServerWorld world, ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(64.0);
		List<GhostEntity> list = world.getEntitiesByClass(GhostEntity.class, box,
				g -> g != null && g.isAlive());
		StringBuilder sb = new StringBuilder("[");
		boolean first = true;
		for (GhostEntity ghost : list) {
			if (!first) {
				sb.append(' ');
			}
			first = false;
			sb.append(ghost.getClass().getSimpleName())
					.append("@").append(Math.round(Math.sqrt(ghost.squaredDistanceTo(player))));
			sb.append("{dom=").append(ghost.hasGhostDomain())
					.append(",on=").append(ghost.isGhostDomainEnabled())
					.append(",sup=").append(ghost.isSuppressed())
					.append(",dead=").append(ghost.isDeadlocked())
					.append(",r=").append((int) ghost.getGhostDomainRadius())
					.append('}');
		}
		return sb.append(']').toString();
	}

	private static void hitTest(ServerPlayerEntity player, GhostEntity ghost, String label) {
		if (ghost == null) {
			return;
		}
		try {
			boolean hit = ghost.tryAttack(player);
			ExistenceOrNothingness.LOGGER.info("{} {} 命中自测：tryAttack={}（创造玩家不吃伤害时也必须挂效果）",
					PREFIX, label, hit);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} {} 命中自测异常", PREFIX, label, t);
		}
	}

	private static GhostEntity summon(ServerWorld world, ServerPlayerEntity player,
							   net.minecraft.entity.EntityType<? extends GhostEntity> type) {
		try {
			GhostEntity ghost = type.create(world);
			if (ghost == null) {
				return null;
			}
			// 五只鬼按序号摆成半圆，别全叠在一个点上（叠一起会互相挤开、抢目标）。
			int index = SUMMONED++;
			double angle = Math.PI * (0.15 + 0.7 * (index % 5) / 4.0);
			double radius = 4.0;
			ghost.refreshPositionAndAngles(
					player.getX() + Math.cos(angle) * radius,
					player.getY(),
					player.getZ() + Math.sin(angle) * radius,
					player.getYaw(), 0.0f);
			world.spawnEntity(ghost);
			return ghost;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} 召唤 {} 失败", PREFIX, type, t);
			return null;
		}
	}
}
