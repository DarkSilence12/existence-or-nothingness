package he.bell;

import com.google.gson.JsonObject;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;

/**
 * 铃的外置独立冷却。
 *
 * <p><b>不使用原版 {@code ItemCooldownManager}</b>，所以物品栏里不会出现
 * 那层灰色冷却条；每个效果一个 key，互不干扰：
 * <ul>
 *   <li>{@link #VISION} 视力召回</li>
 *   <li>{@link #HEARING} 听力召回</li>
 *   <li>{@link #BODY} 身体</li>
 *   <li>{@link #GHOST} 驾驭物招鬼</li>
 *   <li>{@link #ECHO} 灵异照片残响</li>
 * </ul>
 *
 * <p>权威数据在 {@link SoulBellState#cooldowns}，按玩家 + key 存，
 * 同时把结束时间镜像到物品 NBT 的 {@code Cd_<key>}，让客户端 tooltip 能显示。
 *
 * @author 长河
 * @license MIT
 */
public final class BellCooldowns {

	public static final String VISION = "vision";
	public static final String HEARING = "hearing";
	public static final String BODY = "body";
	public static final String GHOST = "ghost";
	public static final String ECHO = "echo";

	private static final String NBT_PREFIX = "Cd_";

	private BellCooldowns() {
	}

	// ------------------------------------------------------------------
	// 查询（服务端权威）
	// ------------------------------------------------------------------

	public static long end(PlayerEntity player, String key) {
		if (player == null || key == null) {
			return 0L;
		}
		JsonObject data = SoulBellState.cooldowns(player.getUuid());
		return data != null && data.has(key) ? data.get(key).getAsLong() : 0L;
	}

	public static long remaining(PlayerEntity player, String key) {
		return Math.max(0L, end(player, key) - System.currentTimeMillis());
	}

	public static boolean ready(PlayerEntity player, String key) {
		return remaining(player, key) <= 0L;
	}

	// ------------------------------------------------------------------
	// 写入
	// ------------------------------------------------------------------

	public static void set(PlayerEntity player, ItemStack stack, String key, long durationMs) {
		if (player == null || key == null) {
			return;
		}
		long end = System.currentTimeMillis() + Math.max(0L, durationMs);
		JsonObject data = SoulBellState.cooldowns(player.getUuid());
		if (data == null) {
			data = new JsonObject();
		}
		data.addProperty(key, end);
		SoulBellState.putCooldowns(player.getUuid(), data);
		writeNbt(stack, key, end);
	}

	public static void clear(PlayerEntity player, ItemStack stack, String key) {
		if (player == null || key == null) {
			return;
		}
		JsonObject data = SoulBellState.cooldowns(player.getUuid());
		if (data != null) {
			data.remove(key);
			SoulBellState.putCooldowns(player.getUuid(), data);
		}
		if (stack != null && !stack.isEmpty()) {
			NbtCompound nbt = stack.getNbt();
			if (nbt != null) {
				nbt.remove(NBT_PREFIX + key);
			}
		}
	}

	/** 把服务端权威冷却镜像到物品 NBT，供客户端 tooltip 读取。 */
	public static void syncToStack(PlayerEntity player, ItemStack stack) {
		if (player == null || stack == null || stack.isEmpty()) {
			return;
		}
		JsonObject data = SoulBellState.cooldowns(player.getUuid());
		if (data == null) {
			return;
		}
		NbtCompound nbt = stack.getOrCreateNbt();
		for (String key : data.keySet()) {
			nbt.putLong(NBT_PREFIX + key, data.get(key).getAsLong());
		}
	}

	private static void writeNbt(ItemStack stack, String key, long end) {
		if (stack == null || stack.isEmpty()) {
			return;
		}
		stack.getOrCreateNbt().putLong(NBT_PREFIX + key, end);
	}

	// ------------------------------------------------------------------
	// 客户端 tooltip 读取
	// ------------------------------------------------------------------

	/** 只读物品 NBT 的镜像值；客户端没有服务端状态也能显示。 */
	public static long remainingFromStack(ItemStack stack, String key) {
		return remainingFromStackKey(stack, NBT_PREFIX + key);
	}

	/** 读任意 NBT 键的结束时间（强制丧失等其他计时也用它）。 */
	public static long remainingFromStackKey(ItemStack stack, String nbtKey) {
		if (stack == null || stack.isEmpty() || nbtKey == null) {
			return 0L;
		}
		NbtCompound nbt = stack.getNbt();
		if (nbt == null || !nbt.contains(nbtKey)) {
			return 0L;
		}
		return Math.max(0L, nbt.getLong(nbtKey) - System.currentTimeMillis());
	}

	/** 4:59 这种格式。 */
	public static String format(long ms) {
		long totalSeconds = (Math.max(0L, ms) + 999L) / 1000L;
		return String.format("%d:%02d", totalSeconds / 60L, totalSeconds % 60L);
	}
}
