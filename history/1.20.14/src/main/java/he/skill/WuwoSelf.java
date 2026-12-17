package he.skill;

import he.ExistenceOrNothingness;
import he.player.SelfCarrier;
import he.ritual.AnomalyEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无我鬼的「自我值」—— 全模组唯一的向下倒计时。
 *
 * <h2>三种持有者</h2>
 * <pre>
 *   普通人没驾驭无我鬼   不持有（不扣）
 *   普通人驾驭无我鬼     每秒 -0.025 × (1 + 复苏比例)   100 点约 66 分钟
 *   异类                 每秒 -2/1200 × (1 + 0.5 × 无我鬼等级)
 *                        不驾驭无我鬼：100 点约 16.7 小时
 *                        10 级无我鬼：100 点约 2.8 小时
 * </pre>
 *
 * <p>异类的倒计时<b>只算在线时间</b>，而且不恢复；普通人不驾驭时每秒 +0.1。
 *
 * <h2>归零</h2>
 * 普通人：进入 {@link WuwoCollapse} 的 60 秒窗口（铃救 / 永久死档）。
 * 异类：直接进无我之境（见 {@code WuwoRealm}）。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoSelf {

	/** 自我值上限。 */
	public static final int MAX = 100;

	/** 一个游戏日 = 24000 tick = 1200 秒。 */
	private static final double SECONDS_PER_DAY = 1200.0;

	/** 异类每游戏日掉多少点。 */
	public static final double ANOMALY_PER_DAY = 2.0;

	/** 普通人驾驭时每多少秒掉 1 点。 */
	public static final double RIDING_SECONDS_PER_POINT = 40.0;

	/** 普通人没驾驭时每秒恢复。 */
	public static final double RECOVER_PER_SECOND = 0.1;

	private static final Map<UUID, Double> REMAINDER = new HashMap<>();

	private WuwoSelf() {
	}

	// ------------------------------------------------------------------
	// 读写
	// ------------------------------------------------------------------

	public static int get(PlayerEntity player) {
		if (player instanceof SelfCarrier carrier) {
			return carrier.eon$getWuwoSelf();
		}
		return MAX;
	}

	public static void set(PlayerEntity player, int value) {
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoSelf(Math.max(0, Math.min(MAX, value)));
		}
	}

	/** 扣自我值；返回实际扣掉的点数。 */
	public static int drain(PlayerEntity player, int amount) {
		if (player == null || amount <= 0) {
			return 0;
		}
		int before = get(player);
		int after = Math.max(0, before - amount);
		set(player, after);
		int lost = before - after;
		if (lost > 0 && after <= 0) {
			handleZero(player);
		}
		return lost;
	}

	/** 是否已经归零。 */
	public static boolean isEmpty(PlayerEntity player) {
		return get(player) <= 0;
	}

	// ------------------------------------------------------------------
	// 每秒结算
	// ------------------------------------------------------------------

	public static void tickPlayer(ServerPlayerEntity player) {
		if (player == null || !player.isAlive()) {
			return;
		}
		// 神格免疫 · 自我值永清：神没有「自我」可以往下掉
		if (he.god.GodImmunity.active(player)) {
			if (get(player) != MAX) {
				set(player, MAX);
			}
			REMAINDER.remove(player.getUuid());
			return;
		}
		// 破境仪式期间：日常流失暂停，自我值只由仪式里的叠层/自我念头结算
		if (he.god.GodRitual.isActive() && he.god.GodRitual.isRitualOwner(player)) {
			return;
		}
		// 正在丢失自我：倒计时归倒计时管，自我值不再变动
		if (WuwoCollapse.isCollapsed(player)) {
			return;
		}
		// 丢失自我爆发期间：自我值归技能管，别再每秒往下扣，
		// 否则 60 秒爆发会被「归零 → 丢失自我」提前打断。
		if (WuwoSelfless.isBursting(player)) {
			return;
		}
		boolean anomaly = AnomalyEffects.isAnomaly(player);
		int level = WuwoSkillController.ghostLevel(player);

		if (anomaly) {
			// 异类：成为时初始化一次；驾驭无我鬼后追加封锁
			he.anomaly.WuwoAnomaly.ensureSelfInit(player);
			if (level > 0) {
				he.anomaly.WuwoAnomaly.lockSpawns(player);
				he.anomaly.WuwoAnomaly.lockWuwo(player);
			}
			// 隐性倒计时，只减不回
			double perSecond = ANOMALY_PER_DAY / SECONDS_PER_DAY
					* (1.0 + 0.5 * Math.max(0, level));
			applyDrift(player, -perSecond);
			return;
		}
		// U18a：方法开头已对 isCollapsed 提前 return，走到这里必为 false，冗余条件删除
		if (level > 0) {
			double ratio = 1.0 + revivalRatio(player);
			double perSecond = 1.0 / (RIDING_SECONDS_PER_POINT / ratio);
			applyDrift(player, -perSecond);
			return;
		}
		// 没驾驭：慢慢回（异类没有这条路）
		applyDrift(player, RECOVER_PER_SECOND);
	}

	/** 按每秒速率累积到整数点。 */
	private static void applyDrift(ServerPlayerEntity player, double perSecond) {
		double acc = REMAINDER.getOrDefault(player.getUuid(), 0.0) + perSecond;
		if (acc >= 1.0) {
			int gain = (int) Math.floor(acc);
			acc -= gain;
			int before = get(player);
			set(player, Math.min(MAX, before + gain));
		} else if (acc <= -1.0) {
			int loss = (int) Math.floor(-acc);
			acc += loss;
			int before = get(player);
			int after = Math.max(0, before - loss);
			set(player, after);
			if (after <= 0 && before > 0) {
				handleZero(player);
				REMAINDER.put(player.getUuid(), 0.0);
				return;
			}
		}
		REMAINDER.put(player.getUuid(), acc);
	}

	/** 归零处理：普通人进 60 秒窗口，异类进无我之境（神不参与）。 */
	private static void handleZero(PlayerEntity player) {
		if (!(player instanceof ServerPlayerEntity serverPlayer)) {
			return;
		}
		if (he.god.GodImmunity.active(serverPlayer)) {
			set(serverPlayer, MAX);
			return;
		}
		if (WuwoCollapse.isCollapsed(serverPlayer)) {
			return;
		}
		if (AnomalyEffects.isAnomaly(serverPlayer)) {
			WuwoRealm.loseAnomaly(serverPlayer);
		} else {
			WuwoCollapse.begin(serverPlayer);
		}
	}

	/** 复苏比例 0~1（复苏值 / 所需值）。 */
	public static float revivalRatio(PlayerEntity player) {
		int[] progress = WuwoRevival.progress(player);
		if (progress == null || progress[1] <= 0) {
			return 0f;
		}
		return Math.max(0f, Math.min(1f, (float) progress[0] / (float) progress[1]));
	}

	/** 动作栏提示文案用。 */
	public static Text label(PlayerEntity player) {
		return Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.self_value",
				get(player), MAX);
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			REMAINDER.remove(uuid);
		}
	}

	public static void clear() {
		REMAINDER.clear();
	}
}
