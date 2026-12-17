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
