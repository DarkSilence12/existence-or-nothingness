package he.command;

import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.Set;
import java.util.UUID;

/**
 * 调试命令的使用者白名单。
 *
 * <p>{@code /changhe} 整棵树都挂着 {@link #allowed}：只有指定的玩家 UUID
 * （也就是作者自己的账号）能看见、能执行；其他玩家在多人服务器里连命令补全都看不到。
 *
 * <p>为什么用 UUID 而不是 OP 等级：OP 是会被临时授予的，
 * 而调试命令能直接改鬼槽、保底计数、仪式状态，不该跟着 OP 走。
 *
 * <p>控制台（没有玩家实体、也没有命令方块坐标）保留放行：
 * 它本来就只有能开控制台的人用得到，不会绕过白名单。
 *
 * @author 长河
 * @license MIT
 */
public final class DebugAccess {

	/** 作者主账号。 */
	public static final UUID OWNER = UUID.fromString("37e89a27-5413-41b0-a158-f10e14fc9411");

	/** 额外允许使用调试命令的玩家。 */
	public static final UUID OWNER_ALT = UUID.fromString("9a282b22-ceda-4497-b24f-1a674807cf49");

	/** 允许使用调试命令的玩家 UUID 集合。 */
	public static final Set<UUID> ALLOWED = Set.of(OWNER, OWNER_ALT);

	private DebugAccess() {
	}

	/** 该 UUID 的玩家是否在白名单内。 */
	public static boolean isAllowed(UUID uuid) {
		return uuid != null && ALLOWED.contains(uuid);
	}

	/** 这个命令来源能不能用 /changhe。 */
	public static boolean allowed(ServerCommandSource source) {
		if (source == null) {
			return false;
		}
		ServerPlayerEntity player = source.getPlayer();
		if (player != null) {
			return isAllowed(player.getUuid());
		}
		// 控制台 / 命令方块：没有玩家实体，本来就只有能开控制台的人用得到
		return source.getEntity() == null;
	}

	/** 给提示信息用的一行。 */
	public static String describe(ServerCommandSource source) {
		ServerPlayerEntity player = source == null ? null : source.getPlayer();
		return player == null ? "控制台" : player.getUuid().toString();
	}
}
