package he.player;

/**
 * 玩家身上的「异类」标签载体。
 *
 * <p>由 {@code he.mixin.AnomalyNbtMixin} 给 {@code PlayerEntity} 实现，
 * 并随玩家 NBT 一起存盘：标签在就是异类（黑白视觉 + 异类感官），
 * 标签不在就是普通玩家。
 *
 * <p>以前这一步靠一条常驻 {@code anomaly_vision} 状态效果，
 * 但效果会被「回归巅峰」的快照还原、被其它系统清 buff、被持续时间处理掉，
 * 于是视觉会莫名其妙消失。改成 NBT 标签后不再受效果系统影响。
 *
 * @author 长河
 * @license MIT
 */
public interface AnomalyCarrier {

	/** 玩家身上有没有异类标签。 */
	boolean eon$hasAnomalyTag();

	/** 设置异类标签。 */
	void eon$setAnomalyTag(boolean value);
}
