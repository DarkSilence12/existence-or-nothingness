package he.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import net.minecraft.class_1937;
import net.minecraft.class_2338;
import net.minecraft.class_2580;
import net.minecraft.class_2680;
import net.minecraft.class_3417;
import net.minecraft.class_3481;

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
@Mixin(class_2580.class)
public abstract class BeaconNoSkyMixin {

	/** 全白的一段光柱；渲染器只读，不会改 height。 */
	private static final float[] EON_WHITE = {1.0f, 1.0f, 1.0f};
	private static final class_2580.class_2581 EON_SEGMENT =
			new class_2580.class_2581(EON_WHITE);

	/** 每 5 tick 重算一次金字塔，别每 tick 扫 164 格。 */
	private static final long EON_REFRESH_TICKS = 5L;

	@Inject(method = "tick", at = @At("TAIL"))
	private static void eon$lightWithoutSky(class_1937 world, class_2338 pos, class_2680 state,
											class_2580 beacon, CallbackInfo ci) {
		if (!eon$inNetherOrEnd(world)) {
			return;
		}
		BeaconBlockEntityAccessor access = (BeaconBlockEntityAccessor) beacon;
		int previous = access.eon$getBeaconLevel();
		long time = world.method_8510();
		int level = (previous <= 0 || time % EON_REFRESH_TICKS == 0L)
				? eon$beaconLevel(world, pos) : previous;

		if (level <= 0) {
			if (previous > 0) {
				access.eon$setBeaconLevel(0);
				if (!world.method_8608()) {
					class_2580.method_10938(world, pos, class_3417.field_19344);
				}
			}
			return;
		}
		access.eon$setBeaconLevel(level);
		List<class_2580.class_2581> segments = access.eon$getBeamSegments();
		if (segments.isEmpty()) {
			segments.add(EON_SEGMENT);
		}
		if (!world.method_8608() && previous <= 0) {
			class_2580.method_10938(world, pos, class_3417.field_14703);
		}
	}

	private static boolean eon$inNetherOrEnd(class_1937 world) {
		return world.method_27983() == class_1937.field_25180 || world.method_27983() == class_1937.field_25181;
	}

	/** 和原版 {@code updateLevel} 一样：从下往上数连续 4 层。 */
	private static int eon$beaconLevel(class_1937 world, class_2338 pos) {
		int level = 0;
		int bottom = world.method_31607();
		for (int layer = 1; layer <= 4; layer++) {
			int y = pos.method_10264() - layer;
			if (y < bottom) {
				break;
			}
			boolean ok = true;
			for (int dx = -layer; dx <= layer && ok; dx++) {
				for (int dz = -layer; dz <= layer; dz++) {
					class_2338 base = new class_2338(pos.method_10263() + dx, y, pos.method_10260() + dz);
					if (!world.method_8320(base).method_26164(class_3481.field_22275)) {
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
