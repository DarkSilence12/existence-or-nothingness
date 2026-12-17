package he.skill;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import he.anomaly.ExistenceAnomaly;
import he.network.ModNetworking;
import he.player.PlayerFlags;
import he.skill.memory.MemoryAccess;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 鬼母面板状态同步。
 *
 * <p>每秒检查一次主鬼是不是鬼母、玩家是否同时满足“鬼母 + 存在异类”：
 * 只在变化时下发 {@link ModNetworking#S2C_GUIMU_AWAKENED}。
 * 第一次满足条件时给一次提示，提示标记写进玩家持久 NBT，重登不重复。
 *
 * <p>这里只做显示同步；N 的实际门禁仍在服务端技能控制器里。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuPanelSync {

	private static final String PROMPT_TEXT =
			"鬼母的能力得到了增强，我也许可以借用他人的记忆来保全自身。";

	private static final Map<UUID, State> LAST = new HashMap<>();

	private GuimuPanelSync() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (server.getTicks() % 20 != 0) {
				return;
			}
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				sync(player);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				LAST.remove(handler.getPlayer().getUuid()));
	}

	private static void sync(ServerPlayerEntity player) {
		boolean main = isMainGuimu(player);
		boolean hasGuimu = MemoryAccess.hasGuimu(player);
		boolean awakened = hasGuimu && ExistenceAnomaly.isPlaceholder(player);
		UUID uuid = player.getUuid();

		State prev = LAST.get(uuid);
		if (prev == null || prev.main != main || prev.awakened != awakened) {
			LAST.put(uuid, new State(main, awakened));
			send(player, main, awakened);
		}

		if (awakened && !hasPrompted(player)) {
			player.sendMessage(Text.literal(PROMPT_TEXT).formatted(Formatting.GRAY), false);
			markPrompted(player);
		}
	}

	private static boolean isMainGuimu(ServerPlayerEntity player) {
		int slot = MainGhostManager.getMainGhostSlot(player);
		if (slot < 0) {
			return false;
		}
		return ExistenceOrNothingness.GUIMU_GHOST.equals(
				PlayerEvents.getGhostTypeInSlot(player, slot));
	}

	private static void send(ServerPlayerEntity player, boolean main, boolean awakened) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeBoolean(main);
		buf.writeBoolean(awakened);
		ServerPlayNetworking.send(player, ModNetworking.S2C_GUIMU_AWAKENED, buf);
	}

	private static boolean hasPrompted(ServerPlayerEntity player) {
		return PlayerFlags.guimuPrompted(player.getUuid());
	}

	private static void markPrompted(ServerPlayerEntity player) {
		PlayerFlags.markGuimuPrompted(player.getUuid());
	}

	private record State(boolean main, boolean awakened) {
	}
}