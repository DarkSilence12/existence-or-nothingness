package he.mixin;

import net.minecraft.block.entity.BeaconBlockEntity;
import net.minecraft.entity.effect.StatusEffect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * {@link BeaconBlockEntity} 的私有字段入口。
 *
 * <p>原版的 {@code level} / {@code beamSegments} / 两个效果都是包私有，
 * 静态注入方法里拿不到 {@code this}，只能用访问器绕进去。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(BeaconBlockEntity.class)
public interface BeaconBlockEntityAccessor {

	@Accessor("level")
	int eon$getBeaconLevel();

	@Accessor("level")
	void eon$setBeaconLevel(int level);

	@Accessor("beamSegments")
	List<BeaconBlockEntity.BeamSegment> eon$getBeamSegments();

	@Accessor("primary")
	StatusEffect eon$getPrimaryEffect();

	@Accessor("secondary")
	StatusEffect eon$getSecondaryEffect();
}
