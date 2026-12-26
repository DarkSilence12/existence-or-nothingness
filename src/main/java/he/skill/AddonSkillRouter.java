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
 *   <li>主鬼是鬼母 → {@link GuimuSkillController}</li>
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
		// 鬼母的「潜行袭击」是记忆基地入口，不是 J 技能：
		// 专用包放在技能锁 / 沉寂 / 引导之前，避免被技能 CD、随机封键或战斗中吞掉。
		// 1.20.54：GuimuMemoryUi.open 内部先校验「存在异类」，非异类只给灰字提示且不产生任何副作用。
		if (action == he.network.ModNetworking.ACTION_GUIMU_MEMORY) {
			he.skill.memory.GuimuMemoryUi.open(player);
			return;
		}
		// 旧客户端 / 兜底路径：潜行时仍发 ACTION_ATTACK 的鬼母，也按同一入口处理。
		// 1.20.54：仅「存在异类」才把鬼母潜行 J 接管为记忆入口；非异类不吞按键，继续按普通 J 技能处理。
		if (action == he.network.ModNetworking.ACTION_ATTACK
				&& player.isSneaking()
				&& ExistenceOrNothingness.GUIMU_GHOST.equals(mainGhostType(player))
				&& he.skill.memory.MemoryAccess.isExistenceAnomaly(player)) {
			he.skill.memory.GuimuMemoryUi.open(player);
			return;
		}
		// 鬼母 V「记忆抹除」留下的随机技能封锁：本模组技能包直接进这里，
		// 本体鬼的 J/V/G/N 由 GhostSkillSealMixin 用同一张表拦。
		int lockedSkill = GuimuSkillLock.skillForAction(action);
		if (lockedSkill > 0 && GuimuSkillLock.isLocked(player, lockedSkill)) {
			GuimuSkillLock.notifyLocked(player, lockedSkill);
			return;
		}
		boolean wuxing = WuxingRoute.isWuxingCurrent(player);
		boolean guixiang = GuiXiangState.isMainGuiXiang(player);

		// 统一前置闸门（放逐 / 意识空白 / 断念沉寂封印）。
		// 独立网络入口 C2S_WUXING_VANISH 也复用 isActionBlocked，避免绕过同一套判定。
		if (isActionBlocked(player, wuxing || guixiang)) {
			return;
		}

		String mainType = mainGhostType(player);
		// B4 修复：真实主鬼是鬼相时，V/G/N/J（20/21/22/4）必须优先走鬼相路由。
		// 化相模仿无形鬼时，WuxingRoute 会因手里的无形鬼碎片 / 主鬼虚拟窗口误判 wuxing=true，
		// 若先进入 WuxingSkillController，20/21/22 会被其 switch 的空 default 静默吞掉；
		// action 4（J）同理：潜行 J 是解除化相的唯一按键，必须进 GuiXiangSkillController.onJ，
		// 否则化相化无形鬼时「潜行+J 解除」会被 WuxingSkillController 的空 default 吞掉（F1）。
		// 正确映射在 GuiXiangSkillController.routeCopiedSkill（20→放逐 / 21→抹除 / 22→十级预留）
		// 与 onJ（4→潜行解除 / 复制 J）。
		// 仅对 isMainGuiXiang=true（真实主鬼为鬼相）的玩家生效：真·无形鬼该值为 false，
		// 仍走下面的 if (wuxing) 原路径，行为与 1.19.73 完全一致。
		if (guixiang
				&& (action == he.network.ModNetworking.ACTION_GUIXIANG_V
						|| action == he.network.ModNetworking.ACTION_GUIXIANG_G
						|| action == he.network.ModNetworking.ACTION_GUIXIANG_N
						|| action == he.network.ModNetworking.ACTION_ATTACK)) {
			GuiXiangSkillController.onClientAction(player, action);
			return;
		}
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
		if (ExistenceOrNothingness.GUIMU_GHOST.equals(mainType)) {
			GuimuSkillController.onClientAction(player, action);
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

	/**
	 * 技能动作的统一前置闸门：异类硬直 → 放逐 → 意识空白 → 断念/沉寂封印。
	 *
	 * <p>{@link #onClientAction} 与 {@code C2S_WUXING_VANISH} 等独立网络入口共用这一份
	 * 判定，避免某个通道绕过闸门。任一条件命中都会给玩家发对应提示并返回 {@code true}；
	 *
	 * @param sealExempt 是否豁免「断念/沉寂」封印：无形鬼与鬼相化无形按原设计不受沉寂压制
	 */
	public static boolean isActionBlocked(ServerPlayerEntity player, boolean sealExempt) {
		// 被放逐进虚无：谁都动不了
		if (WuxingBanish.isBanished(player)) {
			player.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.banished_self"), true);
			return true;
		}

		// 断念 / 沉寂期间：任何厉鬼技能都不响应（本体那边由 GhostSkillSealMixin 拦，
		// 这里再兜一层，顺便给本模组自己的按键一句明确提示）。
		// 无形鬼例外：它没有形体可以被沉寂压住。
		// 无我鬼的意识空白不是沉寂，无形鬼也照封。
		if (player.hasStatusEffect(he.registry.ModEffects.WUWO_BLANK)) {
			player.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.blank_self"), true);
			return true;
		}
		if (!sealExempt && WunianSeal.isSealed(player)) {
			player.sendMessage(net.minecraft.text.Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.sealed"), true);
			return true;
		}
		return false;
	}

	private static String mainGhostType(ServerPlayerEntity player) {
		// 用 NBT 直读，避免服务端「目标鬼虚拟窗口」把真实主鬼短暂换掉。
		return GuiXiangState.rawMainGhostType(player);
	}
}
