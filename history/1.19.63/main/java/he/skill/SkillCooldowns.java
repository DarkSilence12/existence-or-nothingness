package he.skill;

import com.xie.smfs.common.events.PlayerEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;

import java.util.ArrayList;
import java.util.List;

/**
 * 技能冷却的调试工具。
 *
 * <p>本体把鬼域技能冷却存在玩家缓存 NBT 里，键名统一是
 * {@code smfs_skill_cooldown_<技能名>}（见 {@code GhostDomainManager#setSkillCooldown}）。
 * 所以「全部归零」不需要知道每个技能叫什么，把这一前缀的键全删掉再写回即可。
 *
 * <p>本模组自己的 V / G / J 冷却也是走同一个 {@code setSkillCooldown}，
 * 因此会被一起清掉。
 *
 * @author 长河
 * @license MIT
 */
public final class SkillCooldowns {

	/** 本体冷却键前缀。 */
	public static final String PREFIX = "smfs_skill_cooldown_";

	private SkillCooldowns() {
	}

	/**
	 * 清空这个玩家所有鬼域技能冷却。
	 *
	 * @return 实际清掉的条数
	 */
	public static int resetAll(PlayerEntity player) {
		if (player == null) {
			return 0;
		}
		try {
			NbtCompound data = PlayerEvents.getCachedData(player);
			if (data == null) {
				return 0;
			}
			List<String> keys = new ArrayList<>();
			for (String key : data.getKeys()) {
				if (key.startsWith(PREFIX)) {
					keys.add(key);
				}
			}
			for (String key : keys) {
				data.remove(key);
			}
			PlayerEvents.saveDataToPlayer(player, data);
			return keys.size();
		} catch (Throwable t) {
			he.ExistenceOrNothingness.LOGGER.warn("[{}] 清空技能冷却失败",
					he.ExistenceOrNothingness.MOD_ID, t);
			return 0;
		}
	}

	/** 当前有多少条冷却在走（调试显示用）。 */
	public static int countActive(PlayerEntity player) {
		if (player == null) {
			return 0;
		}
		try {
			NbtCompound data = PlayerEvents.getCachedData(player);
			if (data == null) {
				return 0;
			}
			long now = player.getWorld().getTime();
			int active = 0;
			for (String key : data.getKeys()) {
				if (!key.startsWith(PREFIX)) {
					continue;
				}
				if (data.getLong(key) > now) {
					active++;
				}
			}
			return active;
		} catch (Throwable t) {
			return 0;
		}
	}
}
