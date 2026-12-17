package he.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.util.Identifier;

/**
 * 异类的「灵异层的耳朵」——客户端按音源分层。
 *
 * <h2>规则</h2>
 * 异类身上有两条听觉事实同时存在：
 * <ul>
 *   <li>永久 8 级失聪（{@link WuwenHearingClient} 把整体音量压到 20%）；</li>
 *   <li>「灵异层的耳朵」：普通声音被压得更狠，鬼的声音反而清晰。</li>
 * </ul>
 * 所以这里返回的是<b>按音源再乘一次</b>的系数：
 * <ul>
 *   <li>鬼 / 棺材 / 铃 / 魂类的音源 → ×5（把 20% 抬回 100%）；</li>
 *   <li>其他一切（脚步、雨、动物、村民、音乐盒…）→ ×0.4，压到几乎听不见。</li>
 * </ul>
 *
 * <p>只对异类生效；普通玩家 / 无闻鬼驾驭的玩家返回 1.0，完全不改行为。
 * 仪式铃声在 {@link WuwenHearingClient#isHearingExempt} 里单独豁免，连这条都不吃。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyHearingClient {

	/** 鬼类音源：把 8 级失聪压掉的音量抬回来。 */
	private static final float GHOST_BOOST = 5.0f;

	/** 普通音源：在 8 级失聪的基础上再压低。 */
	private static final float MUNDANE_DAMP = 0.4f;

	/** 判定为「鬼的声音」的音源 id 片段。 */
	private static final String[] GHOST_HINTS = {
			"ghost", "coffin", "soul", "bell", "ritual_bell",
			"whisper", "eerie", "spirit", "haunt", "evoker"
	};

	private AnomalyHearingClient() {
	}

	/** 客户端线程每 tick 预算一次，声音线程只读这一个 boolean。 */
	private static volatile boolean anomaly;

	/** 由客户端 tick 调用：不要在声音线程里碰 client.player。 */
	public static void tick(MinecraftClient client) {
		anomaly = client != null && client.player != null
				&& AnomalyClientState.isAnomaly();
	}

	public static boolean isAnomaly() {
		return anomaly;
	}

	/** 按音源给异类的额外系数；非异类恒为 1.0。 */
	public static float factorFor(SoundInstance instance) {
		if (instance == null || !isAnomaly()) {
			return 1.0f;
		}
		return isGhostSound(instance) ? GHOST_BOOST : MUNDANE_DAMP;
	}

	/** 这个音源算不算「灵的层」的声音。 */
	public static boolean isGhostSound(SoundInstance instance) {
		try {
			Identifier id = instance.getId();
			if (id == null) {
				return false;
			}
			String namespace = id.getNamespace();
			String path = id.getPath().toLowerCase(java.util.Locale.ROOT);
			for (String hint : GHOST_HINTS) {
				if (path.contains(hint)) {
					return true;
				}
			}
			// 本体 / 本模组自己的音效默认都算灵异层（它们的命名没有统一前缀）
			return "smfs".equals(namespace)
					|| he.ExistenceOrNothingness.MOD_ID.equals(namespace);
		} catch (Throwable t) {
			return false;
		}
	}
}
