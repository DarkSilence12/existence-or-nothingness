package he.god.domain;

import com.xie.smfs.entity.GhostEntity;
import he.god.GodStore;
import he.skill.WuwoCapture;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.class_1269;
import net.minecraft.class_2561;
import net.minecraft.class_3222;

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
			if (world.method_8608() || !(player instanceof class_3222 god)) {
				return class_1269.field_5811;
			}
			if (!GodStore.isGod(god.method_5667()) || !(entity instanceof GhostEntity ghost)) {
				return class_1269.field_5811;
			}
			if (!DomainServer.inDomain(world, ghost.method_19538())) {
				return class_1269.field_5811;
			}
			if (!isPinnedDown(ghost)) {
				god.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.capture_not_suppressed"), true);
				return class_1269.field_5811;
			}
			WuwoCapture.CaptureResult result = WuwoCapture.captureForDomain(god, ghost);
			if (result == WuwoCapture.CaptureResult.SUCCESS) {
				return class_1269.field_5812;
			}
			if (result == WuwoCapture.CaptureResult.NO_CONTAINER) {
				god.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.capture_no_container"), true);
			}
			return class_1269.field_5811;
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
