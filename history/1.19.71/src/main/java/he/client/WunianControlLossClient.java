package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;

import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 无念鬼驾驭副作用的<b>客户端按键失灵</b>。
 *
 * <p>服务端每秒把当前百分比下发到这里（{@code s2c_control}），
 * 百分比越高，越多的输入会被吞掉。只处理「游戏内操作」这一小组键：
 * 前后左右、跳、潜行、疾跑、攻击、使用 —— 背包 / 聊天 / 技能键不碰，
 * 免得连菜单都开不出来。
 *
 * <p>每个键<b>每 tick 只掷一次骰子</b>：同 tick 内 {@code isPressed()} 会被
 * 调用很多次（移动、疾跑判定等），每次都掷会让同一 tick 内前后矛盾，
 * 表现成抖动而不是「手不听使唤」。所以按玩家年龄做 tick 缓存。
 *
 * <p>不影响服务端判定，也不改任何设置项；断线 / 退出立刻清零。
 *
 * @author 长河
 * @license MIT
 */
public final class WunianControlLossClient {

	/** 当前操作失灵百分比（0~45），由服务端下发。 */
	private static volatile int percent;

	/** 每个键本 tick 的骰子结果；KeyBinding 没有覆写 equals，按身份即按对象。 */
	private static final Map<KeyBinding, Roll> ROLLS = new ConcurrentHashMap<>();
	private static final Random RANDOM = new Random();

	private WunianControlLossClient() {
	}

	/** 收到服务端百分比。 */
	public static void setPercent(int value) {
		int clamped = Math.max(0, Math.min(100, value));
		if (clamped != percent) {
			percent = clamped;
			ROLLS.clear();
		}
	}

	/** 当前百分比（调试 / HUD 用）。 */
	public static int percent() {
		return percent;
	}

	/** 断线 / 换世界时清零。 */
	public static void reset() {
		percent = 0;
		ROLLS.clear();
	}

	/**
	 * 这一次读取该键时，是否应该假装「没按」。
	 *
	 * <p>返回 true 只影响本次读值，不改按键本身的按下状态；
	 * 骰子按 tick 缓存，所以同一 tick 内结果一致。
	 */
	public static boolean shouldFail(KeyBinding binding) {
		int p = percent;
		if (p <= 0 || binding == null) {
			return false;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.currentScreen != null || !client.player.isAlive()) {
			return false;
		}
		if (!isGameplayKey(client.options, binding)) {
			return false;
		}
		// 「吃东西」不吃失灵：使用键在手里（或正在吃的东西）是食物时永远放行。
		// 操作失灵是手脚不听使唤，不该让人饿死、也不该把一次进食打断。
		if (binding == client.options.useKey && allowsEating(client)) {
			return false;
		}
		int tick = client.player.age;
		Roll roll = ROLLS.get(binding);
		if (roll == null || roll.tick != tick) {
			roll = new Roll(tick, RANDOM.nextInt(100) < p);
			ROLLS.put(binding, roll);
		}
		return roll.fail;
	}

	/**
	 * 只对这些键生效。
	 *
	 * <p>刻意<b>不包含</b>背包 / 丢弃 / 聊天 / 视角 / 本体的 J V G N ——
	 * 「操作失灵」是手脚不听使唤，不是连技能键都被鬼抢走；
	 * 技能失败由服务端的同一条概率曲线负责。
	 *
	 * <p>也<b>不包含潜行 / 疾跑</b>：这两个是「姿态」键，按 tick 吞会让角色
	 * 一秒内反复站起 / 停下，看起来像卡顿而不是失灵。移动、跳、攻击、使用
	 * 已经足够表达「手不听使唤」。
	 */
	private static boolean isGameplayKey(GameOptions options, KeyBinding binding) {
		return binding == options.forwardKey
				|| binding == options.backKey
				|| binding == options.leftKey
				|| binding == options.rightKey
				|| binding == options.jumpKey
				|| binding == options.attackKey
				|| binding == options.useKey;
	}

	/**
	 * 使用键是否被「吃东西」豁免。
	 *
	 * <p>三种情况都算：正在吃的东西是食物、主手是食物、副手是食物。
	 * 主手拿食物时 {@code useKey} 只会触发进食，不会做别的事，放行没有副作用；
	 * 不豁免的话，饿到没东西吃的时候失灵会直接把进食掐断。
	 *
	 * <p>只豁免食物，<b>不豁免药水 / 方块 / 其他物品</b> —— 丢药水、放方块
	 * 仍然会失灵，那是「手不听使唤」的一部分。
	 */
	private static boolean allowsEating(MinecraftClient client) {
		if (client.player == null) {
			return false;
		}
		if (client.player.isUsingItem() && client.player.getActiveItem().isFood()) {
			return true;
		}
		return client.player.getMainHandStack().isFood()
				|| client.player.getOffHandStack().isFood();
	}

	/** 单个键本 tick 的骰子结果。 */
	private static final class Roll {
		final int tick;
		final boolean fail;

		Roll(int tick, boolean fail) {
			this.tick = tick;
			this.fail = fail;
		}
	}
}
