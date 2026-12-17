package he.mixin;

import he.skill.memory.MemoryRecorder;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * F05 地面掉落物拾取事件：在原版 {@link ServerPlayerEntity#sendPickup(Entity, int)} 的 HEAD 注入。
 *
 * <p>Yarn 1.20.1+build.10 签名（javap 核对，非猜测）：
 * {@code public void sendPickup(net.minecraft.entity.Entity, int)}，描述符
 * {@code (Lnet/minecraft/entity/Entity;I)V}，由 {@code ItemEntity.onPlayerCollision(PlayerEntity)}
 * 在 {@code PlayerInventory.insertStack(ItemStack)} 返回 true（确实发生了拾取转移）之后调用
 * （javap 字节码偏移 66-70）。因此 HEAD 命中即代表一次真实拾取，且能拿到掉落物实体（含 UUID）
 * 与原版计数；归属由 {@link MemoryRecorder#onPickup} 按实体 UUID 经 groundId 定位段内对象，
 * <b>不按 item id / 种类反推</b>。
 *
 * <p>只打在原版类上，不向其他模组的类新增 Mixin；事件点写入，不新增每 tick 扫描（性能红线第九节）。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(ServerPlayerEntity.class)
public abstract class PickupMixin {

	@Inject(method = "sendPickup(Lnet/minecraft/entity/Entity;I)V", at = @At("HEAD"))
	private void eon$onSendPickup(Entity entity, int count, CallbackInfo ci) {
		if (!(entity instanceof ItemEntity item)) {
			return;
		}
		MemoryRecorder.onPickup((ServerPlayerEntity) (Object) this, item, count);
	}
}
