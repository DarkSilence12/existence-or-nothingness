package he.mixin;

import he.player.AnomalyCarrier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「异类」标签挂到玩家 NBT 上（键 {@code eon_anomaly}）。
 *
 * <p>只动自定义 NBT 的尾巴，不碰任何原版字段；换存档 / 重登 / 死亡 / 回归巅峰
 * 都不会把标签弄丢（{@code BellSnapshot} 的全量还原也把它列进了「保持当前值」）。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEntity.class)
public abstract class AnomalyNbtMixin implements AnomalyCarrier {

	/** NBT 键：eon_anomaly。 */
	@Unique
	private static final String EON_ANOMALY_KEY = "eon_anomaly";

	@Unique
	private boolean eon$anomalyTag;

	@Override
	public boolean eon$hasAnomalyTag() {
		return this.eon$anomalyTag;
	}

	@Override
	public void eon$setAnomalyTag(boolean value) {
		this.eon$anomalyTag = value;
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeAnomaly(NbtCompound nbt, CallbackInfo ci) {
		if (this.eon$anomalyTag) {
			nbt.putByte(EON_ANOMALY_KEY, (byte) 1);
		} else {
			nbt.remove(EON_ANOMALY_KEY);
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readAnomaly(NbtCompound nbt, CallbackInfo ci) {
		this.eon$anomalyTag = nbt.getBoolean(EON_ANOMALY_KEY);
	}
}
