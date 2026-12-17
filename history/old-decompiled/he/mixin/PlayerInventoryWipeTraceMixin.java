package he.mixin;

import he.ExistenceOrNothingness;
import net.minecraft.class_1657;
import net.minecraft.class_1661;
import net.minecraft.class_1799;
import net.minecraft.class_2499;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 背包清空的<b>取证</b>：谁把玩家的包洗了，日志里直接看调用栈。
 *
 * <p>只在「背包里本来有东西」时打 WARN，正常游戏不会刷屏。
 * 两条路径都要盯：
 * <ul>
 *   <li>{@code PlayerInventory#clear()} —— 有人直接清空；</li>
 *   <li>{@code PlayerInventory#readNbt(NbtList)} —— 内部会先 {@code clear()} 再按条回填，
 *       快照缺条 / 空条就是从这里把整包洗掉的。</li>
 * </ul>
 *
 * <p>{@code require = 0}：映射名对不上时静默跳过，绝不因为取证代码崩游戏。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(class_1661.class)
public abstract class PlayerInventoryWipeTraceMixin {

	@Shadow
	@Final
	public class_1657 player;

	@Inject(method = "clear", at = @At("HEAD"), require = 0)
	private void eon$traceClear(CallbackInfo ci) {
		try {
			int count = eon$countItems();
			if (count <= 0 || !(this.player instanceof net.minecraft.class_3222)) {
				return;
			}
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 背包被 clear() 清空：{} 身上还有 {} 件\n{}",
					ExistenceOrNothingness.MOD_ID, this.player.method_5477().getString(),
					count, eon$stack());
		} catch (Throwable ignored) {
			// 取证代码不允许影响游戏
		}
	}

	@Inject(method = "readNbt", at = @At("HEAD"), require = 0)
	private void eon$traceReadNbt(class_2499 nbtList, CallbackInfo ci) {
		try {
			int before = eon$countItems();
			if (before <= 0 || !(this.player instanceof net.minecraft.class_3222)) {
				return;
			}
			int incoming = 0;
			if (nbtList != null) {
				for (int i = 0; i < nbtList.size(); i++) {
					class_1799 stack = class_1799.method_7915(nbtList.method_10602(i));
					if (!stack.method_7960()) {
						incoming++;
					}
				}
			}
			if (incoming >= before) {
				return;
			}
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 背包被 readNbt() 覆盖：{} 身上 {} 件，快照只有 {} 件\n{}",
					ExistenceOrNothingness.MOD_ID, this.player.method_5477().getString(),
					before, incoming, eon$stack());
		} catch (Throwable ignored) {
			// 取证代码不允许影响游戏
		}
	}

	private int eon$countItems() {
		int count = 0;
		for (int i = 0; i < this.player.method_31548().method_5439(); i++) {
			if (!this.player.method_31548().method_5438(i).method_7960()) {
				count++;
			}
		}
		return count;
	}

	private static String eon$stack() {
		StackTraceElement[] frames = new Throwable().getStackTrace();
		StringBuilder sb = new StringBuilder();
		int written = 0;
		for (StackTraceElement frame : frames) {
			String cls = frame.getClassName();
			if (cls.startsWith("java.lang.Thread") || cls.startsWith("he.mixin.PlayerInventoryWipeTrace")) {
				continue;
			}
			sb.append("\tat ").append(frame).append('\n');
			if (++written >= 12) {
				break;
			}
		}
		return sb.toString();
	}
}
