package he.mixin;

import he.client.WunianControlLossClient;
import he.client.WuwoClientState;
import net.minecraft.client.option.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 无念鬼驾驭副作用的<b>客户端按键失灵</b>。
 *
 * <h2>两个入口</h2>
 * <ul>
 *   <li>{@code isPressed()}：持续按住的键（移动 / 跳 / 潜行 / 疾跑 / 攻击）。
 *       在 HEAD 直接返回 false，只影响这一次读取，不改按键本身的按下状态 ——
 *       骰子过了下一 tick 立刻恢复移动。</li>
 *   <li>{@code wasPressed()}：单次触发的键（使用物品等）。这个方法内部会
 *       把 {@code timesPressed} 减一，所以在 RETURN 把结果改成 false：
 *       这次按键被<b>吞掉</b>，不会排队到下一 tick 再触发。</li>
 * </ul>
 *
 * <p>具体哪些键参与、概率多少，全部由 {@link WunianControlLossClient} 决定；
 * 这里只做「问一句然后按结果返回」。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(KeyBinding.class)
public abstract class KeyBindingInputMixin {

	@Inject(method = "isPressed", at = @At("HEAD"), cancellable = true)
	private void eon$wunianIsPressed(CallbackInfoReturnable<Boolean> cir) {
		KeyBinding binding = (KeyBinding) (Object) this;
		// 神域：神身上的鬼域键对本体一律「没按」，K 只走我们自己的神域开关
		if (he.client.GodClientState.isGod()
				&& he.client.domain.DomainKeys.isGhostDomainKey(binding)) {
			cir.setReturnValue(false);
			return;
		}
		if (WunianControlLossClient.shouldFail(binding) || WuwoClientState.shouldFail(binding)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "wasPressed", at = @At("RETURN"), cancellable = true)
	private void eon$wunianWasPressed(CallbackInfoReturnable<Boolean> cir) {
		KeyBinding binding = (KeyBinding) (Object) this;
		if (!cir.getReturnValueZ()) {
			return;
		}
		// 神域：神按 K 开的应该是神域，不是身上某只鬼的鬼域
		if (he.client.GodClientState.isGod()
				&& he.client.domain.DomainKeys.isGhostDomainKey(binding)) {
			he.client.domain.DomainKeys.requestToggle();
			cir.setReturnValue(false);
			return;
		}
		if (WunianControlLossClient.shouldFail(binding)
				|| WuwoClientState.shouldFail(binding)) {
			// timesPressed 已在原方法里减掉，这里改成 false = 这次按键被吞
			cir.setReturnValue(false);
		}
	}
}
