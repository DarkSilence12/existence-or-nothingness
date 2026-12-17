package he.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import he.skill.memory.GameStationRecorder;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;

/**
 * 1.19.71：切石机/锻造台的结果槽点击差量。
 *
 * <p>这两类站点的原料放在界面自己的 inventory 里（不是方块实体），只有点击结果槽的那一刻
 * 还能读到“消耗前”的数量；所以在 {@link ScreenHandler#onSlotClick} 前后各取一次快照。
 * 挂在 ScreenHandler 上而不是匿名结果槽上，避免依赖 {@code StonecutterScreenHandler$2}
 * 这种编译器编号；非这两类界面在 {@link GameStationRecorder} 里直接忽略。
 */
@Mixin(ScreenHandler.class)
public class StationSlotClickMixin {

	@Inject(method = "onSlotClick", at = @At("HEAD"))
	private void eon$beforeSlotClick(int slotIndex, int button, SlotActionType actionType,
			PlayerEntity player, CallbackInfo ci) {
		GameStationRecorder.beforeSlotClick((ScreenHandler) (Object) this, slotIndex, player);
	}

	@Inject(method = "onSlotClick", at = @At("RETURN"))
	private void eon$afterSlotClick(int slotIndex, int button, SlotActionType actionType,
			PlayerEntity player, CallbackInfo ci) {
		GameStationRecorder.afterSlotClick((ScreenHandler) (Object) this, slotIndex, player);
	}

	/** 界面关闭时兜底清理：避免取消/异常路径的临时快照跟着 handler 一起滞留。 */
	@Inject(method = "onClosed", at = @At("HEAD"))
	private void eon$onClosed(PlayerEntity player, CallbackInfo ci) {
		GameStationRecorder.clearSlotClick((ScreenHandler) (Object) this);
	}
}
