package he.mixin;

import he.player.FormCarrier;
import net.minecraft.class_1657;
import net.minecraft.class_2487;
import net.minecraft.class_3532;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「无形鬼 · 身形消失度」挂到玩家 NBT 上。
 *
 * <p>这是驾驭副作用，必须跨重登保留：不然玩家退一次游戏就能把
 * 「生命 -60% / 物攻 -60% / 灵异面板 -10%」全部洗掉，副作用等于不存在。
 *
 * <p>只在读写玩家自定义 NBT 的尾巴上各插一次，不碰任何原版字段。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1657.class)
public abstract class PlayerFormNbtMixin implements FormCarrier {

	/** NBT 键：eon_wuxing_form。 */
	@Unique
	private static final String EON_FORM_KEY = "eon_wuxing_form";

	@Unique
	private int eon$wuxingForm;

	@Override
	public int eon$getWuxingForm() {
		return this.eon$wuxingForm;
	}

	@Override
	public void eon$setWuxingForm(int value) {
		this.eon$wuxingForm = class_3532.method_15340(value, 0, 100);
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeForm(class_2487 nbt, CallbackInfo ci) {
		nbt.method_10569(EON_FORM_KEY, this.eon$wuxingForm);
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readForm(class_2487 nbt, CallbackInfo ci) {
		this.eon$wuxingForm = class_3532.method_15340(nbt.method_10550(EON_FORM_KEY), 0, 100);
	}
}
