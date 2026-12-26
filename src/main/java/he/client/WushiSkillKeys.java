package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import com.xie.smfs.event.KeyEventHandler;
import com.xie.smfs.manager.GhostDomainManager;
import com.xie.smfs.manager.GhostSkillSystem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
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
		// 鬼母面板状态是跟着客户端常驻的静态字段：断线 / 换存档 / 换服务器必须复位，
		// 否则上一个玩家的 main/awakened 会残留到新档首次同步之前（面板误替换、兜底误发包）。
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> GuimuClientState.reset());
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> GuimuClientState.reset());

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
			} else if (!sneaking && !GuiXiangClientState.active && GuiXiangClientState.main
					&& GuiXiangClientState.existenceAnomaly) {
				// 存在异类未化相按 J：只请求打开「鬼相·化相」面板，不直接发化相包。
				GuiXiangPanelClient.open();
			} else {
				sendAction(ModNetworking.ACTION_ATTACK);
			}
		});

		// 鬼母：K 走鬼域扩展，J/V/G/N 按 4 / 7 / 10 级解锁
		//   技能一（V）= 四级 记忆抹除
		//   技能二（G）= 七级 回忆杀
		//   技能三（N）= 十级 记忆重启（只有存在异类可用）
		String guimu = ExistenceOrNothingness.GUIMU_GHOST;
		GhostSkillSystem.registerVSkillHandler(guimu, () -> sendDomainSkill(1, ModNetworking.ACTION_GUIMU_V));
		GhostSkillSystem.registerGSkillHandler(guimu, () -> sendDomainSkill(2, ModNetworking.ACTION_GUIMU_G));
		// N 记忆重启：成为存在异类前客户端不响应（设计 §二），门禁在 sendGuimuNSkill 内
		GhostSkillSystem.registerNSkillHandler(guimu, WushiSkillKeys::sendGuimuNSkill);
		GhostSkillSystem.registerJSkillHandler(guimu, () -> {
			boolean sneaking = net.minecraft.client.MinecraftClient.getInstance().player != null
					&& net.minecraft.client.MinecraftClient.getInstance().player.isSneaking();
			// 潜行袭击 = 记忆基地入口（仅存在异类）；非异类不接管潜行 J，回落到普通 J（腐朽之拥），不吞按键。
			if (sneaking && GuimuClientState.awakened) {
				sendGuimuMemory();
			} else {
				sendAction(ModNetworking.ACTION_ATTACK);
			}
		});

		registerGuiXiangFallback();
		registerGuimuFallback();

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 已接管本体技能键：J=袭击/抹去身形/腐朽之拥 V=失明/断听/断念/放逐/记忆抹除 G=感受/沉寂/抹除/回忆杀 N=十级/预留/记忆重启(存在异类)；K 交给本体鬼域扩展",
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
			// 这里用同一套按键轮询兜住铃手势。即使主鬼不是本模组的鬼、甚至还没驾驭鬼，
			// 只要手里有铃就优先响应；重复包由 sendBell 的短时间去重挡掉。
			boolean bellFallback = player.isSneaking() && bellInHand(player);
			if (!guixiangFallback && !bellFallback) {
				resetHeld();
				return;
			}
			tickKey(KeyEventHandler.GHOST_DOMAIN_TELEPORT, 1, ModNetworking.ACTION_GUIXIANG_V,
					org.lwjgl.glfw.GLFW.GLFW_KEY_V);
			tickKey(KeyEventHandler.GHOST_DOMAIN_TELEPORT_ENTITY, 2, ModNetworking.ACTION_GUIXIANG_G,
					org.lwjgl.glfw.GLFW.GLFW_KEY_G);
			tickKey(KeyEventHandler.GHOST_DOMAIN_REMOVE_BUFFS, 3, ModNetworking.ACTION_GUIXIANG_N,
					org.lwjgl.glfw.GLFW.GLFW_KEY_N);
		});
	}

	/**
	 * 鬼母 V/G/N 的客户端兜底。
	 *
	 * <p>本体的 V/G/N 硬门槛不认附属鬼，鬼母没有鬼域时按键会被直接吞掉；
	 * 有鬼域时本体可能已经派发，所以这里始终轮询，再用
	 * {@link #sendDomainSkill} 里的 120ms 去重把「本体 + 兜底」两份合成一份。
	 */
	private static void registerGuimuFallback() {
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 鬼母 V/G/N/J 客户端兜底已挂载（120ms 去重）",
				ExistenceOrNothingness.MOD_ID);
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			PlayerEntity player = client.player;
			if (player == null || client.currentScreen != null || !GuimuClientState.main) {
				resetGuimuHeld();
				return;
			}
			tickGuimuKey(KeyEventHandler.GHOST_DOMAIN_TELEPORT, 1,
					ModNetworking.ACTION_GUIMU_V, org.lwjgl.glfw.GLFW.GLFW_KEY_V);
			tickGuimuKey(KeyEventHandler.GHOST_DOMAIN_TELEPORT_ENTITY, 2,
					ModNetworking.ACTION_GUIMU_G, org.lwjgl.glfw.GLFW.GLFW_KEY_G);
			// N 走带觉醒门禁的出口：非异类不发技能包，潜行持铃的铃手势不受影响
			tickGuimuNKey(KeyEventHandler.GHOST_DOMAIN_REMOVE_BUFFS,
					org.lwjgl.glfw.GLFW.GLFW_KEY_N);
			// J 的兜底只负责潜行袭击：本体 handleJKeySkill 在沉寂/梦魇下会直接
			// return，连我们的处理器都不会进；这里绕过它，保证记忆基地入口稳定。
			tickGuimuMemoryKey();
		});
	}

	/** 潜行 + 袭击（J）打开记忆基地；与本体处理器共用 300ms 去重，避免双发包。 */
	private static void tickGuimuMemoryKey() {
		// 本体的 J 是 GHOST_DOMAIN_PAUSE_TIME，不是原版攻击键；用同一个 KeyBinding，
		// 玩家改绑后仍然跟着走。
		boolean pressed = down(KeyEventHandler.GHOST_DOMAIN_PAUSE_TIME,
				org.lwjgl.glfw.GLFW.GLFW_KEY_J);
		net.minecraft.client.MinecraftClient client =
				net.minecraft.client.MinecraftClient.getInstance();
		if (pressed && !guimuMemoryHeld && client.player != null && client.player.isSneaking()
				&& GuimuClientState.awakened) {
			sendGuimuMemory();
		}
		guimuMemoryHeld = pressed;
	}

	/** 记忆基地入口包的统一出口：客户端 300ms 去重，避免本体处理器与兜底各发一份。 */
	private static void sendGuimuMemory() {
		long now = System.currentTimeMillis();
		if (now - lastGuimuMemorySent < 300L) {
			return;
		}
		lastGuimuMemorySent = now;
		sendAction(ModNetworking.ACTION_GUIMU_MEMORY);
	}

	/**
	 * 鬼母 N 键的统一出口（本体处理器与客户端兜底共用）。
	 *
	 * <p>设计 §二：N 在成为存在异类前「不显示、不响应」，所以非觉醒状态不发
	 * {@code ACTION_GUIMU_N}；服务端仍有 10 级 + 存在异类的最终门禁，这里只是
	 * 客户端不做无效发包。潜行 + 手持铃是铃的独立手势（念头向后切），不属于
	 * 鬼母技能，不能被异类门禁挡掉，所以先判铃手势再判觉醒。
	 */
	private static void sendGuimuNSkill() {
		net.minecraft.client.MinecraftClient client =
				net.minecraft.client.MinecraftClient.getInstance();
		boolean bellGesture = client.player != null
				&& client.player.isSneaking() && bellInHand(client.player);
		if (!bellGesture && !GuimuClientState.awakened) {
			return;
		}
		sendDomainSkill(3, ModNetworking.ACTION_GUIMU_N);
	}

	private static boolean guimuVHeld;
	private static boolean guimuGHeld;
	private static boolean guimuNHeld;
	private static boolean guimuMemoryHeld;
	private static long lastGuimuMemorySent;

	private static void tickGuimuKey(net.minecraft.client.option.KeyBinding key, int which, byte action,
									 int fallbackKey) {
		boolean pressed = down(key, fallbackKey);
		if (which == 1) {
			if (pressed && !guimuVHeld) {
				sendDomainSkill(1, action);
			}
			guimuVHeld = pressed;
		} else if (which == 2) {
			if (pressed && !guimuGHeld) {
				sendDomainSkill(2, action);
			}
			guimuGHeld = pressed;
		}
	}

	/** 鬼母 N 兜底轮询：边沿触发，是否发包由 {@link #sendGuimuNSkill()} 的觉醒门禁决定。 */
	private static void tickGuimuNKey(net.minecraft.client.option.KeyBinding key, int fallbackKey) {
		boolean pressed = down(key, fallbackKey);
		if (pressed && !guimuNHeld) {
			sendGuimuNSkill();
		}
		guimuNHeld = pressed;
	}

	private static void resetGuimuHeld() {
		guimuVHeld = false;
		guimuGHeld = false;
		guimuNHeld = false;
		guimuMemoryHeld = false;
	}

	/**
	 * 读「鬼域技能一/二/三」当前有没有按下。
	 *
	 * <p>轮询的是本体的 {@code KeyBinding} 对象本身，不是写死的 V/G/N：
	 * 玩家在设置里改绑哪个键，这里就跟着哪个键。
	 * 只有这个键<b>被解绑</b>（Esc 取消绑定）时，才退回默认的 V/G/N 轮询，
	 * 保证铃手势不会因为解绑直接失效。
	 */
	private static boolean down(net.minecraft.client.option.KeyBinding key, int fallbackKey) {
		if (key == null) {
			return false;
		}
		if (key.isPressed()) {
			return true;
		}
		if (!key.isUnbound()) {
			return false;
		}
		net.minecraft.client.MinecraftClient client =
				net.minecraft.client.MinecraftClient.getInstance();
		if (client == null || client.getWindow() == null) {
			return false;
		}
		return net.minecraft.client.util.InputUtil.isKeyPressed(
				client.getWindow().getHandle(), fallbackKey);
	}

	/** 主手或副手任意一只拿着铃。 */
	private static boolean bellInHand(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		return player.getMainHandStack().getItem() instanceof he.item.SoulBellItem
				|| player.getOffHandStack().getItem() instanceof he.item.SoulBellItem;
	}

	private static boolean vHeld;
	private static boolean gHeld;
	private static boolean nHeld;

	private static void tickKey(net.minecraft.client.option.KeyBinding key, int which, byte action,
								int fallbackKey) {
		boolean pressed = down(key, fallbackKey);
		if (which == 1) {
			if (pressed && !vHeld) {
				sendDomainSkill(1, action);
			}
			vHeld = pressed;
		} else if (which == 2) {
			if (pressed && !gHeld) {
				sendDomainSkill(2, action);
			}
			gHeld = pressed;
		} else {
			if (pressed && !nHeld) {
				sendDomainSkill(3, action);
			}
			nHeld = pressed;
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
		if (client.player != null && client.player.isSneaking() && bellInHand(client.player)) {
			switch (which) {
				case 1 -> sendBell(ModNetworking.BELL_ACTION_CYCLE);
				case 2 -> sendBell(ModNetworking.BELL_ACTION_RECORD);
				case 3 -> sendBell(ModNetworking.BELL_ACTION_CYCLE_BACK);
				default -> sendAction(action);
			}
			return;
		}
		// 鬼母 V/G/N：本体派发 + 客户端兜底可能各发一次，120ms 内同 action 只放行一份
		if (action == ModNetworking.ACTION_GUIMU_V
				|| action == ModNetworking.ACTION_GUIMU_G
				|| action == ModNetworking.ACTION_GUIMU_N) {
			long now = System.currentTimeMillis();
			if (action == lastGuimuAction && now - lastGuimuAt < 120L) {
				return;
			}
			lastGuimuAction = action;
			lastGuimuAt = now;
		}
		sendAction(action);
	}

	private static byte lastGuimuAction = Byte.MIN_VALUE;
	private static long lastGuimuAt;

	/** 铃动作短时间去重：本体处理器和客户端兜底可能在同一个按键 tick 各发一次。 */
	private static byte lastBellAction = Byte.MIN_VALUE;
	private static long lastBellAt;

	private static void sendBell(byte action) {
		long now = System.currentTimeMillis();
		if (action == lastBellAction && now - lastBellAt < 120L) {
			return;
		}
		lastBellAction = action;
		lastBellAt = now;
		SoulBellClient.send(action);
	}

	/** 把一次技能意图发给服务端（判定全在服务端）。 */
	public static void sendAction(byte action) {
		ExistenceOrNothingness.LOGGER.debug("[EON] 本体技能键触发 action={}", action);
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(action);
		ClientPlayNetworking.send(ModNetworking.C2S_SKILL, buf);
	}
}
