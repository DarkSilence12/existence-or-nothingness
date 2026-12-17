package he.spawn;

import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.config.ModConfig;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.entity.GuiXiangEntity;
import he.entity.ZhangHeEntity;
import he.registry.ModEntities;
import he.registry.ModItems;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

/**
 * 张和死亡 → 鬼相爆出。
 *
 * <p>主模组 {@code GhostMasterEntity.method_6078} 的爆鬼/掉鬼分支是硬编码
 * {@code ModEntities.*}，没有给 addon 驭鬼者留死亡回调。张和是 addon 实体，
 * 直接 {@code super} 不会认他，所以这里用 Fabric 的 {@code AFTER_DEATH}
 * 复刻主模组两条分支：
 * <ul>
 *   <li>{@code ghostMasterRevival=true}：同 tick 在尸体位置生成鬼相，出生强度 100；</li>
 *   <li>{@code ghostMasterRevival=false}：掉现有的 {@code guixiang_ghost} 驾驭物。</li>
 * </ul>
 *
 * <p>不写 mixin、不反射；如果实测时序和主模组不一致，再加一个只包
 * {@link ZhangHeEntity} 的窄 mixin。
 *
 * @author 长河
 * @license MIT
 */
public final class ZhangHeDeathHandler {

	private ZhangHeDeathHandler() {
	}

	public static void init() {
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ZhangHeEntity zhangHe) {
				handleZhangHeDeath(zhangHe);
			}
			if (entity instanceof GuiXiangEntity ghost) {
				onGuiXiangDeath(ghost);
			}
		});
	}

	/**
	 * 张和死亡入口。{@link ZhangHeEntity#onDeath} 会直接调用一次；
	 * {@code AFTER_DEATH} 只做兜底，靠实体自己的 deathHandled 标记去重。
	 */
	public static void handleZhangHeDeath(ZhangHeEntity zhangHe) {
		if (zhangHe.getWorld().isClient() || !zhangHe.markDeathHandled()) {
			return;
		}
		onZhangHeDeath(zhangHe);
	}

	private static void onZhangHeDeath(ZhangHeEntity zhangHe) {
		if (!(zhangHe.getWorld() instanceof ServerWorld world)) {
			return;
		}

		BlockPos schoolPos = zhangHe.getSchoolPos();
		ZhangHeWorldState.SchoolEntry entry = ZhangHeWorldState.findByZhangHeUuid(zhangHe.getUuid());
		if (entry != null && entry.schoolPos != null) {
			schoolPos = entry.schoolPos;
		}
		if (schoolPos == null) {
			schoolPos = zhangHe.getBlockPos();
		}

		ZhangHeWorldState.markZhangHeDead(
				world, schoolPos, zhangHe.getUuid(), zhangHe.getBlockPos());

		boolean revival = true;
		try {
			revival = ModConfig.getInstance().ghostMasterRevival;
		} catch (Throwable ignored) {
			// 配置没读到就按主模组默认 true 处理
		}

		if (!revival) {
			zhangHe.dropStack(new ItemStack(ModItems.GUIXIANG_GHOST));
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 张和死亡：ghostMasterRevival=false，掉落鬼相驾驭物", ExistenceOrNothingness.MOD_ID);
			return;
		}

		GuiXiangEntity ghost = spawnGuiXiang(world, zhangHe);
		if (ghost == null) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 张和死亡：鬼相生成失败，位置 {}", ExistenceOrNothingness.MOD_ID,
					zhangHe.getBlockPos());
			return;
		}

		ghost.setSchoolPos(schoolPos);
		ZhangHeWorldState.markGhostSpawned(
				world, schoolPos, ghost.getUuid(), ghost.getBlockPos());
		GuiyuDomainCompat.setEntityTier(ghost.getUuid(), 5.0F);

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 张和死亡：鬼相已在 {} 爆出（强度 100）",
				ExistenceOrNothingness.MOD_ID, ghost.getBlockPos());
	}

	private static GuiXiangEntity spawnGuiXiang(ServerWorld world, ZhangHeEntity zhangHe) {
		GhostEntity spawned = null;
		try {
			GhostAPI api = ExistenceOrNothingness.ghost();
			if (api != null) {
				spawned = api.spawnGhost(
						ModEntities.GUIXIANG_GHOST, world,
						zhangHe.getX(), zhangHe.getY(), zhangHe.getZ(),
						true, 5, 96.0D, 'A');
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 张和死亡：GhostAPI 生成鬼相失败，退回原生 spawnEntity",
					ExistenceOrNothingness.MOD_ID, t);
		}

		GuiXiangEntity ghost;
		if (spawned instanceof GuiXiangEntity existing) {
			ghost = existing;
			ghost.refreshPositionAndAngles(
					zhangHe.getX(), zhangHe.getY(), zhangHe.getZ(),
					zhangHe.getYaw(), zhangHe.getPitch());
		} else {
			ghost = ModEntities.GUIXIANG_GHOST.create(world);
			if (ghost == null) {
				return null;
			}
			ghost.refreshPositionAndAngles(
					zhangHe.getX(), zhangHe.getY(), zhangHe.getZ(),
					zhangHe.getYaw(), zhangHe.getPitch());
			if (!world.spawnEntity(ghost)) {
				return null;
			}
		}

		ghost.setSpiritualStrength(100);
		ghost.setGhostDomainLevel(5);
		ghost.setGhostDomainRadius(96.0F);
		ghost.setTerrorLevel('A');
		return ghost;
	}

	private static void onGuiXiangDeath(GuiXiangEntity ghost) {
		if (ghost.getWorld() instanceof ServerWorld world && ghost.getSchoolPos() != null) {
			ZhangHeWorldState.markGhostGone(world, ghost.getSchoolPos());
		}
		GuiyuDomainCompat.clearEntityTier(ghost.getUuid());
	}
}
