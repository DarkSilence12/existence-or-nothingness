package he.player;

/**
 * 玩家身上的「无形鬼 · 身形消失度」载体。
 *
 * <p>由 {@code he.mixin.PlayerFormNbtMixin} 给 {@code PlayerEntity} 实现，
 * 并随玩家 NBT 一起存盘（换存档 / 重登不会把副作用洗掉）。
 *
 * <p>0 = 身形完整，100 = 身形彻底消失。
 *
 * @author 长河
 * @license MIT
 */
public interface FormCarrier {

	/** 当前消失度（0~100）。 */
	int eon$getWuxingForm();

	/** 设置消失度（调用方负责夹取范围）。 */
	void eon$setWuxingForm(int value);
}
