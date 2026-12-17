package he.mixin;

import he.ExistenceOrNothingness;
import he.skill.WuwoRealm;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.world.TeleportTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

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
@Mixin(ServerPlayerEntity.class)
public abstract class WuwoRealmLockMixin {

	@Inject(method = "teleport(Lnet/minecraft/server/world/ServerWorld;DDDFF)V",
			at = @At("HEAD"), cancellable = true)
	private void eon$lockLeaveRealm(ServerWorld target, double x, double y, double z,
									float yaw, float pitch, CallbackInfo ci) {
		ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
		if (!WuwoRealm.blocksEscape(self, target)) {
			return;
		}
		self.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.escape_blocked"), true);
		ci.cancel();
	}

	@Inject(method = "teleport(Lnet/minecraft/server/world/ServerWorld;DDDLjava/util/Set;FF)Z",
			at = @At("HEAD"), cancellable = true)
	private void eon$lockLeaveRealmFlags(ServerWorld target, double x, double y, double z,
										 Set<?> flags, float yaw, float pitch,
										 CallbackInfoReturnable<Boolean> cir) {
		ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
		if (!WuwoRealm.blocksEscape(self, target)) {
			return;
		}
		self.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.escape_blocked"), true);
		cir.setReturnValue(false);
	}

	/** 传送门：目标维度拿不到，传送自然失败。 */
	@Inject(method = "getTeleportTarget", at = @At("HEAD"), cancellable = true)
	private void eon$lockPortal(ServerWorld destination, CallbackInfoReturnable<TeleportTarget> cir) {
		ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
		if (WuwoRealm.blocksEscape(self, destination)) {
			cir.setReturnValue(null);
		}
	}
}
