package he.mixin;

import he.player.ExistenceAnomalyCarrier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「存在异类」的独立状态挂到玩家 NBT 上。
 *
 * <p>只新增 {@code eon_existence_anomaly} 子 compound，不读写虚无异类的
 * {@code eon_anomaly}。现有的 {@code AnomalyGhostRestore} 会按 {@code eon_}
 * 前缀搬运它，因此重生和跨维度重建玩家时无需再注册一套复制逻辑。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEntity.class)
public abstract class PlayerExistenceAnomalyNbtMixin implements ExistenceAnomalyCarrier {

	@Unique
	private static final String EON_EXISTENCE_ANOMALY_KEY = "eon_existence_anomaly";

	@Unique
	private NbtCompound eon$existenceAnomalyData = new NbtCompound();

	@Override
	public NbtCompound eon$getExistenceAnomalyData() {
		return this.eon$existenceAnomalyData;
	}

	@Override
	public void eon$setExistenceAnomalyData(NbtCompound data) {
		this.eon$existenceAnomalyData = data == null ? new NbtCompound() : data.copy();
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeExistenceAnomaly(NbtCompound nbt, CallbackInfo ci) {
		if (this.eon$existenceAnomalyData.isEmpty()) {
			nbt.remove(EON_EXISTENCE_ANOMALY_KEY);
		} else {
			nbt.put(EON_EXISTENCE_ANOMALY_KEY, this.eon$existenceAnomalyData.copy());
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readExistenceAnomaly(NbtCompound nbt, CallbackInfo ci) {
		this.eon$existenceAnomalyData = nbt.contains(EON_EXISTENCE_ANOMALY_KEY)
				? nbt.getCompound(EON_EXISTENCE_ANOMALY_KEY).copy()
				: new NbtCompound();
	}
}
