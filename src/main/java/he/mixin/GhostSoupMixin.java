package he.mixin;

import com.xie.smfs.item.GhostSoupItem;
import he.skill.GuiXiangState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 鬼汤剥的是身体里真实的那只鬼，不是化相借来的那张脸。
 *
 * <p>化相期间服务端把主鬼槽虚拟成目标鬼（{@code GuiXiangServerWindow}），
 * 原版鬼汤随机挑一个已占鬼槽、再按 {@code getGhostTypeInSlot} 读类型，
 * 读到的就成了「相」，剥完还凭空给一份目标鬼的驾驭物。
 *
 * <p>所以化相时直接由 {@link GuiXiangState#stripGuiXiangBySoup} 接管：
 * 只剥鬼相本尊，把鬼相驾驭物还给玩家，化相同时散去。
 *
 * <p>这里只挂一个 HEAD 注入，不改动 {@code stripGhostFromBody} 里的任何调用：
 * 鬼伞、教徒这些附属也会注入同一个方法，改成 Redirect 会互相抢注入点，
 * 抢输的一方直接崩游戏（教徒附属已经这么崩过一次）。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostSoupItem.class)
public abstract class GhostSoupMixin {

	@Inject(method = "stripGhostFromBody", at = @At("HEAD"), cancellable = true, require = 0)
	private static void eon$stripGuiXiangOnly(PlayerEntity player, CallbackInfo ci) {
		if (player instanceof ServerPlayerEntity serverPlayer
				&& GuiXiangState.stripGuiXiangBySoup(serverPlayer)) {
			ci.cancel();
		}
	}
}
