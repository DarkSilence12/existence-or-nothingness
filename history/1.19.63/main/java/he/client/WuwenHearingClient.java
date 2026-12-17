package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import he.skill.SenseState;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.Identifier;

/**
 * 无闻鬼的客户端听力状态。
 *
 * <h2>两个方向</h2>
 * <ul>
 *   <li><b>本地衰减</b>：读玩家身上的 {@code wuwen_deafness} amplifier，
 *       算出音量系数，由 {@code SoundVolumeMixin} 乘在
 *       {@code SoundSystem#getAdjustedVolume} 的返回值上。
 *       <b>不修改 options.txt 里的主音量</b>，只影响本客户端。</li>
 *   <li><b>上报服务端</b>：每秒把「主音量是否为 0」发给服务端，
 *       让无闻鬼的 AI / 玩家袭击能判断目标听不听得见。</li>
 * </ul>
 *
 * <h2>曲线</h2>
 * 1 级约 90% 音量，每升一级少 10%，10 级正好 0（完全无声）。
 * 被动副作用和「断听」技能共用同一条效果，取更高等级；
 * 感受期间强制 100%，所以十级 / 断听状态下也能短暂听见。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwenHearingClient {

	/** 感受剩余 tick。 */
	private static int perceptionTicks;

	/** 客户端 tick 计数，用于每秒上报一次。 */
	private static int tickCounter;

	/** 上次上报的主音量状态，仅用于日志去重（包仍然每秒发）。 */
	private static Boolean lastMuted;

	/**
	 * 十级的「静音底值」。
	 *
	 * <p>不直接用 0.0：{@code SoundSystem#play} 看到音量正好为 0 会直接跳过声音，
	 * 已经播放的环境音 / 音乐也会被停掉。留 0.01% 的底值可以让声音源继续存在，
	 * 感受恢复听力时能立刻接上原来的环境音，同时人耳听不到这个音量。
	 */
	private static final float MIN_FACTOR = 0.0001F;

	/** 本体八音盒音乐的 SoundInstance 类名（运行期字符串比对，避免编译依赖）。 */
	private static final String MUSIC_BOX_INSTANCE =
			"com.xie.smfs.client.sound.MusicBoxCurseSoundInstance";

	/**
	 * 八音盒音乐的音源 id 片段。
	 *
	 * <p>本体的 {@code assets/smfs/sounds.json} 里注册为
	 * {@code background.eerie_music_box}，对应音源 id 的 path 就是
	 * {@code background.eerie_music_box}。
	 */
	private static final String MUSIC_BOX_SOUND_PATH = "eerie_music_box";

	/** 当前音量系数，由客户端线程每 tick 更新一次；声音线程可能读，故 volatile。 */
	private static volatile float currentFactor = 1.0F;

	/** 调试探针：只在等级 / 系数变化时打一行日志（-Deon.senseProbe）。 */
	private static int probeLastLevel = -1;

	private WuwenHearingClient() {
	}

	// ------------------------------------------------------------------
	// 音量计算（SoundVolumeMixin 调用）
	// ------------------------------------------------------------------

	/**
	 * 当前应该乘在游戏音量上的系数（1.0 = 正常，0.0 = 完全无声）。
	 *
	 * <p>这个方法在声音线程 / 客户端线程频繁调用，<b>不要在里面打日志</b>。
	 */
	public static float factor() {
		// 每 tick 由客户端线程算好，这里只读一个 float：
		// 声音更新可能发生在渲染 / 声音线程，避免在这里访问 player。
		return currentFactor;
	}

	/**
	 * 这个音源是不是<b>豁免全部听力衰减</b>的声音。
	 *
	 * <p>两类：
	 * <ul>
	 *   <li>本体的八音盒音乐（剧情锚点音）；</li>
	 *   <li>本模组的仪式铃 {@code existence_or_nothingness:ritual_bell} ——
	 *       仪式最后阶段听力被抹到 10 级、异类平时也永久 8 级，
	 *       那五声铃必须始终听得见，否则仪式没法进行。</li>
	 * </ul>
	 */
	public static boolean isHearingExempt(SoundInstance instance) {
		return isMusicBoxSound(instance) || isRitualBell(instance);
	}

	/** 是不是仪式铃的音源。 */
	private static boolean isRitualBell(SoundInstance instance) {
		if (instance == null) {
			return false;
		}
		try {
			Identifier id = instance.getId();
			return id != null && he.ExistenceOrNothingness.MOD_ID.equals(id.getNamespace())
					&& id.getPath().contains("ritual_bell");
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * 这个音源是不是本体八音盒的音乐。
	 *
	 * <p>无闻鬼的听力衰减会把整体音量压下去，但八音盒是剧情锚点音，
	 * 必须始终听得见，所以单独放行。
	 *
	 * <p>判断用「音源类名 + 音源 id」双条件，都不依赖编译期依赖：
	 * 本体没装、或改了实现时，只是退化成不放行，不会报错。
	 */
	public static boolean isMusicBoxSound(SoundInstance instance) {
		if (instance == null) {
			return false;
		}
		try {
			if (MUSIC_BOX_INSTANCE.equals(instance.getClass().getName())) {
				return true;
			}
			Identifier id = instance.getId();
			return id != null && id.getPath().contains(MUSIC_BOX_SOUND_PATH);
		} catch (Throwable t) {
			return false;
		}
	}

	/** 客户端线程每 tick 重算一次目标系数。 */
	private static float computeFactor(MinecraftClient client) {		if (client == null || client.player == null) {
			return 1.0F;
		}
		// 感受：短暂恢复听力（十级也有效）
		if (perceptionTicks > 0) {
			return 1.0F;
		}
		// 被动损失和「断听」技能共用同一条效果，这里只读最终等级
		int level = SenseState.hearingLevel(client.player);
		float factor = 1.0F - level / (float) SenseState.MAX_LEVEL;
		// 十级留 0.01% 底值，避免声音源被销毁；实际听感是完全无声
		return Math.max(MIN_FACTOR, Math.min(1.0F, factor));
	}

	// ------------------------------------------------------------------
	// 感受状态
	// ------------------------------------------------------------------

	public static boolean isPerceptionActive() {
		return perceptionTicks > 0;
	}

	public static int perceptionTicks() {
		return perceptionTicks;
	}

	/** 服务端下发感受时长。 */
	public static void applyPerception(int ticks) {
		if (ticks > 0) {
			perceptionTicks = Math.max(perceptionTicks, ticks);
		}
	}

	/** 服务端要求立即结束感受。 */
	public static void stopPerception() {
		perceptionTicks = 0;
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	public static void clientTick(MinecraftClient client) {
		if (perceptionTicks > 0) {
			perceptionTicks--;
		}
		currentFactor = computeFactor(client);
		probeFactor(client);
		tickCounter++;
		if (tickCounter % 20 != 0) {
			return;
		}
		if (client != null && client.player != null) {
			sendHearingState(client);
		}
	}

	/**
	 * 调试探针：客户端实际读到的听力等级与音量系数。
	 *
	 * <p>只在 {@code -Deon.senseProbe=true} 且等级变化时打一行，
	 * 用来区分「服务端没写 buff」和「客户端没渲染」。
	 */
	private static void probeFactor(MinecraftClient client) {
		if (!Boolean.getBoolean("eon.senseProbe") || client == null || client.player == null) {
			return;
		}
		int level = SenseState.hearingLevel(client.player);
		if (level == probeLastLevel) {
			return;
		}
		probeLastLevel = level;
		ExistenceOrNothingness.LOGGER.info("[EON-PROBE] 客户端听力等级 -> {}（音量系数 {}）",
				level, String.format("%.3f", currentFactor));
	}

	/** 进入世界时立刻上报一次，避免服务端在头一秒按「听得见」处理。 */
	public static void onJoin(MinecraftClient client) {
		perceptionTicks = 0;
		tickCounter = 0;
		lastMuted = null;
		// 进世界时立刻按当前效果算一次，避免第一 tick 用满音量
		currentFactor = computeFactor(client);
		if (client != null && client.player != null) {
			sendHearingState(client);
		}
	}

	/** 退出世界时清理。 */
	public static void reset() {
		perceptionTicks = 0;
		tickCounter = 0;
		lastMuted = null;
		currentFactor = 1.0F;
	}

	// ------------------------------------------------------------------
	// 上报
	// ------------------------------------------------------------------

	private static void sendHearingState(MinecraftClient client) {
		if (client == null || client.player == null || client.options == null) {
			return;
		}
		try {
			if (!ClientPlayNetworking.canSend(ModNetworking.C2S_HEARING)) {
				return;
			}
			boolean muted = client.options.getSoundVolume(SoundCategory.MASTER) <= 0.0001F;
			if (lastMuted == null || lastMuted != muted) {
				lastMuted = muted;
				ExistenceOrNothingness.LOGGER.info("[EON] 主音量{}，已上报服务端",
						muted ? "为 0" : "正常");
			}
			PacketByteBuf buf = PacketByteBufs.create();
			buf.writeBoolean(muted);
			ClientPlayNetworking.send(ModNetworking.C2S_HEARING, buf);
		} catch (Throwable t) {
			// 连接切换 / 单人暂停等边缘时刻，静默跳过，下一 tick 再试
		}
	}
}
