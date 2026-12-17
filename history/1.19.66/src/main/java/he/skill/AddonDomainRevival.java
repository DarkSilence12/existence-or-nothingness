package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import he.god.GodStore;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 无闻 / 无视鬼域的「开域复苏」。
 *
 * <h2>本体为什么不管这两只</h2>
 * 本体 {@code PlayerEvents#updateRevivalDegreeInGhostDomain} 每 60 tick 给
 * <b>正在开域的那只鬼</b> +2 复苏，但黑域那一支是硬编码的：块鬼 / 食鬼 / 敲门鬼 /
 * 村民鬼 / 鬼差，找不到就退回这五个槽位再找一遍。无闻 / 无视是附属鬼，
 * 不在这张表里 —— 所以域开一整天，两只鬼的复苏值也纹丝不动。
 *
 * <h2>这里补什么</h2>
 * 按本体同一节奏补上：域开着、而且是 {@link AddonDomainExtension} 开的，
 * 每 60 tick 给开域的那只鬼 +2，上限是槽位的 {@code requiredRevivalDegree}。
 *
 * <p><b>不复刻「其它槽 -1」</b>：本体那是「一座域只能熬一只鬼」的回温，
 * 附属鬼域的定位是「开域熬自己」，不该顺手把玩家别的鬼熬回去。
 *
 * @author 长河
 * @license MIT
 */
public final class AddonDomainRevival {

	/** 和本体 {@code updateRevivalDegreeInGhostDomain} 同一个节奏：60 tick = 3 秒。 */
	private static final int INTERVAL = 60;
	/** 每次涨幅，和本体一样 +2。 */
	private static final int GAIN = 2;
	/** 本体鬼槽数量上限。 */
	private static final int SLOTS = 10;

	private static int ticks;

	private AddonDomainRevival() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(AddonDomainRevival::tick);
	}

	private static void tick(MinecraftServer server) {
		if (server == null) {
			return;
		}
		if (++ticks % INTERVAL != 0) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			grow(player);
		}
	}

	private static void grow(ServerPlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return;
		}
		// 只认本扩展开的域：本体自己开的黑域不该算到附属鬼头上
		if (!DomainExtensionState.isOpenByExtension(player)) {
			return;
		}
		String ghostType = DomainExtensionState.openedBy(player.getUuid());
		if (ghostType == null) {
			return;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		int slot = slotOf(player, api, ghostType);
		if (slot < 0) {
			return;
		}
		try {
			int current = api.getGhostSlotRevivalDegree(player, slot);
			int required = api.getGhostSlotRequiredRevivalDegree(player, slot);
			if (required <= 0 || current >= required) {
				return;
			}
			api.setGhostSlotRevivalDegree(player, slot, Math.min(required, current + GAIN));
		} catch (Throwable ignored) {
			// 槽位读不到（不是玩家 / 没解锁）就跳过，别把 tick 打断
		}
	}

	private static int slotOf(ServerPlayerEntity player, TameableItemAPI api, String ghostType) {
		for (int i = 0; i < SLOTS; i++) {
			try {
				if (ghostType.equals(api.getGhostTypeInSlot(player, i))) {
					return i;
				}
			} catch (Throwable ignored) {
				// 槽位未解锁：当作空槽
			}
		}
		return -1;
	}
}
