package he.effect;

import net.minecraft.class_1291;
import net.minecraft.class_1309;
import net.minecraft.class_4081;

/**
 * 无闻鬼的听力损失效果 —— 被动副作用和鬼域技能「断听」共用这一条 buff。
 *
 * <p>服务端每秒按来源刷新 amplifier，取更高的一条：
 * <ul>
 *   <li>amplifier 0（1 级）：听力基本完好；</li>
 *   <li>amplifier 8（9 级）：只剩一成左右；</li>
 *   <li>amplifier 9（10 级）：完全失聪。</li>
 * </ul>
 * 音量完全由客户端读这个 amplifier 后在
 * {@code SoundSystem#getAdjustedVolume} 上乘系数实现，
 * <b>不修改玩家设置里的主音量</b>，也不影响其它玩家。
 *
 * <p>不产生粒子，纯状态标记；感受期间客户端会临时
 * 忽略这条效果，所以不需要在服务端摘掉它。
 *
 * @author 长河
 * @license MIT
 */
public class WuwenHearingLossEffect extends class_1291 {

	/** 这条效果的最高等级（amplifier 0 .. maxLevel-1）。 */
	private final int maxLevel;

	public WuwenHearingLossEffect(int maxLevel, int color) {
		super(class_4081.field_18272, color);
		this.maxLevel = Math.max(1, maxLevel);
	}

	public int getMaxLevel() {
		return maxLevel;
	}

	@Override
	public boolean method_5552(int duration, int amplifier) {
		return false;
	}

	@Override
	public void method_5572(class_1309 entity, int amplifier) {
		// 故意留空：画面 / 音量全部交给客户端，服务端零额外开销
	}
}
