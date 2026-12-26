package he.compat;

/**
 * guiyu 客户端域形状 / 开域条件的探测入口（原反射链路已下线，仅保留缓存复位）。
 *
 * <p>原 {@code DomainShapeStore / RedGhostDomainRenderHandler / DomainMeshRenderer}
 * 的形状与开域动画判定已不再使用；当前仅保留断线 / 换存档时的静态缓存清理入口，
 * 供 {@link he.client.domain.DomainRender} 复位时调用。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiyuDomainRenderProbe {

	/**
	 * 随身域归属的判定原因（最小保留：仅失败态）。
	 */
	public enum Reason {
		/** 反射桥对不上（版本不匹配 / 类缺失）。 */
		PROBE_FAILED
	}

	private static String cachedOwner;
	private static long cachedAt = -1L;
	private static Reason cachedReason = Reason.PROBE_FAILED;

	private GuiyuDomainRenderProbe() {
	}

	/** 断线 / 换存档时把缓存清掉（静态字段，否则会把上一档的判定带进新档）。 */
	public static void reset() {
		cachedOwner = null;
		cachedAt = -1L;
		cachedReason = Reason.PROBE_FAILED;
	}
}
