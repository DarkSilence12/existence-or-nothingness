package he.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.TeleportTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 暴露 {@code Entity#getTeleportTarget(ServerWorld)}（protected）。
 *
 * <p>{@code Entity#moveToWorld} 会先 detach 再取传送目标；如果目标为 {@code null}
 * 就直接返回 null，此时实体已经被从世界里摘掉，等于凭空消失。
 * 所以跨维度前先用这个 accessor 问一句，拿不到目标就不搬。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(Entity.class)
public interface EntityTeleportTargetAccessor {

	@Invoker("getTeleportTarget")
	TeleportTarget eon$getTeleportTarget(ServerWorld destination);
}
