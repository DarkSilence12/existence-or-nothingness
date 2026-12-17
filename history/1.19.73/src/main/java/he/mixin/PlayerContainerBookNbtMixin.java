package he.mixin;

import he.player.ContainerBookCarrier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「摸过的容器」最近 128 条挂到玩家 NBT 上。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEntity.class)
public abstract class PlayerContainerBookNbtMixin implements ContainerBookCarrier {

	@Unique
	private static final String EON_CONTAINER_BOOK_KEY = "eon_container_book";

	@Unique
	private NbtCompound eon$containerBookData = new NbtCompound();

	@Override
	public NbtCompound eon$getContainerBookData() {
		return this.eon$containerBookData;
	}

	@Override
	public void eon$setContainerBookData(NbtCompound data) {
		this.eon$containerBookData = data == null ? new NbtCompound() : data.copy();
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeContainerBook(NbtCompound nbt, CallbackInfo ci) {
		if (this.eon$containerBookData.isEmpty()) {
			nbt.remove(EON_CONTAINER_BOOK_KEY);
		} else {
			nbt.put(EON_CONTAINER_BOOK_KEY, this.eon$containerBookData.copy());
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readContainerBook(NbtCompound nbt, CallbackInfo ci) {
		this.eon$containerBookData = nbt.contains(EON_CONTAINER_BOOK_KEY)
				? nbt.getCompound(EON_CONTAINER_BOOK_KEY).copy()
				: new NbtCompound();
	}
}
