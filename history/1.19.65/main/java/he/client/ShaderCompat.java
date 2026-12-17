package he.client;

import com.xie.smfs.event.KeyEventHandler;
import he.ExistenceOrNothingness;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;

/**
 * Iris（光影）状态探测 + 兼容处理。
 *
 * <h2>感受的灰度</h2>
 * Iris 的最终合成挂在 {@code GameRenderer#renderWorld} 末尾，而原版后处理是在那之后、
 * HUD 之前执行 —— 所以光影包开着时，原版 {@code PostEffectProcessor} 仍然能对
 * Iris 合成后的画面做灰度。{@link WushiGrayscale} <b>不需要</b>因为光影而跳过，
 * 这里的状态只用于日志与按键冲突判断。
 *
 * <h2>Iris 默认按键冲突</h2>
 * Iris 的「切换光影」默认键和本体「打开/关闭鬼域」都是 K，
 * 由 {@link #installKeybindGuard(MinecraftClient)} 一次性处理。
 *
 * <h2>为什么用反射而不是编译期依赖</h2>
 * Iris 是可选前置，不是本模组的硬依赖。这里只按 modId 判断 + 反射调 API；
 * Iris 不在时整层直接短路，API 缺失也只降级、不抛异常。
 *
 * @author 长河
 * @license MIT
 */
public final class ShaderCompat {

	/** Iris 的 modId。 */
	private static final String IRIS_MOD_ID = "iris";

	/** Iris 官方 API 入口（v0，1.6+ 都有）。 */
	private static final String IRIS_API_CLASS = "net.irisshaders.iris.api.v0.IrisApi";

	/** 是否装了 Iris。 */
	private static final boolean IRIS_PRESENT = FabricLoader.getInstance().isModLoaded(IRIS_MOD_ID);

	private static boolean resolved;
	private static Object apiInstance;
	private static Method isShaderPackInUse;

	/** 当前是否有光影包正在渲染（由 {@link #tick()} 刷新）。 */
	private static boolean active;

	/** 上一次记录的日志状态，避免每 tick 刷屏。 */
	private static boolean lastLogged;

	/** 是否替玩家解绑过 Iris 的默认 K 键（只做一次，之后靠 options.txt 记）。 */
	private static boolean keyGuardApplied;

	/** 解绑后等玩家进世界再提示一次。 */
	private static boolean keyGuardPending;

	private ShaderCompat() {
	}

	/** @return 是否安装了 Iris。 */
	public static boolean irisPresent() {
		return IRIS_PRESENT;
	}

	/**
	 * 客户端每 tick 调用一次，刷新光影状态。
	 *
	 * <p>放在 tick 里刷新而不是每帧查询：光影开关是低频操作，
	 * 反射 20 次/秒可以忽略，但没必要在渲染线程每帧反射。
	 */
	public static void tick() {
		if (!IRIS_PRESENT) {
			return;
		}
		resolve();
		if (apiInstance == null) {
			return;
		}
		boolean now;
		try {
			now = (Boolean) isShaderPackInUse.invoke(apiInstance);
		} catch (Throwable t) {
			// API 调用失败：按无光影处理，避免把原版后处理也弄丢
			now = false;
		}
		active = now;
		if (now != lastLogged) {
			lastLogged = now;
			ExistenceOrNothingness.LOGGER.info("[{}] Iris 光影状态：{}",
					ExistenceOrNothingness.MOD_ID, now ? "已启用（原版后处理仍在 Iris 合成之后执行）" : "未启用");
		}
	}

	/** @return 当前是否真有光影包在渲染。没装 Iris / 没开光影都是 {@code false}。 */
	public static boolean shaderPackActive() {
		return IRIS_PRESENT && active;
	}

