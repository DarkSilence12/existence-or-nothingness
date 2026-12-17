package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.player.VoidReturnCarrier;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无形鬼 · 四级「放逐」——把目标关进<b>只有黑暗的虚空维度</b>。
 *
 * <h2>效果</h2>
 * 目标 <b>8 秒</b>内被送进 {@code existence_or_nothingness:void}：
 * <ul>
 *   <li>维度没有天空光、亮度 0、固定黑夜、只有空气层，玩家在那边会再挂 8 秒失明，
 *       所以看起来就是一片纯黑；</li>
 *   <li>位置被钉在虚空落点（每 tick 拉回），<b>无法行动</b>：怪物 / 厉鬼的当前目标被清空，
 *       玩家不能攻击、不能使用厉鬼技能；</li>
 *   <li><b>无法被攻击</b>：玩家 / 厉鬼的 {@code damage} 在 HEAD 直接被取消
 *       （见 {@code WuxingPlayerDamageGuardMixin} / {@code WuxingGhostDamageGuardMixin}），
 *       普通生物靠本体的无敌标记；</li>
 *   <li>到点传送回<b>原来的世界和坐标</b>，身上原来的无敌 / 重力 / 失明状态原样还原；
 *       隐形用的是原版「隐身」效果，会自动到期。</li>
 * </ul>
 *
 * <h2>跨维度</h2>
 * <p>玩家走 {@code ServerPlayerEntity#teleport(ServerWorld, ...)}；
 * 其他生物走 {@code Entity#moveToWorld}，它内部用 {@code copyFrom} 完整复制 NBT
 * （厉鬼的等级 / 驾驭数据都在 NBT 里，不会丢）。
 * 维度不存在时（数据包被删 / 加载失败）自动退回原来的「原地虚无」。
 *
 * <h2>掉线 / 崩服兜底</h2>
 * <p>玩家的返回点写进玩家 NBT（{@code eon_wuxing_void}）；正常回来时清掉。
 * 万一在虚无里崩服 / 强退，下次进服 {@link #onJoin} 会按这份数据送回原点，
 * 不会永远留在黑维度里。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingBanish {

	/** 放逐时长：8 秒。 */
	public static final int DURATION = 160;

	/** 虚空维度 id。 */
	private static final String VOID_PATH = "void";

	/** 虚空维度 key。 */
	private static final RegistryKey<World> VOID_KEY = RegistryKey.of(
			RegistryKeys.WORLD, new Identifier(ExistenceOrNothingness.MOD_ID, VOID_PATH));

	/** 虚空里的落点（维度是空层，定在 y=64 不会掉进虚空）。 */
	private static final Vec3d PRISON = new Vec3d(0.5, 64.0, 0.5);

	private static final class State {

		LivingEntity target;
		final ServerWorld originWorld;
		final Vec3d originPos;
		final float originYaw;
		final float originPitch;
		Vec3d prisonPos;
		boolean inVoid;
		final boolean hadInvisibility;
		final boolean touchedInvulnerable;
		final boolean wasInvulnerable;
		final boolean touchedNoGravity;
		final boolean wasNoGravity;
		final boolean touchedPersistent;
		final boolean wasPersistent;
		final boolean nonPlayer;
		final StatusEffectInstance previousBlindness;
		int ticks;

		State(LivingEntity target, ServerWorld originWorld, Vec3d originPos,
			  float originYaw, float originPitch, Vec3d prisonPos, boolean inVoid,
			  boolean nonPlayer, boolean hadInvisibility,
			  boolean wasInvulnerable, boolean wasNoGravity, boolean wasPersistent,
			  StatusEffectInstance previousBlindness) {
			this.target = target;
			this.originWorld = originWorld;
			this.originPos = originPos;
			this.originYaw = originYaw;
			this.originPitch = originPitch;
			this.prisonPos = prisonPos;
			this.inVoid = inVoid;
			this.nonPlayer = nonPlayer;
			this.hadInvisibility = hadInvisibility;
			this.touchedInvulnerable = nonPlayer;
			this.wasInvulnerable = wasInvulnerable;
			this.touchedNoGravity = nonPlayer || inVoid;
			this.wasNoGravity = wasNoGravity;
			this.touchedPersistent = nonPlayer;
			this.wasPersistent = wasPersistent;
			this.previousBlindness = previousBlindness;
			this.ticks = DURATION;
		}
	}

	private static final Map<UUID, State> ACTIVE = new HashMap<>();

	private WuxingBanish() {
	}

	// ------------------------------------------------------------------
	// 开始 / 结束
	// ------------------------------------------------------------------

	/**
	 * 把目标关进虚无。
	 *
	 * @return 目标已经在虚无里时返回 {@code false}
	 */
	public static boolean start(LivingEntity target) {
		if (target == null || target.getWorld().isClient() || !target.isAlive()) {
			return false;
		}
		// 记忆回放体不能被放逐进虚无（WuxingSkillController 选目标谓词已过滤，forcedTarget 路径这里兜底）
		if (he.entity.EchoEntity.isMemoryReplay(target)) {
			return false;
		}
		// 杨戬豁免：不搬维度、不冻结、不改 noGravity / invulnerable。
		if (he.compat.YangJianGuard.isProtected(target)) {
			return false;
		}
		if (ACTIVE.containsKey(target.getUuid())) {
			return false;
		}
		if (!(target.getWorld() instanceof ServerWorld originWorld)) {
			return false;
		}
		try {
			ServerWorld voidWorld = voidWorld(originWorld.getServer());
			boolean nonPlayer = !(target instanceof PlayerEntity);
			StatusEffectInstance previousBlindness = target instanceof ServerPlayerEntity player
					? player.getStatusEffect(StatusEffects.BLINDNESS)
					: null;
			State state = new State(target, originWorld, target.getPos(),
					target.getYaw(), target.getPitch(),
					voidWorld != null ? PRISON : target.getPos(), voidWorld != null,
					nonPlayer, target.hasStatusEffect(StatusEffects.INVISIBILITY),
					target.isInvulnerable(), target.hasNoGravity(),
					target instanceof MobEntity mob && mob.isPersistent(), previousBlindness);

			if (state.inVoid) {
				boolean moved = false;
				try {
					moved = moveToVoid(state, voidWorld);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 送入虚空维度失败，回退原地虚无",
							ExistenceOrNothingness.MOD_ID, t);
				}
				if (!moved) {
					undoVoid(state, voidWorld);
				}
			}
			ACTIVE.put(state.target.getUuid(), state);
			applyState(state);
			freeze(state);
			particles(state.originWorld, state.originPos);
			ExistenceOrNothingness.LOGGER.info("[{}] 无形鬼放逐：{}（{} tick，{}）",
					ExistenceOrNothingness.MOD_ID, state.target.getName().getString(), DURATION,
					state.inVoid ? "虚空维度" : "原地");
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无形鬼放逐失败", ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	/** 是否正处于「虚无」里（伤害 / 行为拦截查这里）。 */
	public static boolean isBanished(Entity entity) {
		return entity != null && ACTIVE.containsKey(entity.getUuid());
	}

	/** 能否被选中（虚无里的目标不可被攻击 / 被技能选中）。 */
	public static boolean isTargetable(Entity entity) {
		return entity != null && !he.compat.YangJianGuard.isProtected(entity)
				&& !ACTIVE.containsKey(entity.getUuid());
	}

	/** 每 tick 冻结并计时；只在有记录时才有开销。 */
	public static void tick(ServerWorld world) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		var iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, State> entry = iterator.next();
			State state = entry.getValue();
			LivingEntity target = state.target;
			if (target == null || !target.isAlive() || target.isRemoved()
					|| he.compat.YangJianGuard.isProtected(target)) {
				restore(state, false);
				iterator.remove();
				continue;
			}
			// 换维度了：交给目标当前所在维度的 tick 处理
			if (target.getWorld() != world) {
				continue;
			}
			if (state.ticks <= 0) {
				restore(state, true);
				iterator.remove();
				continue;
			}
			freeze(state);
			state.ticks--;
		}
	}

	/** 玩家掉线：若他正被放逐，立刻送回原点。 */
	public static void forget(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		State state = ACTIVE.remove(player.getUuid());
		if (state != null) {
			restore(state, true);
		}
	}

	/** 玩家进服：处理崩服 / 强退时留在虚空里的兜底。 */
	public static void onJoin(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		VoidReturnCarrier carrier = (VoidReturnCarrier) player;
		NbtCompound data = carrier.eon$getVoidReturn();
		boolean inVoid = player.getWorld().getRegistryKey().equals(VOID_KEY);
		if (data == null && !inVoid) {
			return;
		}
		MinecraftServer server = player.getServer();
		ServerWorld world = null;
		Vec3d pos = null;
		float yaw = player.getYaw();
		float pitch = player.getPitch();
		if (data != null) {
			Identifier id = Identifier.tryParse(data.getString("World"));
			if (id != null && server != null) {
				world = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, id));
			}
			pos = new Vec3d(data.getDouble("X"), data.getDouble("Y"), data.getDouble("Z"));
			yaw = data.getFloat("Yaw");
			pitch = data.getFloat("Pitch");
		}
		if (world == null) {
			world = server == null ? null : server.getOverworld();
			if (world == null) {
				return;
			}
			pos = Vec3d.ofCenter(world.getSpawnPos());
		}
		player.teleport(world, pos.x, pos.y, pos.z, yaw, pitch);
		player.setNoGravity(false);
		player.fallDistance = 0.0f;
		player.removeStatusEffect(StatusEffects.BLINDNESS);
		carrier.eon$clearVoidReturn();
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.void_return"), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 从虚空维度送回 {}",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				world.getRegistryKey().getValue());
	}

	public static void clear() {
		for (State state : ACTIVE.values()) {
			try {
				// 玩家在虚空里：保留 NBT，下次进服由 onJoin 送回；这里不硬拉
				if (state.target instanceof ServerPlayerEntity && state.inVoid) {
					continue;
				}
				restore(state, state.inVoid);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 放逐状态清理失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		ACTIVE.clear();
	}

	/**
	 * 开服清场：上一次崩服时被留在虚空里的非玩家生物，统一送回主世界出生点。
	 *
	 * <p>玩家有 NBT 返回点，进服时 {@link #onJoin} 会处理；生物没有存盘，
	 * 只能开服时捞一回，避免永久留在黑维度里。
	 */
	public static void onServerStarted(MinecraftServer server) {
		ServerWorld voidWorld = voidWorld(server);
		if (voidWorld == null) {
			return;
		}
		ServerWorld overworld = server.getOverworld();
		if (overworld == null) {
			return;
		}
		java.util.List<LivingEntity> stranded = new java.util.ArrayList<>();
		for (Entity entity : voidWorld.iterateEntities()) {
			if (entity instanceof LivingEntity living && !(living instanceof ServerPlayerEntity)
					&& !he.compat.YangJianGuard.isProtected(living)) {
				stranded.add(living);
			}
		}
		int moved = 0;
		Vec3d spawn = Vec3d.ofCenter(overworld.getSpawnPos());
		for (LivingEntity living : stranded) {
			try {
				if (!canMove(living, overworld)) {
					continue;
				}
				Entity back = living.moveToWorld(overworld);
				if (back instanceof LivingEntity returned) {
					returned.requestTeleport(spawn.x, spawn.y, spawn.z);
					returned.setVelocity(Vec3d.ZERO);
					returned.fallDistance = 0.0f;
					moved++;
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 虚空残留生物回收失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (moved > 0) {
			ExistenceOrNothingness.LOGGER.info("[{}] 已把 {} 只虚空残留生物送回主世界",
					ExistenceOrNothingness.MOD_ID, moved);
		}
	}

	// ------------------------------------------------------------------
	// 跨维度
	// ------------------------------------------------------------------

	private static ServerWorld voidWorld(MinecraftServer server) {
		return server == null ? null : server.getWorld(VOID_KEY);
	}

	/** 把目标送进虚空维度；失败返回 {@code false}（调用方回退到原地虚无）。 */
	private static boolean moveToVoid(State state, ServerWorld voidWorld) {
		LivingEntity target = state.target;
		if (target instanceof ServerPlayerEntity player) {
			((VoidReturnCarrier) player).eon$setVoidReturn(
					state.originWorld.getRegistryKey().getValue().toString(),
					state.originPos.x, state.originPos.y, state.originPos.z,
					state.originYaw, state.originPitch);
			player.teleport(voidWorld, PRISON.x, PRISON.y, PRISON.z, state.originYaw, state.originPitch);
			player.setNoGravity(true);
			player.fallDistance = 0.0f;
			player.addStatusEffect(new StatusEffectInstance(
					StatusEffects.BLINDNESS, DURATION, 0, false, false, false));
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.void_enter"), true);
			return player.getWorld() == voidWorld;
		}
		// 其他生物：moveToWorld 内部走 copyFrom，NBT（含厉鬼数据）会整体复制
		if (!canMove(target, voidWorld)) {
			return false;
		}
		Entity moved = target.moveToWorld(voidWorld);
		if (!(moved instanceof LivingEntity living)) {
			return false;
		}
		state.target = living;
		living.setNoGravity(true);
		living.setInvulnerable(true);
		living.requestTeleport(PRISON.x, PRISON.y, PRISON.z);
		living.setVelocity(Vec3d.ZERO);
		living.fallDistance = 0.0f;
		clearTargets(living);
		return true;
	}

	/** 送回失败时，把已经动过的玩家状态撤回。 */
	private static void undoVoid(State state, ServerWorld voidWorld) {
		LivingEntity target = state.target;
		if (target instanceof ServerPlayerEntity player) {
			((VoidReturnCarrier) player).eon$clearVoidReturn();
			if (player.getWorld() == voidWorld) {
				player.teleport(state.originWorld, state.originPos.x, state.originPos.y,
						state.originPos.z, state.originYaw, state.originPitch);
			}
			player.setNoGravity(state.wasNoGravity);
			restoreBlindness(player, state.previousBlindness);
		}
		state.inVoid = false;
		state.prisonPos = state.originPos;
	}

	private static LivingEntity teleportBack(State state) {
		LivingEntity target = state.target;
		if (target instanceof ServerPlayerEntity player) {
			player.teleport(state.originWorld, state.originPos.x, state.originPos.y, state.originPos.z,
					state.originYaw, state.originPitch);
			player.setVelocity(Vec3d.ZERO);
			player.fallDistance = 0.0f;
			return player;
		}
		if (target.getWorld() == state.originWorld) {
			target.requestTeleport(state.originPos.x, state.originPos.y, state.originPos.z);
			target.setYaw(state.originYaw);
			target.setPitch(state.originPitch);
			target.setVelocity(Vec3d.ZERO);
			target.fallDistance = 0.0f;
			return target;
		}
		// 先从虚空维度搬回原世界，再落到原点
		if (!canMove(target, state.originWorld)) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 放逐目标拿不到返回坐标，留在虚空",
					ExistenceOrNothingness.MOD_ID);
			return target;
		}
		Entity back = target.moveToWorld(state.originWorld);
		if (back instanceof LivingEntity living) {
			living.requestTeleport(state.originPos.x, state.originPos.y, state.originPos.z);
			living.setYaw(state.originYaw);
			living.setPitch(state.originPitch);
			living.setVelocity(Vec3d.ZERO);
			living.fallDistance = 0.0f;
			return living;
		}
		ExistenceOrNothingness.LOGGER.warn("[{}] 放逐目标无法搬回原世界",
				ExistenceOrNothingness.MOD_ID);
		return target;
	}

	// ------------------------------------------------------------------
	// 状态
	// ------------------------------------------------------------------

	private static void applyState(State state) {
		LivingEntity target = state.target;
		target.addStatusEffect(new StatusEffectInstance(
				StatusEffects.INVISIBILITY, DURATION, 0, false, false, false));
		if (state.nonPlayer) {
			target.setInvulnerable(true);
			target.setNoGravity(true);
			if (target instanceof MobEntity mob) {
				// 虚空里没有玩家，非持久生物会被 despawn 掉，回不来
				mob.setPersistent();
			}
		} else if (state.inVoid && target instanceof PlayerEntity player) {
			player.setNoGravity(true);
		}
		target.setVelocity(Vec3d.ZERO);
		clearTargets(target);
	}

	private static void freeze(State state) {
		LivingEntity target = state.target;
		Vec3d pos = state.inVoid ? state.prisonPos : state.originPos;
		if (target instanceof ServerPlayerEntity player
				&& player.getWorld() instanceof ServerWorld world) {
			player.teleport(world, pos.x, pos.y, pos.z, player.getYaw(), player.getPitch());
			player.setVelocity(Vec3d.ZERO);
		} else {
			target.requestTeleport(pos.x, pos.y, pos.z);
			target.setVelocity(Vec3d.ZERO);
		}
		clearTargets(target);
	}

	private static void restore(State state, boolean teleportBack) {
		LivingEntity target = state.target;
		try {
			if (teleportBack && target != null && target.isAlive()) {
				target = teleportBack(state);
				state.target = target;
			}
			if (target != null) {
				if (!state.hadInvisibility) {
					target.removeStatusEffect(StatusEffects.INVISIBILITY);
				}
				if (state.touchedInvulnerable) {
					target.setInvulnerable(state.wasInvulnerable);
				}
				if (state.touchedNoGravity) {
					target.setNoGravity(state.wasNoGravity);
				}
				if (state.touchedPersistent && target instanceof MobEntity mob) {
					((he.mixin.MobEntityPersistentAccessor) mob).eon$setPersistent(state.wasPersistent);
				}
				if (target instanceof ServerPlayerEntity player) {
					if (state.inVoid) {
						restoreBlindness(player, state.previousBlindness);
						player.sendMessage(Text.translatable(
								"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.void_return"), true);
					}
					((VoidReturnCarrier) player).eon$clearVoidReturn();
				}
			}
			particles(state.originWorld, state.originPos);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 放逐状态还原失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void restoreBlindness(ServerPlayerEntity player, StatusEffectInstance previous) {
		if (player == null) {
			return;
		}
		if (previous == null) {
			player.removeStatusEffect(StatusEffects.BLINDNESS);
			return;
		}
		player.addStatusEffect(new StatusEffectInstance(
				previous.getEffectType(), previous.getDuration(), previous.getAmplifier(),
				previous.isAmbient(), previous.shouldShowParticles(), previous.shouldShowIcon()));
	}

	private static void clearTargets(LivingEntity target) {
		if (target instanceof MobEntity mob) {
			mob.setTarget(null);
		}
		if (target instanceof GhostEntity ghost) {
			ghost.setAttackTarget(null);
		}
	}

	private static void particles(ServerWorld world, Vec3d pos) {
		world.spawnParticles(ParticleTypes.SQUID_INK,
				pos.x, pos.y + 1.0, pos.z,
				24, 0.3, 0.6, 0.3, 0.03);
	}

	/** 先确认 moveToWorld 拿得到传送目标，避免实体被 detach 后凭空消失。 */
	private static boolean canMove(Entity entity, ServerWorld destination) {
		try {
			return ((he.mixin.EntityTeleportTargetAccessor) entity)
					.eon$getTeleportTarget(destination) != null;
		} catch (Throwable t) {
			return true;
		}
	}
}
