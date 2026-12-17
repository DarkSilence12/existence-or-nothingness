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

/**
 * 鬼母的鬼域 —— 灰白域，<b>5.5 级</b>。
 *
 * <p>本体的黑域层数是整数（amplifier + 1），5.5 无法直接塞进效果里；
 * 所以这里做两层：
 * <ul>
 *   <li>本体 {@code BLACK_GHOST_DOMAIN} 用第 5 层做视觉 / 范围底子；</li>
 *   <li>guiyu 的浮点表写 5.5，真正按 5.5 级算域的地方读浮点表。</li>
 * </ul>
 *
 * <p>用 {@link PlayerFlags} 打一个 {@code guimu_domain} 标记，区分
 * 「鬼母开的黑域」和「无闻 / 无视 / 本体鬼开的黑域」。重登后标记还在，
 * 只要黑域效果还挂着，{@link GuimuSkillController} 每秒会把 5.5 补回去。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuDomain {

	/** 鬼母鬼域等级。 */
	public static final float LEVEL = 5.5f;

	/** 本体黑域用第 5 层做底子（5.5 的整数部分）。 */
	private static final int BASE_EFFECT_LEVEL = 5;

	/** 玩家标记：这座黑域是鬼母开的（PlayerFlags 持久化，重登不丢）。 */
	public static final String FLAG_KEY = "guimu_domain";

	private static final StatusEffect HOST_BLACK =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN;

	private static final StatusEffect HOST_BLACK_TARGET =
			com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET;

	private GuimuDomain() {
	}

	/** 当前这座黑域是不是鬼母开的。 */
	public static boolean isActive(PlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return false;
		}
		return player.hasStatusEffect(HOST_BLACK)
				&& PlayerFlags.guimuDomain(player.getUuid());
	}

	/** 张开鬼母鬼域；K 键由 {@link AddonDomainExtension} 接到这里。 */
	public static void open(ServerPlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return;
		}
		PlayerFlags.markGuimuDomain(player.getUuid());
		// 黑域底子：5 级视觉，5.5 由 guiyu 浮点表表达
		player.addStatusEffect(new StatusEffectInstance(
				HOST_BLACK, Integer.MAX_VALUE, BASE_EFFECT_LEVEL - 1,
				false, false, true));
		player.addStatusEffect(new StatusEffectInstance(
				HOST_BLACK_TARGET, Integer.MAX_VALUE, BASE_EFFECT_LEVEL - 1,
				false, false, true));
		GuiyuDomainCompat.setPlayerLevelFloat(player, LEVEL);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 张开了鬼母灰白域（{} 级）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), LEVEL);
	}

	/** 收起鬼母鬼域：清效果、清浮点层数、清标记。 */
	public static void close(ServerPlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return;
		}
		player.removeStatusEffect(HOST_BLACK);
		player.removeStatusEffect(HOST_BLACK_TARGET);
		PlayerFlags.clearGuimuDomain(player.getUuid());
		GuiyuDomainCompat.clearPlayerLevel(player);
		try {
			GhostDomainManager.disableGhostDomain(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 收起鬼母鬼域时本体清理失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 收起了鬼母灰白域",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	/**
	 * 每秒补一次：黑域还在就续 5.5；黑域没了就把残留标记 / 层数 / 目标标记清掉。
	 *
	 * <p>本体 K 关域走 {@code GhostDomainManager.disableGhostDomain}，它不会回调
	 * {@link #close}；字节码核实该方法只清理周围其他玩家身上的
	 * {@code BLACK_GHOST_DOMAIN_TARGET}（{@code removeTargetGhostDomainFromOtherPlayers}），
	 * 不清开域者自己身上的 TARGET。这与 {@link GuiXiangDomain#maintain} /
	 * {@code forgetClosed} 的「K 关域不回调 close，每秒轮询对账」是同一套兜底思路。
	 * 所以这里在发现 {@code BLACK_GHOST_DOMAIN} 效果已消失时，顺手把自己身上残留的
	 * TARGET、浮点层数、{@link DomainExtensionState} 开域记录一起清掉，收起后 1 秒内干净，
	 * 不依赖 {@code AddonDomainRevival} 的 3 秒周期兜底。
	 */
	public static void refresh(ServerPlayerEntity player) {
		if (player == null || GodStore.isGod(player.getUuid())) {
			return;
		}
		if (player.hasStatusEffect(HOST_BLACK)) {
			if (PlayerFlags.guimuDomain(player.getUuid())) {
				GuiyuDomainCompat.setPlayerLevelFloat(player, LEVEL);
			}
			return;
		}
		if (PlayerFlags.guimuDomain(player.getUuid())) {
			PlayerFlags.clearGuimuDomain(player.getUuid());
			GuiyuDomainCompat.clearPlayerLevel(player);
			// 本体关域不清自己的 TARGET；扩展开域记录也在这里一并收回
			player.removeStatusEffect(HOST_BLACK_TARGET);
			DomainExtensionState.forget(player.getUuid());
		}
	}
}