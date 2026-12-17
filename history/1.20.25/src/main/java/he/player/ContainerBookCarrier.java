package he.player;

import net.minecraft.nbt.NbtCompound;

/**
 * 玩家容器册子的 NBT 载体。
 *
 * <p>NBT 里只放最近 128 条坐标，作为「跟着玩家走」的主副本；
 * 世界数据里的册子可以继续长到 512 条，超出 NBT 的部分由世界数据兜底。
 *
 * @author 长河
 * @license MIT
 */
public interface ContainerBookCarrier {

	NbtCompound eon$getContainerBookData();

	void eon$setContainerBookData(NbtCompound data);
}
