package he.skill;

import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.god.GodStore;
import com.xie.smfs.manager.GhostDomainManager;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 1.20.93：<b>开域前域力预置</b>。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>guiyu 0.9 的开域门禁 {@code GhostDomainManagerMixin.onToggleGhostDomainGate}（toggleGhostDomain HEAD）：
 * 玩家当前<b>没有</b>开着的鬼域时，先算 {@code DomainConflict.scaleForPlayer(world, player)}，
 * {@code <= 0} 就直接 {@code §c鬼域被压制} 并取消这一次 K。
 *
 * <p>而 {@code scaleForPlayer} 读的是 {@code domainLevelOf(player)} / {@code playerAr(player)}：
 * <ul>
 *   <li>我们没有在开着域时，1.20.92 之前的清理会把 guiyu 的显式等级表 / 对抗度表清掉
 *       （{@link GuiyuDomainCompat#clearPlayerLevel}），guiyu 只能回落到「开域鬼」兜底 ——
 *       {@code openerDomainLevel}：默认鬼物 3.0 → {@code dl = 3.0 - 1 + (开域鬼等级-1)/9 = 3.0}，
 *       {@code ar = 3.0 - 2 = 1.0}；</li>
 *   <li>鬼风鬼实体是 {@code GhostDomainTier.levelOf = 5.0} / {@code adversarialOf = 3.0}（半径 24）。</li>
 * </ul>
 *
 * <p>于是未开域的人在鬼风域里按 K：{@code canOpen(dl 3.0, adv 3.0)} 靠 {@code +1e-4} 的 {@code >=} 刚好过边界
 * （这就是看到「对抗等级相同」），但 {@code scale(ar 1.0, adv 3.0)} 比较的是对抗度 1.0 < 3.0 → 0 →
 * 门禁判「鬼域被压制」把 K 锁死。鬼差（adversarial 2.5）同理。1.20.92 只覆盖了
 * 「域已开、被鬼差沉默强关」那条路径（{@code RED_PENDING} / {@code PENDING_RESTORE}），
 * 「从来没开域 / 正常关域之后」没有写入 → 仍会被门禁挡住。
 *
 * <h2>做什么</h2>
 *
 * <p>对「此刻按 K 会开我们这座域」的玩家，即使域还没开，也把<b>这座域的真实等级</b>提前写进 guiyu
 * （显式等级 + 对抗度，和开域时 {@code setPlayerLevel} / {@code setPlayerLevelFloat} 同一套口径）：
 * <ul>
 *   <li>主鬼鬼相 · 白板 → 鬼相红域层（{@link GuiXiangState#redDomainLevel}，1~8）；</li>
 *   <li>主鬼鬼相 · 化相成无视 / 无闻 → 复制黑域层（2 / 4）；</li>
 *   <li>鬼母（K 归 {@link AddonDomainExtension} 鬼母分支）→ 5.5；</li>
 *   <li>无闻 / 无视本体 K 黑域（{@link AddonDomainExtension#isAddonDomainSource}）→ 2 / 4。</li>
 * </ul>
 *
 * <p>这样 guiyu 的开域门禁就按<b>我们这座域的真实域级</b>判定（例如鬼相 6 层 → dl/ar 6.0/6.0 ≥ 3.0 放行；
 * 1~2 层 → dl/ar 1~2 < 3.0 仍被压制，语义正确），而不是按开域鬼兜底的 1.0 对抗度一刀切。
 *
 * <h2>边界（不预置的情况）</h2>
 * <ul>
 *   <li>已经开着任何一座鬼域（本体 / 附属 / 神域）→ 不预置，真实层数由开域流程与各自 maintain 写；</li>
 *   <li>化相成别的鬼 → K 走的是本体域（鬼差 4.5 / 鬼风 5.0 …），等级由本体按开域鬼算，不预置，并撤掉旧预置；</li>
 *   <li>主鬼是本体鬼域鬼（鬼眼 / 鬼火 / 雾鬼…）→ K 是本体自己的域，不预置，并撤掉旧预置；</li>
 *   <li>神 → 不预置（神域 8 层由 DomainServer 自己维护）；</li>
 *   <li>不再满足条件 → 撤销：{@link GuiyuDomainCompat#clearPlayerLevel} 把层数清回兜底（与旧清理一致）。</li>
 * </ul>
 *
 * <p>实测过的 guiyu 读取点：除了开域门禁本身，其余 {@code domainLevelOf / playerAr / scaleForPlayer}
 * 调用方（{@code LostEffectAuthority}、{@code GhostDomainSync}、{@code DomainPushRuntime}、
 * {@code SmfsDomainShapeMixin}、{@code GhostDomainIllusion}、{@code RealityEditManager}、
 * {@code PlacedDomainSync}、{@code DomainShapeQuery}）都先判 {@code isGhostDomainActive(player)}，
 * 不会因为「未开域时挂着的预置值」改变语义。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainPreArm {

	/** 已预置的玩家。 */
	private static final Set<UUID> ARMED = new HashSet<>();

	/** 上一次写入的预置等级（只在首写 / 变档时打日志）。 */
	private static final Map<UUID, Float> ARMED_LEVEL = new HashMap<>();

	private DomainPreArm() {
	}

	/**
	 * 每个玩家每秒对账一次（由 {@code GuiyuDomainCompat.tick} 的全服循环 + 各域 maintain / 化相开关调用）。
	 * 幂等：guiyu 侧读到的 dl/ar 已经等于目标值时不重写。
	 */
	public static void tick(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		if (!GuiyuDomainCompat.available() || GodStore.isGod(player.getUuid())) {
			disarm(player);
			return;
		}
		// 已经开着任何一座鬼域 → 不预置（真实层数由开域流程 / 各自 maintain 负责），只收回记账
		if (GhostDomainManager.isGhostDomainActive(player)
				|| GuiXiangDomain.isRedActive(player)
				|| GuiXiangDomain.isCopiedActive(player)
				|| GuimuDomain.isActive(player)) {
			UUID id = player.getUuid();
			ARMED.remove(id);
			ARMED_LEVEL.remove(id);
			return;
		}
		Float want = desiredLevel(player);
		if (want == null) {
			disarm(player);
			return;
		}
		arm(player, want);
	}

	/**
	 * 此刻按 K 会开的「我们的域」对应的真实等级；不会开我们的域返回 {@code null}。
	 */
	private static Float desiredLevel(ServerPlayerEntity player) {
		// 1) 主鬼鬼相：白板红域 / 化相成无视·无闻的复制黑域
		if (GuiXiangState.isMainGuiXiang(player)) {
			if (!GuiXiangState.isActive(player)) {
				return (float) Math.max(1, Math.min(8, GuiXiangState.redDomainLevel(player)));
			}
			String type = GuiXiangState.activeType(player);
			if (ExistenceOrNothingness.WUSHI_GHOST.equals(type)
					|| ExistenceOrNothingness.WUWEN_GHOST.equals(type)) {
				return (float) GuiXiangDomain.copiedRestoreLevel(player);
			}
			// 化相成别的鬼：K 开的是本体域（鬼差 / 鬼风 …），等级不归我们定
			return null;
		}
		// 2) 鬼母灰白域 5.5（与 AddonDomainExtension.matches 的鬼母分支同条件）
		if (AddonDomainExtension.wouldOpenGuimu(player)) {
			return GuimuDomain.LEVEL;
		}
		// 3) 无闻 / 无视本体 K 黑域（2 / 4 层）
		if (AddonDomainExtension.isAddonDomainSource(player)) {
			int level = GuiyuDomainCompat.addonLevel(player);
			if (level <= 0) {
				level = GuiyuDomainCompat.LEVEL_SINGLE;
			}
			return (float) Math.max(1, Math.min(8, level));
		}
		return null;
	}

	private static void arm(ServerPlayerEntity player, float want) {
		UUID id = player.getUuid();
		Float prev = ARMED_LEVEL.get(id);
		if (prev != null && Math.abs(prev - want) < 1.0e-4f) {
			// 已预置过同一档：看 guiyu 实际读数还在不在（别被别的清理冲掉）
			float dl = GuiyuDomainCompat.auditDomainLevel(player);
			float ar = GuiyuDomainCompat.auditPlayerAr(player);
			if (dl >= 0f && Math.abs(dl - want) < 1.0e-3f && Math.abs(ar - want) < 1.0e-3f) {
				ARMED.add(id);
				return;
			}
		}
		if (Math.abs(want - Math.round(want)) < 1.0e-4f) {
			GuiyuDomainCompat.setPlayerLevel(player, Math.round(want));
		} else {
			GuiyuDomainCompat.setPlayerLevelFloat(player, want);
		}
		ARMED.add(id);
		ARMED_LEVEL.put(id, want);
		if (prev == null || Math.abs(prev - want) >= 1.0e-4f) {
			ExistenceOrNothingness.LOGGER.info(
					"[{}] {} 开域前域力预置：guiyu 域级/对抗度 = {}（未开域也按这座域的真实等级过开域门禁）| {}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(),
					String.format(java.util.Locale.ROOT, "%.1f/%.1f", want, want),
					GuiyuDomainCompat.auditLine(player));
		}
	}

	private static void disarm(ServerPlayerEntity player) {
		UUID id = player.getUuid();
		boolean was = ARMED.remove(id);
		ARMED_LEVEL.remove(id);
		if (!was) {
			return;
		}
		GuiyuDomainCompat.clearPlayerLevel(player);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 开域前域力预置已撤销（此刻 K 不再走本模组的域，guiyu 层数清回兜底）| {}",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(),
				GuiyuDomainCompat.auditLine(player));
	}

	/** 玩家下线：只清记账（不动 guiyu 表，角色数据由 guiyu 自己维护）。 */
	public static void forget(UUID id) {
		if (id != null) {
			ARMED.remove(id);
			ARMED_LEVEL.remove(id);
		}
	}

	/** 服务端停止：清空静态状态，换存档不串号。 */
	public static void clearAll() {
		ARMED.clear();
		ARMED_LEVEL.clear();
	}

	/** 这个玩家当前是否处于「预置」状态（只读，调试 / 日志用）。 */
	public static boolean isArmed(UUID id) {
		return id != null && ARMED.contains(id);
	}
}