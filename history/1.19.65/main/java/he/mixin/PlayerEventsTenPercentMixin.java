package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import he.ExistenceOrNothingness;
import he.bell.BellBody;
import he.bell.BellSnapshot;
import he.bell.SoulBellState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 面板重算后的收尾：永久 10% + 身体虚弱。
 *
 * <p>本体的 {@code recalculateAllSpiritAttributesFromSlots} 是「清空 + 按鬼槽重算」，
 * 每次重算（登录、驾驭新鬼、升级等）都会把面板拉回原值：
 * <ul>
 *   <li>有永久 10% 标记的玩家，面板七项再 ×0.9；</li>
 *   <li>处于身体虚弱期的玩家，灵异强度上限 / 当前值 / 灵异伤害再 ×0.5。</li>
 * </ul>
 * 因为本体重算开头会先清空，不会出现 0.9×0.9 或 0.5×0.5 的叠加。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEvents.class)
public abstract class PlayerEventsTenPercentMixin {

	@Inject(method = "recalculateAllSpiritAttributesFromSlots", at = @At("RETURN"))
	private static void eon$applyTenPercent(PlayerEntity player, CallbackInfo ci) {
		if (!(player instanceof ServerPlayerEntity serverPlayer)) {
			return;
		}
		try {
			if (SoulBellState.tenPercent(serverPlayer.getUuid())) {
				BellSnapshot.applyTenPercent(serverPlayer);
			}
			// 虚弱也会被本体重算冲掉，这里在重算末尾重新压回半值
			BellBody.applyWeaknessIfActive(serverPlayer);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 永久 10% 面板结算失败（{}）",
					ExistenceOrNothingness.MOD_ID, serverPlayer.getName().getString(), t);
		}
	}
}
