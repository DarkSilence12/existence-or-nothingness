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
 * 用较低的 priority（后应用、RETURN 回调后执行）在最后再写一次虚拟值。
 * 只对「鬼相仍主鬼 + 正在化相」的人生效，普通玩家和真驾驭补丁鬼不受影响。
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
