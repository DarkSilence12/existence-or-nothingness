package he.registry;

import he.ExistenceOrNothingness;
import net.minecraft.class_2378;
import net.minecraft.class_2960;
import net.minecraft.class_3414;
import net.minecraft.class_7923;

/**
 * 本模组自己注册的声音。
 *
 * <h2>为什么仪式铃声要单独注册</h2>
 * 无闻鬼 / 异类的听力衰减是在客户端按「音源音量」乘系数的，原版
 * {@code minecraft:block.bell.resonate} 会被一起压到几乎听不见。
 * 自己注册一个音源后，就可以在 {@code SoundVolumeMixin} 里按 id 豁免：
 * <b>仪式那五声铃永远按原音量播</b>，耳朵被抹到 10 级也听得见。
 *
 * <p>音频文件：{@code assets/existence_or_nothingness/sounds/ritual_bell.ogg}，
 * 在 {@code sounds.json} 里注册成 {@code ritual_bell}。
 *
 * @author 长河
 * @license MIT
 */
public final class ModSounds {

	/** 仪式铃（四声 + 玩家自己摇的第五声）。 */
	public static final class_3414 RITUAL_BELL = register("ritual_bell");

	private ModSounds() {
	}

	/** 由主初始化器调用一次，触发类加载与注册。 */
	public static void init() {
		ExistenceOrNothingness.LOGGER.info("[{}] 音效注册完成：ritual_bell",
				ExistenceOrNothingness.MOD_ID);
	}

	private static class_3414 register(String name) {
		class_2960 id = new class_2960(ExistenceOrNothingness.MOD_ID, name);
		return class_2378.method_10230(class_7923.field_41172, id, class_3414.method_47908(id));
	}
}
