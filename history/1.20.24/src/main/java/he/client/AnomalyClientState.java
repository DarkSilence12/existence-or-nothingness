package he.client;

/**
 * 客户端镜像：服务端发来的「异类」标签状态。
 *
 * <p>只由 {@code s2c_anomaly} 写入，{@link he.client.WushiGrayscale} 和
 * {@link he.client.AnomalyHearingClient} 读它决定要不要黑白视觉 / 灵异层耳朵。
 * 服务端每秒同步一次，断线时清空。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyClientState {

	private static volatile boolean anomaly;

	private AnomalyClientState() {
	}

	public static boolean isAnomaly() {
		return anomaly;
	}

	public static void set(boolean value) {
		anomaly = value;
	}

	public static void reset() {
		anomaly = false;
	}
}
