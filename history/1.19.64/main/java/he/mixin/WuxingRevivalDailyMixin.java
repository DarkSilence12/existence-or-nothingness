package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import he.ExistenceOrNothingness;
import he.skill.WuxingRevivalSuppression;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 本体每日 +50 复苏值：写进无形鬼槽位前先按「三鬼压制」折算。
 *
 * <h2>为什么拦在写入前</h2>
 * <p>本体的 {@code increaseRevivalDegreeDaily} 是「读取当前值 → 算新值 → 写回」，
 * 写回时 {@code updateGhostSlotValue} 会顺手按
 * {@code revivalDegree / requiredRevivalDegree × 10} <b>判等级并重算面板</b>。
 * 如果等它写完再扣点，等级已经升上去了，压制就白做 ——
 * 所以必须在写入前把 {@code newValue} 换掉。
 *
 * <p>只拦 {@code "revivalDegree"} 那一次调用（本方法里第二次
 * {@code updateGhostSlotValue}）；第一次写的是 {@code requiredRevivalDegree}，不动。
 * 折算逻辑全在 {@link WuxingRevivalSuppression#applyToDaily}：
 * 只压增长段，非增长（本体别的逻辑写同一个键）原样放行。
 *
 * <p>放逐 / 抹除 / 袭击的复苏值不经过这里，它们在
 * {@code WuxingRevival#add} 里已经折算过，不会二次压制。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEvents.class)
public abstract class WuxingRevivalDailyMixin {

	@Redirect(
			method = "increaseRevivalDegreeDaily",
			at = @At(
					value = "INVOKE",
					target = "Lcom/xie/smfs/common/events/PlayerEvents;"
							+ "updateGhostSlotValue(Lnet/minecraft/entity/player/PlayerEntity;ILjava/lang/String;I)V",
					ordinal = 1),
			require = 0)
	private static void eon$suppressWuxingDaily(PlayerEntity player, int slotIndex,
												String valueKey, int newValue) {
		int adjusted = newValue;
		try {
			adjusted = WuxingRevivalSuppression.applyToDaily(player, slotIndex, newValue);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 每日复苏压制失败，按原值写入",
					ExistenceOrNothingness.MOD_ID, t);
		}
		PlayerEvents.updateGhostSlotValue(player, slotIndex, valueKey, adjusted);
	}
}
