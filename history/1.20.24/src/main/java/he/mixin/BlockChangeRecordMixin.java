package he.mixin;

import he.skill.memory.MemoryRecorder;
import net.minecraft.block.BlockState;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * v12（1.20.0）：把方块变更记进正在录制的记忆段。
 *
 * <p><b>为什么需要它</b>：体积快照只在开段那一刻采一次，之后玩家放置/破坏的方块
 * 完全没有进记忆——实测里只留下一句「使用了 草方块」的文字事件，
 * 进记忆看到的还是开段时的地形。用户反馈的「驾驭鬼母后放的方块没有被记录」就是这个。
 *
 * <p><b>注入点选择</b>：{@code World.setBlockState(BlockPos, BlockState, int, int)} 是
 * 1.20.1 里真正落地的那一个重载（三参版委托到它，maxUpdateDepth=512），
 * 玩家放置/破坏、活塞、爆炸、方块更新等一切改动都会走到，比只钩玩家交互完整得多。
 * 只在返回 true（确实改成了）时上报，失败/取消的放置不会污染轨道。
 *
 * <p><b>开销</b>：{@link MemoryRecorder#onBlockChange} 在没有任何录制段时立刻返回，
 * 平时零成本；有录制段时也只做一次整数距离比较。世界生成走 Chunk.setBlockState，
 * 不经过这里，不会被地形生成刷屏。
 *
 * <p>只注入原版类，对基础 guiyu 与本模组之外的模组字节码零注入。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(World.class)
public abstract class BlockChangeRecordMixin {

	@Inject(method = "setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;II)Z",
			at = @At("RETURN"))
	private void eon$recordBlockChange(BlockPos pos, BlockState state, int flags, int maxUpdateDepth,
			CallbackInfoReturnable<Boolean> cir) {
		Boolean result = cir.getReturnValue();
		if (result == null || !result) {
			return;
		}
		if (!((Object) this instanceof ServerWorld server)) {
			return;
		}
		MemoryRecorder.onBlockChange(server, pos, state);
	}
}