package he.player;

import net.minecraft.nbt.NbtCompound;

/**
 * 玩家身上的「鬼相 · 化相」离线残留数据。
 *
 * <p>化相会把目标厉鬼面板的 60% 写进玩家灵异面板。重登 / 死亡时化相本身要清空，
 * 但玩家 NBT 里可能已经把这 60% 存下去了 —— 用一个独立键记下「这次化相加了什么」，
 * 上线时按这份记录把面板减回去，避免重登白嫖 60%。
 *
 * <p>数据只在服务端读写，客户端读不到。
 *
 * @author 长河
 * @license MIT
 */
public interface GuiXiangCarrier {

	/** 鬼相残留数据；没有时返回空 compound。 */
	NbtCompound eon$getGuiXiangData();

	/** 覆盖鬼相残留数据。 */
	void eon$setGuiXiangData(NbtCompound data);

	/**
	 * 鬼相「化相过」厉鬼名册（独立于 {@link #eon$getGuiXiangData()}）。
	 *
	 * <p>名册不会在解除化相 / 重登 / 死亡 / 复活时被清空；没有时返回空 compound。
	 */
	NbtCompound eon$getGuiXiangRoster();

	/** 覆盖鬼相名册数据。 */
	void eon$setGuiXiangRoster(NbtCompound data);
}
