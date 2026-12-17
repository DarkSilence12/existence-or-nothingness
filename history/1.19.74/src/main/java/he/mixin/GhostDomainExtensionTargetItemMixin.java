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

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
 * <p>handler 形参故意声明为 {@code Object} 而不是
 * {@code GhostDomainManager.GhostDomainExtension}：后者是本体较新版本才有的嵌套类型，
 * 直接写进签名会让混入类在<b>加载阶段</b>就 {@code NoClassDefFoundError}
 * （对旧基本体是启动期硬崩，而不是功能缺失）。改成运行期反射取
 * {@code matches} 后，旧本体上本注入点只会被跳过（{@code require = 0}），
 * 表现是"鬼相选不中附属域"，与没装本 mixin 完全一致。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostDomainManager.class)
public abstract class GhostDomainExtensionTargetItemMixin {

	/** 每个扩展实现类对应的 matches 方法，首次调用时解析并缓存（只在服务端线程用）。 */
	private static final Map<Class<?>, Method> EON$MATCHES = new ConcurrentHashMap<>();

	/** 解析失败过的类，避免反复抛异常。 */
	private static final Map<Class<?>, Boolean> EON$NO_MATCHES = new ConcurrentHashMap<>();

	@Redirect(
			method = "findGhostDomainExtension",
			at = @At(
					value = "INVOKE",
					target = "Lcom/xie/smfs/manager/GhostDomainManager$GhostDomainExtension;matches(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/item/Item;)Z"
			),
			require = 0
	)
	private static boolean eon$matchWithTargetItem(Object extension,
			PlayerEntity player, Item original) {
		if (extension == null) {
			return false;
		}
		if (GuiXiangVirtualMain.isActive() && GuiXiangState.isActive(player)) {
			String type = GuiXiangVirtualMain.currentTypeOrNull();
			BaseGhostEyeItem item = GuiXiangState.itemFor(type);
			if (item != null) {
				boolean matched = eon$invokeMatches(extension, player, item);
				if (matched) {
					he.ExistenceOrNothingness.LOGGER.info(
							"[GUIXIANG-K] extension {} matched target={} with item={}",
							extension.getClass().getName(), type,
							net.minecraft.registry.Registries.ITEM.getId(item));
				}
				return matched;
			}
		}
		return eon$invokeMatches(extension, player, original);
	}

	/**
	 * 反射调用扩展自己的 {@code matches(PlayerEntity, Item)}。
	 *
	 * <p>解析不到（旧本体没有该嵌套类型、或签名变了）时返回 {@code false}：
	 * 等价于"这个扩展不认这只鬼"，由本体照常继续问下一个扩展。
	 */
	private static boolean eon$invokeMatches(Object extension, PlayerEntity player, Item item) {
		Class<?> type = extension.getClass();
		Boolean missing = EON$NO_MATCHES.get(type);
		if (Boolean.TRUE.equals(missing)) {
			return false;
		}
		Method method = EON$MATCHES.get(type);
		if (method == null) {
			try {
				method = type.getMethod("matches", PlayerEntity.class, Item.class);
				method.setAccessible(true);
				EON$MATCHES.put(type, method);
			} catch (Throwable throwable) {
				EON$NO_MATCHES.put(type, Boolean.TRUE);
				he.ExistenceOrNothingness.LOGGER.debug(
						"[GUIXIANG-K] extension {} 没有 matches(PlayerEntity, Item)，跳过", type.getName());
				return false;
			}
		}
		try {
			Object result = method.invoke(extension, player, item);
			return result instanceof Boolean value && value;
		} catch (Throwable throwable) {
			he.ExistenceOrNothingness.LOGGER.warn(
					"[GUIXIANG-K] 调用扩展 {} 的 matches 失败", type.getName(), throwable);
			return false;
		}
	}
}
