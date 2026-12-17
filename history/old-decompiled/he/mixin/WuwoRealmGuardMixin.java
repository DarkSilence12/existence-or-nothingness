package he.mixin;

import he.skill.WuwoRealm;
import net.minecraft.class_1282;
import net.minecraft.class_1657;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 无我之境里<b>不受伤</b>。
 *
 * <p>那里面本来就是「什么都没有」：没有饥饿、没有摔落、没有虚空。
 * 更重要的是：一旦在里面死亡，本体的「鬼域幻觉复活」会在自定义维度里
 * 崩掉（实测 `Ticking player` NPE，落在区块追踪上）。
 *
 * <p>血量兜底在 {@link WuwoBurstFloorMixin} 的 {@code setHealth} 上一起做，
 * 这里只拦伤害入口。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1657.class)
public abstract class WuwoRealmGuardMixin {

	@Inject(method = "damage", at = @At("HEAD"), cancellable = true)
	private void eon$realmNoDamage(class_1282 source, float amount,
								   CallbackInfoReturnable<Boolean> cir) {
		class_1657 self = (class_1657) (Object) this;
		if (self.method_37908() != null
				&& WuwoRealm.REALM.equals(self.method_37908().method_27983())) {
			cir.setReturnValue(false);
		}
	}
}
