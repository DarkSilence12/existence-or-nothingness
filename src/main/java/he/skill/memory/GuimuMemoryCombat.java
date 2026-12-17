package he.skill.memory;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.effect.SpiritAttributes;
import he.ExistenceOrNothingness;
import he.compat.SmfsCompat;
import he.entity.EchoEntity;
import he.registry.ModEntities;
import he.skill.WunianSeal;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母 G 技能「回忆杀」对人分支 —— 记忆死斗（接口契约「三 · E」）。
 *
 * <h2>完整流程</h2>
 * <ol>
 *   <li>控制器在 1.5 秒引导结束、24 格距离 / CD / +35 复苏都记完后调用 {@link #start}；</li>
 *   <li>{@link MemoryProjection#create} 复制目标真实基地，建出 {@code Mode.COMBAT} 战斗副本；</li>
 *   <li>双方现实身体各留一个 20% 最大生命的记忆壳（{@link EchoEntity} 的 MemoryBody，
 *       复用 {@code MemoryInvasion} 本体壳同一套机制）；</li>
 *   <li>双方被拉进副本中心，死斗开始；</li>
 *   <li>一方在副本内死亡、或现实壳被打空，即判负；</li>
 *   <li>赢家回自己的现实原坐标；输家回自己的现实原坐标后沉寂 10 秒，
 *       并受 50% 最大生命 / 50% 最大灵异强度伤害，两项合计受总伤害上限 = 施法者灵异力量 × 3 约束；</li>
 *   <li>清理双方记忆壳、{@link MemoryProjection#destroy} 销毁临时副本，真实基地不受影响。</li>
 * </ol>
 *
 * <p>施法者（鬼母）的灵异力量只读取、不扣减，符合「我方灵异力量完整、不受损」。
 * 副本方块默认保护，只有基地主人（副本 owner = 目标）能改动，走
 * {@link MemoryProjection#blocksProtected}。
 *
 * <p>本类只负责「建副本 → 壳 → 死斗 → 结算 → 回现实」；序号、包、{@code MemoryLineState}、
 * CD、复苏、距离校验都不归本类。{@link #inCombat} 与 {@link #isCaster} 是给
 * {@code GhostSkillSealMixin} 白名单分支用的查询口：白名单只约束被拉入的「对方」，施法者不拦。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuMemoryCombat {

	/** 现实记忆壳血量 = 本人最大生命的 20%；壳被打空即判负。 */
	private static final float SHELL_HEALTH_RATIO = 0.2f;
	/** 输家生命惩罚 = 最大生命的 50%。 */
	private static final float LIFE_PENALTY_RATIO = 0.5f;
	/** 输家灵异惩罚 = 最大灵异强度的 50%。 */
	private static final float SPIRIT_PENALTY_RATIO = 0.5f;
	/** 惩罚总伤害上限倍率：生命 + 灵异两项合计上限 = 施法者灵异力量 × 3。 */
	private static final float CAP_MULTIPLIER = 3.0f;
	/** 输家沉寂时长：10 秒（20 tick/秒）。 */
	private static final int SILENCE_TICKS = 20 * 10;
	/** 副本内第二个出生点相对地块中心的横向偏移，避免两人完全重叠。 */
	private static final double SPAWN_OFFSET_X = 1.0D;
	/** 找不到壳实体时的范围扫描半径（格）。 */
	private static final double SHELL_SCAN_RADIUS = 64.0D;
	/** 壳实体范围扫描的垂直余量（格）。 */
	private static final double SHELL_SCAN_VERTICAL = 32.0D;
	/** 区块边长（格），用于把壳坐标换算成区块坐标强制加载。 */
	private static final int CHUNK_SIZE = 16;

	/** 玩家 UUID → 所在死斗会话（双方都映射到同一会话）。 */
	private static final Map<UUID, Session> BY_PLAYER = new HashMap<>();
	/** 全部进行中的会话，供 tick 遍历。 */
	private static final Set<Session> SESSIONS = new HashSet<>();
	/** 绕过 ALLOW_DEATH 的真死亡：重生后补惩罚（玩家 UUID → 施法者 UUID）。 */
	private static final Map<UUID, PendingPenalty> PENDING_PENALTY = new HashMap<>();

	/** 事件只注册一次。 */
	private static boolean initialized;
	/** 同一 server tick 幂等：控制器 tick 与自注册 tick 都调时只跑一次。 */
	private static int lastTick = -1;

	private GuimuMemoryCombat() {
	}

	/**
	 * 注册 tick / 死亡拦截 / 掉线 / 重生 / 副本方块保护事件。幂等，可重复调用。
	 * 主控在模组入口调一次即可；{@link #start} 内部也会兜底调一次。
	 */
	public static void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		ServerTickEvents.END_SERVER_TICK.register(GuimuMemoryCombat::tick);
		ServerLivingEntityEvents.ALLOW_DEATH.register(GuimuMemoryCombat::onAllowDeath);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onDisconnect(handler.player));
		ServerPlayerEvents.AFTER_RESPAWN.register(GuimuMemoryCombat::onAfterRespawn);
		PlayerBlockBreakEvents.BEFORE.register(GuimuMemoryCombat::onBlockBreak);
		UseBlockCallback.EVENT.register(GuimuMemoryCombat::onUseBlock);
		AttackBlockCallback.EVENT.register(GuimuMemoryCombat::onAttackBlock);
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆死斗（GuimuMemoryCombat）已初始化",
				ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 发起一场记忆死斗。
	 *
	 * <p>由 {@code GuimuSkillController.applyRecall} 在 1.5 秒引导结束后调用；
	 * 24 格距离校验、45 秒 CD、+35 复苏都由控制器负责，本方法不重复处理。
	 *
	 * @param caster 施法者（鬼母玩家，服务端）
	 * @param target 目标玩家（被拉进其记忆基地副本）
	 * @return {@code true} 表示死斗已建立；{@code false} 表示失败（副本建不出来 /
	 *         任一方已在战斗中 / 目标不在线 / 壳凝聚失败），已给施法者中文提示，不抛异常
	 */
	public static boolean start(ServerPlayerEntity caster, PlayerEntity target) {
		try {
			init();
			if (caster == null || target == null) {
				return false;
			}
			if (!(target instanceof ServerPlayerEntity targetPlayer)) {
				caster.sendMessage(Text.literal("§c回忆杀：目标不在线，无法进入记忆死斗"), false);
				return false;
			}
			MinecraftServer server = caster.getServer();
			if (server == null) {
				return false;
			}
			if (caster.getUuid().equals(targetPlayer.getUuid())) {
				caster.sendMessage(Text.literal("§c回忆杀：不能与自己进行记忆死斗"), false);
				return false;
			}
			if (inCombat(caster)) {
				caster.sendMessage(Text.literal("§c回忆杀：你已经在记忆死斗中了"), false);
				return false;
			}
			if (inCombat(targetPlayer)) {
				caster.sendMessage(Text.literal("§c回忆杀：对方已经在记忆死斗中了"), false);
				return false;
			}

			// 1) 建战斗副本：复制目标的真实基地（MemoryProjection 由并行包实现）
			ServerWorld copy = MemoryProjection.create(server, targetPlayer.getUuid(),
					MemoryProjection.Mode.COMBAT);
			if (copy == null) {
				caster.sendMessage(Text.literal("§c回忆杀：记忆副本建立失败，回忆杀中断"), false);
				return false;
			}

			// 2) 记录双方现实坐标（赢家 / 输家都回各自原坐标）
			ReturnPoint casterReturn = snapshot(caster);
			ReturnPoint targetReturn = snapshot(targetPlayer);

			// 3) 双方现实身体各留一个 20% 壳
			UUID casterBody = spawnShell(caster.getServerWorld(), caster, casterReturn);
			UUID targetBody = spawnShell(targetPlayer.getServerWorld(), targetPlayer, targetReturn);
			if (casterBody == null || targetBody == null) {
				destroyCopy(server, copy);
				caster.sendMessage(Text.literal("§c回忆杀：现实记忆壳凝聚失败，回忆杀中断"), false);
				return false;
			}

			// 4) 拉进副本：A3-08 起 COMBAT 副本复制自 owner 真实基地维度中心站点 (0,0)，
			//    出生点改用 GuimuBaseLayout 落点（与主人 / 授权访客进入真实基地同一套坐标）。
			double spawnX = GuimuBaseLayout.ARRIVAL_X;
			double spawnZ = GuimuBaseLayout.ARRIVAL_Z;
			int arrivalY = GuimuBaseLayout.arrivalY(copy);
			double spawnY = arrivalY > 0 ? arrivalY : GuimuMemoryBuildings.ARRIVAL_Y;
			// 6 参 teleport 在本映射返回 void；传送失败必须回滚已建的壳与副本，不留悬挂会话。
			try {
				caster.teleport(copy, spawnX, spawnY, spawnZ, caster.getYaw(), caster.getPitch());
				targetPlayer.teleport(copy, spawnX + SPAWN_OFFSET_X, spawnY, spawnZ,
						targetPlayer.getYaw(), targetPlayer.getPitch());
			} catch (Throwable teleportError) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗传送失败，回滚",
						ExistenceOrNothingness.MOD_ID, teleportError);
				discardShell(server, casterBody, casterReturn);
				discardShell(server, targetBody, targetReturn);
				destroyCopy(server, copy);
				caster.sendMessage(Text.literal("§c回忆杀：进入记忆副本失败，回忆杀中断"), false);
				return false;
			}

			// 5) 登记会话
			Session session = new Session(server, caster.getUuid(), targetPlayer.getUuid(), copy,
					casterReturn, targetReturn, casterBody, targetBody);
			SESSIONS.add(session);
			BY_PLAYER.put(session.caster, session);
			BY_PLAYER.put(session.target, session);

			caster.sendMessage(Text.literal("§5记忆死斗开始：击败对方，或守住你的记忆壳"), true);
			targetPlayer.sendMessage(Text.literal("§5你被拉入了 "
					+ caster.getName().getString() + " 的记忆死斗"), true);
			ExistenceOrNothingness.LOGGER.info("[{}] 记忆死斗开始 caster={} target={} copy={}",
					ExistenceOrNothingness.MOD_ID, caster.getUuid(), targetPlayer.getUuid(),
					copy.getRegistryKey().getValue());
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.error("[{}] 记忆死斗启动异常", ExistenceOrNothingness.MOD_ID, t);
			try {
				if (caster != null) {
					caster.sendMessage(Text.literal("§c回忆杀：记忆死斗启动异常，已中止"), false);
				}
			} catch (Throwable ignored) {
				// 提示本身失败也不能再抛
			}
			return false;
		}
	}

	/**
	 * 该玩家是否处于记忆死斗中（未结算）。与 {@link #isCaster} 一起供
	 * {@code GhostSkillSealMixin} 白名单分支使用：{@code inCombat(player) && !isCaster(player)}。
	 */
	public static boolean inCombat(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		Session session = BY_PLAYER.get(player.getUuid());
		return session != null && !session.settled;
	}

	/**
	 * 该玩家是否为当前记忆死斗的施法者（鬼母）。
	 *
	 * <p>白名单只约束被拉入副本的「对方」：施法者的灵异技能照常、不被拦截，
	 * 因此 {@code GhostSkillSealMixin} 的分支条件是
	 * {@code inCombat(player) && !isCaster(player)}。
	 */
	public static boolean isCaster(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		Session session = BY_PLAYER.get(player.getUuid());
		return session != null && !session.settled && session.caster.equals(player.getUuid());
	}

	/**
	 * 服务端 tick：推进所有进行中的死斗会话。
	 *
	 * <p>同一 server tick 内重复调用（控制器 tick 与自注册 tick 同时存在）只跑一次。
	 */
	public static void tick(MinecraftServer server) {
		if (server == null) {
			return;
		}
		int now = server.getTicks();
		if (now == lastTick) {
			return;
		}
		lastTick = now;
		if (SESSIONS.isEmpty()) {
			return;
		}
		for (Session session : new ArrayList<>(SESSIONS)) {
			try {
				tickSession(server, session);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗 tick 异常，尝试中立中止",
						ExistenceOrNothingness.MOD_ID, t);
				try {
					abort(session, "tick-error");
				} catch (Throwable ignored) {
					// 中止失败也不能影响主循环
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// 会话推进 / 结算
	// ------------------------------------------------------------------

	private static void tickSession(MinecraftServer server, Session s) {
		if (s.settled) {
			return;
		}
		ServerPlayerEntity caster = server.getPlayerManager().getPlayer(s.caster);
		ServerPlayerEntity target = server.getPlayerManager().getPlayer(s.target);
		if (caster == null || target == null) {
			// 任一方掉线：中立中止（掉线方无法安全结算，不追加惩罚）
			abort(s, "offline");
			return;
		}
		// 副本内死亡（ALLOW_DEATH 通常已拦；这里兜底绕过死亡事件的秒杀）
		if (isDown(caster)) {
			settle(s, s.caster, "death");
			return;
		}
		if (isDown(target)) {
			settle(s, s.target, "death");
			return;
		}
		// 现实记忆壳被打空：壳主判负
		if (isShellBroken(server, s.casterBody, s.casterReturn)) {
			settle(s, s.caster, "shell");
			return;
		}
		if (isShellBroken(server, s.targetBody, s.targetReturn)) {
			settle(s, s.target, "shell");
			return;
		}
		// 任一方被意外送出副本（非我方结算传送）：中立中止，避免会话悬挂
		if (caster.getWorld() != s.copy || target.getWorld() != s.copy) {
			abort(s, "left-copy");
		}
	}

	/**
	 * 结算：输家回现实受罚，赢家回现实原坐标，清壳、销毁副本。
	 * 幂等：同一会话只结算一次。
	 */
	private static void settle(Session s, UUID loserId, String reason) {
		if (s == null || s.settled) {
			return;
		}
		s.settled = true;
		BY_PLAYER.remove(s.caster);
		BY_PLAYER.remove(s.target);
		SESSIONS.remove(s);

		MinecraftServer server = s.server;
		ServerPlayerEntity loser = server.getPlayerManager().getPlayer(loserId);
		UUID winnerId = loserId.equals(s.caster) ? s.target : s.caster;
		ServerPlayerEntity winner = server.getPlayerManager().getPlayer(winnerId);

		// 先把在线且存活的一方送回各自现实原坐标（传送后壳所在区块才会加载）；
		// 真死亡的输家不搬尸体，由 AFTER_RESPAWN 重生后再送回原坐标。
		ServerPlayerEntity casterNow = server.getPlayerManager().getPlayer(s.caster);
		ServerPlayerEntity targetNow = server.getPlayerManager().getPlayer(s.target);
		if (casterNow != null && casterNow.isAlive()) {
			returnTo(server, s.caster, s.casterReturn);
		}
		if (targetNow != null && targetNow.isAlive()) {
			returnTo(server, s.target, s.targetReturn);
		}

		// 清理双方现实记忆壳（findShell 内部会强制加载壳所在区块，不依赖玩家已传送）
		discardShell(server, s.casterBody, s.casterReturn);
		discardShell(server, s.targetBody, s.targetReturn);

		// 销毁临时战斗副本（只删镜像，不碰真实基地）
		destroyCopy(server, s.copy);

		ReturnPoint loserReturn = loserId.equals(s.caster) ? s.casterReturn : s.targetReturn;
		if (loser != null) {
			if (loser.isAlive()) {
				// 副本内的致死已被 ALLOW_DEATH 取消：先把现实身体恢复到满血，
				// 再吃 50% 反噬，避免 1 血救援态让惩罚变成秒杀。
				loser.setHealth(loser.getMaxHealth());
				applyPenalty(loser, s.caster);
				applyLoserSilence(loser);
				loser.sendMessage(Text.literal("§c你在记忆死斗中落败，沉寂 10 秒并受到记忆反噬"), true);
			} else {
				// 绕过 ALLOW_DEATH 的真死亡：等重生后送回原坐标并补惩罚
				PENDING_PENALTY.put(loserId, new PendingPenalty(s.caster, loserReturn));
			}
		}
		if (winner != null && winner.isAlive()) {
			winner.sendMessage(Text.literal("§a你赢下了记忆死斗，已回到现实"), true);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆死斗结算 reason={} loser={} winner={}",
				ExistenceOrNothingness.MOD_ID, reason, loserId, winnerId);
	}

	/** 中立中止（掉线 / 意外离本 / tick 异常）：在线方回原坐标，清壳、销毁副本，不追加惩罚。 */
	private static void abort(Session s, String reason) {
		if (s == null || s.settled) {
			return;
		}
		s.settled = true;
		BY_PLAYER.remove(s.caster);
		BY_PLAYER.remove(s.target);
		SESSIONS.remove(s);

		MinecraftServer server = s.server;
		ServerPlayerEntity caster = server.getPlayerManager().getPlayer(s.caster);
		ServerPlayerEntity target = server.getPlayerManager().getPlayer(s.target);
		if (caster != null && caster.isAlive()) {
			returnTo(server, s.caster, s.casterReturn);
		}
		if (target != null && target.isAlive()) {
			returnTo(server, s.target, s.targetReturn);
		}
		discardShell(server, s.casterBody, s.casterReturn);
		discardShell(server, s.targetBody, s.targetReturn);
		destroyCopy(server, s.copy);
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆死斗中止 reason={} caster={} target={}",
				ExistenceOrNothingness.MOD_ID, reason, s.caster, s.target);
	}

	/**
	 * 输家惩罚：50% 最大生命 + 50% 最大灵异强度，两项合计受「总伤害上限 = 施法者灵异力量 × 3」约束。
	 *
	 * <p>先按各自 50% 算出原始分量，若合计超过 cap，则按同一比例 {@code cap / (life + spirit)}
	 * 同时缩放两项，保证生命 + 灵异的总伤害不超过上限，同时保留两者的相对比例。
	 * 施法者灵异力量只读取、不扣减。
	 */
	private static void applyPenalty(ServerPlayerEntity loser, UUID casterId) {
		try {
			MinecraftServer server = loser.getServer();
			ServerPlayerEntity caster = server == null ? null : server.getPlayerManager().getPlayer(casterId);
			// 施法者不在线时退化为读输家自己的面板，保证惩罚仍能结算
			float casterSpirit = caster == null ? spiritDamageOf(loser) : spiritDamageOf(caster);
			float cap = Math.max(0.0F, casterSpirit) * CAP_MULTIPLIER;

			float lifeAmount = loser.getMaxHealth() * LIFE_PENALTY_RATIO;
			float spiritAmount = maxSpiritOf(loser) * SPIRIT_PENALTY_RATIO;
			float total = lifeAmount + spiritAmount;
			// 总上限：合计超 cap 时两项按同一比例缩放；total<=0 时无需缩放（也避免除零）
			if (total > cap && total > 0.0F) {
				float scale = cap / total;
				lifeAmount *= scale;
				spiritAmount *= scale;
			}

			if (lifeAmount > 0.0F) {
				loser.damage(loser.getDamageSources().magic(), lifeAmount);
			}
			if (spiritAmount > 0.0F) {
				DamageSource source = ModDamageSources.ghost(loser.getWorld());
				PlayerEvents.handleSpiritDamage(loser, spiritAmount, spiritAmount, source);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗惩罚结算异常", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/**
	 * 输家沉寂 10 秒：模组自身的「无念/沉寂」标记走 {@link WunianSeal#apply}（持续 200 tick），
	 * 但它对玩家额外补的 sMFS 本体沉寂只有 3 秒；这里再补一次 200 tick 的
	 * {@link SmfsCompat#applySilence}，让模组标记与本体 SILENCE 两边都满 10 秒。
	 */
	private static void applyLoserSilence(ServerPlayerEntity loser) {
		WunianSeal.apply(loser, SILENCE_TICKS, false);
		SmfsCompat.applySilence(loser, SILENCE_TICKS);
	}

	// ------------------------------------------------------------------
	// 事件回调
	// ------------------------------------------------------------------

	/** 拦截副本内死亡：取消死亡、救回 1 血，下一 tick 结算判负。 */
	private static boolean onAllowDeath(LivingEntity entity, DamageSource source, float amount) {
		try {
			if (!(entity instanceof ServerPlayerEntity player)) {
				return true;
			}
			Session s = BY_PLAYER.get(player.getUuid());
			if (s == null || s.settled) {
				return true;
			}
			// 只拦副本内的死亡；现实里的死亡（如结算惩罚）走原版
			if (player.getWorld() != s.copy) {
				return true;
			}
			player.setHealth(1.0F);
			player.setFireTicks(0);
			player.fallDistance = 0.0F;
			player.setVelocity(0.0D, 0.0D, 0.0D);
			player.velocityModified = true;
			ServerPlayerEntity dead = player;
			s.server.execute(() -> settle(s, dead.getUuid(), "death"));
			return false;
		} catch (Throwable t) {
			// 拦截器自身异常时放行原版死亡，避免把玩家卡死在死亡界面；重生兜底会补惩罚
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗死亡拦截异常，放行原版死亡",
					ExistenceOrNothingness.MOD_ID, t);
			return true;
		}
	}

	private static void onDisconnect(ServerPlayerEntity player) {
		try {
			if (player == null) {
				return;
			}
			Session s = BY_PLAYER.get(player.getUuid());
			if (s != null) {
				abort(s, "disconnect");
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗掉线处理异常", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 绕过 ALLOW_DEATH 的真死亡：重生后送回原坐标并补沉寂与惩罚。alive=true 是跨维度重生，不处理。 */
	private static void onAfterRespawn(ServerPlayerEntity oldPlayer, ServerPlayerEntity newPlayer, boolean alive) {
		try {
			if (newPlayer == null || alive) {
				return;
			}
			PendingPenalty pending = PENDING_PENALTY.remove(newPlayer.getUuid());
			if (pending == null) {
				return;
			}
			MinecraftServer server = newPlayer.getServer();
			if (server != null && pending.returnPoint != null) {
				// 等重生数据复制完再送回现实原坐标（与 BellBody 同一套延迟口径）
				server.execute(() -> returnTo(server, newPlayer.getUuid(), pending.returnPoint));
			}
			applyPenalty(newPlayer, pending.caster);
			applyLoserSilence(newPlayer);
			newPlayer.sendMessage(Text.literal("§c你在记忆死斗中落败，沉寂 10 秒并受到记忆反噬"), true);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 重生后补结算记忆死斗惩罚异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	// ------------------------------------------------------------------
	// 副本方块保护（只有基地主人能改，走 MemoryProjection.blocksProtected）
	// ------------------------------------------------------------------

	private static boolean combatProtected(ServerPlayerEntity player, World world) {
		try {
			if (player == null || world == null) {
				return false;
			}
			if (!MemoryProjection.isProjection(world)) {
				return false;
			}
			if (MemoryProjection.modeOf(world) != MemoryProjection.Mode.COMBAT) {
				return false;
			}
			if (!inCombat(player)) {
				return false;
			}
			return MemoryProjection.blocksProtected(world, player);
		} catch (Throwable t) {
			// 副本 API 异常时不拦，避免误伤正常游戏
			return false;
		}
	}

	private static boolean onBlockBreak(World world, PlayerEntity player, BlockPos pos,
										BlockState state, BlockEntity blockEntity) {
		try {
			if (player instanceof ServerPlayerEntity serverPlayer && combatProtected(serverPlayer, world)) {
				return false;
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗方块破坏拦截异常，放行",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return true;
	}

	private static ActionResult onUseBlock(PlayerEntity player, World world, Hand hand, BlockHitResult hitResult) {
		try {
			if (player instanceof ServerPlayerEntity serverPlayer && combatProtected(serverPlayer, world)) {
				return ActionResult.FAIL;
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗方块交互拦截异常，放行",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return ActionResult.PASS;
	}

	private static ActionResult onAttackBlock(PlayerEntity player, World world, Hand hand,
											  BlockPos pos, Direction direction) {
		try {
			if (player instanceof ServerPlayerEntity serverPlayer && combatProtected(serverPlayer, world)) {
				return ActionResult.FAIL;
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗方块攻击拦截异常，放行",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return ActionResult.PASS;
	}

	// ------------------------------------------------------------------
	// 现实记忆壳（复用 MemoryInvasion 本体壳同一套 EchoEntity MemoryBody 机制）
	// ------------------------------------------------------------------

	/** 在玩家当前现实位置凝聚一个 20% 最大生命的记忆壳，返回壳实体 UUID；失败返回 null。 */
	private static UUID spawnShell(ServerWorld world, ServerPlayerEntity owner, ReturnPoint point) {
		if (world == null || owner == null || point == null) {
			return null;
		}
		try {
			EchoEntity shell = ModEntities.ECHO.create(world);
			if (shell == null) {
				return null;
			}
			float maxHealth = Math.max(1.0F, owner.getMaxHealth() * SHELL_HEALTH_RATIO);
			shell.refreshPositionAndAngles(point.x, point.y, point.z, point.yaw, 0.0F);
			shell.setAiDisabled(true);
			shell.setSilent(true);
			shell.setPersistent();
			shell.setMemoryBody(true);
			shell.setTargetPlayer(owner.getUuid(), owner.getName().getString());
			// 复制四槽装备（跳过主/副手鬼眼），但壳死亡时不掉落，避免复制玩家装备
			shell.copyEquipmentFrom(owner, true);
			for (EquipmentSlot slot : EquipmentSlot.values()) {
				shell.setEquipmentDropChance(slot, 0.0F);
			}
			shell.setForwardDamage(false);
			shell.setCustomName(Text.literal("〔记忆壳〕" + owner.getName().getString()));
			shell.setCustomNameVisible(true);
			var maxHealthAttribute = shell.getAttributeInstance(EntityAttributes.GENERIC_MAX_HEALTH);
			if (maxHealthAttribute != null) {
				maxHealthAttribute.setBaseValue(maxHealth);
			}
			shell.setHealth(maxHealth);
			if (!world.spawnEntity(shell)) {
				// 位置被占等原因 spawn 失败：丢掉未入世界的实体，避免泄漏与悬挂 bodyId
				shell.discard();
				return null;
			}
			return shell.getUuid();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 凝聚记忆壳失败", ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	/** 查找壳实体：先直查，再强制加载区块，最后范围扫描；找不到返回 null。 */
	private static Entity findShell(MinecraftServer server, ReturnPoint point, UUID bodyId) {
		if (bodyId == null || point == null) {
			return null;
		}
		ServerWorld world = server.getWorld(point.dimension);
		if (world == null) {
			return null;
		}
		Entity direct = world.getEntity(bodyId);
		if (direct != null) {
			return direct;
		}
		int chunkX = (int) Math.floor(point.x / (double) CHUNK_SIZE);
		int chunkZ = (int) Math.floor(point.z / (double) CHUNK_SIZE);
		try {
			world.getChunkManager().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
		} catch (Throwable ignored) {
			// 区块加载失败则走扫描兜底
		}
		direct = world.getEntity(bodyId);
		if (direct != null) {
			return direct;
		}
		Box box = new Box(
				point.x - SHELL_SCAN_RADIUS, point.y - SHELL_SCAN_VERTICAL, point.z - SHELL_SCAN_RADIUS,
				point.x + SHELL_SCAN_RADIUS, point.y + SHELL_SCAN_VERTICAL, point.z + SHELL_SCAN_RADIUS);
		List<EchoEntity> echoes = world.getEntitiesByClass(EchoEntity.class, box,
				echo -> echo.isMemoryBody() && bodyId.equals(echo.getUuid()));
		return echoes.isEmpty() ? null : echoes.get(0);
	}

	/** 壳是否已被打空（死亡 / 血量归零 / 死亡动画中）。找不到壳时不误判。 */
	private static boolean isShellBroken(MinecraftServer server, UUID bodyId, ReturnPoint point) {
		Entity shell = findShell(server, point, bodyId);
		if (shell == null) {
			return false;
		}
		if (shell instanceof LivingEntity living) {
			return living.isDead() || living.getHealth() <= 0.0F || living.deathTime > 0;
		}
		return shell.isRemoved();
	}

	/** 清理记忆壳（先传送回现实、区块加载后调用）。 */
	private static void discardShell(MinecraftServer server, UUID bodyId, ReturnPoint point) {
		if (bodyId == null) {
			return;
		}
		try {
			Entity shell = findShell(server, point, bodyId);
			if (shell != null && !shell.isRemoved()) {
				shell.discard();
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 清理记忆壳失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	// ------------------------------------------------------------------
	// 坐标 / 面板 / 副本
	// ------------------------------------------------------------------

	private static ReturnPoint snapshot(ServerPlayerEntity player) {
		return new ReturnPoint(player.getWorld().getRegistryKey(),
				player.getX(), player.getY(), player.getZ(),
				player.getYaw(), player.getPitch());
	}

	private static void returnTo(MinecraftServer server, UUID playerId, ReturnPoint point) {
		ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerId);
		if (player == null || point == null) {
			return;
		}
		ServerWorld world = server.getWorld(point.dimension);
		if (world == null) {
			world = server.getOverworld();
			if (world == null) {
				return;
			}
		}
		try {
			player.teleport(world, point.x, point.y, point.z, point.yaw, point.pitch);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆死斗回现实传送失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void destroyCopy(MinecraftServer server, ServerWorld copy) {
		if (copy == null) {
			return;
		}
		try {
			MemoryProjection.destroy(server, copy);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 销毁记忆副本失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 读取面板灵异攻击（契约确认 spiritDamage 已含 temp 加成）。 */
	private static float spiritDamageOf(ServerPlayerEntity player) {
		try {
			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			if (data != null && data.contains("spiritDamage")) {
				return (float) data.getDouble("spiritDamage");
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 读取施法者灵异力量失败", ExistenceOrNothingness.MOD_ID, t);
		}
		return 0.0F;
	}

	/** 最大灵异强度 = 基础 maxSpirit + TEMP_MAX_SPIRIT（与化相斩杀门槛同一口径）。 */
	private static float maxSpiritOf(ServerPlayerEntity player) {
		try {
			float base = PlayerEvents.getMaxSpirit(player);
			float temp = PlayerEvents.getSpiritAttribute(player, SpiritAttributes.TEMP_MAX_SPIRIT);
			return Math.max(0.0F, base + temp);
		} catch (Throwable t) {
			try {
				NbtCompound data = PlayerEvents.getSpiritAttributes(player);
				if (data != null && data.contains("maxSpirit")) {
					return Math.max(0.0F, data.getFloat("maxSpirit"));
				}
			} catch (Throwable ignored) {
				// 面板异常时按 0 处理，惩罚不生效但不炸流程
			}
		}
		return 0.0F;
	}

	private static boolean isDown(ServerPlayerEntity player) {
		return player.isDead() || player.getHealth() <= 0.0F || player.deathTime > 0;
	}

	// ------------------------------------------------------------------
	// 内部数据结构
	// ------------------------------------------------------------------

	/** 一场进行中的记忆死斗会话。 */
	private static final class Session {
		final MinecraftServer server;
		final UUID caster;
		final UUID target;
		final ServerWorld copy;
		final ReturnPoint casterReturn;
		final ReturnPoint targetReturn;
		final UUID casterBody;
		final UUID targetBody;
		boolean settled;

		Session(MinecraftServer server, UUID caster, UUID target, ServerWorld copy,
				ReturnPoint casterReturn, ReturnPoint targetReturn, UUID casterBody, UUID targetBody) {
			this.server = server;
			this.caster = caster;
			this.target = target;
			this.copy = copy;
			this.casterReturn = casterReturn;
			this.targetReturn = targetReturn;
			this.casterBody = casterBody;
			this.targetBody = targetBody;
		}
	}

	/** 回现实坐标快照（维度 + 坐标 + 朝向），照 GuimuMemoryBase 的 RETURNS 式记录自实现一份。 */
	private record ReturnPoint(RegistryKey<World> dimension, double x, double y, double z,
							   float yaw, float pitch) {
	}

	/** 真死亡重生后待补的惩罚（记录施法者用于上限计算，以及输家原坐标用于重生后送回）。 */
	private record PendingPenalty(UUID caster, ReturnPoint returnPoint) {
	}
}
