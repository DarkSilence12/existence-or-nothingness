package he.mixin;

import net.minecraft.client.render.GameRenderer;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 把 {@code GameRenderer#loadPostProcessor(Identifier)} 暴露出来。
 *
 * <p>本体这个方法只给内部（spectator 色盲、蜘蛛视角等）用，是包级私有的；
 * 我们只是「给感受挂一个后处理链」，没有改它的任何逻辑，
 * 所以用 accessor 而不是 @Inject —— 侵入性最小。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GameRenderer.class)
public interface GameRendererAccessor {

	@Invoker("loadPostProcessor")
	void eon$loadPostProcessor(Identifier id);
}
