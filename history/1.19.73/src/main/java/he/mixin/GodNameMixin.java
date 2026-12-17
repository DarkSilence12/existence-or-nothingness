package he.mixin;

import he.client.GodClientState;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.gui.hud.PlayerListHud;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 无人识得：Tab 列表里神的名字永远是「？？？」。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerListHud.class)
public class GodNameMixin {

	@Inject(method = "getPlayerName", at = @At("RETURN"), cancellable = true)
	private void eon$maskName(PlayerListEntry entry, CallbackInfoReturnable<Text> cir) {
		if (entry != null && entry.getProfile() != null
				&& GodClientState.isGodName(entry.getProfile().getId())) {
			cir.setReturnValue(Text.literal("？？？"));
		}
	}
}
