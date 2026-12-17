package he.mixin;

import he.client.GodClientState;
import net.minecraft.class_2561;
import net.minecraft.class_355;
import net.minecraft.class_640;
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
@Mixin(class_355.class)
public class GodNameMixin {

	@Inject(method = "getPlayerName", at = @At("RETURN"), cancellable = true)
	private void eon$maskName(class_640 entry, CallbackInfoReturnable<class_2561> cir) {
		if (entry != null && entry.method_2966() != null
				&& GodClientState.isGodName(entry.method_2966().getId())) {
			cir.setReturnValue(class_2561.method_43470("？？？"));
		}
	}
}
