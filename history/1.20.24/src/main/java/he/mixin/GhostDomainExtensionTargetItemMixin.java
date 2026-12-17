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

// 注意：@Redirect 的 handler 第一个形参必须是被重定向调用的接收者类型，
// Mixin 会做严格签名校验（Object 会直接抛 InvalidInjectionException 崩端）。
// 本体嵌套类型由 fabric.mod.json 的 depends.smfs >= 26.11.7 保证存在。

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
 * <p>handler 形参必须声明为 {@code GhostDomainManager.GhostDomainExtension}：
 * {@code @Redirect} 会对接收者类型做严格签名比对，写 {@code Object} 会在 APPLY 阶段
 * 抛 {@code InvalidInjectionException} 直接崩端（1.19.74 曾因此进不了游戏）。
 * 该嵌套类型由 {@code depends.smfs >= 26.11.7} 保证存在。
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
		if (extension == null) {
			return false;
		}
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
