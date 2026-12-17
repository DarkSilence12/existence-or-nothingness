package he.skill;

import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.item.GoldenContainerItem;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;

import java.lang.reflect.Method;

/**
 * 黄金容器的编译期桥。
 *
 * <p>单独一个类的原因：{@code GoldenContainerItem} 只在较新的本体里存在。
 * {@link WuwoCapture} 先用 {@code Class.forName} 探测，探测成功才调用这里；
 * JVM 只有第一次真正调用本类时才加载它，所以旧本体上不会因为缺类而崩。
 *
 * <h2>为什么走私有 captureGhost</h2>
 * <p>本体 {@code useOnEntity} 里硬编码了拒绝名单（有主的玩家鬼、鬼童、高大男尸、
 * 罗千、鬼差）和「必须被棺材钉压制 / 死机」的状态检查。<b>无我代打要的是
 * 「只要是鬼实体就关」</b>，所以绕开这层，直接调它内部真正干活的
 * {@code captureGhost(ItemStack, GhostEntity, PlayerEntity)}：
 * NBT 保存、实体移除、任务 / 成就 / 声望都还是同一套原生逻辑。
 *
 * <p>{@code captureGhost} 是主包自己的方法（不是 Minecraft 成员），运行时名字不变，
 * 反射安全；万一以后改名，会回退到公开的 {@code useOnEntity}。
 *
 * @author 长河
 * @license MIT
 */
final class GoldenContainerBridge {

	private static Method captureGhostMethod;
	private static boolean lookedUp;

	private GoldenContainerBridge() {
	}

	/** 这个物品是不是「空黄金容器」。 */
	static boolean isEmptyContainer(ItemStack stack) {
		return stack != null && !stack.isEmpty()
				&& stack.getItem() instanceof GoldenContainerItem
				&& !GoldenContainerItem.hasGhost(stack);
	}

	/**
	 * 关押一只鬼（不看压制 / 死机 / 类型白名单）。
	 *
	 * @return 关押后容器里是否真的有鬼
	 */
	static boolean capture(ItemStack stack, ServerPlayerEntity player, LivingEntity ghost) {
		if (!(stack.getItem() instanceof GoldenContainerItem container)
				|| !(ghost instanceof GhostEntity)) {
			return false;
		}
		// 首选：私有 captureGhost，无条件关押
		Method method = captureGhost();
		if (method != null) {
			try {
				method.invoke(container, stack, ghost, player);
				if (GoldenContainerItem.hasGhost(stack)) {
					return true;
				}
			} catch (Throwable ignored) {
				// 落到下面的原生入口
			}
		}
		// 回退：公开入口（只有满足本体条件时才会真的关）
		container.useOnEntity(stack, player, ghost, Hand.MAIN_HAND);
		return GoldenContainerItem.hasGhost(stack);
	}

	private static synchronized Method captureGhost() {
		if (lookedUp) {
			return captureGhostMethod;
		}
		lookedUp = true;
		try {
			Method method = GoldenContainerItem.class.getDeclaredMethod(
					"captureGhost", ItemStack.class, GhostEntity.class, PlayerEntity.class);
			method.setAccessible(true);
			captureGhostMethod = method;
		} catch (Throwable t) {
			captureGhostMethod = null;
		}
		return captureGhostMethod;
	}
}
