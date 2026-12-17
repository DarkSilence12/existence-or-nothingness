package he.mixin;

import he.god.GodStore;
import net.minecraft.entity.Entity;
import net.minecraft.registry.Registries;
import net.minecraft.server.world.ServerWorld;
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
@Mixin(ServerWorld.class)
public class GodSpawnMixin {

	@Inject(method = "spawnEntity", at = @At("HEAD"), cancellable = true)
	private void eon$blockErased(Entity entity, CallbackInfoReturnable<Boolean> cir) {
		if (entity == null) {
			return;
		}
		String id = Registries.ENTITY_TYPE.getId(entity.getType()).toString();
		if (GodStore.erasedTypes().contains(id)) {
			entity.discard();
			cir.setReturnValue(false);
		}
	}
}
