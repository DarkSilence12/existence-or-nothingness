package he.mixin;

import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.GhostDomainManager;
import he.skill.GuiXiangState;
import he.skill.GuiXiangVirtualMain;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 鬼相 · 让附属自己的鬼域扩展能被 K 选中。
 *
 * <p>本体 {@code findGhostDomainExtension} 固定用 {@code Items.AIR} 去问每个扩展
 * {@code matches(player, item)}。很多附属（例如负一）的扩展要求手里拿着
 * 自己的鬼域钥匙，空物品永远不匹配，于是鬼相即使把主鬼槽虚拟成目标鬼，
 * 也选不中附属的域。
 *
 * <p>这里只在鬼相的 K 虚拟调用栈里，把传给 {@code matches} 的空物品换成
 * 目标鬼自己的驾驭物。扩展自己的 {@code matches} 仍然按它自己的规则判断，
 * 我们不知道、也不写死任何鬼名；它认这只鬼，就由本体照常调用它的
 * {@code enable} 开域。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostDomainManager.class)
public abstract class GhostDomainExtensionTargetItemMixin {

	@Redirect(
			method = "findGhostDomainExtension",
			at = @At(
					value = "INVOKE",
					target = "Lcom/xie/smfs/manager/GhostDomainManager$GhostDomainExtension;matches(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/item/Item;)Z"
			),
			require = 0
	)
	private static boolean eon$matchWithTargetItem(GhostDomainManager.GhostDomainExtension extension,
			PlayerEntity player, Item original) {
		if (GuiXiangVirtualMain.isActive() && GuiXiangState.isActive(player)) {
			String type = GuiXiangVirtualMain.currentTypeOrNull();
			BaseGhostEyeItem item = GuiXiangState.itemFor(type);
			if (item != null) {
				boolean matched = extension.matches(player, item);
				if (matched) {
					he.ExistenceOrNothingness.LOGGER.info(
							"[GUIXIANG-K] extension {} matched target={} with item={}",
							extension.getClass().getName(), type,
							net.minecraft.registry.Registries.ITEM.getId(item));
				}
				return matched;
			}
		}
		return extension.matches(player, original);
	}
}
