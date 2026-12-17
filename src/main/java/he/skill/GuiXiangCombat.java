package he.skill;

import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 鬼相化相的「战斗门槛」计时器。
 *
 * <h2>PvP</h2>
 * 双方都要在 5 秒内互相打过；连续互殴满 <b>20 秒</b> 才能化对方的主鬼。
 * 单方面打人、打怪蹭标记都不算。
 *
 * <h2>野生厉鬼</h2>
 * 连续战斗 <b>5 分钟</b>；每被它打中一次 <b>-30 秒</b>（没有保底，扣到 0 就算满足；
 * 同一秒最多一次）。脱战 5 秒重置。
 *
 * <p>这是 v1 的判定，数值都是按用户拍板落的；HUD 会显示进度。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangCombat {

	/** PvP 需要连续互殴的 tick：20 秒。 */
	public static final int PVP_REQUIRED_TICKS = 20 * 20;

	/** 野生厉鬼需要连续战斗的 tick：5 分钟。 */
	public static final int WILD_REQUIRED_TICKS = 20 * 60 * 5;

	/** 被野生厉鬼打中一次扣的 tick：30 秒。 */
	public static final int WILD_HIT_PENALTY_TICKS = 20 * 30;

	/** 脱战判定：5 秒。 */
	private static final long COMBAT_TIMEOUT = 20 * 5;

	private static final Map<UUID, Combat> DATA = new HashMap<>();

	private GuiXiangCombat() {
	}

	public static void reset(PlayerEntity player) {
		if (player != null) {
			DATA.remove(player.getUuid());
		}
	}

	/** 服务端停止时清空所有战斗计时，避免换存档后残留上一局的战斗进度。 */
	public static void clearAll() {
		DATA.clear();
	}

	// ------------------------------------------------------------------
	// 事件入口
	// ------------------------------------------------------------------

	/**
	 * 本体 {@code ALLOW_DAMAGE} 统一入口。
	 *
	 * <p>PvP 双向标记：A 打 B 时 A 记「打出」、B 记「挨打」；
	 * B 打 A 时反过来。只有两边都亮才会开始累计 20 秒。
	 * 玩家打野生厉鬼也算进入战斗，否则「连续战斗 5 分钟」只能靠挨打开始。
	 */
	public static void onDamage(LivingEntity victim, DamageSource source) {
		if (victim == null || source == null) {
			return;
		}
		Entity attacker = source.getAttacker();
		if (victim instanceof ServerPlayerEntity target && attacker instanceof ServerPlayerEntity pvpAttacker) {
			markPvp(pvpAttacker, target);
			return;
		}
		if (victim instanceof ServerPlayerEntity target && attacker instanceof GhostEntity ghost) {
			markWild(target, ghost, true);
			return;
		}
		if (victim instanceof ServerPlayerEntity target) {
			GhostEntity ghost = resolveGhostAttacker(target, source);
			if (ghost != null) {
				markWild(target, ghost, true);
				return;
			}
		}
		if (victim instanceof GhostEntity ghost && attacker instanceof ServerPlayerEntity pvpAttacker) {
			// 玩家主动打鬼：先挂上同一只目标，让 5 分钟计时可以开始走
			markWild(pvpAttacker, ghost, false);
		}
	}

	/** 本体 {@code handleSpiritDamage} 入口也记一笔：鬼的袭击不一定走原版伤害事件。 */
	public static void onGhostHit(ServerPlayerEntity victim, DamageSource source) {
		if (victim == null) {
			return;
		}
		GhostEntity ghost = resolveGhostAttacker(victim, source);
		if (ghost != null) {
			markWild(victim, ghost, true);
		}
	}

	/**
	 * 找出这次打中玩家的鬼。
	 *
	 * <p>本体 {@code ModDamageSources.ghost(world)} 造出来的伤害源<b>不带施害者</b>，
	 * 所以拿不到 attacker 时退回「玩家附近正在追他的那只鬼」。
	 */
	public static GhostEntity resolveGhostAttacker(Entity victim, DamageSource source) {
		if (source == null) {
			return null;
		}
		Entity attacker = source.getAttacker();
		if (attacker instanceof GhostEntity ghost) {
			return ghost;
		}
		Entity direct = source.getSource();
		if (direct instanceof GhostEntity ghost) {
			return ghost;
		}
		if (direct != null && direct.getVehicle() instanceof GhostEntity ghost) {
			return ghost;
		}
		if (!(victim instanceof ServerPlayerEntity player) || player.getWorld().isClient()) {
			return null;
		}
		// 只给鬼伤害兜底，别把摔伤 / 火 / 别的怪的账算到鬼头上
		if (!source.isOf(ModDamageSources.GHOST)) {
			return null;
		}
		return nearestGhost(player);
	}

	private static GhostEntity nearestGhost(ServerPlayerEntity player) {
		GhostEntity best = null;
		double bestScore = Double.MAX_VALUE;
		for (GhostEntity ghost : player.getWorld().getEntitiesByClass(GhostEntity.class,
				player.getBoundingBox().expand(24.0),
				g -> g.isAlive() && !g.isSuppressed() && !g.isDeadlocked()
						&& !he.entity.EchoEntity.isMemoryReplay(g))) {
			double d2 = ghost.squaredDistanceTo(player);
			// 正在追玩家的优先，其次才是最近的
			double score = ghost.getTarget() == player ? d2 - 256.0 : d2;
			if (score < bestScore) {
				bestScore = score;
				best = ghost;
			}
		}
		return best;
	}

	/** 玩家用相的能力打中另一个玩家时，也算 PvP 进度。 */
	public static void markPvp(ServerPlayerEntity attacker, ServerPlayerEntity target) {
		if (attacker == null || target == null || attacker == target) {
			return;
		}
		// F8：PvP 双方可能在不同维度，统一服务端全局 tick；空 server 回退世界时间
		long now = attacker.getServer() == null ? attacker.getWorld().getTime() : attacker.getServer().getTicks();
		Combat a = DATA.computeIfAbsent(attacker.getUuid(), id -> new Combat());
		if (!target.getUuid().equals(a.pvpTarget)) {
			// 换人重新计时，不能把打上一个人的 19 秒带过来
			a.pvpTarget = target.getUuid();
			a.pvpTicks = 0;
			a.pvpDealt = false;
			a.pvpTaken = false;
			a.lastPvpDealt = 0;
			a.lastPvpTaken = 0;
		}
		a.pvpDealt = true;
		a.lastPvpDealt = now;

		Combat b = DATA.computeIfAbsent(target.getUuid(), id -> new Combat());
		if (!attacker.getUuid().equals(b.pvpTarget)) {
			b.pvpTarget = attacker.getUuid();
			b.pvpTicks = 0;
			b.pvpDealt = false;
			b.pvpTaken = false;
			b.lastPvpDealt = 0;
			b.lastPvpTaken = 0;
		}
		b.pvpTaken = true;
		b.lastPvpTaken = now;
	}

	/** 玩家与野生厉鬼进入战斗；{@code hit} 表示这一次是它打中了玩家。 */
	public static void markWild(ServerPlayerEntity player, GhostEntity ghost, boolean hit) {
		if (player == null || ghost == null) {
			return;
		}
		// F8：统一服务端全局 tick，跨维度不漂移；空 server 回退世界时间
		long now = player.getServer() == null ? player.getWorld().getTime() : player.getServer().getTicks();
		Combat c = DATA.computeIfAbsent(player.getUuid(), id -> new Combat());
		if (!ghost.getUuid().equals(c.wildTarget)) {
			c.wildTarget = ghost.getUuid();
			c.wildRemaining = WILD_REQUIRED_TICKS;
			c.lastWildHit = 0;
			c.lastWildSeen = 0;
		}
		c.lastWildSeen = now;
		if (hit) {
			if (now - c.lastWildHit >= 20) {
				// 不再留 30 秒保底：保底会让「只剩 1 秒 → 挨一下就回 30 秒」无限循环，
				// 打到 0 就该算满足，所以直接扣到 0 为止
				c.wildRemaining = Math.max(0, c.wildRemaining - WILD_HIT_PENALTY_TICKS);
				c.lastWildHit = now;
			}
		}
	}

	// ------------------------------------------------------------------
	// 每秒 tick
	// ------------------------------------------------------------------

	public static void tick(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		Combat c = DATA.get(player.getUuid());
		if (c == null) {
			return;
		}
		// F8：统一服务端全局 tick，跨维度不漂移；空 server 回退世界时间
		long now = player.getServer() == null ? player.getWorld().getTime() : player.getServer().getTicks();

		// ---- PvP ----
		if (c.pvpTarget != null) {
			ServerPlayerEntity other = player.getServer() == null ? null
					: player.getServer().getPlayerManager().getPlayer(c.pvpTarget);
			boolean fresh = c.pvpDealt && c.pvpTaken
					&& now - c.lastPvpDealt <= COMBAT_TIMEOUT
					&& now - c.lastPvpTaken <= COMBAT_TIMEOUT;
			// U18c：fresh 已含 pvpDealt && pvpTaken 与时间窗，末尾两个冗余条件删除
			if (other == null || !other.isAlive() || !fresh) {
				c.pvpTicks = 0;
				if (other == null || !other.isAlive() || now - c.lastPvpDealt > COMBAT_TIMEOUT * 2) {
					c.pvpTarget = null;
					c.pvpDealt = false;
					c.pvpTaken = false;
				}
			} else {
				c.pvpTicks = Math.min(PVP_REQUIRED_TICKS, c.pvpTicks + 20);
			}
		}

		// ---- 野生厉鬼 ----
		if (c.wildTarget != null) {
			Entity entity = player.getWorld() instanceof ServerWorld world
					? world.getEntity(c.wildTarget) : null;
			if (!(entity instanceof GhostEntity ghost) || !ghost.isAlive()
					|| ghost.squaredDistanceTo(player) > 32 * 32) {
				if (now - c.lastWildSeen > COMBAT_TIMEOUT) {
					c.wildTarget = null;
					c.wildRemaining = WILD_REQUIRED_TICKS;
				}
			} else {
				boolean engaged = ghost.getTarget() == player
						|| now - c.lastWildHit <= COMBAT_TIMEOUT
						|| now - c.lastWildSeen <= COMBAT_TIMEOUT;
				if (engaged) {
					c.lastWildSeen = now;
					c.wildRemaining = Math.max(0, c.wildRemaining - 20);
				} else if (now - c.lastWildSeen > COMBAT_TIMEOUT) {
					c.wildTarget = null;
					c.wildRemaining = WILD_REQUIRED_TICKS;
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// 查询
	// ------------------------------------------------------------------

	public static boolean isPvpReady(ServerPlayerEntity player, ServerPlayerEntity target) {
		Combat c = DATA.get(player.getUuid());
		return c != null && target != null
				&& target.getUuid().equals(c.pvpTarget)
				&& c.pvpTicks >= PVP_REQUIRED_TICKS;
	}

	public static boolean isWildReady(ServerPlayerEntity player, GhostEntity ghost) {
		Combat c = DATA.get(player.getUuid());
		return c != null && ghost != null
				&& ghost.getUuid().equals(c.wildTarget)
				&& c.wildRemaining <= 0;
	}

	public static boolean isReady(ServerPlayerEntity player, Entity target) {
		if (target instanceof ServerPlayerEntity other) {
			return isPvpReady(player, other);
		}
		if (target instanceof GhostEntity ghost) {
			return isWildReady(player, ghost);
		}
		return false;
	}

	/** HUD 用的一行进度；没有战斗返回空串。野生鬼那条不提示，进度自己心里有数就行。 */
	public static String hint(PlayerEntity player) {
		Combat c = player == null ? null : DATA.get(player.getUuid());
		if (c == null) {
			return "";
		}
		if (c.pvpTarget != null) {
			if (c.pvpTicks >= PVP_REQUIRED_TICKS) {
				return "PvP 已满足";
			}
			return "PvP " + (c.pvpTicks / 20) + "/20 秒";
		}
		return "";
	}

	private static final class Combat {
		UUID pvpTarget;
		boolean pvpDealt;
		boolean pvpTaken;
		int pvpTicks;
		long lastPvpDealt;
		long lastPvpTaken;

		UUID wildTarget;
		int wildRemaining = WILD_REQUIRED_TICKS;
		long lastWildSeen;
		long lastWildHit;
	}
}
