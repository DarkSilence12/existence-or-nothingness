package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.compat.SmfsCompat;
import he.ExistenceOrNothingness;
import he.registry.ModEffects;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.world.ServerWorld;

/**
 * 「念头被压住」的统一判定 / 施加出口。
 *
 * <p>断念与沉寂对外只回答一个问题：<b>这个生物现在还能不能起念头？</b>
 * 近战取消、本体技能派发、附加模组技能派发都查这里。
 *
 * <p>状态只用一条 {@link ModEffects#WUNIAN_THOUGHT_SEVERED}（断念 / 沉寂共用），
 * 不再另做「沉寂」buff。另外按主包的做法挂本体 {@code smfs:silence}：
 * <ul>
 *   <li><b>厉鬼</b>：本体沉寂 = 压制 + 关鬼域 + 停击杀规则，时长与封印一致；</li>
 *   <li><b>玩家 / 普通生物</b>：只挂 3 秒本体沉寂（玩家会被定身 / 失明，
 *       时间太长会过头），剩下的时间由本模组标记继续压住行为。</li>
 * </ul>
 *
 * <h2>1.20.71：断念 / 沉寂真的删掉生物 AI</h2>
 * 以前只拦「重新锁定目标」，移动 / 近战 / 游荡 AI 还在跑。现在对挂着标记的
 * {@link MobEntity} 直接 {@code setAiDisabled(true)}（原版 NoAI：目标选择、寻路、
 * 近战、躲闪、游荡全停），并每 tick 清目标、停寻路、把移动输入清零、封掉
 * {@code tryAttack}。解封 / 到期 / 死亡 / 实体移除时还原成「AI 开启」——只还原
 * <b>我们自己停掉</b>的那些（原本就是 NoAI 的生物不碰）；写存档时把临时 NoAI
 * 从 NBT 里摘掉，不留「永久 NoAI」残留，读档后由 {@link #tickWorld} 重新接管。
 *
 * @author 长河
 * @license MIT
 */
public final class WunianSeal {

	/** 玩家 / 普通生物身上的本体沉寂时长（tick）；厉鬼按封印时长走。 */
	private static final int BASE_SILENCE_DURATION = 60;

	private WunianSeal() {
	}

	/** 目标是否处于断念 / 沉寂 / 本体沉寂之中。 */
	public static boolean isSealed(LivingEntity entity) {
		if (entity == null) {
			return false;
		}
		return entity.hasStatusEffect(ModEffects.WUNIAN_THOUGHT_SEVERED)
				|| entity.hasStatusEffect(com.xie.smfs.registry.ModEffects.SILENCE);
	}

	/**
	 * 给目标挂上「念头被压住」。
	 *
	 * @param entity   目标
	 * @param duration 持续 tick
	 * @param severed  {@code true} = 断念，{@code false} = 沉寂
	 */
	public static void apply(LivingEntity entity, int duration, boolean severed) {
		if (entity == null || entity.getWorld().isClient()) {
			return;
		}
		// 记忆回放体不挂断念 / 沉寂（半径扫谓词已过滤，这里是汇聚兜底）
		if (he.entity.EchoEntity.isMemoryReplay(entity)) {
			return;
		}
		// 杨戬豁免：不挂断念，也不调用主模组沉寂。
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return;
		}
		// 无形鬼没有形体可以被沉寂压住：「被沉寂以后，该鬼能力依旧可用」
		if (entity instanceof he.entity.WuxingGhostEntity) {
			return;
		}
		// 断念 / 沉寂共用同一条标记
		entity.addStatusEffect(new StatusEffectInstance(
				ModEffects.WUNIAN_THOUGHT_SEVERED, duration, 0, false, false, false));

		try {
			if (entity instanceof GhostEntity) {
				// 本体对鬼的沉寂 = 压制 + 关鬼域 + 停击杀规则，到期自动恢复
				SmfsCompat.applySilence(entity, duration);
			} else if (!severed) {
				// 玩家 / 普通生物只挂 3 秒本体沉寂，避免定身时间过长
				SmfsCompat.applySilence(entity, BASE_SILENCE_DURATION);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 对目标施加本体沉寂失败",
					ExistenceOrNothingness.MOD_ID, t);
		}

