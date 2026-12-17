package he.mixin;

import he.ExistenceOrNothingness;
import he.skill.WuwoCollapse;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.world.GameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 被流放进无我之境以后<b>所有模式切换一律拒绝</b>。
 *
 * <p>创造 / 生存 / 冒险 / 旁观都拦：锁死的角色就是不能自己改模式。
 * 只有管理员 {@code /changhe wuwo restore} 走
 * {@link WuwoCollapse#modeChangeAllowed} 放行一次。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(ServerPlayerEntity.class)
public abstract class WuwoGamemodeLockMixin {

	@Inject(method = "changeGameMode", at = @At("HEAD"), cancellable = true)
	private void eon$lockGameMode(GameMode mode, CallbackInfoReturnable<Boolean> cir) {
		ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
		if (!WuwoCollapse.isDead(self) || WuwoCollapse.modeChangeAllowed(self)) {
			return;
		}
		self.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.mode_locked"), true);
		cir.setReturnValue(false);
	}
}
