package he.skill;

/**
 * 「这次施法是否不看鬼域」的开关。
 *
 * <h2>为什么需要它</h2>
 * 无念鬼的断念 / 沉寂、无视鬼的失明、无闻鬼的断听都是<b>鬼域技能</b>，
 * 各自的控制器里都有一句 {@code requireDomain(player)}（没有鬼域就静默返回）。
 * 但无我鬼的代打必须能在<b>没有鬼域</b>的情况下借用这些能力 ——
 * 无我鬼自己没有域，代打时往往也不会先张一个域。
 *
 * <p>所以代打借技的地方用 {@link #withoutDomain(Runnable)} 包一层，
 * 三个控制器的 {@code requireDomain} 都会先问这里。
 *
 * <p><b>只在服务端线程用</b>：状态是普通静态字段，没有跨线程语义，
 * 也不做 try/finally 之外的兜底（借技过程本身全同步）。
 *
 * @author 长河
 * @license MIT
 */
public final class SkillCast {

	private static boolean domainFree;
	private static boolean noRevival;

	private SkillCast() {
	}

	/** 当前这次施法是否豁免鬼域判定。 */
	public static boolean domainFree() {
		return domainFree;
	}

	/** 当前这次施法是否不涨复苏值（代打借技用）。 */
	public static boolean noRevival() {
		return noRevival;
	}

	/** 在这一段施法里把「必须开鬼域」这条判定关掉，结束后恢复原状。 */
	public static void withoutDomain(Runnable cast) {
		boolean previous = domainFree;
		domainFree = true;
		try {
			cast.run();
		} finally {
			domainFree = previous;
		}
	}

	/**
	 * 代打借技：既不看鬼域、也不涨复苏值。
	 *
	 * <p>不涨复苏是有意的 —— 借技是鬼自己出手，玩家没有做选择；
	 * 要是每次都往无念的复苏 / 无形的消失度上叠，代打反而会把自己越打越残。
	 */
	public static void autoCast(Runnable cast) {
		boolean previousDomain = domainFree;
		boolean previousRevival = noRevival;
		domainFree = true;
		noRevival = true;
		try {
			cast.run();
		} finally {
			domainFree = previousDomain;
			noRevival = previousRevival;
		}
	}
}
