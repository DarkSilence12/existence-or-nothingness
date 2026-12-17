package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import com.xie.smfs.event.KeyEventHandler;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.GhostSkillSystem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.PacketByteBuf;

/**
 * 技能按键 —— <b>全部复用本体已注册的键位</b>，本模组不新建任何 KeyBinding。
 *
 * <h2>键位对照（本体 {@code KeyEventHandler} 里的原名）</h2>
 * <pre>
 *   K  打开/关闭鬼域    本体 {@code toggleGhostDomain} + 本模组的 GhostDomainExtension
 *   J  触发袭击         GhostSkillSystem.registerJSkillHandler
 *   V  鬼域：技能一       GhostSkillSystem.registerVSkillHandler
 *                        无视 = 失明，无闻 = 断听，无念 = 断念，无形 = 放逐
 *                        潜行 + 手持铃 = 铃的念头向前切
 *   G  鬼域：技能二       GhostSkillSystem.registerGSkillHandler
 *                        无视 = 感受，无闻 = 感受，无念 = 沉寂，无形 = 抹除
 *                        潜行 + 手持铃 = 记录巅峰
 *   N  鬼域：技能三       GhostSkillSystem.registerNSkillHandler
 *                        四只鬼都是十级预留
 *                        潜行 + 手持铃 = 铃的念头向后切
 * </pre>
 *
 * <h2>为什么 K 不在这里接管</h2>
 * 本体提供了 {@code GhostDomainManager#registerGhostDomainExtension}，
 * 附属鬼可以在<b>不切主鬼</b>的情况下响应本体的 K 键。
 * 本模组注册了 {@link he.skill.AddonDomainExtension}，
 * 因此这里只负责 J/V/G/N，不再轮询 K、也不再发包，
 * 避免和本体的鬼域开关各开一次。
 *
 * <h2>为什么不能自己注册按键</h2>
 * 之前用 {@code KeyBindingHelper.registerKeyBinding} 注册了同键位的 KeyBinding，
 * 按键事件被本体的绑定先消费，{@code wasPressed()} 永远 false —— 实测按 N 零反应。
 * 所以技能一律走本体的 {@code GhostSkillSystem} 扩展点。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiSkillKeys {

	private WushiSkillKeys() {
	}

	public static void register() {
		String wushi = ExistenceOrNothingness.WUSHI_GHOST;

		// 无视鬼：鬼域三技能，按本体顺序挂：一 V、二 G、三 N
		GhostSkillSystem.registerVSkillHandler(wushi, () -> sendDomainSkill(1, ModNetworking.ACTION_TOGGLE_BLIND));
		GhostSkillSystem.registerGSkillHandler(wushi, () -> sendDomainSkill(2, ModNetworking.ACTION_PERCEPTION));
		GhostSkillSystem.registerNSkillHandler(wushi, () -> sendDomainSkill(3, ModNetworking.ACTION_TENTH));
		// J 键在本体里的名字就是「触发袭击」
		GhostSkillSystem.registerJSkillHandler(wushi, () -> sendAction(ModNetworking.ACTION_ATTACK));

		// 无闻鬼：按解锁顺序填
		//   技能一（V）= 七级 断听
		//   技能二（G）= 八级 感受
		//   技能三（N）= 十级 ？？？
		String wuwen = ExistenceOrNothingness.WUWEN_GHOST;
		GhostSkillSystem.registerVSkillHandler(wuwen, () -> sendDomainSkill(1, ModNetworking.ACTION_TOGGLE_DEAFEN));
		GhostSkillSystem.registerGSkillHandler(wuwen, () -> sendDomainSkill(2, ModNetworking.ACTION_PERCEPTION));
		GhostSkillSystem.registerNSkillHandler(wuwen, () -> sendDomainSkill(3, ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wuwen, () -> sendAction(ModNetworking.ACTION_ATTACK));

		// 无念鬼：没有鬼域，三个技能按 4 / 7 / 10 级解锁
		//   技能一（V）= 四级 断念
		//   技能二（G）= 七级 沉寂
		//   技能三（N）= 十级 ？？？
		String wunian = ExistenceOrNothingness.WUNIAN_GHOST;
		GhostSkillSystem.registerVSkillHandler(wunian, () -> sendDomainSkill(1, ModNetworking.ACTION_WUNIAN_BREAK));
		GhostSkillSystem.registerGSkillHandler(wunian, () -> sendDomainSkill(2, ModNetworking.ACTION_WUNIAN_SILENCE));
		GhostSkillSystem.registerNSkillHandler(wunian, () -> sendDomainSkill(3, ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wunian, () -> sendAction(ModNetworking.ACTION_ATTACK));

		// 无形鬼：没有鬼域，技能不需要鬼域、被沉寂也能放
		//   技能一（V）= 四级 放逐
		//   技能二（G）= 七级 抹除
		//   技能三（N）= 十级 ？？？
		// J 要额外带上移动键方向，所以走单独的发包方法
		String wuxing = ExistenceOrNothingness.WUXING_GHOST;
		GhostSkillSystem.registerVSkillHandler(wuxing, () -> sendDomainSkill(1, ModNetworking.ACTION_WUXING_BANISH));
		GhostSkillSystem.registerGSkillHandler(wuxing, () -> sendDomainSkill(2, ModNetworking.ACTION_WUXING_ERASE));
		GhostSkillSystem.registerNSkillHandler(wuxing, () -> sendDomainSkill(3, ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wuxing, WuxingClientState::sendVanish);

		// 无我鬼：没有鬼域，袭击不造成伤害（抹除意识）
		//   技能一（V）= 四级 丢失部分操控权
		//   技能二（G）= 七级 丢失自我
		//   技能三（N）= 十级 ？？？
		String wuwo = ExistenceOrNothingness.WUWO_GHOST;
		GhostSkillSystem.registerVSkillHandler(wuwo, () -> sendDomainSkill(1, ModNetworking.ACTION_WUWO_BORROW));
		GhostSkillSystem.registerGSkillHandler(wuwo, () -> sendDomainSkill(2, ModNetworking.ACTION_WUWO_SELFLESS));
		GhostSkillSystem.registerNSkillHandler(wuwo, () -> sendDomainSkill(3, ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wuwo, () -> sendAction(ModNetworking.ACTION_WUWO_ERASE));

		// 鬼相：V/G/N 是「用当前相那只鬼的技能」，服务端再按相的类型翻译；
		// J 未化相时化相，化相后是相那只鬼的 J；潜行 J 才解除化相。
		// 无形鬼的 J 需要带移动方向，所以单独走 C2S_WUXING_VANISH；
		// 潜行时仍发 ACTION_ATTACK，让服务端按「解除」处理。
		String guixiang = ExistenceOrNothingness.GUIXIANG_GHOST;
		GhostSkillSystem.registerVSkillHandler(guixiang, () -> sendDomainSkill(1, ModNetworking.ACTION_GUIXIANG_V));
		GhostSkillSystem.registerGSkillHandler(guixiang, () -> sendDomainSkill(2, ModNetworking.ACTION_GUIXIANG_G));
		GhostSkillSystem.registerNSkillHandler(guixiang, () -> sendDomainSkill(3, ModNetworking.ACTION_GUIXIANG_N));
		GhostSkillSystem.registerJSkillHandler(guixiang, () -> {
			boolean sneaking = net.minecraft.client.MinecraftClient.getInstance().player != null
					&& net.minecraft.client.MinecraftClient.getInstance().player.isSneaking();
			if (!sneaking && GuiXiangClientState.active && GuiXiangClientState.main
					&& ExistenceOrNothingness.WUXING_GHOST.equals(GuiXiangClientState.type)) {
				WuxingClientState.sendVanish();
			} else {
				sendAction(ModNetworking.ACTION_ATTACK);
			}
		});

		registerGuiXiangFallback();

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 已接管本体技能键：J=袭击/抹去身形 V=失明/断听/断念/放逐 G=感受/沉寂/抹除 N=十级/预留；K 交给本体鬼域扩展",
				ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 本体 {@code GhostSkillSystem} 的 V/G/N 有一个硬门槛：
	 * 只有「手里拿碎片 / 特定鬼 / 鬼域开着」才会走到自定义处理器。
	 * 鬼相化无念、无形、无我时没有鬼域，V/G/N 会被这个门槛直接吞掉，
	 * 客户端连包都发不出去。
	 *
	 * <p>这里只补「主鬼是鬼相且当前没有鬼域」的情况：
	 * 如果 K 已经开了红域 / 复制黑域，本体自己会走到我们注册的处理器，
	 * 不重复发包。
	 */
	private static void registerGuiXiangFallback() {
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 鬼相五鬼 V/G/N 客户端兜底已挂载（无鬼域时直接发包）",
				ExistenceOrNothingness.MOD_ID);
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			PlayerEntity player = client.player;
			if (player == null || client.currentScreen != null) {
				resetHeld();
				return;
			}
			boolean guixiangFallback = GuiXiangClientState.active && GuiXiangClientState.main
					&& !GhostDomainManager.isGhostDomainActive(player)
					&& GuiXiangBaseSkillBridge.isOwnType(GuiXiangClientState.type);
			// 手持铃 + 潜行：本体的 V/G/N 在没有鬼域、没拿碎片时会被硬门槛吞掉，
			// 这里用同一套按键轮询兜住铃手势（有鬼域时走注册处理器，不重复）。
			boolean bellFallback = player.isSneaking()
					&& player.getMainHandStack().getItem() instanceof he.item.SoulBellItem
					&& !GhostDomainManager.isGhostDomainActive(player)
					&& !holdingShard(player)
					&& isAddonMainGhost(player);
			if (!guixiangFallback && !bellFallback) {
				resetHeld();
				return;
			}
			tickKey(KeyEventHandler.GHOST_DOMAIN_TELEPORT, 1, ModNetworking.ACTION_GUIXIANG_V);
			tickKey(KeyEventHandler.GHOST_DOMAIN_TELEPORT_ENTITY, 2, ModNetworking.ACTION_GUIXIANG_G);
			tickKey(KeyEventHandler.GHOST_DOMAIN_REMOVE_BUFFS, 3, ModNetworking.ACTION_GUIXIANG_N);
		});
	}

	/** 两只手任意一只拿着鬼碎片（本体 V/G/N 的硬门槛之一）。 */
	private static boolean holdingShard(PlayerEntity player) {
		for (net.minecraft.util.Hand hand : net.minecraft.util.Hand.values()) {
			net.minecraft.item.ItemStack stack = player.getStackInHand(hand);
			if (stack.getItem() instanceof com.xie.smfs.item.BaseGhostEyeItem
					&& com.xie.smfs.item.BaseGhostEyeItem.isShard(stack)) {
				return true;
			}
		}
		return false;
	}

	/** 当前主鬼是不是本模组的鬼（铃手势只接管这几只）。 */
	private static boolean isAddonMainGhost(PlayerEntity player) {
		int slot = com.xie.smfs.manager.MainGhostManager.getMainGhostSlot(player);
		if (slot < 0) {
			return false;
		}
		net.minecraft.item.ItemStack stack =
				com.xie.smfs.common.events.PlayerEvents.getGhostSlotItem(player, slot);
		if (stack == null || stack.isEmpty()) {
			return false;
		}
		String path = net.minecraft.registry.Registries.ITEM.getId(stack.getItem()).getPath();
		return path.equals(ExistenceOrNothingness.WUSHI_GHOST)
				|| path.equals(ExistenceOrNothingness.WUWEN_GHOST)
				|| path.equals(ExistenceOrNothingness.WUNIAN_GHOST)
				|| path.equals(ExistenceOrNothingness.WUXING_GHOST)
				|| path.equals(ExistenceOrNothingness.WUWO_GHOST)
				|| path.equals(ExistenceOrNothingness.GUIXIANG_GHOST);
	}

	private static boolean vHeld;
	private static boolean gHeld;
	private static boolean nHeld;

	private static void tickKey(net.minecraft.client.option.KeyBinding key, int which, byte action) {
		boolean down = key.isPressed();
		if (which == 1) {
			if (down && !vHeld) {
				sendDomainSkill(1, action);
			}
			vHeld = down;
		} else if (which == 2) {
			if (down && !gHeld) {
				sendDomainSkill(2, action);
			}
			gHeld = down;
		} else {
			if (down && !nHeld) {
				sendDomainSkill(3, action);
			}
			nHeld = down;
		}
	}

	private static void resetHeld() {
		vHeld = false;
		gHeld = false;
		nHeld = false;
	}

	/**
	 * 鬼域技能键的统一出口，同时接住「手持铃铛 + 潜行」的铃手势：
	 *
	 * <ul>
	 *   <li>技能一（V）：铃的念头向前切</li>
	 *   <li>技能二（G）：记录巅峰</li>
	 *   <li>技能三（N）：铃的念头向后切</li>
	 * </ul>
	 *
	 * <p>服务端仍会再校验「铃在主手 / 已绑定 / 仪式中」，客户端这里只负责把意图换成铃包。
	 *
	 * @param which  鬼域技能序号：1=V、2=G、3=N
	 * @param action 原本要发给鬼技能控制器的动作
	 */
	public static void sendDomainSkill(int which, byte action) {
		net.minecraft.client.MinecraftClient client =
				net.minecraft.client.MinecraftClient.getInstance();
		if (client.player != null && client.player.isSneaking()
				&& client.player.getMainHandStack().getItem() instanceof he.item.SoulBellItem) {
			switch (which) {
				case 1 -> SoulBellClient.send(ModNetworking.BELL_ACTION_CYCLE);
				case 2 -> SoulBellClient.send(ModNetworking.BELL_ACTION_RECORD);
				case 3 -> SoulBellClient.send(ModNetworking.BELL_ACTION_CYCLE_BACK);
				default -> sendAction(action);
			}
			return;
		}
		sendAction(action);
	}

	/** 把一次技能意图发给服务端（判定全在服务端）。 */
	public static void sendAction(byte action) {
		ExistenceOrNothingness.LOGGER.debug("[EON] 本体技能键触发 action={}", action);
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(action);
		ClientPlayNetworking.send(ModNetworking.C2S_SKILL, buf);
	}
}
