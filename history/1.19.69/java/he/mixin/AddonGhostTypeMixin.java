package he.mixin;

import com.xie.smfs.manager.AdvancementManager;
import he.registry.ModEntities;
import net.minecraft.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 让本体把本模组的四只鬼当成「厉鬼」。
 *
 * <p>本体的 {@code AdvancementManager.isGhostEntityType} 只认
 * {@code GhostSpawnManager.getSpawnedGhostTypes()} 里注册过的类型，
 * 而那个 set 是配置表的 keySet —— 本体的鬼门会直接对它做 {@code remove}，
 * 把附属鬼的生成配置拆掉。所以这里**不注册本体生成器**，
 * 只在这条类型判定上加一个白名单。
 *
 * <p>黑棺存鬼 / 标记鬼类型 / 鬼棺刷怪蛋都走这条判定；
 * 真正的刷新由 {@code he.spawn.HauntSpawner} 负责。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(AdvancementManager.class)
public abstract class AddonGhostTypeMixin {

	@Inject(method = "isGhostEntityType", at = @At("HEAD"), cancellable = true)
	private static void eon$recognizeAddonGhost(EntityType<?> entityType,
												CallbackInfoReturnable<Boolean> cir) {
		if (entityType == ModEntities.WUSHI_GHOST
				|| entityType == ModEntities.WUWEN_GHOST
				|| entityType == ModEntities.WUNIAN_GHOST
				|| entityType == ModEntities.WUXING_GHOST) {
			cir.setReturnValue(true);
		}
	}
}
