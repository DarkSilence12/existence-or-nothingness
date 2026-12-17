/*
 * Existence or Nothingness（存在与虚无）
 * Copyright (c) 2026 长河 (ChangHe)
 *
 * 源代码：MIT License（仅限代码，详见工程根目录 LICENSE）。
 * 美术与内容资产：All Rights Reserved（详见 LICENSE-ASSETS）。
 *
 * @author 长河
 * @license MIT
 */
package he.spawn;

import he.ExistenceOrNothingness;
import he.entity.GuiXiangEntity;
import he.entity.ZhangHeEntity;
import he.registry.ModEntities;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * 仅用于开发期验证「张和死亡 → 鬼相爆出」的服务器 tick 自测。
 *
 * <p>只有运行目录存在 {@code eon_selftest.flag} 时才启用；正式游戏不会触发。
 * 它绕过聊天/命令输入，直接在主世界 (0,100,0) 生成张和，2 秒后 kill，
 * 再等 1.5 秒统计鬼相，专门确认 onDeath 直调链是否真的跑通。
 */
public final class ZhangHeSelfTest {

	private static boolean enabled;
	private static int ticks;
	private static UUID zhangHeId;
	private static ZhangHeEntity zhangHeRef;
	private static UUID spawnedGhostId;
	private static ServerWorld targetWorld;

	private ZhangHeSelfTest() {
	}

