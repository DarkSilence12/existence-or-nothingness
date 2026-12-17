package he.skill;

import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无形鬼的 J「抹去自我身形」——短暂消失、位移并免伤。
 *
 * <h2>表现</h2>
 * <ol>
 *   <li>按出手时的移动键方向位移 <b>3 格</b>（没按方向键就原地不动）；</li>
 *   <li>隐形 <b>1 秒</b>（原版隐身效果，会自动到期，不会留成永久隐形），
 *       原地留一圈黑色残影粒子；</li>
 *   <li>这 1 秒内 <b>免疫一切伤害</b>（{@code PlayerEntity#damage} 在 HEAD 取消）。</li>
 * </ol>
 *
 * <p>只服务端调用；客户端看到的是原版隐形 + 粒子，不需要额外同步。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingVanish {

	/** 隐形 / 免伤时长。 */
	public static final int DURATION = 20;

	/** 位移距离。 */
	public static final double DISTANCE = 3.0;

	private static final class State {

		final boolean hadInvisibility;
		int ticks;

		State(boolean hadInvisibility) {
			this.hadInvisibility = hadInvisibility;
			this.ticks = DURATION;
		}
	}

	private static final Map<UUID, State> ACTIVE = new HashMap<>();

	private WuxingVanish() {
	}

	/**
	 * 触发一次「抹去自我身形」。
	 *
	 * @param forward  移动键前后（-1 ~ 1）
	 * @param sideways 移动键左右（-1 ~ 1，左为正，和原版 Input 一致）
	 * @return 是否真的施放成功（玩家失效 / 不在服务端时返回 {@code false}）
	 */
	public static boolean trigger(ServerPlayerEntity player, float forward, float sideways) {
		if (player == null || !player.isAlive()) {
			return false;
		}
		if (!(player.getWorld() instanceof ServerWorld world)) {
			return false;
		}
		// 残影留在「原来的位置」：先记下来再位移
		double originX = player.getX();
		double originY = player.getBodyY(0.5);
		double originZ = player.getZ();

		Vec3d direction = inputDirection(player, forward, sideways);
		if (direction.lengthSquared() > 1.0e-4) {
			teleportForward(player, world, direction);
		}

		State previous = ACTIVE.get(player.getUuid());
		boolean hadInvisibility = previous != null
				? previous.hadInvisibility
				: player.hasStatusEffect(StatusEffects.INVISIBILITY);
		ACTIVE.put(player.getUuid(), new State(hadInvisibility));
		player.addStatusEffect(new StatusEffectInstance(
				StatusEffects.INVISIBILITY, DURATION, 0, false, false, false));

		// 残影：原地一圈黑色粒子 + 一道向下的黑雾
		world.spawnParticles(ParticleTypes.SQUID_INK,
				originX, originY, originZ,
				48, 0.35, 0.9, 0.35, 0.04);
		world.spawnParticles(ParticleTypes.SCULK_SOUL,
				originX, originY - 0.2, originZ,
				12, 0.3, 0.4, 0.3, 0.01);
		return true;
	}

	/** 是否处于「身形被抹去」的免伤窗口。 */
	public static boolean isImmune(Entity entity) {
		return entity != null && ACTIVE.containsKey(entity.getUuid());
	}

	/** 本次隐形还剩多少 tick（只用于提示 / 调试）。 */
	public static int remaining(Entity entity) {
		State state = entity == null ? null : ACTIVE.get(entity.getUuid());
		return state == null ? 0 : state.ticks;
	}

	/** 每 tick 推进（只在有记录时才有开销）。 */
	public static void tick(ServerWorld world) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		MinecraftServer server = world.getServer();
		if (server == null) {
			return;
		}
		var iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, State> entry = iterator.next();
			State state = entry.getValue();
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(entry.getKey());
			if (player == null) {
				iterator.remove();
				continue;
			}
			// 换维度了：交给玩家当前所在维度的 tick 处理
			if (player.getWorld() != world) {
				continue;
			}
			if (!player.isAlive() || state.ticks <= 1) {
				finish(player, state);
				iterator.remove();
				continue;
			}
			state.ticks--;
		}
	}

	/** 退出 / 死亡时兜底，避免隐形效果残留。 */
	public static void forget(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		State state = ACTIVE.remove(player.getUuid());
		if (state != null) {
			finish(player, state);
		}
	}

	public static void clear() {
		ACTIVE.clear();
	}

	private static void finish(ServerPlayerEntity player, State state) {
		if (!state.hadInvisibility) {
			player.removeStatusEffect(StatusEffects.INVISIBILITY);
		}
		if (player.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(ParticleTypes.SQUID_INK,
					player.getX(), player.getBodyY(0.5), player.getZ(),
					16, 0.3, 0.6, 0.3, 0.02);
		}
	}

	// ------------------------------------------------------------------
	// 方向 / 位移
	// ------------------------------------------------------------------

	/**
	 * 把「前后 / 左右」移动键换算成世界方向。
	 *
	 * <p>原版坐标：yaw 0 = 南（+Z），前方 = (-sin, 0, cos)，左方 = (cos, 0, sin)。
	 */
	private static Vec3d inputDirection(ServerPlayerEntity player, float forward, float sideways) {
		double yaw = Math.toRadians(player.getYaw());
		double sin = Math.sin(yaw);
		double cos = Math.cos(yaw);
		double x = -sin * forward + cos * sideways;
		double z = cos * forward + sin * sideways;
		Vec3d direction = new Vec3d(x, 0.0, z);
		if (direction.lengthSquared() < 1.0e-4) {
			return Vec3d.ZERO;
		}
		return direction.normalize();
	}

	/** 沿方向找第一个能站下的落点，最多后退到 1 格。 */
	private static void teleportForward(ServerPlayerEntity player, ServerWorld world, Vec3d direction) {
		for (double scale = 1.0; scale >= 0.34; scale -= 0.22) {
			double x = player.getX() + direction.x * DISTANCE * scale;
			double z = player.getZ() + direction.z * DISTANCE * scale;
			Box box = player.getBoundingBox().offset(x - player.getX(), 0.0, z - player.getZ());
			if (!world.isSpaceEmpty(player, box)) {
				continue;
			}
			player.teleport(world, x, player.getY(), z, player.getYaw(), player.getPitch());
			player.setVelocity(Vec3d.ZERO);
			return;
		}
	}
}
