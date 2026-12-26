package he.mixin;

import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BeaconBlockEntity;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 下界 / 末地的信标：头顶没有天空也照常点亮、发效果。
 *
 * <h2>原版为什么在下界、末地是「死」的</h2>
 * {@code BeaconBlockEntity.tick} 只在 {@code beamSegments} 非空时才更新等级、
 * 发效果；而光柱扫描要一路通到 {@code WORLD_SURFACE}。下界头顶是基岩天花板，
 * 末地头顶是岛，光柱扫不到顶 → 段列表一直是空 → 等级永远是 0：
 * 不亮、没光柱、选了效果也不生效。
 *
 * <h2>这里补的</h2>
 * 只在下界 / 末地生效：
 * <ul>
 *   <li>金字塔是满的就自己把等级算出来写回去；</li>
 *   <li>段列表为空时塞一段白光柱，渲染器会按满高去画；</li>
 *   <li>段列表在下一个 tick 的开头就非空了，原版那套
 *       {@code updateLevel / applyPlayerEffects / AMBIENT} 自己会接上，
 *       所以效果、环境音仍然走原版，不用抄一遍；</li>
 *   <li>原版看不到 0→4 的这一跳（字段是在 tick 末尾改的），
 *       所以激活 / 熄灭音效由这里补。</li>
 * </ul>
 *
 * <p>主世界不动，仍然是「必须有天空」的原版规则。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(BeaconBlockEntity.class)
public abstract class BeaconNoSkyMixin {

	/** 全白的一段光柱；渲染器只读，不会改 height。 */
	private static final float[] EON_WHITE = {1.0f, 1.0f, 1.0f};
	private static final BeaconBlockEntity.BeamSegment EON_SEGMENT =
			new BeaconBlockEntity.BeamSegment(EON_WHITE);

	/** 每 5 tick 重算一次金字塔，别每 tick 扫 164 格。 */
	private static final long EON_REFRESH_TICKS = 5L;

	@Inject(method = "tick", at = @At("TAIL"))
	private static void eon$lightWithoutSky(World world, BlockPos pos, BlockState state,
											BeaconBlockEntity beacon, CallbackInfo ci) {
		if (!eon$inNetherOrEnd(world)) {
			return;
		}
		BeaconBlockEntityAccessor access = (BeaconBlockEntityAccessor) beacon;
		int previous = access.eon$getBeaconLevel();
		long time = world.getTime();
		int level = (previous <= 0 || time % EON_REFRESH_TICKS == 0L)
				? eon$beaconLevel(world, pos) : previous;

		if (level <= 0) {
			if (previous > 0) {
				access.eon$setBeaconLevel(0);
				if (!world.isClient()) {
					BeaconBlockEntity.playSound(world, pos, SoundEvents.BLOCK_BEACON_DEACTIVATE);
				}
			}
			return;
		}
		access.eon$setBeaconLevel(level);
		List<BeaconBlockEntity.BeamSegment> segments = access.eon$getBeamSegments();
		if (segments.isEmpty()) {
			segments.add(EON_SEGMENT);
		}
		if (!world.isClient() && previous <= 0) {
			BeaconBlockEntity.playSound(world, pos, SoundEvents.BLOCK_BEACON_ACTIVATE);
		}
	}

	private static boolean eon$inNetherOrEnd(World world) {
		return world.getRegistryKey() == World.NETHER || world.getRegistryKey() == World.END;
	}

	/**
	 * 金字塔层数：原版正放（贴信标 3×3 → 9×9）与本模组倒置满级信标（1.20.71 恢复的 1.12.1 旧摆法：
	 * 贴信标 9×9 → 3×3）都认，取层数高的那个。
	 */
	private static int eon$beaconLevel(World world, BlockPos pos) {
		return Math.max(eon$scanPyramid(world, pos, false), eon$scanPyramid(world, pos, true));
	}

	private static int eon$scanPyramid(World world, BlockPos pos, boolean inverted) {
		int level = 0;
		int bottom = world.getBottomY();
		for (int layer = 1; layer <= 4; layer++) {
			int half = inverted ? 5 - layer : layer;
			int y = pos.getY() - layer;
			if (y < bottom) {
				break;
			}
			boolean ok = true;
			for (int dx = -half; dx <= half && ok; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					BlockPos base = new BlockPos(pos.getX() + dx, y, pos.getZ() + dz);
					if (!world.getBlockState(base).isIn(BlockTags.BEACON_BASE_BLOCKS)) {
						ok = false;
						break;
					}
				}
			}
			if (!ok) {
				break;
			}
			level = layer;
		}
		return level;
	}
}
