package he.player;

import net.minecraft.nbt.NbtCompound;

/**
 * 玩家身上的「存在异类」独立数据载体。
 *
 * <p>与虚无异类的 {@link AnomalyCarrier} 分开：存在线不复用
 * {@code eon_anomaly}，也不会继承虚无线的视觉、仪式或鬼槽规则。
 *
 * @author 长河
 * @license MIT
 */
public interface ExistenceAnomalyCarrier {

	/** 存在异类数据；未写入任何占位数据时返回空 compound。 */
	NbtCompound eon$getExistenceAnomalyData();

	/** 覆盖存在异类数据；传入空值等价于清空。 */
	void eon$setExistenceAnomalyData(NbtCompound data);
}
