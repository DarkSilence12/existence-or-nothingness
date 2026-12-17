package he.god.domain;

import com.xie.smfs.entity.GhostEntity;
import he.god.GodStore;
import he.skill.WuwoCapture;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;

/**
 * 神域关押：对域内已经被压制的厉鬼，右键直接收进空的黄金容器。
 *
 * <p>用的还是无我代打那条「无条件关押」通道（{@code GoldenContainerItem#captureGhost}），
 * 所以不需要再满足本体 {@code useOnEntity} 里那套「必须棺材钉压制 / 不能是有主的鬼」
 * 的检查 —— 神域自己已经把鬼压到棺材钉级了。
 *
 * <p>条件只有三条：
 * <ol>
 *   <li>右键的人是神；</li>
 *   <li>鬼站在神域里；</li>
 *   <li>鬼已经被压制（压制 / 死机 / 棺材钉任意一种）。</li>
 * </ol>
 *
 * @author 长河
 * @license MIT
 */
public final class DomainCapture {

	private DomainCapture() {
	}

	public static void init() {
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.isClient() || !(player instanceof ServerPlayerEntity god)) {
				return ActionResult.PASS;
			}
			if (!GodStore.isGod(god.getUuid()) || !(entity instanceof GhostEntity ghost)) {
				return ActionResult.PASS;
			}
			if (!DomainServer.inDomain(world, ghost.getPos())) {
				return ActionResult.PASS;
			}
			if (!isPinnedDown(ghost)) {
				god.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.capture_not_suppressed"), true);
				return ActionResult.PASS;
			}
			WuwoCapture.CaptureResult result = WuwoCapture.captureForDomain(god, ghost);
			if (result == WuwoCapture.CaptureResult.SUCCESS) {
				return ActionResult.SUCCESS;
			}
			if (result == WuwoCapture.CaptureResult.NO_CONTAINER) {
				god.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.capture_no_container"), true);
			}
			return ActionResult.PASS;
		});
	}

	/** 压制 / 死机 / 带钉，任意一种都算「可以被关了」。 */
	private static boolean isPinnedDown(GhostEntity ghost) {
		try {
			return ghost.isSuppressed() || ghost.isDeadlocked() || ghost.hasCoffinNail();
		} catch (Throwable t) {
			return false;
		}
	}
}
