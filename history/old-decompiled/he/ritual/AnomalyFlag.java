package he.ritual;

import he.network.ModNetworking;
import he.player.AnomalyCarrier;
import net.minecraft.class_1657;
import net.minecraft.class_3222;

/**
 * 异类标签（玩家 NBT {@code eon_anomaly}）的唯一入口。
 *
 * <p>服务端说“这个人是异类”只认这个标签；客户端靠 {@code s2c_anomaly}
 * 收到同步值后决定要不要挂黑白后处理。
 *
 * <p>标签不在就是普通玩家，不会有任何异类视觉 / 感官。
 *
 * @author 长河
 * @license MIT
 */
public final class AnomalyFlag {

	/** 玩家 NBT 键。 */
	public static final String NBT_KEY = "eon_anomaly";

	private AnomalyFlag() {
	}

	/** 玩家身上有没有异类标签（客户端实体同样可用：靠同步值写入）。 */
	public static boolean has(class_1657 player) {
		return player instanceof AnomalyCarrier carrier && carrier.eon$hasAnomalyTag();
	}

	/** 设置标签；服务端会顺手下发一次同步。 */
	public static void set(class_1657 player, boolean value) {
		if (player instanceof AnomalyCarrier carrier) {
			carrier.eon$setAnomalyTag(value);
		}
		if (player instanceof class_3222 serverPlayer) {
			ModNetworking.sendAnomaly(serverPlayer, value);
		}
	}
}
