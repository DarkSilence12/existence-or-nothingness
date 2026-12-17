package he.compat;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.entity.GhostMasterEntity;
import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.effect.SpiritAttributes;
import com.xie.smfs.registry.ModEffects;
import he.ExistenceOrNothingness;
import he.skill.GuiXiangState;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

/**
 * 鬼域补丁（guiyubuding）在鬼相化相期间的六成适配。
 *
 * <p>补丁的鬼公交 / 无限入侵 / 鬼血湖都靠 {@code PlayerEvents.getGhostTypeInSlot}
 * 查主鬼槽。鬼相的持久虚拟窗口会让它们整场化相都判定为“真的驾驭了”，
 * 所以这里把会产生滚雪球的数值按 0.6 收口：
 * <ul>
 *     <li>鬼公交：被动伤害 / 控制时长 / 复苏值；</li>
 *     <li>无限入侵：死亡回滚后的复苏值；</li>
 *     <li>鬼血湖：J/G/N 的时长与范围、复苏值。</li>
 * </ul>
 *
 * <p>补丁类不进入编译期依赖，所有补丁侧的挂点都在
 * {@code he.compat.guiyubuding.mixin} 里用字符串 target 完成。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiyuBudingCompat {

	/** 补丁的 mod id。 */
	public static final String PATCH_NAMESPACE = "guiyubuding";

	/** 六成。 */
	public static final float SIXTY = 0.6f;

	/**
	 * 鬼公交斩杀门槛：自身最大灵异强度要达到目标最大强度的 1.6 倍。
	 * 例：目标 1000 强度，自身至少 1600 才进入“必杀”分支。
	 */
	public static final float BUS_EXECUTE_THRESHOLD = 1.6f;

	private GuiyuBudingCompat() {
	}

	/** 目标类型是不是补丁注册的驾驭物。 */
	public static boolean isPatchType(String ghostType) {
		if (ghostType == null || ghostType.isEmpty()) {
			return false;
		}
		for (Item item : Registries.ITEM) {
			if (item instanceof BaseGhostEyeItem eye && ghostType.equals(eye.getGhostType())) {
				// 同名类型可能被其它附属也注册过；不能看到第一个非补丁物品就判死，
				// 要继续找 guiyubuding 命名空间的那一只。
				if (PATCH_NAMESPACE.equals(Registries.ITEM.getId(item).getNamespace())) {
					return true;
				}
			}
		}
		return false;
	}

	/** 当前是否化相成指定补丁鬼。 */
	public static boolean isXiang(PlayerEntity player, String ghostType) {
		return player != null
				&& GuiXiangState.isActive(player)
				&& GuiXiangState.isMainGuiXiang(player)
				&& ghostType.equals(GuiXiangState.activeType(player));
	}

	// ------------------------------------------------------------------
	// 鬼公交
	// ------------------------------------------------------------------

	/**
	 * 鬼公交被动的六成版本：伤害 500 → 300（Lv10），控制 30s → 18s，
	 * 击退 10 → 6，复苏 +40/-15 → +24/-9。
	 */
	public static void busPassive60(ServerPlayerEntity player, LivingEntity target) {
		if (player == null || target == null) {
			return;
		}
		// 记忆回放体不吃鬼公交被动：不击退、不打灵异伤害、不挂沉默/缓慢/挖掘疲劳/虚弱
		if (he.entity.EchoEntity.isMemoryReplay(target)) {
			return;
		}
		// 杨戬豁免：不击退、不结算鬼公交伤害、不挂控制。
		if (he.compat.YangJianGuard.isProtected(target)) {
			return;
		}
		try {
			int level = 0;
			for (int i = 0; i < 10; i++) {
				if ("ghost_bus".equals(PlayerEvents.getGhostTypeInSlot(player, i))) {
					level = PlayerEvents.getGhostSlotLevel(player, i);
					break;
				}
			}
			if (level <= 0) {
				return;
			}
			float damage = level * 20.0f * 1.5f;
			// 化相面板加在 TEMP_MAX_SPIRIT 上，getMaxSpirit 只读基础 maxSpirit；
			// 斩杀门槛必须把 60% 面板算进去，否则 1000 基础 + 60% 也到不了 1600。
			float playerMax = PlayerEvents.getMaxSpirit(player)
					+ PlayerEvents.getSpiritAttribute(player, SpiritAttributes.TEMP_MAX_SPIRIT);
			float targetMax = targetMaxSpiritualStrength(target);
			// 原补丁是“目标最大强度 < 自身最大强度”就必杀；化相鬼公交把门槛抬到 1.6 倍，
			// 目标 1000 时自身要 1600 才走必杀分支，否则只吃普通的六成被动伤害。
			if (targetMax > 0.0f
					&& targetMax * BUS_EXECUTE_THRESHOLD <= playerMax + 1.0e-3f) {
				damage = targetMax * 1.5f;
			}
			double yaw = Math.toRadians(player.getYaw());
			target.setVelocity(-Math.sin(yaw) * 6.0, 0.8, Math.cos(yaw) * 6.0);
			target.velocityModified = true;
			GhostDomainManager.executeSkillSpiritAttack(player, target, damage);
			target.addStatusEffect(new StatusEffectInstance(
					ModEffects.SILENCE, 360, 0, false, false, true));
			target.addStatusEffect(new StatusEffectInstance(
					StatusEffects.SLOWNESS, 360, 0, false, false, true));
			target.addStatusEffect(new StatusEffectInstance(
					StatusEffects.MINING_FATIGUE, 360, 4, false, false, true));
			target.addStatusEffect(new StatusEffectInstance(
					StatusEffects.WEAKNESS, 360, 0, false, false, true));
			addBusRevival60(player, 40, 15);
		} catch (Throwable t) {
			// 补丁的 executePassive 原本有 try/catch；这里在 HEAD 取消原方法后
			// 必须自己兜住，否则异常会穿过攻击 / 碰撞回调把服务端 tick 带走。
			ExistenceOrNothingness.LOGGER.warn("[{}] 化相鬼公交被动执行失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	/**
	 * 鬼公交复苏值六成版本：增加 / 扣除都乘 0.6。
	 * 补丁自己的 {@code addBusRevivalDegree} 也走这里。
	 */
	public static void addBusRevival60(ServerPlayerEntity player, int increase, int decrease) {
		if (player == null) {
			return;
		}
		try {
			int busSlot = -1;
			for (int i = 0; i < 10; i++) {
				if ("ghost_bus".equals(PlayerEvents.getGhostTypeInSlot(player, i))) {
					busSlot = i;
					break;
				}
			}
			if (busSlot < 0) {
				return;
			}
			int add = Math.round(increase * SIXTY);
			int sub = Math.round(decrease * SIXTY);
			int current = PlayerEvents.getGhostSlotRevivalDegree(player, busSlot);
			int cap = PlayerEvents.getGhostSlotRequiredRevivalDegree(player, busSlot);
			if (PlayerEvents.hasGhostType(player, "ghost_blood_lake")) {
				cap = Math.min(cap, 900);
			}
			int next = Math.min(current + add, cap);
			if (next != current) {
				PlayerEvents.updateGhostSlotValue(player, busSlot, "revivalDegree", next);
			}
			for (int i = 0; i < 10; i++) {
				if (i == busSlot) {
					continue;
				}
				String otherType = PlayerEvents.getGhostTypeInSlot(player, i);
				if (otherType == null || otherType.isEmpty()) {
					continue;
				}
				int other = PlayerEvents.getGhostSlotRevivalDegree(player, i);
				int otherNext = Math.max(0, other - sub);
				if (otherNext != other) {
					PlayerEvents.updateGhostSlotValue(player, i, "revivalDegree", otherNext);
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 化相鬼公交复苏调整失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	private static float targetMaxSpiritualStrength(LivingEntity target) {
		if (target instanceof GhostEntity ghost) {
			return ghost.getMaxSpiritualStrength();
		}
		if (target instanceof GhostMasterEntity master) {
			return master.getSpiritualStrength();
		}
		if (target instanceof PlayerEntity player) {
			return PlayerEvents.getMaxSpirit(player)
					+ PlayerEvents.getSpiritAttribute(player, SpiritAttributes.TEMP_MAX_SPIRIT);
		}
		return 0.0f;
	}

	// ------------------------------------------------------------------
	// 无限入侵
	// ------------------------------------------------------------------

	/** 无限入侵死亡回滚后的复苏调整：+20/-10 → +12/-6。 */
	public static void applyInvasionRevival60(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		try {
			int slot = -1;
			for (int i = 0; i < 10; i++) {
				if ("infinite_invasion".equals(PlayerEvents.getGhostTypeInSlot(player, i))) {
					slot = i;
					break;
				}
			}
			if (slot < 0) {
				return;
			}
			int current = PlayerEvents.getGhostSlotRevivalDegree(player, slot);
			int required = PlayerEvents.getGhostSlotRequiredRevivalDegree(player, slot);
			int next = Math.min(current + Math.round(20 * SIXTY), required);
			if (next != current) {
				PlayerEvents.updateGhostSlotValue(player, slot, "revivalDegree", next);
			}
			for (int i = 0; i < 10; i++) {
				if (i == slot) {
					continue;
				}
				String otherType = PlayerEvents.getGhostTypeInSlot(player, i);
				if (otherType == null || otherType.isEmpty()) {
					continue;
				}
				int other = PlayerEvents.getGhostSlotRevivalDegree(player, i);
				int otherNext = Math.max(0, other - Math.round(10 * SIXTY));
				if (otherNext != other) {
					PlayerEvents.updateGhostSlotValue(player, i, "revivalDegree", otherNext);
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 化相无限入侵复苏调整失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	/** 化相期间吞噬鬼实体不给永久压制名额时的提示。 */
	public static void warnNoDevour(PlayerEntity player) {
		if (player != null) {
			player.sendMessage(Text.literal("§c化相之鬼差无法吞噬厉鬼（不获得压制名额）"), true);
		}
	}
}
