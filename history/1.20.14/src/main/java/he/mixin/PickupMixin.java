package he.mixin;

import he.skill.memory.MemoryInvasion;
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
 * 与原版计数。
 *
 * <p>两个消费方分工不同，互不重叠：
 * <ul>
 *   <li>{@link MemoryRecorder#onPickup}：现实世界的录制（按实体 UUID 写进因果账本 / 段对象）；
 *       施术者在记忆里时它自己早退，不会污染现实账本。</li>
 *   <li>{@link MemoryInvasion#onMemoryItemPickup}：记忆世界地面复制品的拿取订单。
 *       必须在这个事件点上报：原版在整叠拾取后会 {@code discard()} 再
 *       {@code stack.setCount(拾取前数量)} 恢复实体栈（字节码头 80-87），
 *       在 {@code onPlayerCollision} 返回后再算差值恒为 0，整叠拾取报不出来。</li>
 * </ul>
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
		ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
		// 记忆世界：地面复制品 -> 拿取订单（只在施术者自己的会话/记忆世界内生效，其余情况内部早退）
		MemoryInvasion.onMemoryItemPickup(self, item, count);
		// 现实世界：录制拾取证据（点事件写入，不扫背包）
		MemoryRecorder.onPickup(self, item, count);
	}
}
