package he.mixin;

import he.ExistenceOrNothingness;
import he.skill.memory.MemoryLineManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.world.ServerWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 鬼母记忆线：非玩家宿主「消失」（despawn / discard）时断线。
 *
 * <p><b>为什么</b>：宿主放宽到全部活物后，动物、怪物、Boss 不会像玩家那样走死亡事件
 * 之外还被记得——它们会自然消失（怪物远离玩家 128 格被 {@code discard()}、Boss 被清除、
 * 被剧情脚本 {@code discard()} 等）。这些路径只走 {@link Entity#setRemoved(Entity.RemovalReason)}
 * 而不会触发 {@code SERVER_LIVING_ENTITY_AFTER_DEATH}，所以在这里兜底断线。
 *
 * <p><b>注入点</b>：{@code Entity#setRemoved(RemovalReason)} 的 TAIL（原版 {@code remove()} 与
 * 各处 {@code discard()} 都汇聚到这里）。只处理：
 * <ul>
 *   <li>{@code DISCARDED} / {@code KILLED}：真正消失（KILLED 通常已由 AFTER_DEATH 处理，这里幂等）；</li>
 *   <li>{@code UNLOADED_TO_CHUNK} / {@code UNLOADED_WITH_PLAYER} / {@code CHANGED_DIMENSION}：不算消失，
 *       区块卸载 / 玩家跨维度都会再回来，线必须保留。</li>
 * </ul>
 *
 * <p>玩家实体一律跳过：玩家下线 / 换维度 / 重生保留线（设计 §7.4），玩家死亡由
 * {@link MemoryLineManager} 的 AFTER_DEATH 监听处理。只在服务端世界触发，客户端实体移除不动存档。
 *
 * <p>只注入原版类，对基础 guiyu 字节码零注入。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(Entity.class)
public abstract class MemoryLineHostRemoveMixin {

	@Inject(method = "setRemoved(Lnet/minecraft/entity/Entity$RemovalReason;)V", at = @At("TAIL"))
	private void eon$memoryLineHostRemoved(Entity.RemovalReason reason, CallbackInfo ci) {
		try {
			if (reason != Entity.RemovalReason.DISCARDED && reason != Entity.RemovalReason.KILLED) {
				return;
			}
			if (!((Object) this instanceof LivingEntity living)) {
				return;
			}
			// 玩家下线 / 换维度 / 重生都不在这里断线
			if (living instanceof PlayerEntity) {
				return;
			}
			// 客户端世界的实体移除不碰服务端存档
			if (!(living.getWorld() instanceof ServerWorld)) {
				return;
			}
			MemoryLineManager.onHostRemoved(living.getUuid());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线宿主消失断线异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}