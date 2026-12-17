package he.client;

/**
 * 客户端鬼母面板状态。
 *
 * <p>服务端每秒只在变化时同步一次；客户端只拿来做面板显示替换，
 * 不做任何技能判定。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuClientState {

	public static boolean main;
	public static boolean awakened;

	private GuimuClientState() {
	}

	public static void apply(boolean main, boolean awakened) {
		GuimuClientState.main = main;
		GuimuClientState.awakened = awakened;
	}

	public static void reset() {
		main = false;
		awakened = false;
	}
}