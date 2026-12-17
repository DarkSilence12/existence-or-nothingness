package he.skill;

import com.xie.smfs.manager.GhostDomainManager;
import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无我鬼 · 七级「丢失自我」—— 主动把自己的自我值打到 0。
 *
 * <h2>三段</h2>
 * <ol>
 *   <li><b>清空</b>：不管剩多少，自我值立刻归 0；</li>
 *   <li><b>60 秒爆发</b>：鬼替你打（索敌 12 格 / 普攻 ×2 / 每 <b>0.5 秒</b>一击 /
 *       每 2 秒自动抹意识），物理免伤、灵异照吃、普通伤害最低 1 血、禁疗，
 *       开场 16 格内所有有意识生物抹掉 12 秒意识；<b>再按一次 G 可手动结束</b>；</li>
 *   <li><b>60 秒丢失自我</b>：交给 {@link WuwoCollapse}（铃救 / 永久死档）。</li>
 * </ol>
 *
 * <p>手动结束（再按 G）不会进入丢失自我，但自我值只留 {@link #STOP_SELF_LEFT} 点，
 * 免得「打完就收手」变成零代价；自然结束才走完整的 60 秒窗口。
 *
 * <p>放逐与抹除<b>放行</b>：它们能打断爆发、也能直接把人送走。
 *
 * <p>冷却 120 秒，复苏值 +250。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoSelfless {

	/** 爆发 60 秒。 */
	public static final int DURATION_TICKS = 1200;

	/** 冷却 120 秒。 */
	public static final int COOLDOWN_TICKS = 2400;

	/** 开场抹意识的半径。 */
	private static final double ERASE_RADIUS = 16.0;

	/** 索敌半径。 */
	private static final double RADIUS = 12.0;

	/** 开场抹意识的时长（12 秒）。 */
	private static final int ERASE_TICKS = 240;

	/** 普攻间隔：10 tick = 0.5 秒。 */
	private static final int ATTACK_INTERVAL = 10;

	private static final int AUTO_ERASE_INTERVAL = 40;

	/** 手动收手后留下的自我值。 */
	public static final int STOP_SELF_LEFT = 10;

	private static final UUID SPEED_ID = UUID.fromString("b1f5a2d8-7c3e-4e19-9a61-2d4c8f0b5e77");

	private static final Map<UUID, Integer> ACTIVE = new HashMap<>();

	/** 被「抹除 / 强制击杀」放行的玩家；key = uuid，value = 截止毫秒。 */
	private static final Map<UUID, Long> LETHAL_ALLOWED = new HashMap<>();

	private WuwoSelfless() {
	}

	/** 放行一次致命结算（抹除用）：这段时间里 setHealth 的兜底不再把人拉回 1 血。 */
	public static void markLethal(ServerPlayerEntity player) {
		if (player != null) {
			LETHAL_ALLOWED.put(player.getUuid(), System.currentTimeMillis() + 2000L);
		}
	}

	/** 这一次致命结算是否被放行。 */
	public static boolean isLethalAllowed(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		Long until = LETHAL_ALLOWED.get(player.getUuid());
		if (until == null) {
			return false;
		}
		if (until < System.currentTimeMillis()) {
			LETHAL_ALLOWED.remove(player.getUuid());
			return false;
		}
		return true;
	}

	/** 触发一次 G；爆发中再按一次就是手动结束。 */
	public static boolean start(ServerPlayerEntity player, int level) {
		if (player == null) {
			return false;
		}
		// 神格免疫 · 五无归一：神没有自我可以丢，G 直接不生效
		if (he.god.GodImmunity.active(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".god.no_selfless"), true);
			return false;
		}
		// 再按一次 G：手动收手（不进入丢失自我，自我值只留 10 点）
		if (isBursting(player)) {
			return stop(player);
		}
		if (WuwoCollapse.isCollapsed(player)) {
			return false;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wuwo_selfless")) {
			long left = GhostDomainManager.getSkillCooldownRemaining(player, "eon_wuwo_selfless");
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".cooldown",
					String.format("%.1f", left / 20.0)), true);
			return false;
		}
		GhostDomainManager.setSkillCooldown(player, "eon_wuwo_selfless", COOLDOWN_TICKS);
		// 直接归零，不触发 handleZero（爆发结束才进 60 秒窗口）
		WuwoSelf.set(player, 0);
		ACTIVE.put(player.getUuid(), DURATION_TICKS);
		ModNetworking.sendWuwoControl(player, 100, false);
		ModNetworking.sendWuwoBurst(player, true);

		// 开场：16 格内所有有意识的生物抹掉 12 秒意识
		if (player.getWorld() instanceof ServerWorld world) {
			int erased = 0;
			for (LivingEntity entity : world.getEntitiesByClass(LivingEntity.class,
					player.getBoundingBox().expand(ERASE_RADIUS),
					e -> e != player && !he.entity.EchoEntity.isMemoryReplay(e)
							&& WuwoAttackRules.canPlayerAttack(e))) {
				WuwoBlank.apply(entity, ERASE_TICKS);
				erased++;
			}
			world.playSound(null, player.getX(), player.getY(), player.getZ(),
					SoundEvents.ENTITY_WARDEN_SONIC_BOOM, SoundCategory.PLAYERS, 1.2f, 0.4f);
			world.spawnParticles(net.minecraft.particle.ParticleTypes.SQUID_INK,
					player.getX(), player.getBodyY(0.5), player.getZ(),
					120, 1.2, 1.2, 1.2, 0.12);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 发动丢失自我（等级 {}，自我值清零）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), level);
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.selfless_hint"), true);
		return true;
	}

	/**
	 * 手动结束爆发（爆发中再按一次 G）。
	 *
	 * <p>不进 {@link WuwoCollapse}，但自我值只留 {@link #STOP_SELF_LEFT} 点：
	 * 想收手可以，不能当成零代价的 60 秒无敌。
	 */
	public static boolean stop(ServerPlayerEntity player) {
		if (player == null || !isBursting(player)) {
			return false;
		}
		ACTIVE.remove(player.getUuid());
		EntityAttributeInstance speed = player.getAttributeInstance(
				EntityAttributes.GENERIC_MOVEMENT_SPEED);
		if (speed != null) {
			speed.removeModifier(SPEED_ID);
		}
		ModNetworking.sendWuwoBurst(player, false);
		// 爆发开头把操控权压到了 100%（全吞键），手动收手必须还回来，
		// 否则客户端会一直吞键、玩家站着动不了（旧版就是这个 bug）。
		ModNetworking.sendWuwoControl(player, 0, false);
		player.removeStatusEffect(he.registry.ModEffects.WUWO_BLANK);
		WuwoSelf.set(player, STOP_SELF_LEFT);
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.selfless_stop",
				STOP_SELF_LEFT), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 手动结束丢失自我（自我值回 {}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), STOP_SELF_LEFT);
		return true;
	}

	/** 每 tick 驱动爆发。 */
	public static void tick(ServerWorld world) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		var iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Integer> entry = iterator.next();
			ServerPlayerEntity player = world.getServer() == null ? null
					: world.getServer().getPlayerManager().getPlayer(entry.getKey());
			if (player == null || player.getWorld() != world) {
				continue;
			}
			int left = entry.getValue() - 1;
			if (!player.isAlive() || left <= 0) {
				iterator.remove();
				finish(player);
				continue;
			}
			entry.setValue(left);
			drive(player, left);
		}
	}

	private static void drive(ServerPlayerEntity player, int left) {
		EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED);
		if (speed != null && speed.getModifier(SPEED_ID) == null) {
			speed.addTemporaryModifier(new EntityAttributeModifier(
					SPEED_ID, "eon_wuwo_selfless", 0.30, EntityAttributeModifier.Operation.MULTIPLY_TOTAL));
		}
		// 免控：意识空白 / 缓慢 / 定身都清掉
		player.removeStatusEffect(he.registry.ModEffects.WUWO_BLANK);
		player.removeStatusEffect(StatusEffects.SLOWNESS);

		LivingEntity target = WuwoCombat.nearestTarget(player,
				WuwoCombat.searchRange(player, RADIUS));
		// 鬼替你打的时候，也会借玩家身上其他鬼的技能（每秒一次，见 WuwoBorrowedSkills）
		WuwoBorrowedSkills.tick(player, target, left);
		if (target == null) {
			return;
		}
		// 鬼域覆盖范围内直接扑过去
		double distance = player.squaredDistanceTo(target);
		if (distance > 9.0 && left % ATTACK_INTERVAL == 0) {
			WuwoCombat.teleportNextTo(player, target);
		}
		if (left % ATTACK_INTERVAL == 0) {
			WuwoCombat.strike(player, target, 2.0f);
		}
		if (left % AUTO_ERASE_INTERVAL == 0) {
			WuwoBlank.erase(player, target);
		}
	}

	private static void finish(ServerPlayerEntity player) {
		EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED);
		if (speed != null) {
			speed.removeModifier(SPEED_ID);
		}
		ModNetworking.sendWuwoBurst(player, false);
		// 神格免疫：爆发结束也不进 60 秒丢失自我
		if (he.god.GodImmunity.active(player)) {
			WuwoSelf.set(player, WuwoSelf.MAX);
			return;
		}
		player.addStatusEffect(new StatusEffectInstance(
				StatusEffects.SLOWNESS, 40, 1, false, false, false));
		WuwoCollapse.begin(player);
	}

	/** 是否在 12 秒爆发里（伤害 / 免死 / 禁疗的 mixin 查这个）。 */
	public static boolean isBursting(ServerPlayerEntity player) {
		return player != null && ACTIVE.containsKey(player.getUuid());
	}

	/** 剩余 tick。 */
	public static int remaining(ServerPlayerEntity player) {
		return player == null ? 0 : ACTIVE.getOrDefault(player.getUuid(), 0);
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			ACTIVE.remove(uuid);
		}
	}

	public static void clear() {
		ACTIVE.clear();
	}
}