		// 1.20.71：生物直接停 AI（不等下一 tick）
		if (entity instanceof MobEntity mob) {
			freezeAi(mob, severed ? "断念" : "沉寂", duration);
		}
	}

	/**
	 * 服务端世界每 tick 末调用（{@code END_WORLD_TICK}）：
	 * 把刚被挂上标记 / 读档后新加载的生物停掉 AI，把解封 / 死亡 / 移除的还原。
	 */
	public static void tickWorld(ServerWorld world) {
		if (world == null || world.isClient) {
			return;
		}
		for (Entity e : world.iterateEntities()) {
			if (!(e instanceof MobEntity mob) || !(mob instanceof SealedAiAccess access)) {
				continue;
			}
			boolean sealed = isSealed(mob);
			boolean ours = access.eon$aiDisabledBySeal();
			if (sealed && mob.isAlive() && !mob.isRemoved()) {
				if (!ours) {
					if (mob.isAiDisabled()) {
						// 原本就是 NoAI（玩家指令 / 刷怪蛋设的）：不是我们停的，也不该由我们恢复
						continue;
					}
					mob.setAiDisabled(true);
					access.eon$setAiDisabledBySeal(true);
					ExistenceOrNothingness.LOGGER.info(
							"[{}] WUNIAN-AI 接管停 AI：{}（{}）→ setAiDisabled(true)",
							ExistenceOrNothingness.MOD_ID, mob.getName().getString(),
							mob.getType().getTranslationKey());
				}
				holdStill(mob);
			} else if (ours) {
				restoreAi(mob, access, sealed ? "死亡/移除" : "到期/解封");
			}
		}
	}

	/** 立即停 AI（施加那一 tick 就生效）。 */
	private static void freezeAi(MobEntity mob, String kind, int duration) {
		if (!(mob instanceof SealedAiAccess access)) {
			return;
		}
		if (mob.isAiDisabled()) {
			ExistenceOrNothingness.LOGGER.info(
					"[{}] WUNIAN-AI {}命中：{}（{}）原本已 NoAI，不改；时长={}t",
					ExistenceOrNothingness.MOD_ID, kind, mob.getName().getString(),
					mob.getType().getTranslationKey(), duration);
		} else {
			mob.setAiDisabled(true);
			access.eon$setAiDisabledBySeal(true);
			ExistenceOrNothingness.LOGGER.info(
					"[{}] WUNIAN-AI {}命中：{}（{}）→ setAiDisabled(true)，时长={}t，清目标/停寻路/零输入",
					ExistenceOrNothingness.MOD_ID, kind, mob.getName().getString(),
					mob.getType().getTranslationKey(), duration);
		}
		holdStill(mob);
	}

	/** 压住当前动作：清目标、停寻路、零移动输入（每 tick 调用，防止残余惯性 / 惯性路径）。 */
	private static void holdStill(MobEntity mob) {
		if (mob.getTarget() != null) {
			mob.setTarget(null);
		}
		try {
			mob.getNavigation().stop();
		} catch (Throwable ignored) {
			// 没有导航的生物（非 PathAwareEntity）忽略
		}
		mob.setForwardSpeed(0f);
		mob.setSidewaysSpeed(0f);
		mob.setJumping(false);
		mob.setAttacking(false);
		// 水平速度清零：不滑步（纵向保留，正常落地）
		var v = mob.getVelocity();
		if (v.x != 0.0 || v.z != 0.0) {
			mob.setVelocity(0.0, v.y, 0.0);
		}
	}

	private static void restoreAi(MobEntity mob, SealedAiAccess access, String reason) {
		access.eon$setAiDisabledBySeal(false);
		if (mob.isAiDisabled()) {
			mob.setAiDisabled(false);
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] WUNIAN-AI 恢复 AI（{}）：{}（{}）→ setAiDisabled(false)",
				ExistenceOrNothingness.MOD_ID, reason, mob.getName().getString(),
				mob.getType().getTranslationKey());
	}

	/** 被封印时尝试攻击 / 用技能，给一句即时反馈（只对服务端玩家说话）。 */
	public static void notifySealed(net.minecraft.entity.player.PlayerEntity player) {
		if (player instanceof net.minecraft.server.network.ServerPlayerEntity serverPlayer) {
			serverPlayer.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.sealed"), true);
		}
	}
}