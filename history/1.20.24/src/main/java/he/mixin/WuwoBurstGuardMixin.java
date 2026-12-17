package he.mixin;

import com.xie.smfs.damage.ModDamageSources;
import he.skill.WuwoSelfless;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 无我鬼 12 秒爆发的伤害模型。
 *
 * <table>
 *   <tr><th>伤害</th><th>处理</th></tr>
 *   <tr><td>物理 / 环境（近战、箭、爆炸、摔落、火、窒息、饥饿、虚空）</td><td>免伤</td></tr>
 *   <tr><td>灵异伤害（{@code smfs:ghost}）</td><td>照吃，但生命最低 1</td></tr>
 *   <tr><td>抹除（{@code generic_kill}）</td><td><b>放行</b>，可以杀</td></tr>
 * </table>
 *
 * <p>「最低 1 血」不是在 HEAD 拦 damage —— 那样灵异穿透还是会走
 * {@code setHealth} 把人打到 0。这里用 {@code @ModifyVariable} 把伤害量夹到
 * 「当前血量 - 1」，物理之外一律不拦。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEntity.class)
public abstract class WuwoBurstGuardMixin {

	/** 物理伤害直接取消。 */
	@Inject(method = "damage", at = @At("HEAD"), cancellable = true)
	private void eon$wuwoBurstGuard(DamageSource source, float amount,
									CallbackInfoReturnable<Boolean> cir) {
		PlayerEntity self = (PlayerEntity) (Object) this;
		if (!(self instanceof ServerPlayerEntity serverPlayer)
				|| !WuwoSelfless.isBursting(serverPlayer)) {
			return;
		}
		if (source == null || isSpirit(source) || isKill(source)) {
			return;
		}
		cir.setReturnValue(false);
	}

	/** 灵异伤害照吃，但这一下最多把人打到 1 点血。 */
	@ModifyVariable(method = "damage", at = @At("HEAD"), argsOnly = true)
	private float eon$wuwoBurstCap(float amount, DamageSource source) {
		PlayerEntity self = (PlayerEntity) (Object) this;
		if (!(self instanceof ServerPlayerEntity serverPlayer)
				|| !WuwoSelfless.isBursting(serverPlayer)) {
			return amount;
		}
		if (source != null && isKill(source)) {
			return amount;
		}
		float max = Math.max(0.0f, self.getHealth() - 1.0f);
		return Math.min(amount, max);
	}

	private static boolean isSpirit(DamageSource source) {
		try {
			return source.getTypeRegistryEntry().matchesKey(ModDamageSources.GHOST);
		} catch (Throwable t) {
			return false;
		}
	}

	private static boolean isKill(DamageSource source) {
		try {
			return source.getTypeRegistryEntry().matchesKey(DamageTypes.GENERIC_KILL);
		} catch (Throwable t) {
			return false;
		}
	}
}
