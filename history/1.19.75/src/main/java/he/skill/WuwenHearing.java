package he.skill;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 「能不能听见声音」的服务端判定。
 *
 * <h2>为什么需要客户端上报</h2>
 * 主音量是客户端 {@code options.txt} 里的私有选项，服务端读不到。
 * 所以客户端每秒把「主音量是否为 0」用一个字节的包发上来，
 * 服务端按 UUID 记在内存里；无闻鬼的 AI / 玩家 J 袭击都查这张表。
 *
 * <h2>判定顺序（统一走 {@link SenseState#hasHearing}）</h2>
 * <ol>
 *   <li>听力损失 10 级（{@code wuwen_deafness} amplifier 9）→ 听不见；</li>
 *   <li>本体失聪药水效果 {@code smfs:deafness} → 听不见；</li>
 *   <li>玩家主音量为 0（客户端上报）→ 听不见；</li>
 *   <li>1~9 级损失仍然算「听得见」，只是音量变小。</li>
 * </ol>
 *
 * <p>驾驭者驱动无闻鬼的判定单独走 {@link #isDeaf}：只看失聪药水 / 主音量 0，
 * 不看自身被动的听力损失，否则十级驾驭者会连 J 都按不出来。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwenHearing {

	/** 主音量为 0 的玩家（只在当前服务器进程内有效）。 */
	private static final Set<UUID> SOUND_OFF = new HashSet<>();

	private WuwenHearing() {
	}

	// ------------------------------------------------------------------
	// 注册 / 清理
	// ------------------------------------------------------------------

	public static void init() {
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				forget(handler.player.getUuid());
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> clear());
	}

	// ------------------------------------------------------------------
	// 客户端上报
	// ------------------------------------------------------------------

	/** 客户端主音量是否为 0（true = 静音）。 */
	public static void setSoundOff(ServerPlayerEntity player, boolean off) {
		if (player == null) {
			return;
		}
		boolean changed;
		if (off) {
			changed = SOUND_OFF.add(player.getUuid());
		} else {
			changed = SOUND_OFF.remove(player.getUuid());
		}
		if (changed) {
			ExistenceOrNothingness.LOGGER.info("[{}] {} 主音量{}，无闻鬼袭击判定已更新",
					ExistenceOrNothingness.MOD_ID,
					player.getName().getString(),
					off ? "为 0" : "已恢复");
		}
	}

	public static boolean isSoundOff(PlayerEntity player) {
		return player != null && SOUND_OFF.contains(player.getUuid());
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			SOUND_OFF.remove(uuid);
		}
	}

	public static void clear() {
		SOUND_OFF.clear();
	}

	// ------------------------------------------------------------------
	// 听觉判定
	// ------------------------------------------------------------------

	/** 该生物现在能不能听见声音。 */
	public static boolean canHear(LivingEntity entity) {
		return SenseState.hasHearing(entity);
	}

	/**
	 * 驾驭者是否已经「失聪到无法驱动无闻鬼」。
	 *
	 * <p>只看本体失聪药水 / 主音量 0，<b>不看自身被动的听力损失</b>：
	 * 否则十级无闻鬼驾驭者会连 J 都按不出来，等于把十级技能废掉。
	 * 目标判定仍然走 {@link #canHear}，被动 10 级的目标算听不见。
	 */
	public static boolean isDeaf(PlayerEntity player) {
		if (player == null) {
			return true;
		}
		return player.hasStatusEffect(com.xie.smfs.registry.ModEffects.DEAFNESS)
				|| isSoundOff(player);
	}
}
