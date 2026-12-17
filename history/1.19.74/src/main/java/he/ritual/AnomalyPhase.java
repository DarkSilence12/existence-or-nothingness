package he.ritual;

import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 异类的「四相切换器」（A 方案：四槽保留，同一时刻只有一只当前相出技能）。
 *
 * <h2>为什么不用另做一套技能门</h2>
 * 本模组的按键分发 {@code AddonSkillRouter} 本来就是按<b>主鬼</b>走的：
 * 主鬼是哪只，就只有哪只的技能会响应。所以「当前相」直接复用主鬼槽位，
 * 切换 = 换主鬼，切完 2 秒硬直。
 *
 * <h2>硬直</h2>
 * 切换后 {@link #STUN_MS} 毫秒内所有技能按键都被拦（{@code AddonSkillRouter} 查），
 * 同时挂 2 秒缓慢，手感上就是「换相要定一下神」。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyPhase {

	/** 切换后的硬直。 */
	public static final long STUN_MS = 2000L;

	/** 硬直截止时间；key = 玩家 uuid。 */
	private static final Map<UUID, Long> STUN_UNTIL = new HashMap<>();

	private static final String[] TYPES = {
			ExistenceOrNothingness.WUSHI_GHOST,
			ExistenceOrNothingness.WUWEN_GHOST,
			ExistenceOrNothingness.WUNIAN_GHOST,
			ExistenceOrNothingness.WUXING_GHOST,
			ExistenceOrNothingness.WUWO_GHOST
	};

	/** 切相后「我还没完全进来」的不可选中 tick；key = 玩家 uuid。 */
	private static final Map<UUID, Integer> GHOST_TICKS = new HashMap<>();

	private AnomalyPhase() {
	}

	/** 切相硬直里的那 1 秒不可被选中（见 {@link #switchNext}）。 */
	public static void init() {
		net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register(
				(handler, sender, server) -> {
					// 上线兜底：没在硬直里就别带着无敌进服
					if (handler.player != null
							&& !GHOST_TICKS.containsKey(handler.player.getUuid())) {
						handler.player.setInvulnerable(false);
					}
				});
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (GHOST_TICKS.isEmpty()) {
				return;
			}
			var iterator = GHOST_TICKS.entrySet().iterator();
			while (iterator.hasNext()) {
				Map.Entry<UUID, Integer> entry = iterator.next();
				int left = entry.getValue() - 1;
				ServerPlayerEntity player = server.getPlayerManager().getPlayer(entry.getKey());
				if (left <= 0) {
					iterator.remove();
					if (player != null && !he.ritual.AnomalyRitual.isBusy(player)) {
						player.setInvulnerable(false);
					}
					continue;
				}
				entry.setValue(left);
			}
		});
	}

	public static boolean isStunned(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		Long until = STUN_UNTIL.get(player.getUuid());
		if (until == null) {
			return false;
		}
		if (until <= System.currentTimeMillis()) {
			STUN_UNTIL.remove(player.getUuid());
			return false;
		}
		return true;
	}

	/** 切到下一相。 */
	public static boolean switchNext(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		if (!AnomalyEffects.isAnomaly(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.not"), true);
			return false;
		}
		if (isStunned(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.stun"), true);
			return false;
		}
		List<Integer> slots = ownedPhaseSlots(player);
		if (slots.size() < 2) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.one_phase"), true);
			return false;
		}
		int current = MainGhostManager.getMainGhostSlot(player);
		int index = slots.indexOf(current);
		int next = slots.get((index + 1) % slots.size());
		MainGhostManager.switchMainGhostToSlot(player, next);
		STUN_UNTIL.put(player.getUuid(), System.currentTimeMillis() + STUN_MS);
		// 硬直的前 1 秒「我还没完全进来」：不可被选中
		player.setInvulnerable(true);
		GHOST_TICKS.put(player.getUuid(), 20);
		player.addStatusEffect(new StatusEffectInstance(
				StatusEffects.SLOWNESS, (int) (STUN_MS / 50L), 2, false, false, false));
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.phase",
				MainGhostManager.getMainGhostName(player)), true);
		player.getWorld().playSound(null, player.getX(), player.getY(), player.getZ(),
				SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 1.2f, 0.6f);
		return true;
	}

	/** 当前主鬼在第几相（0..3），不是四无之一返回 -1。 */
	public static int currentPhase(PlayerEntity player) {
		int slot = MainGhostManager.getMainGhostSlot(player);
		List<Integer> slots = ownedPhaseSlots(player);
		int index = slots.indexOf(slot);
		return index < 0 ? -1 : index;
	}

	/** 四只「无」鬼所在的槽位，按槽位顺序。 */
	private static List<Integer> ownedPhaseSlots(PlayerEntity player) {
		List<Integer> result = new ArrayList<>();
		var api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return result;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				String type = api.getGhostTypeInSlot(player, i);
				for (String candidate : TYPES) {
					if (candidate.equals(type)) {
						result.add(i);
						break;
					}
				}
			} catch (Throwable ignored) {
				// 未解锁槽位
			}
		}
		return result;
	}

	/** 下线清场。 */
	public static void forget(UUID player) {
		if (player != null) {
			STUN_UNTIL.remove(player);
		}
	}

	/** 调试用一行。 */
	public static String describe(ServerPlayerEntity player) {
		int phase = currentPhase(player);
		long stun = STUN_UNTIL.getOrDefault(player.getUuid(), 0L) - System.currentTimeMillis();
		return "相=" + (phase < 0 ? "无" : String.valueOf(phase + 1))
				+ " 硬直=" + (stun > 0 ? stun + "ms" : "无");
	}
}
