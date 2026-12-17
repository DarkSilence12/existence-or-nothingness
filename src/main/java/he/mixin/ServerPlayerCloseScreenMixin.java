/*
 * Existence or Nothingness（存在与虚无）
 * Copyright (c) 2026 长河 (ChangHe)
 *
 * 源代码：MIT License（仅限代码，详见工程根目录 LICENSE）。
 * 美术与内容资产：All Rights Reserved（详见 LICENSE-ASSETS）。
 *
 * @author 长河
 * @license MIT
 */
package he.mixin;

import he.skill.memory.ContainerBook;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 关容器界面时通知记录器：目标在界面里拿走的东西要立刻记下时间。 */
@Mixin(ServerPlayerEntity.class)
public abstract class ServerPlayerCloseScreenMixin {

	/**
	 * v15 (1.20.3)：注入点从 closeHandledScreen 改为 onHandledScreenClosed。
	 *
	 * <p>1.20.1 的调用图（javap 实证）：
	 * 客户端正常关屏 → ServerPlayNetworkHandler.onCloseHandledScreen → onHandledScreenClosed()；
	 * 服务端强制关屏 → closeHandledScreen() → 发 CloseScreenS2CPacket 后内部也调 onHandledScreenClosed()。
	 * 旧注入点 closeHandledScreen 只覆盖服务端强制关屏，玩家自己按 E/Esc 关箱从未触发，
	 * 导致关屏存款登记（1.20.2）与移除核对一直只靠 5 秒定时扫描兜底。
	 * 改注 onHandledScreenClosed 后两条路径都覆盖；HEAD 处 currentScreenHandler 仍是容器 handler。
	 */
	@Inject(method = "onHandledScreenClosed", at = @At("HEAD"))
	private void eon$closeContainer(CallbackInfo ci) {
		ContainerBook.onScreenClosed((ServerPlayerEntity) (Object) this);
	}
}
