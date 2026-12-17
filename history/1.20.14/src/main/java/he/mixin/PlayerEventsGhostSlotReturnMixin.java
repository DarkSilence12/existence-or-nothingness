package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import he.skill.GuiXiangVirtualMain;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼相主鬼槽虚拟值的「最后一手」。
 *
 * <p>guiyu 的 {@code PlayerEventsMixin} 对神 / 梦玩家在 {@code getGhostTypeInSlot}
 * 的 RETURN 把主鬼槽改成 {@code ghost_dream}，并在 {@code getGhostSlotLevel}
 * 的 HEAD 把等级改成 5。鬼相自己的 HEAD 注入会先返回目标鬼，但 guiyu 的
 * RETURN 仍会在方法真正返回前覆盖掉它，导致神 / 梦玩家化相后补丁的
 * {@code hasGhostBus} / {@code hasGhostBloodLake} / {@code hasInfiniteInvasion}
 * 全部判 false。
 *
 * <p>本类只 mixin smfs 的 {@link PlayerEvents}，不碰 guiyu 的任何类；
 * 在两个方法的 RETURN 点再写一次虚拟值，只对「鬼相仍主鬼 + 正在化相」的人生效，
 * 普通玩家和真驾驭补丁鬼不受影响。
 *
 * <p><b>顺序说明（审查更正：本轮只改注释，不动 priority 与注入行为）</b>：
 * Mixin 0.8.7 按 priority 升序应用 mixin（低 priority 先应用），本类 priority=500
 * 实际是<b>先</b>应用，并非旧注释所称「后应用、RETURN 回调后执行」。RETURN 注入与
 * HEAD 不同：后应用的 RETURN 块会对先前注入块新增的 cancel-return 指令再次匹配，
 * 多个 RETURN 块的最终覆盖顺序静态不能 100% 定论；在「神 / 梦玩家 + 化相」重叠场景，
 * guiyu 的 RETURN 块理论上可能覆盖本类虚拟值。若日后用
 * {@code -Dmixin.debug.export=true} 导出字节码确认 guiyu 先返回、本类被覆盖，
 * 应把 priority 提到 2000（与 BellDeathFirstMixin 一致）让本类最后应用；
 * 本轮按任务口径保持 priority=500 与两处注入不变，仅更正注释表述。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = PlayerEvents.class, priority = 500)
public abstract class PlayerEventsGhostSlotReturnMixin {

	@Inject(method = "getGhostTypeInSlot", at = @At("RETURN"), cancellable = true, require = 0)
	private static void eon$returnVirtualType(PlayerEntity player, int slot,
			CallbackInfoReturnable<String> cir) {
		String virtual = GuiXiangVirtualMain.virtualType(player, slot);
		if (virtual == null) {
			virtual = GuiXiangVirtualMain.clientType(player, slot);
		}
		if (virtual != null) {
			cir.setReturnValue(virtual);
		}
	}

	@Inject(method = "getGhostSlotLevel", at = @At("RETURN"), cancellable = true, require = 0)
	private static void eon$returnVirtualLevel(PlayerEntity player, int slot,
			CallbackInfoReturnable<Integer> cir) {
		Integer virtual = GuiXiangVirtualMain.virtualLevel(player, slot);
		if (virtual == null) {
			virtual = GuiXiangVirtualMain.clientLevel(player, slot);
		}
		if (virtual != null) {
			cir.setReturnValue(virtual);
		}
	}
}
