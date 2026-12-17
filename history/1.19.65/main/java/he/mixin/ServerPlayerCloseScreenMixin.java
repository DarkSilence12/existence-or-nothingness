package he.mixin;

import he.skill.memory.ContainerBook;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 关容器界面时通知记录器：目标在界面里拿走的东西要立刻记下时间。 */
@Mixin(ServerPlayerEntity.class)
public abstract class ServerPlayerCloseScreenMixin {

	@Inject(method = "closeHandledScreen", at = @At("HEAD"))
	private void eon$closeContainer(CallbackInfo ci) {
		ContainerBook.onScreenClosed((ServerPlayerEntity) (Object) this);
	}
}
