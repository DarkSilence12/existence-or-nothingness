package he.anomaly;

import he.ExistenceOrNothingness;
import he.player.ExistenceAnomalyCarrier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 存在线「存在异类」的状态占位符。
 *
 * <h2>当前边界</h2>
 * <ul>
 *   <li>只保存占位标记和阶段序号；</li>
 *   <li>不自动转化玩家，不注册 tick，不修改面板、鬼槽、复苏或死亡流程；</li>
 *   <li>不启用记忆入侵、重启、遗忘、记忆体等能力；</li>
 *   <li>不使用虚无异类的 {@code eon_anomaly} 标签，两条异类路线互不误判。</li>
 * </ul>
 *
 * <p>后续鬼母与记忆系统只通过这里查询存在线身份和阶段，不直接读写玩家 NBT。
 * 阶段含义尚未定案，因此当前只保留非负整数，不提前固化阶段枚举。
 *
 * @author 长河
 * @license MIT
 */
public final class ExistenceAnomaly {

	/** 玩家 NBT 中保存本状态的外层键。 */
	public static final String NBT_KEY = "eon_existence_anomaly";

	private static final String SCHEMA_KEY = "Schema";
	private static final String PLACEHOLDER_KEY = "Placeholder";
	private static final String STAGE_KEY = "Stage";
	private static final int SCHEMA_VERSION = 1;

	private ExistenceAnomaly() {
	}

	/** 只登记结构，不挂任何游戏行为。 */
	public static void init() {
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 存在异类占位结构已挂载（独立 NBT / 阶段字段；能力尚未启用）",
				ExistenceOrNothingness.MOD_ID);
	}

	/** 玩家是否已被写入存在异类占位标记。 */
	public static boolean isPlaceholder(PlayerEntity player) {
		return player instanceof ExistenceAnomalyCarrier carrier
				&& carrier.eon$getExistenceAnomalyData().getBoolean(PLACEHOLDER_KEY);
	}

	/** 存在线阶段；未占位或数据缺失时返回 0。 */
	public static int stage(PlayerEntity player) {
		if (!(player instanceof ExistenceAnomalyCarrier carrier)) {
			return 0;
		}
		return Math.max(0, carrier.eon$getExistenceAnomalyData().getInt(STAGE_KEY));
	}

	/**
	 * 写入占位标记，已有阶段保持不变。
	 *
	 * <p>该方法只供调试和后续转化流程调用，不会赋予任何能力。
	 */
	public static void markPlaceholder(ServerPlayerEntity player) {
		if (!(player instanceof ExistenceAnomalyCarrier carrier)) {
			return;
		}
		NbtCompound data = carrier.eon$getExistenceAnomalyData().copy();
		data.putInt(SCHEMA_KEY, SCHEMA_VERSION);
		data.putBoolean(PLACEHOLDER_KEY, true);
		if (!data.contains(STAGE_KEY)) {
			data.putInt(STAGE_KEY, 0);
		} else {
			data.putInt(STAGE_KEY, Math.max(0, data.getInt(STAGE_KEY)));
		}
		carrier.eon$setExistenceAnomalyData(data);
	}

	/** 设置阶段序号；尚未占位时会先补占位标记，不触发阶段能力。 */
	public static void setStage(ServerPlayerEntity player, int stage) {
		if (player == null) {
			return;
		}
		markPlaceholder(player);
		if (player instanceof ExistenceAnomalyCarrier carrier) {
			NbtCompound data = carrier.eon$getExistenceAnomalyData().copy();
			data.putInt(STAGE_KEY, Math.max(0, stage));
			carrier.eon$setExistenceAnomalyData(data);
		}
	}

	/** 清空存在异类占位数据；不影响虚无异类状态。 */
	public static void clear(ServerPlayerEntity player) {
		if (player instanceof ExistenceAnomalyCarrier carrier) {
			carrier.eon$setExistenceAnomalyData(new NbtCompound());
		}
	}

	/** 获取防御性副本，供后续记忆系统或调试工具读取完整状态。 */
	public static NbtCompound snapshot(PlayerEntity player) {
		return player instanceof ExistenceAnomalyCarrier carrier
				? carrier.eon$getExistenceAnomalyData().copy()
				: new NbtCompound();
	}
}
