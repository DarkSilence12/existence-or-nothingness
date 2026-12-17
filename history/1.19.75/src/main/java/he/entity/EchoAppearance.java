package he.entity;

import java.util.UUID;

/**
 * 「残影外观」：玩家模型 + 目标 UUID / 名字。
 *
 * <p>{@link EchoEntity}（死档点虚影、意识残响）和
 * {@link WuwoEchoEntity}（无我之境拦路残影）都实现它，
 * 这样 {@code EchoRenderer} 一套皮肤查找就能同时服务两种实体。
 *
 * @author 长河
 * @license MIT
 */
public interface EchoAppearance {

	/** 残影复刻的那个人；没有就返回 {@code null}，渲染器用默认皮肤。 */
	UUID getTargetUuid();

	/** 残影复刻的那个人的名字。 */
	String getTargetName();
}
