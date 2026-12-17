package he.skill.memory;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 鬼母记忆面板的服务端汇总。
 *
 * <p>只把「施术者自己的时间线」拆成玩家 → 时间段的索引发给客户端：
 * 玩家列表就是这段记忆里出现过的人，时间段里带着目标名下的可拿数量。
 * 真正进入哪一段仍由服务端 {@link MemoryInvasion} 校验，客户端只发意图。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryUi {

	/** 一次最多展示多少个玩家，防止大服把面板塞爆。 */
	private static final int MAX_TARGETS = 24;

	private MemoryUi() {
	}

	public static final class SegmentView {
		public int index;
		public long epoch;
		public String dimension = "minecraft:overworld";
		public int objects;
		public int people;
		public int tracks;
	}

	public static final class TargetView {
		public UUID uuid;
		public String name = "";
		public boolean online;
		public final List<SegmentView> segments = new ArrayList<>();
	}

	public static void open(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		// F9 是记忆面板键，但在记忆里同一个键直接退出，省得只能敲指令。
		if (MemoryInvasion.isInside(player)) {
			if (MemoryInvasion.exit(player)) {
				player.sendMessage(Text.literal("§7已退出记忆"), true);
			}
			return;
		}
		if (!MemoryRecorder.isEnabled(player)) {
			player.sendMessage(Text.literal("§c你没有驾驭鬼母"), false);
			return;
		}
		List<TargetView> targets = build(player);
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(targets.size());
		for (TargetView target : targets) {
			buf.writeUuid(target.uuid);
			buf.writeString(target.name);
			buf.writeBoolean(target.online);
			buf.writeVarInt(target.segments.size());
			for (SegmentView segment : target.segments) {
				buf.writeVarInt(segment.index);
				buf.writeLong(segment.epoch);
				buf.writeString(segment.dimension);
				buf.writeVarInt(segment.objects);
				buf.writeVarInt(segment.people);
				buf.writeVarInt(segment.tracks);
			}
		}
		ServerPlayNetworking.send(player, ModNetworking.S2C_MEMORY_OVERVIEW, buf);
	}

	public static void enter(ServerPlayerEntity player, UUID target, int index) {
		if (player == null) {
			return;
		}
		String error = MemoryInvasion.enter(player, target, index);
		if (error != null) {
			player.sendMessage(Text.literal(error), false);
		}
	}

	/**
	 * N2：物理槽位被<b>其他会话</b>占用时，拒绝本次 take/destroy 的明确提示（actionbar）。
	 * 调用方负责按 physicalKey 节流，避免每 tick 刷屏。
	 */
	public static void slotOccupied(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		player.sendMessage(Text.literal("§c这个容器槽位正被另一段记忆占用，本次操作已拒绝"), true);
	}

	/**
	 * F07：退出时把因果账本里的「缺口数量 + 原因」展示给施术者，展示后清空。
	 *
	 * <p>缺口只记录与提示，<b>不阻断退出</b>。A 组 markShortfall 是累加语义，
	 * 一次订单一次结算；这里把本次退出前账本里的全部缺口快照展示完即 clear，
	 * 避免下次退出重复提示。
	 */
	public static void showShortfalls(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		List<CausalLedger.Shortfall> all = CausalLedger.shortfalls();
		if (all.isEmpty()) {
			return;
		}
		int total = CausalLedger.sumShortfalls();
		player.sendMessage(Text.literal(
				"§e记忆追溯缺口：共 §f" + total + " §e件未能从现实追回（不影响退出）"), false);
		int shown = 0;
		for (CausalLedger.Shortfall sf : all) {
			if (shown++ >= 8) {
				player.sendMessage(Text.literal("§7…其余 " + (all.size() - 8) + " 笔缺口已省略"), false);
				break;
			}
			String reason = shortfallReasonText(
					sf.reasons.isEmpty() ? "现实中数量不足" : sf.reasons.get(0));
			player.sendMessage(Text.literal(
					"§7- " + shortCausalLabel(sf.causalId) + " §f×" + sf.amount + "§7：" + reason), false);
		}
		// 展示后清空：账本是全局累加的，不清会在每次退出时重复弹旧缺口。
		CausalLedger.clearShortfalls();
	}

	/** 把账本里的机器可读原因（如 ghost-strip-failed）转成现有风格的中文提示；其余原文展示。 */
	private static String shortfallReasonText(String reason) {
		if (reason == null || reason.isEmpty()) {
			return "现实中数量不足";
		}
		if (reason.contains("ghost-strip-failed")) {
			// 反馈2：地面鬼物剥离失败（同类型多只无法确定剥离哪一只 / 目标已无该鬼），保守不猜。
			return "鬼物剥离失败：目标身上同类型鬼多于 1 只，无法确定剥离哪一只（或该鬼已不在目标身上），未跨只误删";
		}
		return reason;
	}

	/** 把 causalId 前缀压缩成可读短标签，避免把整串坐标/UUID 糊到聊天栏。 */
	private static String shortCausalLabel(String causalId) {
		if (causalId == null || causalId.isEmpty()) {
			return "未知物品";
		}
		int colon = causalId.indexOf(':');
		String prefix = colon > 0 ? causalId.substring(0, colon) : "item";
		String rest = colon > 0 ? causalId.substring(colon + 1) : causalId;
		if (rest.length() > 24) {
			rest = rest.substring(0, 24) + "…";
		}
		if ("container".equals(prefix)) {
			return "容器物品 " + rest;
		}
		if ("inventory".equals(prefix)) {
			return "背包物品 " + rest;
		}
		if ("ground".equals(prefix)) {
			return "地面物品 " + rest;
		}
		if ("craft".equals(prefix)) {
			return "合成成品 " + rest;
		}
		if ("ghost".equals(prefix)) {
			return "鬼槽 " + rest;
		}
		return prefix + ":" + rest;
	}

	/** 把最近 64 段拆成「玩家 → 时间段」，新段在前。 */
	private static List<TargetView> build(ServerPlayerEntity player) {
		Map<UUID, TargetView> map = new LinkedHashMap<>();
		List<MemorySegment> timeline = MemoryTimeline.list(player.getUuid());
		for (int index = timeline.size() - 1; index >= 0; index--) {
			MemorySegment segment = timeline.get(index);
			for (MemorySegment.Participant participant : segment.participants) {
				UUID uuid;
				try {
					uuid = UUID.fromString(participant.uuid);
				} catch (RuntimeException ignored) {
					continue;
				}
				TargetView target = map.computeIfAbsent(uuid, key -> {
					TargetView view = new TargetView();
					view.uuid = key;
					return view;
				});
				target.name = participant.name;
				target.online = player.getServer() != null
						&& player.getServer().getPlayerManager().getPlayer(uuid) != null;
				SegmentView view = new SegmentView();
				view.index = index;
				view.epoch = segment.startEpoch;
				view.dimension = segment.dimension;
				view.people = segment.participants.size();
				view.tracks = segment.tracks.size();
				for (MemorySegment.StoredObject object : segment.objects) {
					if (object.owns(uuid)) {
						view.objects++;
					}
				}
				target.segments.add(view);
			}
		}
		List<TargetView> list = new ArrayList<>(map.values());
		list.sort(Comparator.comparing((TargetView view) -> !view.online)
				.thenComparing(view -> view.name == null ? "" : view.name));
		if (list.size() > MAX_TARGETS) {
			list = new ArrayList<>(list.subList(0, MAX_TARGETS));
		}
		ExistenceOrNothingness.LOGGER.debug("[EON] 记忆面板：{} 个玩家 / {} 段",
				list.size(), timeline.size());
		return list;
	}
}
