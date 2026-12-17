package he.mixin;

import he.player.VoidReturnCarrier;
import net.minecraft.class_1657;
import net.minecraft.class_2487;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「虚无放逐的返回点」挂到玩家 NBT 上。
 *
 * <p>正常放逐 8 秒就回来了，不依赖这份数据；它只在崩服 / 强退时兜底：
 * 玩家被留在虚空维度，下次进服读到这个 compound 就送回原坐标。
 *
 * <p>和 {@code PlayerFormNbtMixin} 一样只在读写玩家自定义 NBT 的尾巴上各插一次。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1657.class)
public abstract class PlayerVoidReturnMixin implements VoidReturnCarrier {

	/** NBT 键：eon_wuxing_void。 */
	@Unique
	private static final String EON_VOID_KEY = "eon_wuxing_void";

	@Unique
	private class_2487 eon$voidReturn;

	@Override
	public boolean eon$hasVoidReturn() {
		return this.eon$voidReturn != null && !this.eon$voidReturn.method_33133();
	}

	@Override
	public class_2487 eon$getVoidReturn() {
		return this.eon$voidReturn;
	}

	@Override
	public void eon$setVoidReturn(String worldId, double x, double y, double z, float yaw, float pitch) {
		class_2487 nbt = new class_2487();
		nbt.method_10582("World", worldId);
		nbt.method_10549("X", x);
		nbt.method_10549("Y", y);
		nbt.method_10549("Z", z);
		nbt.method_10548("Yaw", yaw);
		nbt.method_10548("Pitch", pitch);
		this.eon$voidReturn = nbt;
	}

	@Override
	public void eon$clearVoidReturn() {
		this.eon$voidReturn = null;
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeVoidReturn(class_2487 nbt, CallbackInfo ci) {
		if (this.eon$voidReturn != null) {
			nbt.method_10566(EON_VOID_KEY, this.eon$voidReturn.method_10553());
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readVoidReturn(class_2487 nbt, CallbackInfo ci) {
		this.eon$voidReturn = nbt.method_10545(EON_VOID_KEY)
				? nbt.method_10562(EON_VOID_KEY).method_10553()
				: null;
	}
}