	public static void init() {
		// 是否启用只在 init 判一次：旧写法在 tick 里每 tick 每世界做一次 Files.exists，
		// 关着的时候也在打文件系统。
		enabled = Files.exists(Path.of("eon_selftest.flag"));
		if (!enabled) {
			ExistenceOrNothingness.LOGGER.info(
					"[EON-SELFTEST] 未找到 eon_selftest.flag，自测不启用");
			return;
		}
		ExistenceOrNothingness.LOGGER.warn(
				"[EON-SELFTEST] 自测已启用：会在主城生成张和并 kill，请勿在有玩家存档的服务器上运行");
		net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ZhangHeEntity zhangHe) {
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] AFTER_DEATH uuid={} hp={} removed={}",
						zhangHe.getUuid(), zhangHe.getHealth(), zhangHe.isRemoved());
			}
		});
		ServerTickEvents.END_WORLD_TICK.register(world -> {
			if (!enabled) {
				return;
			}
			if (targetWorld == null) {
				net.minecraft.server.network.ServerPlayerEntity player =
						world.getServer().getPlayerManager().getPlayerList().isEmpty()
								? null : world.getServer().getPlayerManager().getPlayerList().get(0);
				if (player == null) {
					return;
				}
				targetWorld = player.getServerWorld();
			}
			if (world != targetWorld) {
				return;
			}
			ticks++;
			if (ticks == 40) {
				net.minecraft.server.network.ServerPlayerEntity player =
						world.getServer().getPlayerManager().getPlayerList().isEmpty()
								? null : world.getServer().getPlayerManager().getPlayerList().get(0);
				if (player == null) {
					ExistenceOrNothingness.LOGGER.warn("[EON-SELFTEST] 没有玩家，跳过");
					return;
				}
				double sx = player.getX() + 2.0D;
				double sy = player.getY();
				double sz = player.getZ();
				ZhangHeEntity zhangHe = ModEntities.ZHANG_HE.create(world);
				if (zhangHe == null) {
					ExistenceOrNothingness.LOGGER.warn("[EON-SELFTEST] 张和 create 返回 null");
					return;
				}
				zhangHe.refreshPositionAndAngles(sx, sy, sz, 0.0F, 0.0F);
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] 生成前 removed={} reason={} chunkLoaded={} worldClient={} pos={} dim={} alive={} spectator={}",
						zhangHe.isRemoved(), zhangHe.getRemovalReason(),
						world.isChunkLoaded((int) Math.floor(sx) >> 4, (int) Math.floor(sz) >> 4),
						world.isClient(), zhangHe.getBlockPos(), world.getRegistryKey(),
						player.isAlive(), player.isSpectator());
				boolean spawned = world.spawnEntity(zhangHe);
				if (!spawned) {
					zhangHe = ModEntities.ZHANG_HE.spawn(
							world, new BlockPos((int) sx, (int) sy, (int) sz),
							net.minecraft.entity.SpawnReason.COMMAND);
					spawned = zhangHe != null;
				}
				zhangHeId = zhangHe == null ? null : zhangHe.getUuid();
				zhangHeRef = zhangHe;
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] 生成张和 success={} uuid={} hp={}/{} pos={}",
						spawned, zhangHeId,
						zhangHe == null ? -1 : zhangHe.getHealth(),
						zhangHe == null ? -1 : zhangHe.getMaxHealth(),
						zhangHe == null ? null : zhangHe.getBlockPos());
			}
			if (ticks == 41) {
				ZhangHeEntity zhangHe = findZhangHe(world);
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] 生成后 1 tick 是否存在={} refRemoved={} refReason={} refAlive={} refWorldSame={} refPos={}",
						zhangHe != null,
						zhangHeRef == null ? null : zhangHeRef.isRemoved(),
						zhangHeRef == null ? null : zhangHeRef.getRemovalReason(),
						zhangHeRef == null ? null : zhangHeRef.isAlive(),
						zhangHeRef != null && zhangHeRef.getWorld() == world,
						zhangHeRef == null ? null : zhangHeRef.getBlockPos());
				if (zhangHe != null) {
					zhangHe.tick();
				}
			}
			if (ticks == 80) {
				net.minecraft.server.network.ServerPlayerEntity player =
						world.getServer().getPlayerManager().getPlayerList().isEmpty()
								? null : world.getServer().getPlayerManager().getPlayerList().get(0);
				ServerWorld current = player == null ? world : player.getServerWorld();
				ZhangHeEntity zhangHe = findZhangHe(current);
				if (zhangHe == null) {
					ExistenceOrNothingness.LOGGER.warn("[EON-SELFTEST] 2 秒后找不到张和，uuid={}", zhangHeId);
					return;
				}
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] 准备 kill：hp={}/{} dead={} removed={} pos={}",
						zhangHe.getHealth(), zhangHe.getMaxHealth(), zhangHe.isDead(),
						zhangHe.isRemoved(), zhangHe.getBlockPos());
				zhangHe.kill();
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] kill 调用后：dead={} removed={}",
						zhangHe.isDead(), zhangHe.isRemoved());
			}
			if (ticks == 110) {
				net.minecraft.server.network.ServerPlayerEntity player =
						world.getServer().getPlayerManager().getPlayerList().isEmpty()
								? null : world.getServer().getPlayerManager().getPlayerList().get(0);
				ServerWorld current = player == null ? world : player.getServerWorld();
				double cx = player == null ? 0.0D : player.getX();
				double cy = player == null ? 100.0D : player.getY();
				double cz = player == null ? 0.0D : player.getZ();
				Box box = new Box(cx - 32, cy - 16, cz - 32, cx + 32, cy + 16, cz + 32);
				List<GuiXiangEntity> ghosts = current.getEntitiesByClass(GuiXiangEntity.class, box, e -> true);
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] 1.5 秒后鬼相数量={} 学校状态={}",
						ghosts.size(), ZhangHeWorldState.count());
				for (GuiXiangEntity ghost : ghosts) {
					ExistenceOrNothingness.LOGGER.info(
							"[EON-SELFTEST] 鬼相 uuid={} pos={} 强度={} 等级={} 域={} 实际域={} 锁={}",
							ghost.getUuid(), ghost.getBlockPos(),
							ghost.getSpiritualStrength(), ghost.getGhostLevel(),
							ghost.getGhostDomainLevel(), ghost.getGhostDomainActualLevel(),
							ghost.isDeadlocked());
					if (ghost.getSpiritualStrength() <= 100) {
						spawnedGhostId = ghost.getUuid();
					}
				}
				FileDump.dump();
			}
			if (ticks == 180) {
				ServerWorld current = targetWorld == null ? world : targetWorld;
				GuiXiangEntity ghost = findGhost(current, spawnedGhostId);
				ExistenceOrNothingness.LOGGER.info(
						"[EON-SELFTEST] 3.5 秒后鬼相存在={} 可封印={} 强度={}",
						ghost != null, ghost != null && ghost.isDeadlocked(),
						ghost == null ? -1 : ghost.getSpiritualStrength());
				if (ghost != null) {
					ghost.discard();
					ExistenceOrNothingness.LOGGER.info(
							"[EON-SELFTEST] 模拟黄金容器 discard 后 removed={} reason={}",
							ghost.isRemoved(), ghost.getRemovalReason());
				}
			}
		});
	}

	private static GuiXiangEntity findGhost(ServerWorld world, UUID uuid) {
		if (uuid == null) {
			return null;
		}
		for (GuiXiangEntity ghost : world.getEntitiesByClass(
				GuiXiangEntity.class,
				new Box(-2048, -128, -2048, 2048, 512, 2048), e -> true)) {
			if (uuid.equals(ghost.getUuid())) {
				return ghost;
			}
		}
		return null;
	}

	private static ZhangHeEntity findZhangHe(ServerWorld world) {
		if (zhangHeId == null) {
			return null;
		}
		for (ZhangHeEntity zhangHe : world.getEntitiesByClass(
				ZhangHeEntity.class,
				new Box(-2048, -128, -2048, 2048, 512, 2048), e -> true)) {
			if (zhangHeId.equals(zhangHe.getUuid())) {
				return zhangHe;
			}
		}
		return null;
	}

	/** 小工具：把状态文件路径打到日志，避免 file 未初始化时静默。 */
	private static final class FileDump {
		private static void dump() {
			ExistenceOrNothingness.LOGGER.info(
					"[EON-SELFTEST] 状态文件是否已初始化={}",
					ZhangHeWorldState.debugFile() != null);
		}
	}
}
