package he.mixin;

import he.player.SelfCarrier;
import net.minecraft.class_1657;
import net.minecraft.class_2487;
import net.minecraft.class_3532;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把「无我鬼 · 自我值」挂到玩家 NBT 上。
 *
 * <p>自我值是这只鬼的命门：它必须跨重登保留，否则退一次游戏就能把倒计时洗回 100。
 * 已死档的标记也一起存盘（{@code eon_wuwo_dead}），重进服务器仍然是旁观。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1657.class)
public abstract class WuwoSelfNbtMixin implements SelfCarrier {

	/** NBT 键：自我值。 */
	@Unique
	private static final String EON_SELF_KEY = "eon_wuwo_self";

	/** NBT 键：永久死档。 */
	@Unique
	private static final String EON_DEAD_KEY = "eon_wuwo_dead";

	/** NBT 键：异类自我值已初始化。 */
	@Unique
	private static final String EON_ANOMALY_INIT_KEY = "eon_wuwo_anomaly_init";

	/** NBT 键：流放记录。 */
	@Unique
	private static final String EON_LOST_KEY = "eon_wuwo_lost";
	@Unique
	private static final String EON_LOST_DIM_KEY = "eon_wuwo_lost_dim";
	@Unique
	private static final String EON_LOST_X_KEY = "eon_wuwo_lost_x";
	@Unique
	private static final String EON_LOST_Y_KEY = "eon_wuwo_lost_y";
	@Unique
	private static final String EON_LOST_Z_KEY = "eon_wuwo_lost_z";

	/** NBT 键：欠一次「死亡后五鬼重嵌」。 */
	@Unique
	private static final String EON_GHOST_RESTORE_KEY = "eon_ghost_restore";

	@Unique
	private int eon$wuwoSelf = 100;

	@Unique
	private boolean eon$wuwoDead;

	@Unique
	private boolean eon$anomalySelfInit;

	@Unique
	private boolean eon$wuwoLost;

	@Unique
	private String eon$lostDim = "";

	@Unique
	private int eon$lostX;

	@Unique
	private int eon$lostY;

	@Unique
	private int eon$lostZ;

	@Unique
	private boolean eon$ghostRestorePending;

	@Override
	public int eon$getWuwoSelf() {
		return this.eon$wuwoSelf;
	}

	@Override
	public void eon$setWuwoSelf(int value) {
		this.eon$wuwoSelf = class_3532.method_15340(value, 0, 100);
	}

	@Override
	public boolean eon$isWuwoDead() {
		return this.eon$wuwoDead;
	}

	@Override
	public void eon$setWuwoDead(boolean dead) {
		this.eon$wuwoDead = dead;
	}

	@Override
	public boolean eon$isAnomalySelfInit() {
		return this.eon$anomalySelfInit;
	}

	@Override
	public void eon$setAnomalySelfInit(boolean value) {
		this.eon$anomalySelfInit = value;
	}

	@Override
	public boolean eon$isWuwoLost() {
		return this.eon$wuwoLost;
	}

	@Override
	public void eon$setWuwoLostSpot(String dimension, int x, int y, int z) {
		this.eon$wuwoLost = true;
		this.eon$lostDim = dimension == null ? "" : dimension;
		this.eon$lostX = x;
		this.eon$lostY = y;
		this.eon$lostZ = z;
	}

	@Override
	public void eon$clearWuwoLost() {
		this.eon$wuwoLost = false;
		this.eon$lostDim = "";
	}

	@Override
	public String eon$getWuwoLostDimension() {
		return this.eon$lostDim;
	}

	@Override
	public int eon$getWuwoLostX() {
		return this.eon$lostX;
	}

	@Override
	public int eon$getWuwoLostY() {
		return this.eon$lostY;
	}

	@Override
	public int eon$getWuwoLostZ() {
		return this.eon$lostZ;
	}

	@Override
	public boolean eon$isGhostRestorePending() {
		return this.eon$ghostRestorePending;
	}

	@Override
	public void eon$setGhostRestorePending(boolean value) {
		this.eon$ghostRestorePending = value;
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$writeSelf(class_2487 nbt, CallbackInfo ci) {
		nbt.method_10569(EON_SELF_KEY, this.eon$wuwoSelf);
		nbt.method_10556(EON_DEAD_KEY, this.eon$wuwoDead);
		nbt.method_10556(EON_ANOMALY_INIT_KEY, this.eon$anomalySelfInit);
		nbt.method_10556(EON_LOST_KEY, this.eon$wuwoLost);
		nbt.method_10556(EON_GHOST_RESTORE_KEY, this.eon$ghostRestorePending);
		if (this.eon$wuwoLost) {
			nbt.method_10582(EON_LOST_DIM_KEY, this.eon$lostDim);
			nbt.method_10569(EON_LOST_X_KEY, this.eon$lostX);
			nbt.method_10569(EON_LOST_Y_KEY, this.eon$lostY);
			nbt.method_10569(EON_LOST_Z_KEY, this.eon$lostZ);
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$readSelf(class_2487 nbt, CallbackInfo ci) {
		// 老存档没有这个键：给满值
		this.eon$wuwoSelf = nbt.method_10545(EON_SELF_KEY)
				? class_3532.method_15340(nbt.method_10550(EON_SELF_KEY), 0, 100) : 100;
		this.eon$wuwoDead = nbt.method_10577(EON_DEAD_KEY);
		this.eon$anomalySelfInit = nbt.method_10577(EON_ANOMALY_INIT_KEY);
		this.eon$wuwoLost = nbt.method_10577(EON_LOST_KEY);
		this.eon$ghostRestorePending = nbt.method_10577(EON_GHOST_RESTORE_KEY);
		this.eon$lostDim = nbt.method_10558(EON_LOST_DIM_KEY);
		this.eon$lostX = nbt.method_10550(EON_LOST_X_KEY);
		this.eon$lostY = nbt.method_10550(EON_LOST_Y_KEY);
		this.eon$lostZ = nbt.method_10550(EON_LOST_Z_KEY);
	}
}
