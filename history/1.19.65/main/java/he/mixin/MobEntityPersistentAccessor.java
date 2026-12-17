package he.mixin;

import net.minecraft.entity.mob.MobEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 暴露 {@code MobEntity#persistent}（private，没有公开的 setter）。
 *
 * <p>放逐时会把生物临时设成持久（虚空维度没有玩家，非持久生物会 despawn），
 * 回来以后要还原成原来的值，只能走这个 accessor。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(MobEntity.class)
public interface MobEntityPersistentAccessor {

	@Accessor("persistent")
	void eon$setPersistent(boolean persistent);
}
