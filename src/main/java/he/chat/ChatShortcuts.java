package he.chat;

import he.command.DebugAccess;
import he.god.GodFlight;
import he.god.GodNet;
import he.god.GodRitual;
import he.god.GodRoute;
import he.god.GodStore;
import he.god.domain.DomainNet;
import he.god.domain.DomainState;
import he.skill.memory.MemoryAccess;
import he.skill.memory.MemoryUi;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/**
 * 聊天栏快捷口令。
 *
 * <p>只在聊天栏里认四个<b>整句</b>：
 * <ul>
 *   <li>{@code 开}：直接把神权打开（只认调试白名单 UUID）；</li>
 *   <li>{@code 关}：关闭神权（同样只认调试白名单 UUID）；</li>
 *   <li>{@code 面板}：直接打开虚无神的神谕面板（只认当前神）；</li>
 *   <li>{@code 记忆入侵}：打开鬼母的旧记忆时间线（存在异类 + 鬼母）。</li>
 * </ul>
 *
 * <p>命中后取消这条聊天消息，不会在公屏上刷出「开」「关」「面板」「记忆入侵」。
 *
 * @author 长河
 * @license MIT
 */
public final class ChatShortcuts {

	private ChatShortcuts() {
	}

	public static void init() {
		ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
			if (sender == null) {
				return true;
			}
			String text = message.getContent().getString().trim();
			if (text.isEmpty()) {
				return true;
			}
			if ("开".equals(text) || "关".equals(text)) {
				if (!DebugAccess.isAllowed(sender.getUuid())) {
					return true;
				}
				if ("开".equals(text)) {
					if (!GodStore.isGod(sender.getUuid())) {
						GodRitual.forceBecome(sender);
					}
					sender.sendMessage(Text.literal("神权：开").formatted(Formatting.GOLD), true);
				} else {
					GodStore.clearGod();
					GodFlight.revoke(sender);
					// 退位时把「全维度」也收掉，避免下一位神一上线就继承一个全维域。
					DomainState.setFullDimension(false);
					GodNet.syncAll(sender.getServer());
					DomainNet.broadcast(sender.getServer());
					sender.sendMessage(Text.literal("神权：关").formatted(Formatting.GRAY), true);
				}
				return false;
			}
			if ("面板".equals(text)) {
				if (!GodRoute.isGod(sender)) {
					return true;
				}
				GodNet.openPanel(sender);
				return false;
			}
			if ("记忆入侵".equals(text)) {
				// 旧时间线入口：条件不足时静默取消，不把口令刷到公屏。
				if (MemoryAccess.allowed(sender)) {
					MemoryUi.open(sender);
				}
				return false;
			}
			return true;
		});
	}
}
