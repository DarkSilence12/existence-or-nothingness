package he.ritual;

import he.ExistenceOrNothingness;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.entity.passive.MerchantEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 异类的两条「世界不再围着你转」。
 *
 * <h2>存在稀薄</h2>
 * 敌对生物（{@link Monster}）不会主动把你设成目标；只有<b>先动手打它</b>
 * 之后 60 秒内，那只生物才被允许锁你。判定入口
 * {@link #canTarget(MobEntity, LivingEntity)} 由 {@code MobTargetAnomalyMixin}
 * 挂在 {@code MobEntity#setTarget} 上调。
 *
 * <h2>世界迟钝</h2>
 * <ul>
 *   <li>村民 / 流浪商人：不交易（{@code UseEntityCallback} 直接吞掉交互）；</li>
 *   <li>动物：靠近就受惊跑开（每秒一次，给一小段朝反方向的寻路）；</li>
 *   <li>铁傀儡：把异类当敌对目标。</li>
 * </ul>
 *
 * <p>只对 {@link AnomalyEffects#isAnomaly} 为真的玩家生效，普通玩家完全不受影响。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyPassives {

	/** 打了怪之后，允许它锁你多久。 */
	private static final long PROVOKE_MS = 60_000L;

	/** 动物受惊的半径。 */
	private static final double ANIMAL_RANGE = 6.0;

	/** 铁傀儡敌对的半径。 */
	private static final double GOLEM_RANGE = 16.0;

	/** 被打过的生物 uuid → 允许反锁的截止时间。 */
	private static final Map<UUID, Long> PROVOKED = new HashMap<>();

	private AnomalyPassives() {
	}

	/** 注册村民交互拦截。由主初始化器调用。 */
	public static void init() {
		net.fabricmc.fabric.api.event.player.UseEntityCallback.EVENT.register(
				AnomalyPassives::onUseEntity);
		ExistenceOrNothingness.LOGGER.info("[{}] 异类被动已挂载（存在稀薄 / 世界迟钝）",
				ExistenceOrNothingness.MOD_ID);
	}

	private static ActionResult onUseEntity(PlayerEntity player, World world, Hand hand,
											Entity entity, EntityHitResult hit) {
		if (!world.isClient && blockTrade(player, entity)) {
			return ActionResult.SUCCESS;
		}
		return ActionResult.PASS;
	}

	/**
	 * 这只怪能不能把 target 设成目标。
	 *
	 * @return {@code false} 表示这一下 {@code setTarget} 要被拦掉
	 */
	public static boolean canTarget(MobEntity mob, LivingEntity target) {
		// 记忆回放体不允许任何怪物 / 厉鬼锁定（含铃召鬼、野生鬼）；O(1) 判定，
		// 经 MobTargetAnomalyMixin 挂在 MobEntity.setTarget HEAD，清目标（null）不受影响
		if (target != null && he.entity.EchoEntity.isMemoryReplay(target)) {
			return false;
		}
		if (mob == null || !(target instanceof PlayerEntity player)) {
			return true;
		}
		if (!(mob instanceof Monster) || !AnomalyEffects.isAnomaly(player)) {
			return true;
		}
		Long until = PROVOKED.get(mob.getUuid());
		return until != null && until > System.currentTimeMillis();
	}

	/** 异类打了某只生物：允许它反锁 60 秒。 */
	public static void markProvoked(Entity mob) {
		if (mob == null || mob.getWorld().isClient) {
			return;
		}
		PROVOKED.put(mob.getUuid(), System.currentTimeMillis() + PROVOKE_MS);
		if (PROVOKED.size() > 512) {
			long now = System.currentTimeMillis();
			PROVOKED.entrySet().removeIf(e -> e.getValue() < now);
		}
	}

	/**
	 * 异类右键村民 / 流浪商人：不交易。
	 *
	 * @return {@code true} 表示这次交互已经被吞掉
	 */
	public static boolean blockTrade(PlayerEntity player, Entity entity) {
		if (!(player instanceof ServerPlayerEntity serverPlayer)
				|| !(entity instanceof MerchantEntity merchant)
				|| !AnomalyEffects.isAnomaly(serverPlayer)) {
			return false;
		}
		serverPlayer.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.no_trade"), true);
		merchant.getWorld().playSound(null, merchant.getX(), merchant.getY(), merchant.getZ(),
				SoundEvents.ENTITY_VILLAGER_NO, SoundCategory.NEUTRAL, 1.0f, 0.9f);
		return true;
	}

	/** 每秒一次的世界反应。 */
	public static void tick(MinecraftServer server) {
		if (server.getTicks() % 20 != 0) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			if (!AnomalyEffects.isAnomaly(player) || player.isSpectator()
					|| !(player.getWorld() instanceof ServerWorld world)) {
				continue;
			}
			try {
				scareAnimals(world, player);
				angerGolems(world, player);
				// 存在稀薄：怪物近身 8 格，每 10 秒丢一次目标
				if (server.getTicks() % 200 == 0) {
					dropUnprovokedTargets(world, player);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 异类世界反应异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
	}

	/** 动物惊逃：给一小段朝反方向的寻路 + 偶尔一声受惊叫。 */
	private static void scareAnimals(ServerWorld world, ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(ANIMAL_RANGE);
		for (AnimalEntity animal : world.getEntitiesByClass(AnimalEntity.class, box,
				a -> a.isAlive())) {
			Vec3d away = animal.getPos().subtract(player.getPos());
			if (away.lengthSquared() < 0.01) {
				away = new Vec3d(1.0, 0.0, 0.0);
			}
			away = away.normalize().multiply(6.0);
			EntityNavigation navigation = animal.getNavigation();
			navigation.startMovingTo(animal.getX() + away.x, animal.getY(),
					animal.getZ() + away.z, 1.35);
			if (world.random.nextInt(4) == 0) {
				world.playSound(null, animal.getX(), animal.getY(), animal.getZ(),
						SoundEvents.ENTITY_CHICKEN_HURT, SoundCategory.NEUTRAL,
						0.5f, 0.8f + world.random.nextFloat() * 0.5f);
				world.spawnParticles(ParticleTypes.SMOKE,
						animal.getX(), animal.getBodyY(0.6), animal.getZ(),
						3, 0.2, 0.2, 0.2, 0.01);
			}
		}
	}

	/** 铁傀儡敌对：没目标的铁傀儡把异类当目标。 */
	private static void angerGolems(ServerWorld world, ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(GOLEM_RANGE);
		for (IronGolemEntity golem : world.getEntitiesByClass(IronGolemEntity.class, box,
				g -> g.isAlive())) {
			if (golem.getTarget() == null) {
				golem.setTarget(player);
			}
		}
	}

	/** 已经锁着异类的敌对生物：没被打过就松开（近身 8 格，每 10 秒一次）。 */
	private static void dropUnprovokedTargets(ServerWorld world, ServerPlayerEntity player) {
		Box box = player.getBoundingBox().expand(8.0);
		for (MobEntity mob : world.getEntitiesByClass(MobEntity.class, box,
				m -> m.getTarget() == player)) {
			if (!canTarget(mob, player)) {
				mob.setTarget(null);
			}
		}
	}

	/** 下线 / 服务器关闭时清记录。 */
	public static void clear() {
		PROVOKED.clear();
	}

	/** 调试用一行：当前有多少只怪被允许反锁。 */
	public static String describe() {
		long now = System.currentTimeMillis();
		long alive = PROVOKED.values().stream().filter(v -> v > now).count();
		return alive + " 只";
	}
}
