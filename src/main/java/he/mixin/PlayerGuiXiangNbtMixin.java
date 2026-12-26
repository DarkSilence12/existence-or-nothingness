package he.mixin;

import he.player.GuiXiangCarrier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「鬼相 · 化相」的离线清理数据挂到玩家 NBT 上。
 *
 * <p>只加一个 {@code eon_guixiang} 子 compound，不碰原版和其它模组的字段。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEntity.class)
public abstract class PlayerGuiXiangNbtMixin implements GuiXiangCarrier {

	@Unique
	private static final String EON_GUIXIANG_KEY = "eon_guixiang";

	@Unique
	private static final String EON_GUIXIANG_ROSTER_KEY = "eon_guixiang_roster";

	@Unique
	private NbtCompound eon$guiXiangData = new NbtCompound();

	@Unique
	private NbtCompound eon$guiXiangRoster = new NbtCompound();

	@Override
	public NbtCompound eon$getGuiXiangData() {
		return this.eon$guiXiangData;
	}

	@Override
	public void eon$setGuiXiangData(NbtCompound data) {
		this.eon$guiXiangData = data == null ? new NbtCompound() : data.copy();
	}

	@Override
	public NbtCompound eon$getGuiXiangRoster() {
		return this.eon$guiXiangRoster;
	}

	@Override
	public void eon$setGuiXiangRoster(NbtCompound data) {
		this.eon$guiXiangRoster = data == null ? new NbtCompound() : data.copy();
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeGuiXiang(NbtCompound nbt, CallbackInfo ci) {
		if (!this.eon$guiXiangData.isEmpty()) {
			nbt.put(EON_GUIXIANG_KEY, this.eon$guiXiangData.copy());
		}
		if (!this.eon$guiXiangRoster.isEmpty()) {
			nbt.put(EON_GUIXIANG_ROSTER_KEY, this.eon$guiXiangRoster.copy());
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readGuiXiang(NbtCompound nbt, CallbackInfo ci) {
		this.eon$guiXiangData = nbt.contains(EON_GUIXIANG_KEY)
				? nbt.getCompound(EON_GUIXIANG_KEY).copy()
				: new NbtCompound();
		this.eon$guiXiangRoster = nbt.contains(EON_GUIXIANG_ROSTER_KEY)
				? nbt.getCompound(EON_GUIXIANG_ROSTER_KEY).copy()
				: new NbtCompound();
	}
}
