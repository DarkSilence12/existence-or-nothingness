package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * 鬼母 V「记忆抹除」对玩家留下的「随机一只鬼的一个技能被封」。
 *
 * <p>设计口径（v1.7 §五）：从目标所有鬼槽里随机选一只鬼，再随机选 V / G / N / J
 * 其中一个，封印 {@value #LOCK_DURATION_SECONDS} 秒。封到的是<b>那只鬼</b>的技能，
 * 目标切到别的鬼用同名键位不受影响 —— 「封到副鬼、目标不用那只鬼，就当作没封中」。
 *
 * <p>判定放在两个入口：
 * <ul>
 *   <li>{@link AddonSkillRouter}：本模组自己的技能包；</li>
 *   <li>{@code GhostSkillSealMixin}：本体鬼的 J/V/G/N 静态入口。</li>
 * </ul>
 *
 * <p>计时统一用<b>服务端 tick</b>（{@code MinecraftServer#getTicks()}）：它跨维度单调递增，
 * 不会像世界时间那样在主世界 / 下界之间跳变；只有拿不到服务端实例时才退回世界时间。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuSkillLock {

	/** 技能序号：1=V、2=G、3=N、4=J。 */
	public static final int SKILL_V = 1;
	public static final int SKILL_G = 2;
	public static final int SKILL_N = 3;
	public static final int SKILL_J = 4;

	/** 封印时长（秒）：设计 §五「持续 10 秒」。 */
	public static final int LOCK_DURATION_SECONDS = 10;

	/** 每秒 tick 数，用于把秒换成 tick。 */
	private static final int TICKS_PER_SECOND = 20;

	/** 目标身上用来挑鬼的鬼槽数量上限（本体驾驭物 10 槽）。 */
	private static final int SLOT_SCAN_LIMIT = 10;

	/** 技能序号取值范围：1..4。 */
	private static final int SKILL_MIN = SKILL_V;
	private static final int SKILL_MAX = SKILL_J;

	private static final Random RANDOM = new Random();
	private static final Map<UUID, Lock> LOCKS = new HashMap<>();

	private GuimuSkillLock() {
	}

	/**
	 * 一条封印记录。
	 *
	 * @param skill     被封的技能序号（1=V、2=G、3=N、4=J）
	 * @param ghostType 被封的是哪只鬼的技能；空串表示「没挑到鬼」时退化成任意鬼
	 * @param until     到期时刻（服务端 tick）
	 */
	private record Lock(int skill, String ghostType, long until) {
	}

	/**
	 * 随机封目标「某一只鬼的某一个技能」。
	 *
	 * @return 被封的技能序号；0 表示没封（目标没驾驭任何鬼）
	 */
	public static int lockRandom(PlayerEntity target, int durationTicks) {
		if (target == null || durationTicks <= 0) {
			return 0;
		}
		String ghostType = pickRandomGhostType(target);
		int skill = SKILL_MIN + RANDOM.nextInt(SKILL_MAX - SKILL_MIN + 1);
		long until = now(target) + durationTicks;
		LOCKS.put(target.getUuid(), new Lock(skill, ghostType == null ? "" : ghostType, until));
		ExistenceOrNothingness.LOGGER.debug("[{}] 记忆抹除：封住 {} 的 {} 技能 {}（{} tick）",
				ExistenceOrNothingness.MOD_ID, target.getName().getString(),
				ghostType == null ? "(任意鬼)" : ghostType, skill, durationTicks);
		return skill;
	}

	/** 按设计时长封一次。 */
	public static int lockRandom(PlayerEntity target) {
		return lockRandom(target, LOCK_DURATION_SECONDS * TICKS_PER_SECOND);
	}

	/**
	 * 目标身上是否有可封的鬼技能。
	 *
	 * <p>没有任何驾驭物时 V 不该生效、也不该吃冷却。
	 */
	public static boolean hasTamedGhost(PlayerEntity target) {
		return target != null && pickRandomGhostType(target) != null;
	}

	/** 技能序号的短标签（用于聊天栏回执）。 */
	public static String skillLabel(int skill) {
		return skillName(skill);
	}

	/**
	 * 指定技能此刻是否正被封着。
	 *
	 * <p>只有「这次按键派发的鬼」和记录里的鬼一致才算封中；目标切到别的鬼时，
	 * 同名键位照常可用。
	 */
	public static boolean isLocked(PlayerEntity player, int skill) {
		Lock lock = liveLock(player);
		if (lock == null || lock.skill() != skill) {
			return false;
		}
		if (lock.ghostType().isEmpty()) {
			return true;
		}
		return lock.ghostType().equals(currentGhostType(player));
	}

	/** 当前被封的技能序号；没封返回 0。 */
	public static int lockedSkill(PlayerEntity player) {
		Lock lock = liveLock(player);
		return lock == null ? 0 : lock.skill();
	}

	/** 当前被封的鬼类型；没封返回空串。 */
	public static String lockedGhostType(PlayerEntity player) {
		Lock lock = liveLock(player);
		return lock == null ? "" : lock.ghostType();
	}

	/**
	 * 取一条仍在有效期内的记录，顺带清掉过期项。
	 *
	 * @return 没有有效记录时返回 {@code null}
	 */
	private static Lock liveLock(PlayerEntity player) {
		if (player == null) {
			return null;
		}
		Lock lock = LOCKS.get(player.getUuid());
		if (lock == null) {
			return null;
		}
		if (now(player) >= lock.until()) {
			LOCKS.remove(player.getUuid());
			return null;
		}
		return lock;
	}

	/**
	 * 把技能包 action 翻译成技能序号。
	 *
	 * @return 1=V、2=G、3=N、4=J；不是技能键返回 0
	 */
	public static int skillForAction(byte action) {
		return switch (action) {
			case ModNetworking.ACTION_TOGGLE_BLIND,
					ModNetworking.ACTION_TOGGLE_DEAFEN,
					ModNetworking.ACTION_WUNIAN_BREAK,
					ModNetworking.ACTION_WUXING_BANISH,
					ModNetworking.ACTION_WUWO_BORROW,
					ModNetworking.ACTION_GUIXIANG_V,
					ModNetworking.ACTION_GUIMU_V -> SKILL_V;
			case ModNetworking.ACTION_PERCEPTION,
					ModNetworking.ACTION_WUNIAN_SILENCE,
					ModNetworking.ACTION_WUXING_ERASE,
					ModNetworking.ACTION_WUWO_SELFLESS,
					ModNetworking.ACTION_GUIXIANG_G,
					ModNetworking.ACTION_GUIMU_G -> SKILL_G;
			case ModNetworking.ACTION_TENTH,
					ModNetworking.ACTION_GUIXIANG_N,
					ModNetworking.ACTION_GUIMU_N -> SKILL_N;
			case ModNetworking.ACTION_ATTACK,
					ModNetworking.ACTION_WUWO_ERASE -> SKILL_J;
			default -> 0;
		};
	}

	/** 被封时给玩家一句明确提示。 */
	public static void notifyLocked(PlayerEntity player, int skill) {
		if (!(player instanceof ServerPlayerEntity serverPlayer)) {
			return;
		}
		serverPlayer.sendMessage(Text.literal("记忆被抹去了一角：")
				.append(Text.literal(skillName(skill)).formatted(Formatting.LIGHT_PURPLE))
				.append(Text.literal(" 暂时想不起来（" + LOCK_DURATION_SECONDS + " 秒）"))
				.formatted(Formatting.GRAY), true);
	}

	/**
	 * 清掉所有已过期的封印。
	 *
	 * <p>旧实现只对 V 位做一次判断，封到 G / N / J 的记录永远不会被清理；
	 * 现在按到期时刻统一清扫，离线玩家的残留记录也会在这一步消失。
	 */
	public static void cleanup(MinecraftServer server) {
		if (server == null || LOCKS.isEmpty()) {
			return;
		}
		long now = server.getTicks();
		Iterator<Map.Entry<UUID, Lock>> iterator = LOCKS.entrySet().iterator();
		while (iterator.hasNext()) {
			if (now >= iterator.next().getValue().until()) {
				iterator.remove();
			}
		}
	}

	/**
	 * 从目标当前驾驭的鬼里随机挑一只。
	 *
	 * @return 鬼类型；一只都没有时返回 {@code null}
	 */
	private static String pickRandomGhostType(PlayerEntity target) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return null;
		}
		List<String> types = new ArrayList<>();
		for (int slot = 0; slot < SLOT_SCAN_LIMIT; slot++) {
			try {
				if (!api.isGhostSlotOccupied(target, slot)) {
					continue;
				}
				String type = api.getGhostTypeInSlot(target, slot);
				if (type != null && !type.isEmpty() && !"null".equals(type)) {
					types.add(type);
				}
			} catch (Throwable ignored) {
				// 单个槽位读不出来不影响其它槽位
			}
		}
		if (types.isEmpty()) {
			return null;
		}
		return types.get(RANDOM.nextInt(types.size()));
	}

	/**
	 * 这次按键实际派发的鬼类型，口径与本体
	 * {@code GhostSkillSystem#getCurrentSkillType} 一致：手持碎片优先，否则取主鬼槽。
	 *
	 * @return 鬼类型；读不出来返回空串（按「不是那只鬼」处理）
	 */
	private static String currentGhostType(PlayerEntity player) {
		try {
			for (Hand hand : Hand.values()) {
				ItemStack stack = player.getStackInHand(hand);
				if (stack.getItem() instanceof BaseGhostEyeItem eye && BaseGhostEyeItem.isShard(stack)) {
					return eye.getGhostType();
				}
			}
			if (MainGhostManager.hasMainGhost(player)) {
				int slot = MainGhostManager.getMainGhostSlot(player);
				TameableItemAPI api = ExistenceOrNothingness.tameable();
				if (api != null && slot >= 0) {
					String type = api.getGhostTypeInSlot(player, slot);
					if (type != null && !type.isEmpty()) {
						return type;
					}
				}
			}
		} catch (Throwable t) {
			return "";
		}
		return "";
	}

	/** 统一时基：优先服务端 tick，拿不到时退回世界时间。 */
	private static long now(PlayerEntity player) {
		MinecraftServer server = player.getServer();
		if (server != null) {
			return server.getTicks();
		}
		return player.getWorld().getTime();
	}

	private static String skillName(int skill) {
		return switch (skill) {
			case SKILL_V -> "技能一（V）";
			case SKILL_G -> "技能二（G）";
			case SKILL_N -> "技能三（N）";
			case SKILL_J -> "袭击（J）";
			default -> "某个技能";
		};
	}

	/** 调试 / 清理用。 */
	public static void clear(UUID id) {
		if (id != null) {
			LOCKS.remove(id);
		}
	}

	public static void clearAll() {
		LOCKS.clear();
	}
}