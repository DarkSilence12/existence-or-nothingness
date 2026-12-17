package he.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;
import net.minecraft.class_1291;
import net.minecraft.class_2580;

/**
 * {@link class_2580} 的私有字段入口。
 *
 * <p>原版的 {@code level} / {@code beamSegments} / 两个效果都是包私有，
 * 静态注入方法里拿不到 {@code this}，只能用访问器绕进去。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_2580.class)
public interface BeaconBlockEntityAccessor {

	@Accessor("level")
	int eon$getBeaconLevel();

	@Accessor("level")
	void eon$setBeaconLevel(int level);

	@Accessor("beamSegments")
	List<class_2580.class_2581> eon$getBeamSegments();

	@Accessor("primary")
	class_1291 eon$getPrimaryEffect();

	@Accessor("secondary")
	class_1291 eon$getSecondaryEffect();
}
