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
 * 无闻鬼的鬼域 —— 复用本体的黑色鬼域效果，层数固定由「驾驭了几只」决定。
 *
 * <p>无闻鬼的鬼域<b>本身不提供飞行</b>：单独驾驭无闻鬼时，
 * 这里只挂黑雾和域内标记，不碰 {@code allowFlying}。
 * 飞行由 {@link WuwenFlight} 在「无闻鬼 + 无视鬼」同时存在时额外授予。
 *
 * <h2>鬼域等级（1.11 起）</h2>
 * 不再拿「鬼的复苏等级」当域等级 —— 鬼 10 级时那是 352 格的域，
 * 和无闻鬼自身的索敌半径完全不是一个量级。现在固定：
 * <ul>
 *   <li>只有无闻 / 只有无视 → <b>第 2 层</b>（黑域半径 96）；</li>
 *   <li>无闻 + 无视同时驾驭 → <b>第 4 层</b>（黑域半径 160）。</li>
 * </ul>
 * 同一个数字会通过 {@link GuiyuDomainCompat} 写进鬼域附属，guiyu 画的球
 * 和本体的黑域半径因此始终一致（它按 {@code 64 + (层数-1)*32} 算）。
 *
 * <h2>为什么要注册本体扩展</h2>
 * 本体的开关里有一长串硬编码的内置鬼判断，附属鬼按 K 会被静默丢弃；
 * 所以注册本体的 {@code GhostDomainExtension}，让 K 在<b>不要求主鬼是无闻/无视</b>
 * 的情况下也能开 / 关本鬼域（见 {@link AddonDomainExtension}）。
 *
 * <p>为什么要挂 {@code black_ghost_domain_target}：本体黑域在没有 TARGET 时
 * 会给玩家反复补夜视，等于把黑雾废掉；挂上 TARGET 后这段逻辑被跳过。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwenDomain {

	/** 鬼域最高层数（guiyu 上限 8）。 */
	public static final int MAX_DOMAIN_LEVEL = 8;

	private static final StatusEffect HOST_BLACK =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN;

	private static final StatusEffect HOST_BLACK_TARGET =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET;

	private WuwenDomain() {
	}

	/**
	 * 鬼域是否张开 —— 直接看本体的黑色鬼域效果。
	 *
	 * <p>神的黑域是「神域」本体（见 {@link he.god.domain.DomainServer}），
	 * 不是无闻鬼域：这里必须排掉，否则神域会被无闻 / 无视的每秒 tick
	 * 当成自己的域，重复挂失明 / 断听。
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
	 * 张开无闻鬼域。
	 *
	 * <p>层数自动取：双鬼 4、单鬼 2。黑域振幅与 guiyu 层数用同一个值，
	 * 保证两边的域半径对得上。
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
		player.addStatusEffect(new StatusEffectInstance(
				HOST_BLACK, Integer.MAX_VALUE, level - 1,
				false, false, true));
		player.addStatusEffect(new StatusEffectInstance(
				HOST_BLACK_TARGET, Integer.MAX_VALUE, level - 1,
				false, false, true));

		// 双鬼共鸣：无闻 + 无视同时驾驭才允许飞行；单独无闻不会给
		WuwenFlight.onDomainOpened(player);
		// 写进鬼域附属：无闻/无视第 2 层、双鬼第 4 层
		GuiyuDomainCompat.setPlayerLevel(player, level);

		ExistenceOrNothingness.LOGGER.info("[{}] {} 张开了 {} 级无闻鬼域 | guiyu 等级核对 {}",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), level,
				GuiyuDomainCompat.auditLine(player));
	}

	/** 收起鬼域：先收掉两个鬼的域内状态，再交给本体清理效果 / 能力。 */
	public static void close(ServerPlayerEntity player) {
		// 神的黑域是真正的神域，不能被「收无闻鬼域」顺手关掉
		if (GodStore.isGod(player.getUuid())) {
			return;
		}
		WuwenSkillController.onDomainClosed(player);
		// 黑域是共用的：如果玩家之前开着无视鬼域、中途切主鬼再收域，
		// 只清他自己身上的失明 / 感受，不清周围生物
		WushiSkillController.onForeignDomainClosed(player);
		WuwenFlight.revoke(player);
		try {
			GhostDomainManager.disableGhostDomain(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 收起无闻鬼域时本体清理失败，改为手动清理",
					ExistenceOrNothingness.MOD_ID, t);
		}
		player.removeStatusEffect(HOST_BLACK);
		player.removeStatusEffect(HOST_BLACK_TARGET);
		GuiyuDomainCompat.clearPlayerLevel(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 收起了无闻鬼域",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}
}
