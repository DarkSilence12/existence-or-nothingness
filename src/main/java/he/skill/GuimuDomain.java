package he.skill;

import com.xie.smfs.manager.GhostDomainManager;
import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.god.GodStore;
import he.player.PlayerFlags;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母的鬼域 —— 灰白域，<b>5.5 级</b>。
 *
 * <p>1.20.71 起画面交给 <b>guiyu 原生鬼域渲染器</b>画「灰白色」，本模组不再自绘任何灰白天空 / 域幕 / 雾：
 * <ul>
 *   <li><b>底子</b>：本体（smfs 26.11.7）自带的灰域效果 {@code GRAY_GHOST_DOMAIN}（第 5 层做范围底子，
 *       并让 guiyu 的 {@code SmfsIntegration.isGhostDomainActive} 认这座域）+ guiyu 浮点层数 5.5；</li>
 *   <li><b>灰白配色</b>：本类在开域时把 guiyu 玩家域色钉成 {@link GuiyuDomainCompat#PALETTE_GUIMU}
 *       （{@code "guimu_gray"}，guiyu 公开 API {@code registerColor} 注册的<b>白雾模式（mode=1）+ 灰白配色</b>
 *       调色板：tint (0.93,0.94,0.96)、skyTop (0.80,0.81,0.83)、skyBottom (0.62,0.63,0.66) …）。
 *       不用内置 {@code gray}（index 4）：那套是暗灰（skyTop 0.05 近黑）→ 展开前段发黑，正是用户否掉的黑色；</li>
 *   <li><b>渲染</b>：guiyu 服务端 {@code GhostDomainSync} 把玩家域快照的颜色号写成
 *       {@code colorIndex("guimu_gray")}（≥ 10，没有独立渲染器实例，走「调色板直取」分支），客户端
 *       {@code RedGhostDomainRenderHandler.renderBlockDomain} → {@code DomainPalette.of(色号)} →
 *       guiyu 原生 {@code ghost_domain} 着色器的白雾分支 → 灰白天空 / 灰白雾团 / 灰白域膜；</li>
 *   <li><b>展开 / 收起动画（guiyu 原生）</b>：开域 = 快照到达后 {@code otherGameTime(域主)} 0→5 秒
 *       （{@code domainOpenSpeed}，主半径生长 + {@code smoothstep(0,1,U_GameTime)} 淡入）；关域 = 快照从
 *       {@code get()} 掉进 {@code getClosing()}，{@code closeStartGameTime × (1 - goneAge / closeSeconds)}
 *       1.2 秒收拢。本模组不压 guiyu 灰槽 / 本调色板渲染器、不摘它的快照（见 {@code DomainRender}）；</li>
 *   <li><b>对外可见</b>：开域时给域主打开 guiyu 的 {@code outline}（域外玩家也能看到这座域），关域时关掉；</li>
 *   <li><b>5.5 级</b>：本体效果 amplifier 只有整数，用第 5 层做范围底子；guiyu 的浮点层数表写 5.5。</li>
 * </ul>
 *
 * <p>不给自己挂 TARGET：本体 {@code GrayGhostDomainEffect} 对 TARGET 持有者施加
 * {@code SPIRIT_EROSION}；域内其他玩家的 TARGET 由本体 {@code ServerTickHandler} 自己发。
 *
 * <p>用 {@link PlayerFlags} 打一个 {@code guimu_domain} 标记，区分
 * 「鬼母开的灰域」和本体别的灰域（例如鬼雾 / 鬼烟）。重登后标记还在，
 * 只要灰域效果还挂着，{@link GuimuSkillController} 每秒会把 5.5 与灰白调色板色号补回去；
 * 旧版（1.20.69-）存档里带标记 + 黑域效果的，下次刷新时自动迁移成灰域。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuDomain {

	/** 鬼母鬼域等级。 */
	public static final float LEVEL = 5.5f;

	/** 本体灰域用第 5 层做底子（5.5 的整数部分）。 */
	private static final int BASE_EFFECT_LEVEL = 5;

	/** guiyu 鬼母灰白域调色板 id（1.20.71，白雾模式 + 灰白配色；见 {@link GuiyuDomainCompat#PALETTE_GUIMU}）。 */
	public static final String PALETTE_GUIMU = GuiyuDomainCompat.PALETTE_GUIMU;

	/** 调色板没注册上时的兜底：guiyu 内置灰槽色号（暗灰，至少是「灰」不是黑）。 */
	private static final String PALETTE_GRAY_FALLBACK = "gray";

	/** 本体灰白域效果（opener 本体）。 */
	private static final StatusEffect HOST_GRAY =
			com.xie.smfs.registry.ModEffects.GRAY_GHOST_DOMAIN;

	/** 本体灰白域目标标记（域内其他玩家用；鬼母自己不挂）。 */
	private static final StatusEffect HOST_GRAY_TARGET =
			com.xie.smfs.registry.ModEffects.GRAY_GHOST_DOMAIN_TARGET;

	/** 旧版（1.20.69-）底子：仅用于迁移 / 兜底清理，不再挂。 */
	private static final StatusEffect LEGACY_BLACK =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN;
	private static final StatusEffect LEGACY_BLACK_TARGET =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET;

	/** 本体「沉默」（鬼差的鬼域攻击）—— 它会在玩家带沉默时每 tick 调 disableGhostDomain 强关鬼域。 */
	private static final StatusEffect SILENCE = com.xie.smfs.registry.ModEffects.SILENCE;

	/**
	 * 1.20.92：被鬼差沉默强关的鬼母灰白域。
	 *
	 * <p>被强关后 guiyu 的 5.5 / 调色板 / 对抗度会回落到开域鬼兜底（dl 3.0 / ar 1.0），
	 * guiyu 的开域门禁（{@code scaleForPlayer <= 0}）就会按 1.0 < 鬼差对抗度 2.5 判「鬼域被压制」并把 K 锁死。
	 * 这里记一笔：沉默期间保住 guiyu 写入，沉默一结束自动复位重开。
	 */
	private static final Set<UUID> PENDING_RESTORE = new HashSet<>();

	private GuimuDomain() {
	}

	/** 当前这座灰域是不是鬼母开的。 */
	public static boolean isActive(PlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return false;
		}
		return player.hasStatusEffect(HOST_GRAY)
				&& PlayerFlags.guimuDomain(player.getUuid());
	}

	/** 张开鬼母灰白域；K 键由 {@link AddonDomainExtension} 接到这里。 */
	public static void open(ServerPlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return;
		}
		PlayerFlags.markGuimuDomain(player.getUuid());
		PENDING_RESTORE.remove(player.getUuid());
		// 旧版黑域底子先清掉（1.20.69 存档里还挂着黑域效果的情况），别让黑槽跟着一起亮
		removeLegacyBlack(player);
		// 自己身上绝不能带 TARGET：本体 GrayGhostDomainEffect 对 TARGET 持有者施加 SPIRIT_EROSION
		player.removeStatusEffect(HOST_GRAY_TARGET);
		// 灰白域底子：本体灰域第 5 层（灰雾 + 灰白天空 + 灰白膜）；5.5 由 guiyu 浮点表表达
		player.addStatusEffect(new StatusEffectInstance(
				HOST_GRAY, Integer.MAX_VALUE, BASE_EFFECT_LEVEL - 1,
				false, false, true));
		applyGuiyuGray(player);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] {} 张开了鬼母灰白域（{} 级 · 本体灰域第 {} 层 + guiyu 原生调色板 {} 颜色号={}）| guiyu 等级核对 {}",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), LEVEL, BASE_EFFECT_LEVEL,
				PALETTE_GUIMU, GuiyuDomainCompat.guimuPaletteIndex(),
				GuiyuDomainCompat.auditLine(player));
	}

	/** 收起鬼母灰白域：清灰域效果、清浮点层数、清调色板钉色、关 outline、清标记。 */
	public static void close(ServerPlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return;
		}
		player.removeStatusEffect(HOST_GRAY);
		player.removeStatusEffect(HOST_GRAY_TARGET);
		removeLegacyBlack(player);
		PlayerFlags.clearGuimuDomain(player.getUuid());
		PENDING_RESTORE.remove(player.getUuid());
		GuiyuDomainCompat.clearPlayerLevel(player);
		GuiyuDomainCompat.clearPlayerColor(player);
		GuiyuDomainCompat.setOutline(player.getUuid(), false);
		try {
			GhostDomainManager.disableGhostDomain(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 收起鬼母灰白域时本体清理失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		DomainExtensionState.forget(player.getUuid());
		ExistenceOrNothingness.LOGGER.info("[{}] {} 收起了鬼母灰白域",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	/**
	 * 每秒补一次：灰域还在就续 5.5 + 灰白调色板色号 + outline；旧版黑域存档自动迁到灰域；
	 * 灰域没了就把残留标记 / 层数 / 钉色 / outline 清掉。
	 *
	 * <p>本体 K 关域走 {@code GhostDomainManager.disableGhostDomain}，它不会回调
	 * {@link #close}（也不清自己身上的 TARGET）；所以这里每秒轮询对账：
	 * 发现灰域效果已消失时，顺手把自己身上残留的 TARGET、浮点层数、钉色、outline、
	 * {@link DomainExtensionState} 开域记录一起清掉，收起后 1 秒内干净。
	 */
	public static void refresh(ServerPlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return;
		}
		boolean flagged = PlayerFlags.guimuDomain(player.getUuid());
		if (player.hasStatusEffect(HOST_GRAY)) {
			PENDING_RESTORE.remove(player.getUuid());
			if (flagged) {
				if (player.hasStatusEffect(HOST_GRAY_TARGET)) {
					// TARGET 是本体发给「域内其他玩家」的；自己身上带会吃到 SPIRIT_EROSION，兜底摘掉
					player.removeStatusEffect(HOST_GRAY_TARGET);
				}
				applyGuiyuGray(player);
			}
			return;
		}
		// 1.20.69 及以前的存档：标记还在、底子还是黑域 → 自动迁到灰域，别掉回黑槽
		if (flagged && player.hasStatusEffect(LEGACY_BLACK)) {
			player.removeStatusEffect(LEGACY_BLACK_TARGET);
			player.removeStatusEffect(HOST_GRAY_TARGET);
			player.addStatusEffect(new StatusEffectInstance(
					HOST_GRAY, Integer.MAX_VALUE, BASE_EFFECT_LEVEL - 1,
					false, false, true));
			removeLegacyBlack(player);
			applyGuiyuGray(player);
			ExistenceOrNothingness.LOGGER.info(
					"[{}] {} 的鬼母灰白域已从旧版黑域底子迁到本体灰域第 {} 层 + guiyu 原生调色板 {}（{} 级）",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(),
					BASE_EFFECT_LEVEL, PALETTE_GUIMU, LEVEL);
			return;
		}
		if (flagged) {
			// 1.20.92：被鬼差的「沉默」强关（本体 SilenceEffect 每 tick 调 disableGhostDomain）——
			// 沉默期间保住 guiyu 的 5.5 / 灰白调色板 / outline / 对抗度（否则回落到兜底 ar 1.0 会被 guiyu 门禁判「鬼域被压制」），
			// 沉默一结束自动把灰白域复位重开。
			if (player.hasStatusEffect(SILENCE)) {
				PENDING_RESTORE.add(player.getUuid());
				applyGuiyuGray(player);
				return;
			}
			if (PENDING_RESTORE.contains(player.getUuid())) {
				player.removeStatusEffect(HOST_GRAY_TARGET);
				player.addStatusEffect(new StatusEffectInstance(
						HOST_GRAY, Integer.MAX_VALUE, BASE_EFFECT_LEVEL - 1,
						false, false, true));
				applyGuiyuGray(player);
				PENDING_RESTORE.remove(player.getUuid());
				ExistenceOrNothingness.LOGGER.info(
						"[{}] {} 鬼母灰白域被外力强关（鬼差沉默结束），已自动复位重开（{} 级 · 本体灰域第 {} 层）| guiyu 等级核对 {}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), LEVEL,
						BASE_EFFECT_LEVEL, GuiyuDomainCompat.auditLine(player));
				return;
			}
			PlayerFlags.clearGuimuDomain(player.getUuid());
			GuiyuDomainCompat.clearPlayerLevel(player);
			GuiyuDomainCompat.clearPlayerColor(player);
			GuiyuDomainCompat.setOutline(player.getUuid(), false);
			// 本体关域不清自己的 TARGET；扩展开域记录也在这里一并收回
			player.removeStatusEffect(HOST_GRAY_TARGET);
			removeLegacyBlack(player);
			DomainExtensionState.forget(player.getUuid());
			// 1.20.93：收起后立刻按「开域前域力预置」把 5.5 重新挂上（或按最新状态撤销）——
			// 别让 guiyu 的开域门禁（scaleForPlayer）在收起后的空窗里按兜底 ar 1.0 判「鬼域被压制」。
			DomainPreArm.tick(player);
		}
	}

	/** 服务端停止时清空等待复位记录。 */
	public static void clearAllPending() {
		PENDING_RESTORE.clear();
	}

	/** 玩家离线时清掉等待复位记录（避免重登后把沉默期被强关的灰白域又自动开出来）。 */
	public static void clearPending(UUID id) {
		if (id != null) {
			PENDING_RESTORE.remove(id);
		}
	}

	/**
	 * 把 guiyu 的 5.5 浮点层数、鬼母灰白域调色板色号（{@code guimu_gray}）、outline 一起钉好。
	 *
	 * <p>色号就是 guiyu 原生渲染器的取色依据：服务端 {@code GhostDomainSync} 把
	 * {@code colorIndex("guimu_gray")} 写进玩家域快照 → 客户端
	 * {@code RedGhostDomainRenderHandler} 按这个号取 {@code DomainPalette.of(号)}（白雾模式灰白配色）绘制。
	 */
	private static void applyGuiyuGray(ServerPlayerEntity player) {
		GuiyuDomainCompat.setPlayerLevelFloat(player, LEVEL);
		String paletteId = GuiyuDomainCompat.guimuPaletteIndex() >= 0 ? PALETTE_GUIMU : PALETTE_GRAY_FALLBACK;
		GuiyuDomainCompat.setPlayerColor(player, paletteId);
		GuiyuDomainCompat.setOutline(player.getUuid(), true);
	}

	/** 清掉旧版黑域底子（以及可能残留的黑域 TARGET）。 */
	private static void removeLegacyBlack(ServerPlayerEntity player) {
		if (player.hasStatusEffect(LEGACY_BLACK)) {
			player.removeStatusEffect(LEGACY_BLACK);
		}
		if (player.hasStatusEffect(LEGACY_BLACK_TARGET)) {
			player.removeStatusEffect(LEGACY_BLACK_TARGET);
		}
	}
}