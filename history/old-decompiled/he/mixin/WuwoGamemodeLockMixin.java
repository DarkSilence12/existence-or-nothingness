package he.mixin;

import he.ExistenceOrNothingness;
import he.skill.WuwoCollapse;
import net.minecraft.class_1934;
import net.minecraft.class_2561;
import net.minecraft.class_3222;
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
@Mixin(class_3222.class)
public abstract class WuwoGamemodeLockMixin {

	@Inject(method = "changeGameMode", at = @At("HEAD"), cancellable = true)
	private void eon$lockGameMode(class_1934 mode, CallbackInfoReturnable<Boolean> cir) {
		class_3222 self = (class_3222) (Object) this;
		if (!WuwoCollapse.isDead(self) || WuwoCollapse.modeChangeAllowed(self)) {
			return;
		}
		self.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.mode_locked"), true);
		cir.setReturnValue(false);
	}
}
