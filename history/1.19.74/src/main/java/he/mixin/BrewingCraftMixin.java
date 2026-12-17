package he.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import he.skill.memory.GameStationRecorder;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BrewingStandBlockEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 1.19.71：酿造台在 tick 末尾对比原料槽数量，原料被消耗视为一次酿造完成。
 *
 * <p>药水在酿造完成时就进入 0..2 槽，不是“拿走时”才产生；所以在完成瞬间记账，
 * 而不是在 BrewingStandScreenHandler 的点击里记（那时原料早就没了，算不出配方）。
 */
@Mixin(BrewingStandBlockEntity.class)
public class BrewingCraftMixin {

	@Inject(method = "tick", at = @At("TAIL"))
	private static void eon$recordBrewingCraft(World world, BlockPos pos, BlockState state,
			BrewingStandBlockEntity stand, CallbackInfo ci) {
		GameStationRecorder.brewingTick(world, pos, stand);
	}
}
