package he.client;

import he.ExistenceOrNothingness;
import he.api.GuiXiangApi;
import he.compat.GuiyuBudingCompat;
import he.network.ModNetworking;
import com.xie.smfs.manager.GhostSkillSystem;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.PacketByteBuf;

/**
 * 鬼相 · 非五鬼的自动技能桥。
 *
 * <p>本模组自己的五鬼（无视 / 无闻 / 无念 / 无形 / 无我）有独立的服务端控制器，
 * 走 {@code ACTION_GUIXIANG_*} / 各鬼自己的 action。
 *
 * <p>除此之外的鬼（主包鬼、走本体 {@code GhostSkillSystem} 的附属鬼）不逐只写适配：
 * 按 V/G/N/J 时把「当前鬼类型」临时换成目标鬼，直接调用本体自己的
 * {@code handleVKeySkill / handleGKeySkill / handleNKeySkill / handleJKeySkill}。
 * 这样技能表、等级、冷却、鬼域门槛、沉默判定都复用本体逻辑；以后新增鬼只要
 * 它注册了 {@code BaseGhostEyeItem} 并走本体技能入口，就自动可用。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangBaseSkillBridge {

	private GuiXiangBaseSkillBridge() {
	}

	/** 本模组五鬼：它们有自己的服务端控制器，不能走本体的客户端直发包。 */
	public static boolean isOwnType(String type) {
		return ExistenceOrNothingness.WUSHI_GHOST.equals(type)
				|| ExistenceOrNothingness.WUWEN_GHOST.equals(type)
				|| ExistenceOrNothingness.WUNIAN_GHOST.equals(type)
				|| ExistenceOrNothingness.WUXING_GHOST.equals(type)
				|| ExistenceOrNothingness.WUWO_GHOST.equals(type);
	}

	/** 当前客户端是否处于「鬼相化相成非五鬼」的状态。 */
	public static boolean isActiveCopied(PlayerEntity player) {
		return player != null
				&& player.getWorld().isClient()
				&& GuiXiangClientState.active
				&& GuiXiangClientState.main
				&& GuiXiangClientState.type != null
				&& !GuiXiangClientState.type.isEmpty()
				&& !isOwnType(GuiXiangClientState.type);
	}

	/**
	 * 补丁鬼自己注册了「按键 fallback」，会无条件发包；鬼相如果再走本体桥，
	 * 同一次按键会发两次包（血湖 V/N 甚至刚切过去又切回来）。这里只消费、不转发。
	 */
	private static boolean isPatchDriven(PlayerEntity player) {
		return isActiveCopied(player)
				&& GuiyuBudingCompat.isPatchType(GuiXiangClientState.type);
	}

	/** V：API 优先；没注册 API 就走本体按目标鬼的类型完整跑一遍。 */
	public static boolean handleV(PlayerEntity player) {
		if (isPatchDriven(player)) {
			return true;
		}
		return castOrApi(player, GuiXiangApi.Skill.V, ModNetworking.ACTION_GUIXIANG_V,
				() -> GhostSkillSystem.handleVKeySkill(player));
	}

	/** G：API 优先；没注册 API 就走本体按目标鬼的类型完整跑一遍。 */
	public static boolean handleG(PlayerEntity player) {
		if (isPatchDriven(player)) {
			return true;
		}
		return castOrApi(player, GuiXiangApi.Skill.G, ModNetworking.ACTION_GUIXIANG_G,
				() -> GhostSkillSystem.handleGKeySkill(player));
	}

	/** N：API 优先；没注册 API 就走本体按目标鬼的类型完整跑一遍。 */
	public static boolean handleN(PlayerEntity player) {
		if (isPatchDriven(player)) {
			return true;
		}
		return castOrApi(player, GuiXiangApi.Skill.N, ModNetworking.ACTION_GUIXIANG_N,
				() -> GhostSkillSystem.handleNKeySkill(player));
	}

	/**
	 * J：普通 J 用目标鬼的 J；潜行 J 不进入目标鬼的 J，直接发解除请求。
	 *
	 * @return true 表示这次 J 已经被鬼相接管，本体不要再派发
	 */
	public static boolean handleJ(PlayerEntity player) {
		if (player == null || !player.getWorld().isClient()
				|| !GuiXiangClientState.active || !GuiXiangClientState.main) {
			return false;
		}
		if (player.isSneaking()) {
			// 潜行 + J = 解除化相。服务端按 ACTION_ATTACK 识别。
			sendAction(ModNetworking.ACTION_ATTACK);
			return true;
		}
		if (isPatchDriven(player)) {
			// 补丁自己的 J fallback 会发 guiyubuding:j_skill。
			return true;
		}
		if (GuiXiangApi.hasSkill(GuiXiangClientState.type, GuiXiangApi.Skill.J)) {
			sendAction(ModNetworking.ACTION_ATTACK);
			return true;
		}
		return cast(player, () -> GhostSkillSystem.handleJKeySkill(player));
	}

	private static boolean castOrApi(PlayerEntity player, GuiXiangApi.Skill skill,
			byte action, Runnable fallback) {
		if (!isActiveCopied(player)) {
			return false;
		}
		if (GuiXiangApi.hasSkill(GuiXiangClientState.type, skill)) {
			sendAction(action);
			return true;
		}
		return cast(player, fallback);
	}

	private static void sendAction(byte action) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(action);
		ClientPlayNetworking.send(ModNetworking.C2S_SKILL, buf);
	}

	private static boolean cast(PlayerEntity player, Runnable action) {
		if (!isActiveCopied(player) || GhostSkillTypeOverride.isActive()) {
			return false;
		}
		// 先让服务端把「主鬼」短时间虚拟成目标鬼，再发本体原来的技能包。
		// 本体/附属的 C2S 包很多只带按键，服务端收到后才查主鬼类型和等级。
		sendAction(ModNetworking.ACTION_GUIXIANG_ARM);
		String type = GuiXiangClientState.type;
		GhostSkillTypeOverride.run(type, action);
		return true;
	}
}
