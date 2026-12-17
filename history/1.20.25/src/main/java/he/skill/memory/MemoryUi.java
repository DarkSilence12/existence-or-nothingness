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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

	/** 用调试命令打开过面板的玩家：这一次从面板点「进入」也走调试旁路。 */
	private static final java.util.Set<UUID> DEBUG_PANELS = new java.util.HashSet<>();

	public static void open(ServerPlayerEntity player) {
		open(player, false);
	}

	/** 调试命令入口：跳过「存在异类 + 鬼母」门禁。 */
	public static void openDebug(ServerPlayerEntity player) {
		open(player, true);
	}

	private static void open(ServerPlayerEntity player, boolean bypassGate) {
		if (player == null) {
			return;
		}
		// 在记忆里时，同一个入口直接退出。
		if (MemoryInvasion.isInside(player)) {
			if (MemoryInvasion.exit(player)) {
				player.sendMessage(Text.literal("§7已退出记忆"), true);
			}
			return;
		}
		if (!bypassGate && !MemoryRecorder.isEnabled(player)) {
			return;
		}
		if (bypassGate) {
			DEBUG_PANELS.add(player.getUuid());
		} else {
			DEBUG_PANELS.remove(player.getUuid());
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
		boolean debug = DEBUG_PANELS.remove(player.getUuid());
		String error = debug
				? MemoryInvasion.enterDebug(player, target, index)
				: MemoryInvasion.enter(player, target, index);
		if (error != null && !error.isEmpty()) {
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

	/** 括号内位置片段：优先抓中文/英文括号里含「槽/末影箱/容器/坐标数字」的说明。 */
	private static final Pattern LOCATION_PAREN = Pattern.compile(
			"[（(]([^（）()]*?(?:槽|末影箱|容器|\\d)[^（）()]*?)[）)]");

	/** 无括号时直接抓「末影箱第 N 槽」「容器 x,y,z 第 N 槽」一类位置片段。 */
	private static final Pattern LOCATION_FRAGMENT = Pattern.compile(
			"(?:末影箱|容器)[^，。；;（）()]*?槽");

	/**
	 * 把账本里的机器可读/上下文原因转成现有风格的中文提示；其余原文展示。
	 *
	 * <p>1.19.66：识别 A 组地面物四步追溯的三种缺口原因——
	 * ①拾取后位置改变/已转移但未记录新位置；②记录的新位置（末影箱/容器槽位）已空；
	 * ③无拾取事件记录。统一成与 ghost-strip-failed 同风格的完整句，
	 * 但<b>保留 A 给的具体槽位/坐标</b>（如「末影箱第 3 槽」「容器 12,64,-8 第 5 槽」），
	 * 不吞掉位置信息；识别不到的原因仍原文展示，避免误改 A 后续措辞。
	 */
	private static String shortfallReasonText(String reason) {
		if (reason == null || reason.isEmpty()) {
			return "现实中数量不足";
		}
		if (reason.contains("ghost-strip-failed")) {
			// 反馈2：地面鬼物剥离失败（目标不在线/身上、背包、末影箱都已无该鬼，或已结算）。
			return "鬼物剥离失败：目标身上已找不到该类型鬼（或目标不在线/已结算），未误删其他物品";
		}
		String detail = extractLocationDetail(reason);
		// 兜底：原文带位置字样却没抽出片段时，整句作为细节保留，绝不吞掉 A 给的槽位/坐标。
		if (detail.isEmpty() && hasLocationMarker(reason)) {
			detail = reason;
		}
		// ① 有拾取证据但 movedWhere 为空：位置改变/已被转移（含转给第三方）/未能定位新位置。
		// 必须先于②③判定：①的规范措辞里也含「新位置」三字，且「已被转移，无法追溯」
		// 不能被③的「无法追溯」抢先归类。
		if (reason.contains("位置改变") || reason.contains("转移") || reason.contains("未能定位")) {
			return "目标拾取后物品位置改变/已被转移，未能定位新位置，未跨位置误扣" + wrapLocation(detail);
		}
		// ② movedWhere 非空但该槽已无物：A 措辞含「新位置/新位置已空/已无该物」，括号里的槽位/坐标必须保留。
		if (reason.contains("新位置") || reason.contains("已无该物")) {
			return "记录的新位置已空" + wrapLocation(detail) + "，未跨位置误扣";
		}
		// ③ 无拾取证据：无拾取记录 / 没有拾取事件记录 / 无法追溯。
		if (reason.contains("无拾取记录") || reason.contains("没有拾取")
				|| reason.contains("拾取事件记录") || reason.contains("无法追溯")) {
			return "无拾取记录：没有拾取事件证据，无法追溯目标身上的物品，未按种类全局回退" + wrapLocation(detail);
		}
		// 兼容 1.19.65 旧笼统文案（A 组 1.19.66 已替换为上面三种）：不再只显示「实体已不存在」。
		if (reason.contains("实体已不存在")) {
			return "地面掉落物实体已不存在，且未定位到拾取后的新位置，未按种类全局回退" + wrapLocation(detail);
		}
		return reason;
	}

	/** 原文是否带槽位/末影箱/容器/坐标等位置字样（用于抽片段失败时的整句保留兜底）。 */
	private static boolean hasLocationMarker(String reason) {
		return reason.contains("槽") || reason.contains("末影箱") || reason.contains("容器")
				|| LOCATION_FRAGMENT.matcher(reason).find();
	}

	/** 从原始原因里抽出槽位/坐标等具体位置片段；抽不到返回空串（由 {@link #wrapLocation} 决定是否加后缀）。 */
	private static String extractLocationDetail(String reason) {
		Matcher paren = LOCATION_PAREN.matcher(reason);
		while (paren.find()) {
			String group = paren.group(1);
			if (group != null && !group.trim().isEmpty()) {
				return group.trim();
			}
		}
		Matcher fragment = LOCATION_FRAGMENT.matcher(reason);
		if (fragment.find()) {
			return fragment.group().trim();
		}
		return "";
	}

	/** 把抽到的位置片段包成中文括号后缀；无片段时返回空串。 */
	private static String wrapLocation(String detail) {
		return detail == null || detail.isEmpty() ? "" : "（" + detail + "）";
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
		if ("carried".equals(prefix)) {
			return "随身物品 " + rest;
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
