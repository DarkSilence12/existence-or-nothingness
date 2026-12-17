package he.watch.control.client;

import com.mojang.brigadier.arguments.LongArgumentType;
import he.ExistenceOrNothingness;
import he.watch.WatchChannels;
import he.watch.control.WatchProtocol;
import he.watch.render.PanelPlacement;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.network.PacketByteBuf;
import org.lwjgl.glfw.GLFW;

import java.util.function.Function;

/**
 * 记忆投影 B 线客户端装配：0x02 / 0x04 / 0x06 / 0x07 / 0x09 接收器、
 * 聊天空截「观看」、主人侧客户端同意命令、tick 维度检测、HUD、断线清理。
 *
 * <p>只在客户端入口 {@code WatchModule.initClient()} 被调用时加载，
 * 专用服务端不会触碰本类。
 *
 * @author 长河
 * @license MIT
 */
public final class ClientWatchControl {

	private static final String KEY_CATEGORY = "category.existence_or_nothingness";
	private static final String KEY_GROUP_WATCH = "key.existence_or_nothingness.watch_";

	/** 手动关闭记忆投影（主人 / 访客通用，默认 F9；避开本体模组占用的 J/K/V/G/N 等键）。 */
	private static KeyBinding stopKey;
	/** 关闭键原始按下状态：1.20.1 每个物理键只派发给 KeyBinding map 中唯一绑定，若被其它 mod 抢占则用 GLFW 原始轮询兜底。 */
	private static boolean rawStopKeyDown;
	/** 访客观看时拖动天幕板的状态：右键按住拖动移动，Shift+右键拖动转向，拖动期间冻结相机。 */
	private static boolean dragging;
	private static boolean dragRotate;
	private static boolean dragChanged;
	private static float dragCameraYaw;
	private static float dragCameraPitch;
	private static boolean rawLeftDown;
	private static boolean rawRightDown;

	private ClientWatchControl() {
	}

	public static void register() {
		registerKeyBindings();
		registerReceivers();
		// 1.20.52：恢复聊天栏 [同意]/[拒绝]/[面板] 的客户端本地命令入口；面板内同意/拒绝入口仍保留。
		// 聊天「观看」触发仍统一收在潜行+J 面板，不恢复。
		registerClientCommands();
		registerPanelPointerGuards();
		registerTickAndHud();
		registerConnection();
	}

	// ------------------------------------------------------------------
	// 主人侧同意 / 拒绝 / 面板：客户端本地命令（不新增服务端命令根）
	// 聊天里的 [同意]/[拒绝]/[面板] 点击后执行 /watchconsent ...，
	// Fabric 客户端命令分发器在发包前拦截并本地执行。
	// ------------------------------------------------------------------

