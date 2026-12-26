package he.skill;

import he.ExistenceOrNothingness;
import he.skill.memory.MemoryAccess;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * 鬼相 · 化相面板（仅存在异类）。
 *
 * <p>存在异类未化相按 J：服务端校验鬼相 / 主鬼门槛后下发名册快照，客户端打开
 * 「鬼相·化相」面板。名册来自 {@link GuiXiangState#roster}（独立持久 NBT）：
 * <ul>
 *   <li>点选名册中的厉鬼 → 服务端 {@link GuiXiangState#beginFromRoster} 权威校验后立即化相；</li>
 *   <li>「对准 / 手持目标化相」→ 走原 {@link GuiXiangSkillController#tryBeginFromPanel}
 *       的手持驾驭物 / 准星 32 格 + 战斗 / 三步流程门槛，成功即入册；</li>
 *   <li>「解除化相」→ 存在异类立即 end（跳过 60 秒 CD）。</li>
 * </ul>
 * 所有选择 / 解除 / 面板请求都由服务端二次校验，伪造包一律拒绝。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangPanelUi {

	public static final int STATUS_SELECTABLE = 0;
	public static final int STATUS_TAMED = 1;
	public static final int STATUS_NO_ITEM = 2;
	public static final int STATUS_FORBIDDEN = 3;
	public static final int STATUS_SELF = 4;

	private static final int MAX_ENTRIES = 512;

	private GuiXiangPanelUi() {
	}

	/** 名册中的一只厉鬼。status 决定客户端是否灰置及原因。 */
	public record Entry(String type, String name, int status) {
	}

	/** 面板快照：当前化相状态 + 鬼相等级 + 化相名册。 */
	public record Snapshot(boolean active, String activeType, String activeName, int activeLevel,
						   int guiXiangLevel, List<Entry> entries) {
		public Snapshot {
			activeType = activeType == null ? "" : activeType;
			activeName = activeName == null ? "" : activeName;
			entries = entries == null ? List.of() : List.copyOf(entries);
		}
	}

	/** 打开面板（由服务端 onJ / C2S_OPEN 调用）；非异类 / 无鬼相 / 非主鬼直接拒绝。 */
	public static void open(ServerPlayerEntity player) {
		if (!requireAnomaly(player)) {
			return;
		}
		if (GuiXiangState.guiXiangLevel(player) <= 0) {
			player.sendMessage(msg("no_ghost"), true);
			return;
		}
		if (!GuiXiangState.isMainGuiXiang(player)) {
			player.sendMessage(msg("not_main"), true);
			return;
		}
		sendSnapshot(player);
	}

	/** C2S：点选名册中的厉鬼。服务端权威校验在 beginFromRoster 内完成。 */
	public static void handleSelect(ServerPlayerEntity player, String type) {
		if (player == null) {
			return;
		}
		boolean wasActive = GuiXiangState.isActive(player);
		boolean ok = GuiXiangState.beginFromRoster(player, type);
		if (ok || wasActive) {
			sendSnapshot(player);
		}
	}

	/** C2S：解除化相（仅存在异类，立即解除，跳过 60 秒 CD）。 */
	public static void handleEnd(ServerPlayerEntity player) {
		if (!requireAnomaly(player)) {
			return;
		}
		if (!GuiXiangState.isActive(player)) {
			player.sendMessage(msg("not_active"), false);
			sendSnapshot(player);
			return;
		}
		GuiXiangState.end(player, false);
		sendSnapshot(player);
	}

	/** C2S：面板的「对准 / 手持目标化相」入口，沿用原 tryBegin 全部门槛。 */
	public static void handleTarget(ServerPlayerEntity player) {
		if (!requireAnomaly(player)) {
			return;
		}
		if (GuiXiangState.guiXiangLevel(player) <= 0) {
			player.sendMessage(msg("no_ghost"), true);
			return;
		}
		if (!GuiXiangState.isMainGuiXiang(player)) {
			player.sendMessage(msg("not_main"), true);
			return;
		}
		if (GuiXiangState.isActive(player)) {
			player.sendMessage(msg("already_active"), true);
			return;
		}
		GuiXiangSkillController.tryBeginFromPanel(player);
		sendSnapshot(player);
	}

	/** 组装并下发当前名册快照。 */
	public static void sendSnapshot(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		writeSnapshot(buf, buildSnapshot(player));
		ServerPlayNetworking.send(player, he.network.ModNetworking.S2C_GUIXIANG_ROSTER, buf);
	}

	public static Snapshot buildSnapshot(ServerPlayerEntity player) {
		boolean active = GuiXiangState.isActive(player);
		String activeType = active ? GuiXiangState.activeType(player) : "";
		if (activeType == null) {
			activeType = "";
		}
		int activeLevel = active ? GuiXiangState.activeLevel(player) : 0;
		String activeName = active ? cleanName(GuiXiangState.displayName(activeType)) : "";
		List<Entry> entries = new ArrayList<>();
		for (String type : GuiXiangState.roster(player)) {
			entries.add(new Entry(type, cleanName(GuiXiangState.displayName(type)),
					status(player, type)));
		}
		return new Snapshot(active, activeType, activeName, activeLevel,
				GuiXiangState.guiXiangLevel(player), entries);
	}

	private static int status(ServerPlayerEntity player, String type) {
		if (ExistenceOrNothingness.GUIXIANG_GHOST.equals(type)
				|| ExistenceOrNothingness.GODHEAD_GHOST.equals(type)) {
			return STATUS_SELF;
		}
		if (GuiXiangState.isForbiddenMimic(type)) {
			return STATUS_FORBIDDEN;
		}
		if (GuiXiangState.itemFor(type) == null) {
			return STATUS_NO_ITEM;
		}
		if (GuiXiangState.hasTamed(player, type)) {
			return STATUS_TAMED;
		}
		return STATUS_SELECTABLE;
	}

	private static boolean requireAnomaly(ServerPlayerEntity player) {
		if (player != null && MemoryAccess.isExistenceAnomaly(player)) {
			return true;
		}
		if (player != null) {
			ExistenceOrNothingness.LOGGER.info("[{}] 拒绝非存在异类使用鬼相化相面板：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
			player.sendMessage(msg("anomaly_required"), true);
		}
		return false;
	}

	private static Text msg(String key) {
		return Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".guixiang." + key);
	}

	private static String cleanName(String value) {
		if (value == null) {
			return "";
		}
		return value.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
	}

	// ------------------------------------------------------------------
	// 快照编解码（字段顺序与客户端 readSnapshot 一致）
	// ------------------------------------------------------------------

	public static void writeSnapshot(PacketByteBuf buf, Snapshot snapshot) {
		buf.writeBoolean(snapshot.active());
		buf.writeString(snapshot.activeType(), 64);
		buf.writeString(snapshot.activeName(), 128);
		buf.writeVarInt(Math.max(0, snapshot.activeLevel()));
		buf.writeVarInt(Math.max(0, snapshot.guiXiangLevel()));
		List<Entry> entries = snapshot.entries();
		buf.writeVarInt(entries.size());
		for (Entry entry : entries) {
			buf.writeString(entry.type() == null ? "" : entry.type(), 64);
			buf.writeString(entry.name() == null ? "" : entry.name(), 128);
			buf.writeVarInt(Math.max(0, entry.status()));
		}
	}

	public static Snapshot readSnapshot(PacketByteBuf buf) {
		boolean active = buf.readBoolean();
		String activeType = buf.readString(64);
		String activeName = buf.readString(128);
		int activeLevel = buf.readVarInt();
		int guiXiangLevel = buf.readVarInt();
		int count = Math.max(0, Math.min(MAX_ENTRIES, buf.readVarInt()));
		List<Entry> entries = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			String type = buf.readString(64);
			String name = buf.readString(128);
			int status = buf.readVarInt();
			entries.add(new Entry(type, name, status));
		}
		return new Snapshot(active, activeType, activeName, activeLevel, guiXiangLevel, entries);
	}
}