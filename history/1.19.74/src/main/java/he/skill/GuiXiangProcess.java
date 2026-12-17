package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 化相的三步：见全 → 知律 → 承劫。
 *
 * <p><b>见全</b>：看它一眼，知道这张相长什么样（不读条、不会「相断」）。
 * <b>知律</b>：被它亲手打中一次，摸到它的规律。
 * <b>承劫</b>：知律之后在它手下再活 10 秒。
 *
 * <p>三步按「只」记：每只鬼各算各的，看过 A 不等于看过 B；
 * 死了只把知律 / 承劫打回原形，见全还留着。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangProcess {

	/** 看得见就算记住的距离。 */
	private static final double RANGE = 32.0;
	/** 朝向锥：约 ±70°。 */
	private static final double MIN_DOT = 0.35;
	/** 4 格内不用正对也算看着。 */
	private static final double CLOSE_RANGE2 = 4.0 * 4.0;
	/** 承劫：知律之后要在它手下活多久。 */
	private static final int CALAMITY_TICKS = 200;

	public static final int STAGE_NONE = 0;
	public static final int STAGE_SEEN = 1;
	public static final int STAGE_LAW = 2;
	public static final int STAGE_READY = 3;

	/** 玩家 -> （鬼的 UUID -> 这一只的三步）。 */
	private static final Map<UUID, Map<UUID, Record>> RECORDS = new HashMap<>();

	private GuiXiangProcess() {
	}

	/** 一只鬼的三步。 */
	private static final class Record {
		boolean seen;
		boolean law;
		long lawTick;
		boolean calamity;
	}

	/** 化相结束 / 重登都不清记忆：见过就是见过。 */
	public static void reset(ServerPlayerEntity player) {
	}

	/** 死一次：见全留着，知律 / 承劫打回原形。 */
	public static void onPlayerDeath(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		Map<UUID, Record> records = RECORDS.get(player.getUuid());
		if (records == null) {
			return;
		}
		for (Record record : records.values()) {
			record.law = false;
			record.lawTick = 0L;
			record.calamity = false;
		}
	}

	/** 清掉某个玩家的全部记录（换号 / 调试）。 */
	public static void forget(UUID playerId) {
		if (playerId != null) {
			RECORDS.remove(playerId);
		}
	}

	private static Record record(ServerPlayerEntity player, Entity target) {
		return RECORDS.computeIfAbsent(player.getUuid(), id -> new HashMap<>())
				.computeIfAbsent(target.getUuid(), id -> new Record());
	}

	/** 见全：看见一眼，记住这张相。 */
	public static void markSeen(ServerPlayerEntity player, Entity target) {
		if (player == null || target == null) {
			return;
		}
		String type = GuiXiangState.ghostTypeOf(target);
		if (type == null || type.isEmpty()) {
			return;
		}
		record(player, target).seen = true;
	}

	/** 看得到它就顺手记下；看不到就什么都不做。 */
	public static void markSeenIfLooking(ServerPlayerEntity player, Entity target) {
		if (player == null || target == null) {
			return;
		}
		if (canObserve(player, target)) {
			markSeen(player, target);
		}
	}

	/** 这一只鬼走到第几步。 */
	public static int stage(ServerPlayerEntity player, Entity target) {
		if (player == null || target == null) {
			return STAGE_NONE;
		}
		Map<UUID, Record> records = RECORDS.get(player.getUuid());
		Record record = records == null ? null : records.get(target.getUuid());
		if (record == null || !record.seen) {
			return STAGE_NONE;
		}
		if (!record.law) {
			return STAGE_SEEN;
		}
		return record.calamity ? STAGE_READY : STAGE_LAW;
	}

	public static boolean hasSeen(ServerPlayerEntity player, Entity target) {
		return stage(player, target) >= STAGE_SEEN;
	}

	/** 旧接口：按 J 时「看一眼」。 */
	public static void start(ServerPlayerEntity player, Entity target) {
		markSeenIfLooking(player, target);
	}

	/** 每秒扫一眼周围，并把撑够时间的承劫结掉；静默。 */
	public static void tick(ServerPlayerEntity player) {
		if (player == null || player.getWorld().isClient()) {
			return;
		}
		long now = player.getWorld().getTime();
		Map<UUID, Record> records = RECORDS.get(player.getUuid());
		if (records != null && !records.isEmpty()) {
			for (Record record : records.values()) {
				if (record.law && !record.calamity && now - record.lawTick >= CALAMITY_TICKS) {
					record.calamity = true;
				}
			}
		}
		for (GhostEntity ghost : player.getWorld().getEntitiesByClass(GhostEntity.class,
				player.getBoundingBox().expand(RANGE), Entity::isAlive)) {
			if (canObserve(player, ghost)) {
				markSeen(player, ghost);
			}
		}
	}

	/** 三步都走完，才能化这一只。 */
	public static boolean isReady(ServerPlayerEntity player, Entity target) {
		return stage(player, target) >= STAGE_READY;
	}

	/**
	 * 被它亲手打中：算见全，也算知律。
	 *
	 * <p>知律只记第一次，后面再挨打不会把承劫的倒计时往回推。
	 */
	public static void onTargetHit(ServerPlayerEntity player, Entity attacker) {
		if (player == null || attacker == null) {
			return;
		}
		String type = GuiXiangState.ghostTypeOf(attacker);
		if (type == null || type.isEmpty()) {
			return;
		}
		Record record = record(player, attacker);
		record.seen = true;
		if (record.law) {
			return;
		}
		record.law = true;
		record.lawTick = player.getWorld().getTime();
		player.sendMessage(Text.translatable("msg." + ExistenceOrNothingness.MOD_ID
				+ ".guixiang.process_law").formatted(Formatting.GRAY), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 知律 {}（承劫开始）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), type);
	}

	/** 现在这一步差什么。 */
	public static String hint(ServerPlayerEntity player, Entity target) {
		int stage = stage(player, target);
		if (stage == STAGE_READY) {
			return "";
		}
		if (stage == STAGE_NONE) {
			return "§7先看它一眼";
		}
		if (stage == STAGE_SEEN) {
			return Text.translatable("msg." + ExistenceOrNothingness.MOD_ID
					+ ".guixiang.process_seen").getString();
		}
		Map<UUID, Record> records = RECORDS.get(player.getUuid());
		Record record = records == null ? null : records.get(target.getUuid());
		if (record == null) {
			return "";
		}
		long left = (CALAMITY_TICKS - (player.getWorld().getTime() - record.lawTick) + 19) / 20;
		return "§7承劫 " + Math.max(0, left) + " / " + (CALAMITY_TICKS / 20) + " 秒";
	}

	/** 旧接口：不再单独给提示。 */
	public static String hint(ServerPlayerEntity player) {
		return "";
	}

	/** 见过多少只。 */
	public static int seenCount(ServerPlayerEntity player) {
		if (player == null) {
			return 0;
		}
		Map<UUID, Record> records = RECORDS.get(player.getUuid());
		return records == null ? 0 : records.size();
	}

	/**
	 * 能不能算「看着它」。
	 *
	 * <p>不拿 {@code player.canSee} 判：厉鬼常年隐身 / 半透明，那个方法一直 false。
	 * 这里只认距离 + 朝向 + 中间没有实体方块挡着。
	 */
	private static boolean canObserve(ServerPlayerEntity player, Entity target) {
		Vec3d eye = player.getEyePos();
		Vec3d center = target.getPos().add(0, target.getHeight() * 0.5, 0);
		double distance2 = eye.squaredDistanceTo(center);
		if (distance2 > RANGE * RANGE) {
			return false;
		}
		if (distance2 > CLOSE_RANGE2) {
			Vec3d dir = center.subtract(eye);
			if (dir.lengthSquared() > 1.0e-4
					&& player.getRotationVec(1.0f).dotProduct(dir.normalize()) < MIN_DOT) {
				return false;
			}
		}
		BlockHitResult hit = player.getWorld().raycast(new RaycastContext(eye, center,
				RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, player));
		return hit.getType() != HitResult.Type.BLOCK
				|| hit.getPos().squaredDistanceTo(eye) >= distance2 - 1.0;
	}
}
