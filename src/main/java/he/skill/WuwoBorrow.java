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
 * 无我鬼 · 四级「失我」—— 6 秒内把操控权交给鬼。
 *
 * <h2>效果</h2>
 * <ul>
 *   <li>鬼自动索敌 8 格、自动普攻（面板 ×1.0）、移速 +30%；</li>
 *   <li>玩家操作全部吞掉（{@code s2c_wuwo_ctrl} 100%），视角保留；</li>
 *   <li>免疫意识空白 / 定身；<b>没有任何免伤</b>；</li>
 *   <li>代价：自我值 -5；结束后 3 秒操控不稳（50% 吞键）+ 缓慢 II。</li>
 * </ul>
 *
 * <p>冷却 20 秒，复苏值 +150。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoBorrow {

	/** 持续 6 秒。 */
	public static final int DURATION_TICKS = 120;

	/** 冷却 20 秒。 */
	public static final int COOLDOWN_TICKS = 400;

	/** 自我值消耗。 */
	public static final int SELF_COST = 5;

	/** 索敌半径。 */
	private static final double RADIUS = 8.0;

	/** 每次普攻间隔。 */
	private static final int ATTACK_INTERVAL = 10;

	/** 代打里「抹除意识」的间隔（2 秒）。 */
	private static final int AUTO_ERASE_INTERVAL = 40;

	/**
	 * 结束后操控不稳的时长。
	 *
	 * <p>不稳的<b>概率</b>由客户端写死 50%（{@code WuwoClientState#shouldFail}），
	 * 这里只发时长；不要再用 {@code s2c_wuwo_ctrl} 下发一个 50 的常驻百分比。
	 */
	private static final int UNSTABLE_TICKS = 60;

	private static final UUID SPEED_ID = UUID.fromString("6b4c1c7e-4c17-4a55-9f5e-1b0f0c2d7a31");

	private static final Map<UUID, State> ACTIVE = new HashMap<>();

	private WuwoBorrow() {
	}

	/** 触发一次 V。 */
	public static boolean start(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		if (WuwoCollapse.isCollapsed(player)) {
			return false;
		}
		if (GhostDomainManager.isSkillOnCooldown(player, "eon_wuwo_borrow")) {
			long left = GhostDomainManager.getSkillCooldownRemaining(player, "eon_wuwo_borrow");
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".cooldown",
					String.format("%.1f", left / 20.0)), true);
			return false;
		}
		// 必须严格大于消耗：恰好 5 时 drain 会把自我值扣到 0 并触发丢失自我窗口（F2）
		if (WuwoSelf.get(player) <= SELF_COST) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.not_enough_self"), true);
			return false;
		}
		WuwoSelf.drain(player, SELF_COST);
		GhostDomainManager.setSkillCooldown(player, "eon_wuwo_borrow", COOLDOWN_TICKS);
		ACTIVE.put(player.getUuid(), new State(DURATION_TICKS));
		ModNetworking.sendWuwoControl(player, 100, false);
		if (player.getWorld() instanceof ServerWorld world) {
			world.playSound(null, player.getX(), player.getY(), player.getZ(),
					SoundEvents.ENTITY_EVOKER_CAST_SPELL, SoundCategory.PLAYERS, 0.9f, 0.6f);
		}
		return true;
	}

	/** 每 tick 驱动。 */
	public static void tick(ServerWorld world) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		var iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, State> entry = iterator.next();
			ServerPlayerEntity player = world.getServer() == null ? null
					: world.getServer().getPlayerManager().getPlayer(entry.getKey());
			if (player == null || player.getWorld() != world) {
				continue;
			}
			State state = entry.getValue();
			// 防御：借身期间丢失自我窗口若已开始（外部归零等），立即收掉代打，
			// 避免两套战斗循环叠加。操控包归 WuwoCollapse 管理（begin 已发 100/true
			// 放行摇铃），这里不能走 finish 的 control(0,false) 覆盖它，只撤移速修饰。
			if (WuwoCollapse.isCollapsed(player)) {
				iterator.remove();
				EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED);
				if (speed != null) {
					speed.removeModifier(SPEED_ID);
				}
				continue;
			}
			if (!player.isAlive() || state.ticks <= 0) {
				iterator.remove();
				finish(player);
				continue;
			}
			state.ticks--;
			drive(player, state);
		}
	}

	private static void drive(ServerPlayerEntity player, State state) {
		// 双保险：tick 与 drive 之间窗口开始时，不再执行代打动作（F2）
		if (WuwoCollapse.isCollapsed(player)) {
			return;
		}
		// 移速 +30%
		EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED);
		if (speed != null && speed.getModifier(SPEED_ID) == null) {
			speed.addTemporaryModifier(new EntityAttributeModifier(
					SPEED_ID, "eon_wuwo_borrow", 0.30, EntityAttributeModifier.Operation.MULTIPLY_TOTAL));
		}
		// 免疫意识空白 / 定身
		player.removeStatusEffect(he.registry.ModEffects.WUWO_BLANK);
		player.removeStatusEffect(StatusEffects.SLOWNESS);

		LivingEntity target = WuwoCombat.nearestTarget(player,
				WuwoCombat.searchRange(player, RADIUS));
		// 鬼替你打的时候，也会借玩家身上其他鬼的技能（每秒一次，见 WuwoBorrowedSkills）
		WuwoBorrowedSkills.tick(player, target, state.ticks);
		if (target == null) {
			return;
		}
		// 鬼域覆盖范围内直接扑过去
		double distance = player.squaredDistanceTo(target);
		if (distance > 9.0 && state.ticks % ATTACK_INTERVAL == 0) {
			WuwoCombat.teleportNextTo(player, target);
		}
		if (state.ticks % ATTACK_INTERVAL == 0) {
			WuwoCombat.strike(player, target, 1.0f);
		}
		// 代打也会用「抹除意识」：每 2 秒一次
		if (state.ticks % AUTO_ERASE_INTERVAL == 0) {
			WuwoBlank.erase(player, target);
		}
	}

	private static void finish(ServerPlayerEntity player) {
		EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED);
		if (speed != null) {
			speed.removeModifier(SPEED_ID);
		}
		player.addStatusEffect(new StatusEffectInstance(
				StatusEffects.SLOWNESS, 60, 1, false, false, false));
		// 收手必须把操控权还回来：50% 只活在下面那 3 秒「操控不稳」窗口里。
		// 不能拿 s2c_wuwo_ctrl 把它常驻下去 —— 旧版就是这里发的 50，
		// 用一次失我之后玩家半秒按一下的键全被吞，直到重开客户端才恢复。
		ModNetworking.sendWuwoControl(player, 0, false);
		ModNetworking.sendWuwoUnstable(player, UNSTABLE_TICKS);
	}

	public static boolean isActive(ServerPlayerEntity player) {
		return player != null && ACTIVE.containsKey(player.getUuid());
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			ACTIVE.remove(uuid);
		}
	}

	public static void clear() {
		ACTIVE.clear();
	}

	private static final class State {
		int ticks;

		State(int ticks) {
			this.ticks = ticks;
		}
	}
}
