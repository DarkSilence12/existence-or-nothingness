package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.compat.SmfsCompat;
import he.ExistenceOrNothingness;
import he.registry.ModEffects;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;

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
	}

	/** 被封印时尝试攻击 / 用技能，给一句即时反馈（只对服务端玩家说话）。 */
	public static void notifySealed(net.minecraft.entity.player.PlayerEntity player) {
		if (player instanceof net.minecraft.server.network.ServerPlayerEntity serverPlayer) {
			serverPlayer.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.sealed"), true);
		}
	}
}
