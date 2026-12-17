package he.mixin;

import he.god.GodStore;
import net.minecraft.class_1297;
import net.minecraft.class_3218;
import net.minecraft.class_7923;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 生成口拦截：被虚无神抹除的类型，一出现就消失。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_3218.class)
public class GodSpawnMixin {

	@Inject(method = "spawnEntity", at = @At("HEAD"), cancellable = true)
	private void eon$blockErased(class_1297 entity, CallbackInfoReturnable<Boolean> cir) {
		if (entity == null) {
			return;
		}
		String id = class_7923.field_41177.method_10221(entity.method_5864()).toString();
		if (GodStore.erasedTypes().contains(id)) {
			entity.method_31472();
			cir.setReturnValue(false);
		}
	}
}