	private static void registerClientCommands() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
				dispatcher.register(ClientCommandManager.literal(WatchProtocol.CLIENT_COMMAND_ROOT)
						.then(ClientCommandManager.literal(WatchProtocol.CMD_ACCEPT)
								.then(ClientCommandManager.argument("requestId",
												LongArgumentType.longArg(1L))
										.executes(context -> {
											long id = LongArgumentType.getLong(context, "requestId");
											ClientWatchState.reply(id, true);
											return 1;
										})))
						.then(ClientCommandManager.literal(WatchProtocol.CMD_DENY)
								.then(ClientCommandManager.argument("requestId",
												LongArgumentType.longArg(1L))
										.executes(context -> {
											long id = LongArgumentType.getLong(context, "requestId");
											ClientWatchState.reply(id, false);
											return 1;
										})))
						.then(ClientCommandManager.literal(WatchProtocol.CMD_UI)
								.then(ClientCommandManager.argument("requestId",
												LongArgumentType.longArg(1L))
										.executes(context -> {
											long id = LongArgumentType.getLong(context, "requestId");
											ClientWatchState.openConsentScreen(id);
											return 1;
										})))));
	}

	private static KeyBinding registerKey(String path, int glfwKey) {
		return KeyBindingHelper.registerKeyBinding(new KeyBinding(
				KEY_GROUP_WATCH + path, InputUtil.Type.KEYSYM, glfwKey, KEY_CATEGORY));
	}

	private static void registerKeyBindings() {
		// 只保留 F9 手动关闭投影；天幕板调节改为鼠标直接操作（不再注册 7 个调节键）。
		stopKey = registerKey("stop", GLFW.GLFW_KEY_F9);
	}

	// ------------------------------------------------------------------
	// 0x02 / 0x04 / 0x06 / 0x07 / 0x09
	// ------------------------------------------------------------------

	private static void registerReceivers() {
		ClientPlayNetworking.registerGlobalReceiver(WatchChannels.S2C_PANEL,
				(client, handler, buf, sender) -> {
					WatchProtocol.PanelData data = readOrNull(buf, WatchProtocol::readPanel);
					if (data != null) {
						client.execute(() -> ClientWatchState.onPanel(data));
					}
				});

		ClientPlayNetworking.registerGlobalReceiver(WatchChannels.S2C_CONSENT,
				(client, handler, buf, sender) -> {
					WatchProtocol.ConsentData data = readOrNull(buf, WatchProtocol::readConsent);
					if (data != null) {
						client.execute(() -> ClientWatchState.onConsent(data));
					}
				});

		ClientPlayNetworking.registerGlobalReceiver(WatchChannels.S2C_RESULT,
				(client, handler, buf, sender) -> {
					WatchProtocol.ResultData data = readOrNull(buf, WatchProtocol::readResult);
					if (data != null) {
						client.execute(() -> ClientWatchState.onResult(data));
					}
				});

		ClientPlayNetworking.registerGlobalReceiver(WatchChannels.S2C_START,
				(client, handler, buf, sender) -> {
					WatchProtocol.StartData data = readOrNull(buf, WatchProtocol::readStart);
					if (data != null) {
						client.execute(() -> ClientWatchState.onStart(data));
					}
				});

		ClientPlayNetworking.registerGlobalReceiver(WatchChannels.S2C_STOP,
				(client, handler, buf, sender) -> {
					WatchProtocol.StopData data = readOrNull(buf, WatchProtocol::readStop);
					if (data != null) {
						client.execute(() -> ClientWatchState.onStop(data));
					}
				});
	}

	/** 网络线程读包容错：截断 / 畸形包直接丢弃，不让异常冒到网络层。 */
	private static <T> T readOrNull(PacketByteBuf buf, Function<PacketByteBuf, T> reader) {
		try {
			return reader.apply(buf);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.debug("[{}] 记忆投影丢弃畸形控制包(客户端)",
					ExistenceOrNothingness.MOD_ID, throwable);
			return null;
		}
	}

	// ------------------------------------------------------------------

	private static void registerTickAndHud() {
		ClientTickEvents.END_CLIENT_TICK.register(ClientWatchControl::onClientTick);
		HudRenderCallback.EVENT.register(ClientWatchState::renderHud);
	}

	/** 每 tick：维度检测 + 手动关闭键 + 天幕板鼠标拖动 / 转向 / 左键复位。 */
	private static void onClientTick(MinecraftClient client) {
		ClientWatchState.tick(client);

		boolean stopPressed = false;
		while (stopKey != null && stopKey.wasPressed()) {
			stopPressed = true;
		}
		// 原始键状态兜底：即使同键被其它 mod 的 KeyBinding 覆盖（1.20.1 单键单绑定），F9 仍能触发关闭
		if (client.currentScreen == null && client.getWindow() != null) {
			boolean down = GLFW.glfwGetKey(client.getWindow().getHandle(), GLFW.GLFW_KEY_F9)
					== GLFW.GLFW_PRESS;
			if (down && !rawStopKeyDown) {
				stopPressed = true;
			}
			rawStopKeyDown = down;
		} else {
			rawStopKeyDown = false;
		}
		if (stopPressed) {
			if (!ClientWatchState.requestManualStop()
					&& ClientWatchState.phase() == ClientWatchState.Phase.IDLE) {
				ClientWatchState.notifyNoProjection();
			}
		}

		updatePanelMouse(client);
	}

	// ------------------------------------------------------------------
	// 天幕板鼠标直接操作：准星指向面板 → 按住右键拖动移动；Shift+右键拖动转向；左键单击复位。
	// 未指向面板时不拦截任何鼠标事件，原版右键 / 左键行为保持不变。
	// ------------------------------------------------------------------

	private static void updatePanelMouse(MinecraftClient client) {
		if (!ClientWatchState.isViewerStreaming() || client.player == null
				|| client.getWindow() == null || client.currentScreen != null) {
			if (dragging) {
				finishDrag(client);
			}
			rawLeftDown = false;
			rawRightDown = false;
			return;
		}
		long handle = client.getWindow().getHandle();
		boolean aimed = PanelPlacement.isAimed(client);
		boolean leftDown = GLFW.glfwGetMouseButton(handle, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
		boolean rightDown = GLFW.glfwGetMouseButton(handle, GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
		boolean shiftDown = GLFW.glfwGetKey(handle, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS
				|| GLFW.glfwGetKey(handle, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS;

		// 左键单击（指向面板时）→ 复位到当前视角正前方
		if (leftDown && !rawLeftDown && aimed && !dragging) {
			PanelPlacement.resetToCamera(client);
			ClientWatchState.notifyPanelReset();
		}
		rawLeftDown = leftDown;

		// 右键按下（指向面板时）→ 进入持续拖动；之后不再重新判定 aimed，直到松开右键 / 退出观看才结束。
		// 未指向面板不进入拖动，右键原版交互不受影响。
		if (rightDown && !rawRightDown && aimed && !dragging) {
			dragging = true;
			dragRotate = shiftDown;
			dragChanged = false;
			dragCameraYaw = client.player.getYaw();
			dragCameraPitch = client.player.getPitch();
		}

		if (dragging) {
			if (!rightDown) {
				finishDrag(client);
			} else {
				applyDragSample(client, client.player.getYaw(), client.player.getPitch());
			}
		}
		rawRightDown = rightDown;
	}

	/**
	 * 摄入一帧拖动采样：相机基准在拖动开始时已锁定，本方法在每 tick 末把视角重置回
	 * {@link #dragCameraYaw}/{@link #dragCameraPitch}，因此 {@code rawYaw - dragCameraYaw}
	 * 就是「本 tick 内鼠标累计位移」，而不是两次采样绝对朝向之差（后者在每次重置后会
	 * 抵消上一次位移，表现为拖一下停一下）。偏移经角度环绕处理，跨 ±180° 也不会回弹。
	 */
	private static void applyDragSample(MinecraftClient client, float rawYaw, float rawPitch) {
		float dyaw = net.minecraft.util.math.MathHelper.wrapDegrees(rawYaw - dragCameraYaw);
		float dpitch = rawPitch - dragCameraPitch;
		// 冻结相机：把本 tick 鼠标引起的视角偏移全部转给面板，松开后视角仍在按下时位置
		client.player.setYaw(dragCameraYaw);
		client.player.setPitch(dragCameraPitch);
		if (Math.abs(dyaw) > 1.0E-4F || Math.abs(dpitch) > 1.0E-4F) {
			boolean changed = dragRotate
					? PanelPlacement.rotateBy(dyaw, dpitch)
					: PanelPlacement.moveBy(dyaw, dpitch, dragCameraYaw, dragCameraPitch);
			dragChanged |= changed;
		}
	}

	/** 当前是否正在拖动天幕板（只读，供自检 / 界面提示）。 */
	public static boolean isDragging() {
		return dragging;
	}

	private static void finishDrag(MinecraftClient client) {
		dragging = false;
		if (client.player != null) {
			client.player.setYaw(dragCameraYaw);
			client.player.setPitch(dragCameraPitch);
		}
		if (dragChanged) {
			if (dragRotate) {
				ClientWatchState.notifyPanelRotated();
			} else {
				ClientWatchState.notifyPanelPlacement();
			}
		}
		dragChanged = false;
	}

	/**
	 * 指向 / 正在拖动面板时吞掉原版左键攻击与右键使用，避免误挖 / 误用身后方块或物品；
	 * 未指向面板时全部 PASS / 原版行为不变。
	 */
	private static void registerPanelPointerGuards() {
		net.fabricmc.fabric.api.event.player.AttackBlockCallback.EVENT.register(
				(player, world, hand, pos, direction) ->
						shouldConsumePanelPointer(player, world) ? net.minecraft.util.ActionResult.FAIL
								: net.minecraft.util.ActionResult.PASS);
		net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register(
				(player, world, hand, hitResult) ->
						shouldConsumePanelPointer(player, world) ? net.minecraft.util.ActionResult.FAIL
								: net.minecraft.util.ActionResult.PASS);
		net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register(
				(player, world, hand, entity, hitResult) ->
						shouldConsumePanelPointer(player, world) ? net.minecraft.util.ActionResult.FAIL
								: net.minecraft.util.ActionResult.PASS);
		net.fabricmc.fabric.api.event.player.UseItemCallback.EVENT.register(
				(player, world, hand) ->
						shouldConsumePanelPointer(player, world)
								? net.minecraft.util.TypedActionResult.fail(net.minecraft.item.ItemStack.EMPTY)
								: net.minecraft.util.TypedActionResult.pass(net.minecraft.item.ItemStack.EMPTY));
	}

	private static boolean shouldConsumePanelPointer(net.minecraft.entity.player.PlayerEntity player,
													  net.minecraft.world.World world) {
		MinecraftClient client = MinecraftClient.getInstance();
		return world != null && world.isClient && client.player != null && player == client.player
				&& client.currentScreen == null
				&& ClientWatchState.isViewerStreaming()
				&& (dragging || PanelPlacement.isAimed(client));
	}

	// ------------------------------------------------------------------
	// 断线 / 进服：清掉上一局残留状态
	// ------------------------------------------------------------------

	private static void registerConnection() {
		ClientPlayConnectionEvents.DISCONNECT.register(
				(handler, client) -> client.execute(ClientWatchState::reset));
		ClientPlayConnectionEvents.JOIN.register(
				(handler, sender, client) -> client.execute(ClientWatchState::reset));
	}
}
