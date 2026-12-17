package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.compat.SmfsCompat;
import he.ExistenceOrNothingness;
import he.registry.ModEffects;
import net.minecraft.class_1293;
import net.minecraft.class_1309;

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
	public static boolean isSealed(class_1309 entity) {
		if (entity == null) {
			return false;
		}
		return entity.method_6059(ModEffects.WUNIAN_THOUGHT_SEVERED)
				|| entity.method_6059(com.xie.smfs.registry.ModEffects.SILENCE);
	}

	/**
	 * 给目标挂上「念头被压住」。
	 *
	 * @param entity   目标
	 * @param duration 持续 tick
	 * @param severed  {@code true} = 断念，{@code false} = 沉寂
	 */
	public static void apply(class_1309 entity, int duration, boolean severed) {
		if (entity == null || entity.method_37908().method_8608()) {
			return;
		}
		// 无形鬼没有形体可以被沉寂压住：「被沉寂以后，该鬼能力依旧可用」
		if (entity instanceof he.entity.WuxingGhostEntity) {
			return;
		}
		// 断念 / 沉寂共用同一条标记
		entity.method_6092(new class_1293(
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
	public static void notifySealed(net.minecraft.class_1657 player) {
		if (player instanceof net.minecraft.class_3222 serverPlayer) {
			serverPlayer.method_7353(net.minecraft.class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.sealed"), true);
		}
	}
}
