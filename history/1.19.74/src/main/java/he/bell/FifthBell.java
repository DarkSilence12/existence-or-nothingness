package he.bell;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.registry.ModSounds;
import he.ritual.AnomalyEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 异类的第四个念头：<b>第五声</b>。
 *
 * <p>16 格内所有鬼（含别人的）硬直 3 秒，代价 3 点铃魂，冷却 5 分钟。
 *
 * <h2>硬直怎么实现</h2>
 * 本体 {@code GhostEntity} 没有现成的「眩晕」API，但它有
 * {@code setGhostBehaviorsEnabled(boolean)}：关掉之后鬼的整套行为（索敌、追击、
 * 攻击、鬼域动作）都会停。这里关掉它并清空所有目标，3 秒后再恢复成原来的状态。
 *
 * <p>被压住的鬼同时清掉 chase / attack / faction 三种目标，否则行为关了、
 * 目标还挂着，恢复的瞬间会立刻扑上来。
 *
 * @author 长河
 * @license MIT
 */
public final class FifthBell {

	/** 生效半径。 */
	public static final int RANGE = 16;

	/** 硬直时长：3 秒。 */
	public static final int STUN_TICKS = 60;

	/** 消耗铃魂。 */
	public static final int ENERGY_COST = 3;

	/** 冷却：5 分钟。 */
	public static final long COOLDOWN_MS = 300_000L;

	/** 冷却键。 */
	public static final String COOLDOWN_KEY = "fifth";

	/** 正在硬直中的鬼。 */
	private static final class Stun {
		int ticks;
		boolean previousBehaviors;
		ServerWorld world;

		Stun(int ticks, boolean previousBehaviors, ServerWorld world) {
			this.ticks = ticks;
			this.previousBehaviors = previousBehaviors;
			this.world = world;
		}
	}

	private static final Map<UUID, Stun> STUNNED = new HashMap<>();

	private FifthBell() {
	}

	/**
	 * 摇第五声。
	 *
	 * @return {@code true} 表示真的发动了（范围里没有鬼时不扣魂、不进冷却）
	 */
	public static boolean trigger(ServerPlayerEntity player, ItemStack stack) {
		if (player == null || stack == null || stack.isEmpty()) {
			return false;
		}
		if (!AnomalyEffects.isAnomaly(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.not"), true);
			return false;
		}
		if (!(player.getWorld() instanceof ServerWorld world)) {
			return false;
		}
		long cooldown = BellCooldowns.remaining(player, COOLDOWN_KEY);
		if (cooldown > 0L) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.cooldown",
					BellCooldowns.format(cooldown)), true);
			return false;
		}
		if (BellEnergy.get(stack) < ENERGY_COST) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.no_energy",
					ENERGY_COST), true);
			return false;
		}
		Box box = player.getBoundingBox().expand(RANGE);
		List<GhostEntity> ghosts = world.getEntitiesByClass(GhostEntity.class, box,
				GhostEntity::isAlive);
		if (ghosts.isEmpty()) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.no_ghost"), true);
			return false;
		}
		BellEnergy.set(stack, Math.max(0, BellEnergy.get(stack) - ENERGY_COST));
		BellCooldowns.set(player, stack, COOLDOWN_KEY, COOLDOWN_MS);
		for (GhostEntity ghost : ghosts) {
			stun(ghost);
		}
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".fifth.done",
				ghosts.size()), true);
		world.playSound(null, player.getX(), player.getY(), player.getZ(),
				ModSounds.RITUAL_BELL, SoundCategory.PLAYERS, 3.0f, 0.42f);
		world.spawnParticles(ParticleTypes.SOUL, player.getX(), player.getBodyY(0.8),
				player.getZ(), 80, RANGE / 2.0, 1.2, RANGE / 2.0, 0.02);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 摇了第五声：{} 只鬼硬直 {} tick",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				ghosts.size(), STUN_TICKS);
		return true;
	}

	private static void stun(GhostEntity ghost) {
		stunQuietly(ghost, true);
		Stun previous = STUNNED.get(ghost.getUuid());
		boolean wasEnabled = previous == null ? true : previous.previousBehaviors;
		STUNNED.put(ghost.getUuid(),
				new Stun(STUN_TICKS, wasEnabled, (ServerWorld) ghost.getWorld()));
	}

	private static void stunQuietly(GhostEntity ghost, boolean stopNow) {
		try {
			if (stopNow) {
				ghost.setGhostBehaviorsEnabled(false);
			}
			ghost.setChaseTarget(null);
			ghost.setAttackTarget(null);
			ghost.setGhostFactionTarget(null);
			ghost.setTarget(null);
			ghost.getNavigation().stop();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 第五声压鬼失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 每 tick 推进：到点的鬼恢复行为。 */
	public static void tick(ServerWorld world) {
		if (STUNNED.isEmpty()) {
			return;
		}
		var iterator = STUNNED.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Stun> entry = iterator.next();
			Stun state = entry.getValue();
			if (state.world != world) {
				continue;
			}
			var entity = world.getEntity(entry.getKey());
			if (entity == null) {
				iterator.remove();
				continue;
			}
			if (!(entity instanceof GhostEntity ghost) || !ghost.isAlive()) {
				iterator.remove();
				continue;
			}
			if (state.ticks-- <= 0) {
				try {
					ghost.setGhostBehaviorsEnabled(state.previousBehaviors);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 第五声恢复鬼行为失败",
							ExistenceOrNothingness.MOD_ID, t);
				}
				iterator.remove();
			}
		}
	}

	public static void clear() {
		STUNNED.clear();
	}

	public static String describe() {
		return STUNNED.size() + " 只";
	}
}
