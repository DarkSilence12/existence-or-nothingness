package he.skill;

import he.ExistenceOrNothingness;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.MinecraftServer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母 G「回忆杀」的前置：<b>记忆标记</b>。
 *
 * <p>设计口径（v1.7 §六 / 对鬼）：目标必须带记忆标记，回忆杀才能直接生效。
 * 标记来源三条：
 * <ul>
 *   <li>在灰白域里连续待满 {@value #DOMAIN_MARK_SECONDS} 秒；</li>
 *   <li>被 J「腐朽之拥」抱中；</li>
 *   <li>被 V「记忆抹除」读取。</li>
 * </ul>
 *
 * <p>标记本身有时效（{@value #MARK_SECONDS} 秒），到期自动脱落；
 * 计时统一用服务端 tick，跨维度不会跳。
 *
 * <p>灰白域内的「连续 3 秒」用「每秒扫描一次 → 记录首次被看到的服务端 tick →
 * 差值够 3 秒才落标记」实现，扫描结束后把本轮没被看到的进度清掉，
 * 这样离开域再回来会重新计时。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryMark {

	/** 在灰白域里连续待满多少秒才落标记（设计 §六：3 秒）。 */
	public static final int DOMAIN_MARK_SECONDS = 3;

	/** 标记有效期（秒）。设计未写死，取 30 秒便于实战衔接，可调。 */
	public static final int MARK_SECONDS = 30;

	/** 每秒 tick 数。 */
	private static final int TICKS_PER_SECOND = 20;

	/** 域内计时所需的 tick 数。 */
	private static final int DOMAIN_MARK_TICKS = DOMAIN_MARK_SECONDS * TICKS_PER_SECOND;

	/** 标记有效期 tick 数。 */
	private static final int MARK_TICKS = MARK_SECONDS * TICKS_PER_SECOND;

	/** 目标 UUID → 标记到期时刻（服务端 tick）。 */
	private static final Map<UUID, Long> MARKS = new HashMap<>();

	/** 目标 UUID → 本轮域内连续观察的起始时刻（服务端 tick）。 */
	private static final Map<UUID, Long> DOMAIN_SINCE = new HashMap<>();

	/** 本轮扫描实际看到的实体，用于清掉离开域的目标进度。 */
	private static final Set<UUID> SCAN_SEEN = new HashSet<>();

	private MemoryMark() {
	}

	/** 打一个默认时长的记忆标记（被 J 抱中 / 被 V 读取）。 */
	public static void mark(LivingEntity target) {
		mark(target, MARK_TICKS);
	}

	/**
	 * 打一个指定时长的记忆标记。
	 *
	 * @param ticks 有效期，负数或 0 时用默认值
	 */
	public static void mark(LivingEntity target, int ticks) {
		if (target == null) {
			return;
		}
		MinecraftServer server = target.getServer();
		long now = server != null ? server.getTicks() : target.getWorld().getTime();
		MARKS.put(target.getUuid(), now + Math.max(1, ticks));
	}

	/** 目标当前是否带记忆标记；顺手清掉过期项。 */
	public static boolean isMarked(LivingEntity target) {
		if (target == null) {
			return false;
		}
		Long until = MARKS.get(target.getUuid());
		if (until == null) {
			return false;
		}
		MinecraftServer server = target.getServer();
		long now = server != null ? server.getTicks() : target.getWorld().getTime();
		if (now >= until) {
			MARKS.remove(target.getUuid());
			return false;
		}
		return true;
	}

	/** 消耗一次标记（回忆杀命中后脱落，避免连点白嫖）。 */
	public static void consume(LivingEntity target) {
		if (target != null) {
			MARKS.remove(target.getUuid());
		}
	}

	/**
	 * 开始一轮灰白域扫描。
	 *
	 * <p>必须与 {@link #endDomainScan()} 成对调用。
	 */
	public static void beginDomainScan() {
		SCAN_SEEN.clear();
	}

	/**
	 * 记录「本轮扫描看到这个目标在灰白域里」。
	 *
	 * <p>第一次看到只记起始时刻；连续满 3 秒（被看到至少两次且差值够）就落标记。
	 */
	public static void touchDomain(LivingEntity target) {
		if (target == null) {
			return;
		}
		MinecraftServer server = target.getServer();
		long now = server != null ? server.getTicks() : target.getWorld().getTime();
		UUID id = target.getUuid();
		SCAN_SEEN.add(id);
		Long since = DOMAIN_SINCE.get(id);
		if (since == null) {
			DOMAIN_SINCE.put(id, now);
			return;
		}
		if (now - since >= DOMAIN_MARK_TICKS) {
			DOMAIN_SINCE.remove(id);
			mark(target, MARK_TICKS);
		}
	}

	/** 结束一轮扫描：把本轮没出现的目标进度清掉（等于「离开域就重新计时」）。 */
	public static void endDomainScan() {
		if (DOMAIN_SINCE.isEmpty()) {
			return;
		}
		DOMAIN_SINCE.keySet().retainAll(SCAN_SEEN);
		SCAN_SEEN.clear();
	}

	/** 清理过期标记；由控制器每秒调用一次。 */
	public static void tick(MinecraftServer server) {
		if (server == null) {
			return;
		}
		if (MARKS.isEmpty()) {
			return;
		}
		long now = server.getTicks();
		Iterator<Map.Entry<UUID, Long>> iterator = MARKS.entrySet().iterator();
		while (iterator.hasNext()) {
			if (now >= iterator.next().getValue()) {
				iterator.remove();
			}
		}
	}

	/** 停服 / 换档前清空，避免静态表带到下一个存档。 */
	public static void clearAll() {
		MARKS.clear();
		DOMAIN_SINCE.clear();
		SCAN_SEEN.clear();
		ExistenceOrNothingness.LOGGER.debug("[{}] 记忆标记表已清空", ExistenceOrNothingness.MOD_ID);
	}
}