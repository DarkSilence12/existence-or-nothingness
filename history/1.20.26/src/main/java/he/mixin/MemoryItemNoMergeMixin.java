package he.mixin;

import he.entity.MemoryItemEntity;
import net.minecraft.entity.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * v12（1.20.0）：禁止记忆复制品参与原版掉落物合并。
 *
 * <p><b>为什么</b>：{@link MemoryItemEntity} 继承原版 {@code ItemEntity}，
 * 而原版 {@code tick()} 会调私有的 {@code tryMerge()} 把附近同种类掉落物并成一只。
 * 记忆副本每一只都绑着一个批次 id（{@code causalId}），一旦两只不同批次被合并，
 * 幸存那只只保留自己的 id，被吃掉那批的拿取订单就永远上报不出来——
 * 玩家看到「明明捡了一叠，退出却只追溯了一小部分」。
 * 反过来，玩家自己丢的真品也可能把记忆副本吸走，副本 id 直接消失。
 *
 * <p><b>注入点</b>：{@code tryMerge(ItemEntity)} 是真正执行两两合并的那一个重载，
 * 由无参 {@code tryMerge()} 对每只邻近实体调用。在它的 HEAD 取消，
 * 即可同时挡住「副本吸别人」和「别人吸副本」两个方向；
 * 无参版是私有的、无法覆写，所以只能走 Mixin。
 *
 * <p>只影响记忆副本参与的合并，现实世界的掉落物合并行为完全不变。
 * 只注入原版类，对基础 guiyu 字节码零注入。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(ItemEntity.class)
public abstract class MemoryItemNoMergeMixin {

	@Inject(method = "tryMerge(Lnet/minecraft/entity/ItemEntity;)V", at = @At("HEAD"),
			cancellable = true)
	private void eon$blockMemoryCopyMerge(ItemEntity other, CallbackInfo ci) {
		if ((Object) this instanceof MemoryItemEntity || other instanceof MemoryItemEntity) {
			ci.cancel();
		}
	}
}