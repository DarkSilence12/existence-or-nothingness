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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

import java.util.UUID;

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
		// 回写 key 必须与落库的「学校所在维度@学校坐标」一致：张和可能被引到下界 / 末地等
		// 异维度死亡，直接用死亡维度拼 key 会在死亡维度新建重复条目，学校维度原条目永远不置 dead。
		// 与鬼相死亡 onGuiXiangDeath 同一套 findEntryWorld 口径。
		ServerWorld entryWorld = findEntryWorld(world, schoolPos, zhangHe.getUuid());

		ZhangHeWorldState.markZhangHeDead(
				entryWorld, schoolPos, zhangHe.getUuid(), zhangHe.getBlockPos());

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
		// 鬼相实体在死亡维度生成（spawnGuiXiang 用 world），但状态 key 必须挂学校维度条目，
		// 否则异维度死亡时会在死亡维度再建一条重复学校记录。
		ZhangHeWorldState.markGhostSpawned(
				entryWorld, schoolPos, ghost.getUuid(), ghost.getBlockPos());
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
		if (ghost.getWorld() instanceof ServerWorld deathWorld && ghost.getSchoolPos() != null) {
			// 回写 key 必须与 ZhangHeWorldState 落库的「学校所在维度@学校坐标」一致。
			// 条目挂在学校维度，鬼可能被引到下界/末地等其他维度死亡；直接用死亡维度拼 key
			// 会查不到条目，ghostAlive 永久为 true。这里先定位条目真正所属的维度世界再回写。
			ServerWorld entryWorld = findEntryWorld(deathWorld, ghost.getSchoolPos(), ghost.getUuid());
			ZhangHeWorldState.markGhostGone(entryWorld, ghost.getSchoolPos());
		}
		GuiyuDomainCompat.clearEntityTier(ghost.getUuid());
	}

	/**
	 * 找到学校条目实际所属的维度世界（跨维度死亡回写用）。
	 *
	 * <p>ZhangHeWorldState 的 key 是 {@code 维度@坐标}，条目在张和死亡/鬼相生成时按
	 * 学校所在维度落库；张和 / 鬼相可能在别的维度死亡，因此不能用死亡维度直接查。
	 * 遍历服务器所有维度：
	 * <ol>
	 *   <li>优先用 {@code entryUuid} 精确匹配条目里的 {@code ghostUuid} 或
	 *       {@code zhangHeUuid}——即使两个维度在同一坐标都有学校，也不会认错条目；</li>
	 *   <li>老档缺对应 uuid 时，退化为「死亡维度命中 → 任意同坐标条目 → 死亡维度」。</li>
	 * </ol>
	 * 找不到任何条目时返回死亡维度，{@code markGhostGone} 内部 find 为 null 会安全空转，
	 * {@code markZhangHeDead} 则按死亡维度新建条目，均与旧行为一致。
	 */
	private static ServerWorld findEntryWorld(ServerWorld deathWorld, BlockPos schoolPos, UUID entryUuid) {
		MinecraftServer server = deathWorld.getServer();
		ServerWorld samePosFallback = null;
		if (server != null) {
			for (ServerWorld world : server.getWorlds()) {
				ZhangHeWorldState.SchoolEntry entry = ZhangHeWorldState.find(world, schoolPos);
				if (entry == null) {
					continue;
				}
				if (entryUuid != null && (entryUuid.toString().equals(entry.ghostUuid)
						|| entryUuid.toString().equals(entry.zhangHeUuid))) {
					return world;
				}
				if (samePosFallback == null) {
					samePosFallback = world;
				}
			}
		}
		// 老档没有对应 uuid：优先死亡维度（同维度死亡的常规路径），否则用第一个同坐标条目。
		if (ZhangHeWorldState.find(deathWorld, schoolPos) != null) {
			return deathWorld;
		}
		return samePosFallback != null ? samePosFallback : deathWorld;
	}
}
