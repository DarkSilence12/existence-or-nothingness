package he.compat.guiyu.mixin;

import he.compat.GuiyuDomainCompat;
import he.skill.GuiXiangDomain;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼相红域不能借用鬼眼的“范围重启”。
 *
 * <p>guiyu 0.9 的 {@code RangeRestartSystem.canRecordWorldState} 仍然只看
 * {@code SmfsIntegration.isGhostEyeDomainActive}，不看新的
 * {@code GuiyuDomainAPI.setPlayerDomainSource} 来源标记。鬼相红域和鬼眼红域
 * 共用 {@code RED_GHOST_DOMAIN}，所以“鬼相 8 层 + 身上带鬼眼”会误触发。
 *
 * <p>这里只在“当前红域确实是鬼相开的、且 guiyu 认为它不是鬼眼源”时挡掉
 * 范围重启；玩家真正开鬼眼域时不拦截。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(targets = "com.bai.guiyu.patch.feature.RangeRestartSystem", remap = false)
public abstract class GuiyuRangeRestartXiangMixin {

	@Inject(method = "canRecordWorldState", at = @At("HEAD"), cancellable = true, require = 0)
	private static void eon$blockGuiXiangRangeRestart(ServerPlayerEntity player,
													  CallbackInfoReturnable<Boolean> cir) {
		if (player == null || !GuiXiangDomain.isRedActive(player)) {
			return;
		}
		if (GuiyuDomainCompat.isGhostEyeSource(player)) {
			return;
		}
		player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.guixiang.range_restart_blocked")
				.formatted(Formatting.RED), true);
		cir.setReturnValue(false);
	}
}
