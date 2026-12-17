package he.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import he.skill.memory.GameStationRecorder;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 1.19.71：熔炉/烟熏炉/高炉统一在 {@link AbstractFurnaceBlockEntity#tick} 末尾做输入/输出差量。
 *
 * <p>不注入私有的 craftRecipe：它拿不到方块坐标/世界，也没法归属到具体玩家。
 * tick 末尾的槽位差量是公开状态，三种炉子共用同一个实现。
 */
@Mixin(AbstractFurnaceBlockEntity.class)
public class FurnaceCraftMixin {

	@Inject(method = "tick", at = @At("TAIL"))
	private static void eon$recordFurnaceCraft(World world, BlockPos pos, BlockState state,
			AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
		GameStationRecorder.furnaceTick(world, pos, furnace);
	}
}
