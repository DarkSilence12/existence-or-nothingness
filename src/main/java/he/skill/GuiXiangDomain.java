package he.skill;

import com.xie.smfs.registry.ModEffects;
import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼相的两套鬼域。
 *
 * <h2>白板红域</h2>
 * 没化相时按 K 张开鬼相自己的暗红鬼域，层数按 guiyu 鬼眼表
 * （最大灵异强度分档，整体比鬼眼表低一层，最高 8 层；guiyu 域级上限就是 8）。
 * 1.20.91：红域开着期间每秒对账一次 —— 最大灵异强度跨档时自动把层数刷新上去（不关域重开）。
 *
 * <h2>化相复制域</h2>
 * 化相成无视 / 无闻时，按 K 张开它们的黑色鬼域（2 / 4 层）。
 * 化相成无念 / 无形 / 无我时没有鬼域，按 K 提示「这个相没有鬼域」。
 *
 * <p>鬼相的红域与复制域互斥：开始化相会把红域收掉；解除化相会把复制域收掉。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangDomain {

	private static final StatusEffect RED = ModEffects.RED_GHOST_DOMAIN;
	private static final StatusEffect RED_TARGET = ModEffects.RED_GHOST_DOMAIN_TARGET;
	private static final StatusEffect BLACK = ModEffects.BLACK_GHOST_DOMAIN;
	private static final StatusEffect BLACK_TARGET = ModEffects.BLACK_GHOST_DOMAIN_TARGET;

	/** 哪些玩家的红域 / 复制域是鬼相开的；切主鬼时要能只收自己开的那一座。 */
	private static final Set<UUID> RED_OPEN = new HashSet<>();
	private static final Set<UUID> COPIED_OPEN = new HashSet<>();

	private GuiXiangDomain() {
	}

	// ------------------------------------------------------------------
	// 红域
	// ------------------------------------------------------------------

	public static boolean isRedActive(PlayerEntity player) {
		return player != null && player.hasStatusEffect(RED);
	}

	public static int redLevel(PlayerEntity player) {
		if (!isRedActive(player)) {
			return 0;
		}
		StatusEffectInstance effect = player.getStatusEffect(RED);
		return effect == null ? 0 : effect.getAmplifier() + 1;
	}

	public static void openRed(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		int level = GuiXiangState.redDomainLevel(player);
		level = Math.max(1, Math.min(8, level));
		player.addStatusEffect(new StatusEffectInstance(
				RED, Integer.MAX_VALUE, level - 1, false, false, true));
		player.addStatusEffect(new StatusEffectInstance(
				RED_TARGET, Integer.MAX_VALUE, level - 1, false, false, true));
		RED_OPEN.add(player.getUuid());
		GuiyuDomainCompat.setPlayerLevel(player, level);
		// 关键：告诉 guiyu 这座域是鬼相开的，不是鬼眼域。
		// 鬼相红域和鬼眼红域共用 RED_GHOST_DOMAIN，没有这个来源标记，
		// 身上带鬼眼的玩家会把鬼相的 8 层红域误判成鬼眼域，放出范围重启。
		GuiyuDomainCompat.setGuiXiangSource(player);
		player.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".guixiang.red_domain", level)
				.formatted(Formatting.DARK_RED), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 张开鬼相红域（第 {} 层，最大灵异强度 {}）| guiyu 等级核对 {}",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), level,
				Math.round(GuiXiangState.redDomainLevel(player) == level ? effectiveMaxSpirit(player) : 0),
				GuiyuDomainCompat.auditLine(player));
	}

	public static void closeRed(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		player.removeStatusEffect(RED);
		player.removeStatusEffect(RED_TARGET);
		RED_OPEN.remove(player.getUuid());
		if (!isCopiedActive(player)) {
			GuiyuDomainCompat.clearPlayerLevel(player);
			GuiyuDomainCompat.clearPlayerSource(player);
		}
	}

	// ------------------------------------------------------------------
	// 复制域（无视 / 无闻黑域）
	// ------------------------------------------------------------------

	public static boolean isCopiedActive(PlayerEntity player) {
		return player != null && player.hasStatusEffect(BLACK);
	}

	public static int copiedLevel(PlayerEntity player) {
		if (!isCopiedActive(player)) {
			return 0;
		}
		StatusEffectInstance effect = player.getStatusEffect(BLACK);
		return effect == null ? 0 : effect.getAmplifier() + 1;
	}

	/**
	 * 化相成无视 / 无闻时张开对应的黑域。
	 *
	 * @return 是否真的张开了
	 */
	public static boolean openCopied(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		String type = GuiXiangState.activeType(player);
		if (!ExistenceOrNothingness.WUSHI_GHOST.equals(type)
				&& !ExistenceOrNothingness.WUWEN_GHOST.equals(type)) {
			// 这个相自己没有黑域：安静返回，交给上层的本体域 / 玩家已有域兜底。
			return false;
		}
		int level = GuiyuDomainCompat.addonLevel(player);
		if (level <= 0) {
			level = GuiyuDomainCompat.LEVEL_SINGLE;
		}
		level = Math.max(1, Math.min(4, level));
		player.addStatusEffect(new StatusEffectInstance(
				BLACK, Integer.MAX_VALUE, level - 1, false, false, true));
		player.addStatusEffect(new StatusEffectInstance(
				BLACK_TARGET, Integer.MAX_VALUE, level - 1, false, false, true));
		COPIED_OPEN.add(player.getUuid());
		GuiyuDomainCompat.setPlayerLevel(player, level);
		GuiyuDomainCompat.setGuiXiangSource(player);
		player.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".guixiang.copied_domain", level)
				.formatted(Formatting.DARK_GRAY), true);
		return true;
	}

	public static void closeCopied(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		player.removeStatusEffect(BLACK);
		player.removeStatusEffect(BLACK_TARGET);
		COPIED_OPEN.remove(player.getUuid());
		GuiyuDomainCompat.clearPlayerLevel(player);
		if (!isRedActive(player)) {
			GuiyuDomainCompat.clearPlayerSource(player);
		}
	}

	// ------------------------------------------------------------------
	// 收尾
	// ------------------------------------------------------------------

	/**
	 * K 关域走的是本体 {@code disableGhostDomain}，不会回调我们的 close。
	 * 这里每秒兜一次：主鬼是鬼相、身上却没有红域 / 黑域时，把 guiyu 层数清回 1。
	 */
	public static void maintain(ServerPlayerEntity player) {
		if (player == null || !GuiXiangState.isMainGuiXiang(player)) {
			return;
		}
		if (isRedActive(player) || isCopiedActive(player)) {
			// guiyu 的 SourceOverride 只保 120 秒，60 秒续一次。
			GuiyuDomainCompat.refreshGuiXiangSource(player);
			// 1.20.91：红域层数原来只在 openRed 瞬间算一次，域开着时最大灵异强度跨档不会刷新。
			// 这里每秒对账一次，鬼相自己开的红域按当前最大灵异强度重算层数并同步到本体效果 + guiyu。
			syncRedLevel(player);
			return;
		}
		try {
			if (GuiyuDomainCompat.playerLevel(player) > 1) {
				GuiyuDomainCompat.clearPlayerLevel(player);
			}
		} catch (Throwable ignored) {
			// guiyu 不可用
		}
		GuiyuDomainCompat.clearPlayerSource(player);
	}

	/**
	 * 1.20.91：红域开着期间的对账刷新。
	 *
	 * <p>只处理「鬼相自己开的」红域（{@link #RED_OPEN} 记账），本体 / 化相桥接 / 鬼眼自己开的红域不碰。
	 * 最大灵异强度跨过下一档（{@link GuiXiangState#redDomainLevel}）时，重写
	 * {@code RED_GHOST_DOMAIN} / {@code RED_GHOST_DOMAIN_TARGET} 的 amplifier 并同步 guiyu 层数，
	 * 不关域重开（不触发关域动画 / 不丢其他域状态）。
	 */
	private static void syncRedLevel(ServerPlayerEntity player) {
		if (player == null || !RED_OPEN.contains(player.getUuid()) || !isRedActive(player)) {
			return;
		}
		int cur = redLevel(player);
		int want = Math.max(1, Math.min(8, GuiXiangState.redDomainLevel(player)));
		if (want == cur) {
			return;
		}
		// 本体 StatusEffectInstance.upgrade 只升不降：先摘再挂，升 / 降都能落到目标层。
		player.removeStatusEffect(RED);
		player.removeStatusEffect(RED_TARGET);
		player.addStatusEffect(new StatusEffectInstance(
				RED, Integer.MAX_VALUE, want - 1, false, false, true));
		player.addStatusEffect(new StatusEffectInstance(
				RED_TARGET, Integer.MAX_VALUE, want - 1, false, false, true));
		GuiyuDomainCompat.setPlayerLevel(player, want);
		GuiyuDomainCompat.setGuiXiangSource(player);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 鬼相红域层数随最大灵异强度刷新：第 {} 层 → 第 {} 层（最大灵异强度 {}）| guiyu 等级核对 {}",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), cur, want,
				Math.round(effectiveMaxSpirit(player)), GuiyuDomainCompat.auditLine(player));
	}

	/**
	 * 本体 K 关域不会回调 {@link #closeRed} / {@link #closeCopied}，
	 * 效果已经没了就把归属记录一起清掉，避免之后切主鬼时误关别人的域。
	 */
	public static void forgetClosed(PlayerEntity player) {
		if (player == null) {
			return;
		}
		if (!isRedActive(player)) {
			RED_OPEN.remove(player.getUuid());
		}
		if (!isCopiedActive(player)) {
			COPIED_OPEN.remove(player.getUuid());
		}
	}

	/**
	 * 主鬼切走时只收「鬼相自己开的」那座域。
	 *
	 * <p>不能无脑 remove 黑域效果：玩家可能切到无视 / 无闻后重新按 K，
	 * 那座黑域是它们自己的，鬼相不能顺手关掉。这里靠 {@link #RED_OPEN} /
	 * {@link #COPIED_OPEN} 记录归属。
	 */
	public static void closeIfNotMain(ServerPlayerEntity player) {
		if (player == null || GuiXiangState.isMainGuiXiang(player)) {
			return;
		}
		if (COPIED_OPEN.contains(player.getUuid())) {
			closeCopied(player);
		}
		if (RED_OPEN.contains(player.getUuid())) {
			closeRed(player);
		}
	}

	/** 服务端停止时清空归属记录，避免换存档后误关新局的域。 */
	public static void clearAll() {
		RED_OPEN.clear();
		COPIED_OPEN.clear();
	}

	private static double effectiveMaxSpirit(PlayerEntity player) {
		return com.xie.smfs.common.events.PlayerEvents.getMaxSpirit(player)
				+ com.xie.smfs.common.events.PlayerEvents.getSpiritAttribute(
				player, com.xie.smfs.effect.SpiritAttributes.TEMP_MAX_SPIRIT);
	}
}
