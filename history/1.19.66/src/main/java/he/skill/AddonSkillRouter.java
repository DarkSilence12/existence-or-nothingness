package he.skill;

import he.ExistenceOrNothingness;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 按键意图分发器。
 *
 * <p>本体的 V/G/N/J 技能派发只认「主鬼」；K（鬼域开关）走本体的
 * {@code GhostDomainExtension}，不经过这里。
 * 这里只做一件事：<b>主鬼是本模组的鬼，才接管技能</b>。
 *
 * <ul>
 *   <li>主鬼是无闻鬼 → {@link WuwenSkillController}</li>
 *   <li>主鬼是无视鬼 → {@link WushiSkillController}</li>
 *   <li>主鬼是无念鬼 → {@link WunianSkillController}</li>
 *   <li>主鬼是无形鬼 → {@link WuxingSkillController}</li>
 *   <li>主鬼是本体 / 其它附属的鬼 → <b>静默返回，不干预</b></li>
 * </ul>
 *
 * <p>玩家被「断念 / 沉寂」压住念头时，所有按键意图都不派发 ——
 * 这是 {@link WunianSeal} 的统一缺口。<b>唯一的例外是无形鬼</b>：
 * 「被沉寂以后，该鬼能力依旧可用」，所以主鬼是无形鬼时照常放行。
 *
 * @author 长河
 * @license MIT
 */
public final class AddonSkillRouter {

	private AddonSkillRouter() {
	}

	public static void onClientAction(ServerPlayerEntity player, byte action) {
		// 鬼相自动桥的登记包：只登记目标鬼，不执行技能，也不该被主鬼虚拟窗口带偏。
		if (action == he.network.ModNetworking.ACTION_GUIXIANG_ARM) {
			GuiXiangSkillController.onClientAction(player, action);
			return;
		}
		boolean wuxing = WuxingRoute.isWuxingCurrent(player);
		boolean guixiang = GuiXiangState.isMainGuiXiang(player);

		// 异类四相切换后的 2 秒硬直：所有技能键都不响应
		if (he.ritual.AnomalyPhase.isStunned(player)) {
			player.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".anomaly.stun"), true);
			return;
		}

		// 被放逐进虚无：谁都动不了
		if (WuxingBanish.isBanished(player)) {
			player.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.banished_self"), true);
			return;
		}

		// 断念 / 沉寂期间：任何厉鬼技能都不响应（本体那边由 GhostSkillSealMixin 拦，
		// 这里再兜一层，顺便给本模组自己的按键一句明确提示）。
		// 无形鬼例外：它没有形体可以被沉寂压住。
		// 无我鬼的意识空白不是沉寂，无形鬼也照封。
		if (player.hasStatusEffect(he.registry.ModEffects.WUWO_BLANK)) {
			player.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.blank_self"), true);
			return;
		}
		if (!wuxing && !guixiang && WunianSeal.isSealed(player)) {
			player.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.sealed"), true);
			return;
		}

		String mainType = mainGhostType(player);
		if (wuxing) {
			WuxingSkillController.onClientAction(player, action);
			return;
		}
		if (ExistenceOrNothingness.GUIXIANG_GHOST.equals(mainType)) {
			GuiXiangSkillController.onClientAction(player, action);
			return;
		}
		if (ExistenceOrNothingness.WUWO_GHOST.equals(mainType)) {
			WuwoSkillController.onClientAction(player, action);
			return;
		}
		if (ExistenceOrNothingness.WUNIAN_GHOST.equals(mainType)) {
			WunianSkillController.onClientAction(player, action);
			return;
		}
		if (ExistenceOrNothingness.WUWEN_GHOST.equals(mainType)) {
			WuwenSkillController.onClientAction(player, action);
			return;
		}
		if (ExistenceOrNothingness.WUSHI_GHOST.equals(mainType)) {
			WushiSkillController.onClientAction(player, action);
			return;
		}
		// 主鬼不是本模组的鬼：不接管、不提示、不动本体的鬼域开关
	}

	private static String mainGhostType(ServerPlayerEntity player) {
		// 用 NBT 直读，避免服务端「目标鬼虚拟窗口」把真实主鬼短暂换掉。
		return GuiXiangState.rawMainGhostType(player);
	}
}
