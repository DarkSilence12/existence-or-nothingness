package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.player.VoidReturnCarrier;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1297;
import net.minecraft.class_1308;
import net.minecraft.class_1309;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_2487;
import net.minecraft.class_2561;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_5321;
import net.minecraft.class_7924;
import net.minecraft.server.MinecraftServer;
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
	private static final class_5321<class_1937> VOID_KEY = class_5321.method_29179(
			class_7924.field_41223, new class_2960(ExistenceOrNothingness.MOD_ID, VOID_PATH));

	/** 虚空里的落点（维度是空层，定在 y=64 不会掉进虚空）。 */
	private static final class_243 PRISON = new class_243(0.5, 64.0, 0.5);

	private static final class State {

		class_1309 target;
		final class_3218 originWorld;
		final class_243 originPos;
		final float originYaw;
		final float originPitch;
		class_243 prisonPos;
		boolean inVoid;
		final boolean hadInvisibility;
		final boolean touchedInvulnerable;
		final boolean wasInvulnerable;
		final boolean touchedNoGravity;
		final boolean wasNoGravity;
		final boolean touchedPersistent;
		final boolean wasPersistent;
		final boolean nonPlayer;
		final class_1293 previousBlindness;
		int ticks;

		State(class_1309 target, class_3218 originWorld, class_243 originPos,
			  float originYaw, float originPitch, class_243 prisonPos, boolean inVoid,
			  boolean nonPlayer, boolean hadInvisibility,
			  boolean wasInvulnerable, boolean wasNoGravity, boolean wasPersistent,
			  class_1293 previousBlindness) {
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
	public static boolean start(class_1309 target) {
		if (target == null || target.method_37908().method_8608() || !target.method_5805()) {
			return false;
		}
		if (ACTIVE.containsKey(target.method_5667())) {
			return false;
		}
		if (!(target.method_37908() instanceof class_3218 originWorld)) {
			return false;
		}
		try {
			class_3218 voidWorld = voidWorld(originWorld.method_8503());
			boolean nonPlayer = !(target instanceof class_1657);
			class_1293 previousBlindness = target instanceof class_3222 player
					? player.method_6112(class_1294.field_5919)
					: null;
			State state = new State(target, originWorld, target.method_19538(),
					target.method_36454(), target.method_36455(),
					voidWorld != null ? PRISON : target.method_19538(), voidWorld != null,
					nonPlayer, target.method_6059(class_1294.field_5905),
					target.method_5655(), target.method_5740(),
					target instanceof class_1308 mob && mob.method_5947(), previousBlindness);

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
			ACTIVE.put(state.target.method_5667(), state);
			applyState(state);
			freeze(state);
			particles(state.originWorld, state.originPos);
			ExistenceOrNothingness.LOGGER.info("[{}] 无形鬼放逐：{}（{} tick，{}）",
					ExistenceOrNothingness.MOD_ID, state.target.method_5477().getString(), DURATION,
					state.inVoid ? "虚空维度" : "原地");
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无形鬼放逐失败", ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	/** 是否正处于「虚无」里（伤害 / 行为拦截查这里）。 */
	public static boolean isBanished(class_1297 entity) {
		return entity != null && ACTIVE.containsKey(entity.method_5667());
	}

	/** 能否被选中（虚无里的目标不可被攻击 / 被技能选中）。 */
	public static boolean isTargetable(class_1297 entity) {
		return entity != null && !ACTIVE.containsKey(entity.method_5667());
	}

	/** 每 tick 冻结并计时；只在有记录时才有开销。 */
	public static void tick(class_3218 world) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		var iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, State> entry = iterator.next();
			State state = entry.getValue();
			class_1309 target = state.target;
			if (target == null || !target.method_5805() || target.method_31481()) {
				restore(state, false);
				iterator.remove();
				continue;
			}
			// 换维度了：交给目标当前所在维度的 tick 处理
			if (target.method_37908() != world) {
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
	public static void forget(class_3222 player) {
		if (player == null) {
			return;
		}
		State state = ACTIVE.remove(player.method_5667());
		if (state != null) {
			restore(state, true);
		}
	}

	/** 玩家进服：处理崩服 / 强退时留在虚空里的兜底。 */
	public static void onJoin(class_3222 player) {
		if (player == null) {
			return;
		}
		VoidReturnCarrier carrier = (VoidReturnCarrier) player;
		class_2487 data = carrier.eon$getVoidReturn();
		boolean inVoid = player.method_37908().method_27983().equals(VOID_KEY);
		if (data == null && !inVoid) {
			return;
		}
		MinecraftServer server = player.method_5682();
		class_3218 world = null;
		class_243 pos = null;
		float yaw = player.method_36454();
		float pitch = player.method_36455();
		if (data != null) {
			class_2960 id = class_2960.method_12829(data.method_10558("World"));
			if (id != null && server != null) {
				world = server.method_3847(class_5321.method_29179(class_7924.field_41223, id));
			}
			pos = new class_243(data.method_10574("X"), data.method_10574("Y"), data.method_10574("Z"));
			yaw = data.method_10583("Yaw");
			pitch = data.method_10583("Pitch");
		}
		if (world == null) {
			world = server == null ? null : server.method_30002();
			if (world == null) {
				return;
			}
			pos = class_243.method_24953(world.method_43126());
		}
		player.method_14251(world, pos.field_1352, pos.field_1351, pos.field_1350, yaw, pitch);
		player.method_5875(false);
		player.field_6017 = 0.0f;
		player.method_6016(class_1294.field_5919);
		carrier.eon$clearVoidReturn();
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.void_return"), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 从虚空维度送回 {}",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				world.method_27983().method_29177());
	}

	public static void clear() {
		for (State state : ACTIVE.values()) {
			try {
				// 玩家在虚空里：保留 NBT，下次进服由 onJoin 送回；这里不硬拉
				if (state.target instanceof class_3222 && state.inVoid) {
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
		class_3218 voidWorld = voidWorld(server);
		if (voidWorld == null) {
			return;
		}
		class_3218 overworld = server.method_30002();
		if (overworld == null) {
			return;
		}
		java.util.List<class_1309> stranded = new java.util.ArrayList<>();
		for (class_1297 entity : voidWorld.method_27909()) {
			if (entity instanceof class_1309 living && !(living instanceof class_3222)) {
				stranded.add(living);
			}
		}
		int moved = 0;
		class_243 spawn = class_243.method_24953(overworld.method_43126());
		for (class_1309 living : stranded) {
			try {
				if (!canMove(living, overworld)) {
					continue;
				}
				class_1297 back = living.method_5731(overworld);
				if (back instanceof class_1309 returned) {
					returned.method_5859(spawn.field_1352, spawn.field_1351, spawn.field_1350);
					returned.method_18799(class_243.field_1353);
					returned.field_6017 = 0.0f;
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

	private static class_3218 voidWorld(MinecraftServer server) {
		return server == null ? null : server.method_3847(VOID_KEY);
	}

	/** 把目标送进虚空维度；失败返回 {@code false}（调用方回退到原地虚无）。 */
	private static boolean moveToVoid(State state, class_3218 voidWorld) {
		class_1309 target = state.target;
		if (target instanceof class_3222 player) {
			((VoidReturnCarrier) player).eon$setVoidReturn(
					state.originWorld.method_27983().method_29177().toString(),
					state.originPos.field_1352, state.originPos.field_1351, state.originPos.field_1350,
					state.originYaw, state.originPitch);
			player.method_14251(voidWorld, PRISON.field_1352, PRISON.field_1351, PRISON.field_1350, state.originYaw, state.originPitch);
			player.method_5875(true);
			player.field_6017 = 0.0f;
			player.method_6092(new class_1293(
					class_1294.field_5919, DURATION, 0, false, false, false));
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.void_enter"), true);
			return player.method_37908() == voidWorld;
		}
		// 其他生物：moveToWorld 内部走 copyFrom，NBT（含厉鬼数据）会整体复制
		if (!canMove(target, voidWorld)) {
			return false;
		}
		class_1297 moved = target.method_5731(voidWorld);
		if (!(moved instanceof class_1309 living)) {
			return false;
		}
		state.target = living;
		living.method_5875(true);
		living.method_5684(true);
		living.method_5859(PRISON.field_1352, PRISON.field_1351, PRISON.field_1350);
		living.method_18799(class_243.field_1353);
		living.field_6017 = 0.0f;
		clearTargets(living);
		return true;
	}

	/** 送回失败时，把已经动过的玩家状态撤回。 */
	private static void undoVoid(State state, class_3218 voidWorld) {
		class_1309 target = state.target;
		if (target instanceof class_3222 player) {
			((VoidReturnCarrier) player).eon$clearVoidReturn();
			if (player.method_37908() == voidWorld) {
				player.method_14251(state.originWorld, state.originPos.field_1352, state.originPos.field_1351,
						state.originPos.field_1350, state.originYaw, state.originPitch);
			}
			player.method_5875(state.wasNoGravity);
			restoreBlindness(player, state.previousBlindness);
		}
		state.inVoid = false;
		state.prisonPos = state.originPos;
	}

	private static class_1309 teleportBack(State state) {
		class_1309 target = state.target;
		if (target instanceof class_3222 player) {
			player.method_14251(state.originWorld, state.originPos.field_1352, state.originPos.field_1351, state.originPos.field_1350,
					state.originYaw, state.originPitch);
			player.method_18799(class_243.field_1353);
			player.field_6017 = 0.0f;
			return player;
		}
		if (target.method_37908() == state.originWorld) {
			target.method_5859(state.originPos.field_1352, state.originPos.field_1351, state.originPos.field_1350);
			target.method_36456(state.originYaw);
			target.method_36457(state.originPitch);
			target.method_18799(class_243.field_1353);
			target.field_6017 = 0.0f;
			return target;
		}
		// 先从虚空维度搬回原世界，再落到原点
		if (!canMove(target, state.originWorld)) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 放逐目标拿不到返回坐标，留在虚空",
					ExistenceOrNothingness.MOD_ID);
			return target;
		}
		class_1297 back = target.method_5731(state.originWorld);
		if (back instanceof class_1309 living) {
			living.method_5859(state.originPos.field_1352, state.originPos.field_1351, state.originPos.field_1350);
			living.method_36456(state.originYaw);
			living.method_36457(state.originPitch);
			living.method_18799(class_243.field_1353);
			living.field_6017 = 0.0f;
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
		class_1309 target = state.target;
		target.method_6092(new class_1293(
				class_1294.field_5905, DURATION, 0, false, false, false));
		if (state.nonPlayer) {
			target.method_5684(true);
			target.method_5875(true);
			if (target instanceof class_1308 mob) {
				// 虚空里没有玩家，非持久生物会被 despawn 掉，回不来
				mob.method_5971();
			}
		} else if (state.inVoid && target instanceof class_1657 player) {
			player.method_5875(true);
		}
		target.method_18799(class_243.field_1353);
		clearTargets(target);
	}

	private static void freeze(State state) {
		class_1309 target = state.target;
		class_243 pos = state.inVoid ? state.prisonPos : state.originPos;
		if (target instanceof class_3222 player
				&& player.method_37908() instanceof class_3218 world) {
			player.method_14251(world, pos.field_1352, pos.field_1351, pos.field_1350, player.method_36454(), player.method_36455());
			player.method_18799(class_243.field_1353);
		} else {
			target.method_5859(pos.field_1352, pos.field_1351, pos.field_1350);
			target.method_18799(class_243.field_1353);
		}
		clearTargets(target);
	}

	private static void restore(State state, boolean teleportBack) {
		class_1309 target = state.target;
		try {
			if (teleportBack && target != null && target.method_5805()) {
				target = teleportBack(state);
				state.target = target;
			}
			if (target != null) {
				if (!state.hadInvisibility) {
					target.method_6016(class_1294.field_5905);
				}
				if (state.touchedInvulnerable) {
					target.method_5684(state.wasInvulnerable);
				}
				if (state.touchedNoGravity) {
					target.method_5875(state.wasNoGravity);
				}
				if (state.touchedPersistent && target instanceof class_1308 mob) {
					((he.mixin.MobEntityPersistentAccessor) mob).eon$setPersistent(state.wasPersistent);
				}
				if (target instanceof class_3222 player) {
					if (state.inVoid) {
						restoreBlindness(player, state.previousBlindness);
						player.method_7353(class_2561.method_43471(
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

	private static void restoreBlindness(class_3222 player, class_1293 previous) {
		if (player == null) {
			return;
		}
		if (previous == null) {
			player.method_6016(class_1294.field_5919);
			return;
		}
		player.method_6092(new class_1293(
				previous.method_5579(), previous.method_5584(), previous.method_5578(),
				previous.method_5591(), previous.method_5581(), previous.method_5592()));
	}

	private static void clearTargets(class_1309 target) {
		if (target instanceof class_1308 mob) {
			mob.method_5980(null);
		}
		if (target instanceof GhostEntity ghost) {
			ghost.setAttackTarget(null);
		}
	}

	private static void particles(class_3218 world, class_243 pos) {
		world.method_14199(class_2398.field_11233,
				pos.field_1352, pos.field_1351 + 1.0, pos.field_1350,
				24, 0.3, 0.6, 0.3, 0.03);
	}

	/** 先确认 moveToWorld 拿得到传送目标，避免实体被 detach 后凭空消失。 */
	private static boolean canMove(class_1297 entity, class_3218 destination) {
		try {
			return ((he.mixin.EntityTeleportTargetAccessor) entity)
					.eon$getTeleportTarget(destination) != null;
		} catch (Throwable t) {
			return true;
		}
	}
}
