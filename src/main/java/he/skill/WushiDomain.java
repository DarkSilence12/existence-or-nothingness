package he.skill;

import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.god.GodStore;
import com.xie.smfs.manager.GhostDomainManager;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 无视鬼的鬼域 —— <b>用本体自己的黑色鬼域效果</b>，不再另起一套。
 *
 * <h2>鬼域等级（1.11 起）</h2>
 * 和无闻鬼域同一套规则：
 * <ul>
 *   <li>只有无视 / 只有无闻 → <b>第 2 层</b>（黑域半径 96）；</li>
 *   <li>无闻 + 无视同时驾驭 → <b>第 4 层</b>（黑域半径 160）。</li>
 * </ul>
 * 不再按鬼的复苏等级开域（10 级鬼 = 352 格的域，和无视鬼 24 格的索敌半径
 * 完全脱节），层数同时写进鬼域附属，guiyu 的球和本体黑域一样大。
 *
 * <h2>为什么要注册本体扩展</h2>
 * 本体的内置鬼域开关里是一长串硬编码判断（{@code hasValidGhostEye} / {@code hasFogGhost}
 * / {@code MainGhostManager.isMainGhostType(SilentGhostEyeItem.class)} …），
 * 附属鬼永远进不去。所以本模组注册本体的 {@code GhostDomainExtension}，
 * 让 K 在<b>不需要切主鬼</b>的情况下也能开 / 关本鬼域（见 {@link AddonDomainExtension}）。
 *
 * <h2>为什么自己也要挂 TARGET</h2>
 * 本体的 {@code BlackGhostDomainEffect} 会在<i>没有</i> TARGET 时给玩家
 * 反复补「夜视」——张开鬼域反而看得更清楚，和「无视鬼让人失明」完全相反。
 * 同时挂上 TARGET 后，这段夜视逻辑被跳过，黑域才是真的黑。
 *
 * <h2>效果链</h2>
 * <pre>
 *   black_ghost_domain          黑雾 + 鬼域等级（amplifier = 等级-1）
 *   black_ghost_domain_target   标记「在鬼域里」，跳过夜视（自己 + 域内他人）
 * </pre>
 * 域内其他人由本体 {@code ServerTickHandler#updatePlayerGhostDomainEffects}
 * 每秒自动补 TARGET，不需要我们遍历。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiDomain {

	/** 鬼域最高层数（guiyu 上限 8）。 */
	public static final int MAX_DOMAIN_LEVEL = 8;

	/** 本体黑色鬼域：开鬼域的那个人身上的效果。 */
	private static final StatusEffect HOST_BLACK =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN;

	/** 本体黑色鬼域目标标记：挂上后不再被补夜视。 */
	private static final StatusEffect HOST_BLACK_TARGET =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET;

	private WushiDomain() {
	}

	/**
	 * 鬼域是否张开 —— 直接看本体的黑色鬼域效果，和本体所有判定同源。
	 *
	 * <p>神的黑域是「神域」本体，不是无视鬼域：排掉，避免无闻/无视的每秒 tick
	 * 把神域当成自己的域。
	 */
	public static boolean isActive(PlayerEntity player) {
		return player != null
				&& !GodStore.isGod(player.getUuid())
				&& player.hasStatusEffect(HOST_BLACK);
	}

	/** 当前鬼域层数（2 / 4）；没张开返回 0。 */
	public static int level(PlayerEntity player) {
		if (!isActive(player)) {
			return 0;
		}
		StatusEffectInstance effect = player.getStatusEffect(HOST_BLACK);
		return effect == null ? 0 : effect.getAmplifier() + 1;
	}

	/**
	 * 张开鬼域。
	 *
	 * <p>层数自动取：双鬼 4、单鬼 2；黑域振幅与 guiyu 层数同源。
	 */
	public static void open(ServerPlayerEntity player) {
		// 神域是第 8 层的真域，不能被附属鬼域顶成第 2 / 4 层
		if (GodStore.isGod(player.getUuid())) {
			return;
		}
		int wanted = GuiyuDomainCompat.addonLevel(player);
		if (wanted <= 0) {
			wanted = GuiyuDomainCompat.LEVEL_SINGLE;
		}
		int level = Math.max(1, Math.min(wanted, MAX_DOMAIN_LEVEL));
		// 本体黑域：永久，amplifier 从 0 开始
		player.addStatusEffect(new StatusEffectInstance(
				HOST_BLACK, Integer.MAX_VALUE, level - 1,
				false, false, true));
		// 自己也算「域内目标」：跳过本体黑域自带的那层夜视
		player.addStatusEffect(new StatusEffectInstance(
				HOST_BLACK_TARGET, Integer.MAX_VALUE, level - 1,
				false, false, true));
		// 双鬼共鸣：无视 + 无闻同时驾驭时，开域即飞行
		WuwenFlight.onDomainOpened(player);
		// 写进鬼域附属：无闻/无视第 2 层、双鬼第 4 层
		GuiyuDomainCompat.setPlayerLevel(player, level);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 张开了 {} 级无视鬼域 | guiyu 等级核对 {}",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), level,
				GuiyuDomainCompat.auditLine(player));
	}

	/** 收起鬼域：先收掉失明 / 感受，再交给本体清理效果 / 目标 / 能力。 */
	public static void close(ServerPlayerEntity player) {
		// 神的黑域是真正的神域，不能被「收无视鬼域」顺手关掉
		if (GodStore.isGod(player.getUuid())) {
			return;
		}
		WushiSkillController.onDomainClosed(player);
		// 黑域是共用的：顺手结束无闻鬼的感受
		WuwenSkillController.onDomainClosed(player);
		WuwenFlight.revoke(player);
		try {
			GhostDomainManager.disableGhostDomain(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 收起鬼域时本体清理失败，改为手动清理",
					ExistenceOrNothingness.MOD_ID, t);
		}
		player.removeStatusEffect(HOST_BLACK);
		player.removeStatusEffect(HOST_BLACK_TARGET);
		GuiyuDomainCompat.clearPlayerLevel(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 收起了无视鬼域",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}
}
