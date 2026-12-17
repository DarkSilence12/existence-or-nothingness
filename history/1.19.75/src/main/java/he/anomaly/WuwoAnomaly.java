package he.anomaly;

import com.xie.smfs.api.GhostSpawnAPI;
import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import he.player.SelfCarrier;
import he.registry.ModEntities;
import he.registry.ModItems;
import he.skill.WuwoSelf;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.EntityType;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 异类和「无我鬼」的接缝：隐性自我值、五鬼重嵌、以及全存档限量。
 *
 * <h2>隐性自我值</h2>
 * 异类成为那一刻，自我值初始化成 100（只初始化一次，NBT 记
 * {@code eon_wuwo_anomaly_init}）。之后每秒由 {@link WuwoSelf} 按
 * 「-2 / 游戏日」往下扣，无我鬼等级越高扣得越快。
 *
 * <h2>五鬼重嵌</h2>
 * 异类死亡后丢掉五只鬼（无视 / 无闻 / 无念 / 无形 / 无我），
 * 重生 / 旁观转世 / 上线时自动补回，<b>等级 10、面板按 10 级算、复苏值归 0</b>。
 *
 * <p><b>不要再把复苏值补到 required（1000）</b>：主包
 * {@code GhostDomainManager#checkRevivalDegree} 看到任意槽 >= 1000 会直接
 * {@code InstantKillUtil.executePlayerSelfKill}，补满等于当场处决。
 *
 * <h2>全存档唯一</h2>
 * 异类诞生后，五只鬼全部停止刷新（主包 {@code lockGhostType} +
 * 本模组 {@link he.spawn.HauntSpawner} 的闸门）。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoAnomaly {

	/** 五只鬼（按槽位顺序）。 */
	private static final String[] FIVE = {
			ExistenceOrNothingness.WUSHI_GHOST,
			ExistenceOrNothingness.WUWEN_GHOST,
			ExistenceOrNothingness.WUNIAN_GHOST,
			ExistenceOrNothingness.WUXING_GHOST,
			ExistenceOrNothingness.WUWO_GHOST
	};

	/** 已经锁定的鬼类型。 */
	private static final Set<String> LOCKED = new HashSet<>();

	private WuwoAnomaly() {
	}

	public static void init() {
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.player));
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> onJoin(newPlayer));
		ServerLifecycleEvents.SERVER_STARTED.register(WuwoAnomaly::onServerStarted);
		// LOCKED 是无文件的纯内存镜像：停服时清空，避免同 JVM 退回标题再开新档时残留上一档锁定。
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> LOCKED.clear());
	}

	private static void onServerStarted(MinecraftServer server) {
		// 先清空再按新世界的持久封锁状态重建：同 JVM 切档 / 重复 STARTED 时都不会残留旧档数据。
		LOCKED.clear();
		// 世界里的封锁状态是持久的：重启后把内存表补回来
		try {
			if (GhostSpawnAPI.isGhostLocked(ModEntities.WUSHI_GHOST)) {
				for (int i = 0; i < 4; i++) {
					LOCKED.add(FIVE[i]);
				}
			}
			if (GhostSpawnAPI.isGhostLocked(ModEntities.WUWO_GHOST)) {
				LOCKED.add(ExistenceOrNothingness.WUWO_GHOST);
			}
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				onJoin(player);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 异类封锁状态恢复失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void onJoin(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		if (!he.ritual.AnomalyEffects.isAnomaly(player)) {
			return;
		}
		ensureSelfInit(player);
		// 只在上线时「欠着一次重嵌」才补——平时不缺也补会把鬼白送出去
		if (AnomalyGhostRestore.isPending(player)) {
			AnomalyGhostRestore.schedule(player);
		}
		lockSpawns(player);
	}

	/** 异类成为时把自我值初始化成 100（只做一次）。 */
	public static void ensureSelfInit(ServerPlayerEntity player) {
		if (!(player instanceof SelfCarrier carrier) || carrier.eon$isAnomalySelfInit()) {
			return;
		}
		carrier.eon$setAnomalySelfInit(true);
		carrier.eon$setWuwoSelf(WuwoSelf.MAX);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 成为异类，自我值初始化为 100",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	/** 五只鬼缺哪只补哪只，统一顶配。 */
	public static int ensureFiveGhosts(ServerPlayerEntity player) {
		return ensureFiveGhosts(player, true);
	}

	/**
	 * 五只鬼缺哪只补哪只，统一顶配；{@code notify} 控制要不要报一句。
	 *
	 * <p><b>无我鬼例外</b>：它只有在玩家驾驭过（世界里已封锁该鬼）时才会补，
	 * 没驾驭过的异类不会凭空多一只第五相。
	 *
	 * @return 这次补回来的只数
	 */
	public static int ensureFiveGhosts(ServerPlayerEntity player, boolean notify) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return 0;
		}
		int added = 0;
		for (String type : FIVE) {
			try {
				if (api.hasTamedGhost(player, type)) {
					continue;
				}
				// 无我鬼是第五相：没驾驭过就不白送。驾驭过的话
				// WuwoSelf#tickPlayer 会走 lockWuwo，世界里的封锁状态是持久的。
				if (ExistenceOrNothingness.WUWO_GHOST.equals(type) && !isLocked(type)) {
					continue;
				}
				int slot = GhostSlots.firstWritableSlot(api, player);
				if (slot < 0) {
					ExistenceOrNothingness.LOGGER.warn("[{}] {} 的鬼槽已满，无法补回 {}",
							ExistenceOrNothingness.MOD_ID, player.getName().getString(), type);
					continue;
				}
				ItemStack stack = ghostItem(type);
				if (stack.isEmpty()) {
					continue;
				}
				if (GhostSlots.place(api, player, slot, stack, type)) {
					added++;
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 补回 {} 失败",
						ExistenceOrNothingness.MOD_ID, type, t);
			}
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的五鬼重嵌：补回 {} 只",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), added);
		if (added > 0 && notify) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.reembed", added), false);
		}
		return added;
	}

	private static ItemStack ghostItem(String type) {
		return switch (type) {
			case ExistenceOrNothingness.WUSHI_GHOST -> new ItemStack(ModItems.WUSHI_GHOST);
			case ExistenceOrNothingness.WUWEN_GHOST -> new ItemStack(ModItems.WUWEN_GHOST);
			case ExistenceOrNothingness.WUNIAN_GHOST -> new ItemStack(ModItems.WUNIAN_GHOST);
			case ExistenceOrNothingness.WUXING_GHOST -> new ItemStack(ModItems.WUXING_GHOST);
			case ExistenceOrNothingness.WUWO_GHOST -> new ItemStack(ModItems.WUWO_GHOST);
			default -> ItemStack.EMPTY;
		};
	}

	// ------------------------------------------------------------------
	// 封锁
	// ------------------------------------------------------------------

	/** 异类存在：四只「无」鬼停止刷新。 */
	public static void lockSpawns(ServerPlayerEntity player) {
		lock(player, FIVE, 4, "异类已存在：四只鬼停止刷新");
	}

	/** 异类驾驭无我鬼之后：无我鬼也一起封锁。 */
	public static void lockWuwo(ServerPlayerEntity player) {
		lock(player, new String[]{ExistenceOrNothingness.WUWO_GHOST}, 1,
				"异类已驾驭无我鬼：无我鬼停止刷新");
	}

	private static void lock(ServerPlayerEntity player, String[] types, int size, String log) {
		if (LOCKED.size() >= FIVE.length) {
			return;
		}
		ServerWorld overworld = player.getServer() == null ? null : player.getServer().getOverworld();
		int before = LOCKED.size();
		for (int i = 0; i < size; i++) {
			String type = types[i];
			if (!LOCKED.add(type)) {
				continue;
			}
			try {
				EntityType<?> entityType = entityType(type);
				if (overworld != null && entityType != null) {
					GhostSpawnAPI.lockGhostType(overworld, entityType);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 封锁 {} 刷新失败",
						ExistenceOrNothingness.MOD_ID, type, t);
			}
		}
		if (LOCKED.size() > before) {
			ExistenceOrNothingness.LOGGER.info("[{}] {}", ExistenceOrNothingness.MOD_ID, log);
		}
	}

	private static EntityType<?> entityType(String type) {
		return switch (type) {
			case ExistenceOrNothingness.WUSHI_GHOST -> ModEntities.WUSHI_GHOST;
			case ExistenceOrNothingness.WUWEN_GHOST -> ModEntities.WUWEN_GHOST;
			case ExistenceOrNothingness.WUNIAN_GHOST -> ModEntities.WUNIAN_GHOST;
			case ExistenceOrNothingness.WUXING_GHOST -> ModEntities.WUXING_GHOST;
			case ExistenceOrNothingness.WUWO_GHOST -> ModEntities.WUWO_GHOST;
			default -> null;
		};
	}

	/** 这个鬼类型是否已被异类锁死（HauntSpawner 查）。 */
	public static boolean isLocked(String type) {
		return type != null && LOCKED.contains(type);
	}

	/** 五只鬼的列表（命令用）。 */
	public static List<String> fiveTypes() {
		return List.of(FIVE);
	}
}
