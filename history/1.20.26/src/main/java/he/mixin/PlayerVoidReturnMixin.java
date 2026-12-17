package he.mixin;

import he.player.VoidReturnCarrier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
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
@Mixin(PlayerEntity.class)
public abstract class PlayerVoidReturnMixin implements VoidReturnCarrier {

	/** NBT 键：eon_wuxing_void。 */
	@Unique
	private static final String EON_VOID_KEY = "eon_wuxing_void";

	@Unique
	private NbtCompound eon$voidReturn;

	@Override
	public boolean eon$hasVoidReturn() {
		return this.eon$voidReturn != null && !this.eon$voidReturn.isEmpty();
	}

	@Override
	public NbtCompound eon$getVoidReturn() {
		return this.eon$voidReturn;
	}

	@Override
	public void eon$setVoidReturn(String worldId, double x, double y, double z, float yaw, float pitch) {
		NbtCompound nbt = new NbtCompound();
		nbt.putString("World", worldId);
		nbt.putDouble("X", x);
		nbt.putDouble("Y", y);
		nbt.putDouble("Z", z);
		nbt.putFloat("Yaw", yaw);
		nbt.putFloat("Pitch", pitch);
		this.eon$voidReturn = nbt;
	}

	@Override
	public void eon$clearVoidReturn() {
		this.eon$voidReturn = null;
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeVoidReturn(NbtCompound nbt, CallbackInfo ci) {
		if (this.eon$voidReturn != null) {
			nbt.put(EON_VOID_KEY, this.eon$voidReturn.copy());
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readVoidReturn(NbtCompound nbt, CallbackInfo ci) {
		this.eon$voidReturn = nbt.contains(EON_VOID_KEY)
				? nbt.getCompound(EON_VOID_KEY).copy()
				: null;
	}
}
