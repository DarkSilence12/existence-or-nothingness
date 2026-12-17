package he.mixin;

import he.ExistenceOrNothingness;
import he.skill.WuwoRealm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;
import net.minecraft.class_2561;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_5454;

/**
 * 被流放进无我之境的玩家<b>出不去</b>。
 *
 * <p>三个出口全堵：
 * <ol>
 *   <li>{@code teleport(ServerWorld, x, y, z, yaw, pitch)} —— `/tp`、本模组传送；</li>
 *   <li>{@code teleport(ServerWorld, x, y, z, Set<PositionFlag>, yaw, pitch)} —— 带标记的传送；</li>
 *   <li>{@code getTeleportTarget} 返回 null —— 下界/末地传送门直接传送失败。</li>
 * </ol>
 *
 * <p>同维度位移放行（桥上跑没问题），往无我之境里传送也放行。
 * 再加一层每 tick 的兜底（{@code WuwoRealm#contain}），绕过 teleport 的模组也带不出去。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_3222.class)
public abstract class WuwoRealmLockMixin {

	@Inject(method = "teleport(Lnet/minecraft/server/world/ServerWorld;DDDFF)V",
			at = @At("HEAD"), cancellable = true)
	private void eon$lockLeaveRealm(class_3218 target, double x, double y, double z,
									float yaw, float pitch, CallbackInfo ci) {
		class_3222 self = (class_3222) (Object) this;
		if (!WuwoRealm.blocksEscape(self, target)) {
			return;
		}
		self.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.escape_blocked"), true);
		ci.cancel();
	}

	@Inject(method = "teleport(Lnet/minecraft/server/world/ServerWorld;DDDLjava/util/Set;FF)Z",
			at = @At("HEAD"), cancellable = true)
	private void eon$lockLeaveRealmFlags(class_3218 target, double x, double y, double z,
										 Set<?> flags, float yaw, float pitch,
										 CallbackInfoReturnable<Boolean> cir) {
		class_3222 self = (class_3222) (Object) this;
		if (!WuwoRealm.blocksEscape(self, target)) {
			return;
		}
		self.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.escape_blocked"), true);
		cir.setReturnValue(false);
	}

	/** 传送门：目标维度拿不到，传送自然失败。 */
	@Inject(method = "getTeleportTarget", at = @At("HEAD"), cancellable = true)
	private void eon$lockPortal(class_3218 destination, CallbackInfoReturnable<class_5454> cir) {
		class_3222 self = (class_3222) (Object) this;
		if (WuwoRealm.blocksEscape(self, destination)) {
			cir.setReturnValue(null);
		}
	}
}