	/**
	 * 解决 Iris 默认按键和本体「打开/关闭鬼域」的冲突。
	 *
	 * <p>Iris 的 {@code iris.keybind.toggleShaders} 默认是 <b>K</b>，本体
	 * {@code key.smfs.ghostdomain.toggle} 默认也是 <b>K</b>。装了 Iris 的玩家按 K 开鬼域时，
	 * 会顺带把光影包关掉/重载（实测一次 1~2 秒卡顿），这是本体和 Iris 的默认键冲突，
	 * 不是本模组引入的，但附属模组可以替玩家收拾掉。
	 *
	 * <p>处理原则：
	 * <ul>
	 *   <li>只在两个键<b>确实相同</b>时处理；</li>
	 *   <li>只解绑 <b>Iris 仍在默认键</b> 的情况（{@code isDefault()}）——
	 *       玩家自己改过 Iris 键位就绝不动；</li>
	 *   <li>解绑 = 设为 {@code GLFW_KEY_UNKNOWN}，玩家随时能在「按键设置」里改回来；</li>
	 *   <li>写入 options.txt，并记一条 WARN 日志。</li>
	 * </ul>
	 */
	public static void installKeybindGuard(MinecraftClient client) {
		if (!IRIS_PRESENT || client == null || client.options == null) {
			return;
		}
		try {
			KeyBinding domain = KeyEventHandler.TOGGLE_GHOST_DOMAIN;
			int domainCode = InputUtil.fromTranslationKey(domain.getBoundKeyTranslationKey()).getCode();
			for (KeyBinding mapping : client.options.allKeys) {
				if (!"iris.keybind.toggleShaders".equals(mapping.getTranslationKey())) {
					continue;
				}
				int irisCode = InputUtil.fromTranslationKey(mapping.getBoundKeyTranslationKey()).getCode();
				if (irisCode == GLFW.GLFW_KEY_UNKNOWN || irisCode != domainCode) {
					return;
				}
				if (!mapping.isDefault()) {
					// 玩家自己把 Iris 键改到了和鬼域同一个键：尊重玩家选择，只警告
					ExistenceOrNothingness.LOGGER.warn(
							"[{}] Iris 的「切换光影」键与鬼域键同为 {}，建议在按键设置里改掉其中一个",
							ExistenceOrNothingness.MOD_ID, mapping.getBoundKeyTranslationKey());
					return;
				}
				mapping.setBoundKey(InputUtil.Type.KEYSYM.createFromCode(GLFW.GLFW_KEY_UNKNOWN));
				KeyBinding.updateKeysByCode();
				client.options.write();
				keyGuardApplied = true;
				keyGuardPending = true;
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] Iris 默认 K 键与鬼域键冲突，已自动解绑 Iris 的「切换光影」键（可在按键设置里改回）",
						ExistenceOrNothingness.MOD_ID);
				return;
			}
		} catch (Throwable t) {
			// 键位 API 在不同版本有差异：失败只记日志，不影响游戏
			ExistenceOrNothingness.LOGGER.warn("[{}] Iris 按键冲突检查失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	/** 进世界后把「已解绑 Iris K 键」提示一次（actionbar）。 */
	public static void notifyIfNeeded(MinecraftClient client) {
		if (!keyGuardPending || !keyGuardApplied || client == null || client.player == null) {
			return;
		}
		keyGuardPending = false;
		if (client.inGameHud != null) {
			client.inGameHud.setOverlayMessage(
					Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".iris_key"), false);
		}
	}

	/** 解析一次 Iris API（懒加载，只执行一次）。 */
	private static void resolve() {
		if (resolved) {
			return;
		}
		resolved = true;
		try {
			Class<?> apiClass = Class.forName(IRIS_API_CLASS);
			Object instance = apiClass.getMethod("getInstance").invoke(null);
			Method method = apiClass.getMethod("isShaderPackInUse");
			apiInstance = instance;
			isShaderPackInUse = method;
			ExistenceOrNothingness.LOGGER.info("[{}] 已接入 Iris API（{}）",
					ExistenceOrNothingness.MOD_ID, IRIS_API_CLASS);
		} catch (Throwable t) {
			// Iris 版本太旧或 API 被改：不崩，纯当作没有光影
			ExistenceOrNothingness.LOGGER.warn("[{}] Iris 已安装但 API 不可用，按无光影处理：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}
}
