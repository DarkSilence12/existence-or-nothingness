package he.player;

import net.minecraft.nbt.NbtCompound;

/**
 * 玩家身上的「虚无放逐返回点」载体。
 *
 * <p>由 {@code he.mixin.PlayerVoidReturnMixin} 实现，随玩家 NBT 存盘。
 * 只有被无形鬼放逐进黑暗维度时才有值；正常回来后立刻清空。
 *
 * <p>存盘是为了兜底：放逐只有 8 秒，但万一在这 8 秒里崩服 / 强退，
 * 玩家会被留在虚空维度。下次进服时 {@code WuxingBanish#onJoin} 会读这份数据，
 * 把人送回原来的世界和坐标。
 *
 * @author 长河
 * @license MIT
 */
public interface VoidReturnCarrier {

	/** 是否还留着返回点。 */
	boolean eon$hasVoidReturn();

	/** 原始 NBT（只读；没有时返回 {@code null}）。 */
	NbtCompound eon$getVoidReturn();

	/** 记录返回点。 */
	void eon$setVoidReturn(String worldId, double x, double y, double z, float yaw, float pitch);

	/** 清空返回点。 */
	void eon$clearVoidReturn();
}
