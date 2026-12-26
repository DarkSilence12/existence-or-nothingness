package he.client.domain;

import com.mojang.blaze3d.systems.RenderSystem;
import he.ExistenceOrNothingness;
import he.client.ShaderCompat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.gl.GlUniform;
import net.minecraft.client.gl.ShaderProgram;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.Identifier;
import org.joml.Matrix4f;

/**
 * 神域专属 GLSL 着色器（1.20.1 core shader）的注册与取值。
 *
 * <h2>管线</h2>
 * <pre>
 *   assets/existence_or_nothingness/shaders/core/eon_domain_dome.json     穹顶域壁（墨幕 + 熔金符纹 + 菲涅尔金边）
 *   assets/existence_or_nothingness/shaders/core/eon_domain_ground.json   八芒神冕地面金带 + 旋转符阵 + 星内压暗
 *   assets/existence_or_nothingness/shaders/core/eon_domain_glow.json     光柱 / 天顶金环 / 日冕霞光 / 粒子 / 屏幕边缘渗光
 *   assets/existence_or_nothingness/shaders/core/eon_domain_sky.json      全维度：墨云漩涡 + 神冕巨环 + 高空巨眼
 *   assets/existence_or_nothingness/shaders/core/eon_domain_overlay.json  屏幕空间后处理：暗角 / 黑金分级 / 边缘伪色散 / 颗粒抖动
 * </pre>
 *
 * <h2>降级</h2>
 * <ul>
 *   <li>任一程序没注册上（编译/链接失败、资源被别的包覆盖）：{@link #ready()} 为 false，
 *       渲染层走「纯几何 + 原版 position_color」的完整美观版本；</li>
 *   <li>Iris 正开着光影包：原版 core shader 会被光影包管线接管、观感不可控，同样走降级版；</li>
 *   <li>{@code -Deon.domain.forceFallback=true}：强制降级（联调 / 实机验证降级路径用）。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class GodDomainShaders {

	public static final Identifier DOME = new Identifier(ExistenceOrNothingness.MOD_ID, "eon_domain_dome");
	public static final Identifier GROUND = new Identifier(ExistenceOrNothingness.MOD_ID, "eon_domain_ground");
	public static final Identifier GLOW = new Identifier(ExistenceOrNothingness.MOD_ID, "eon_domain_glow");
	public static final Identifier SKY = new Identifier(ExistenceOrNothingness.MOD_ID, "eon_domain_sky");
	public static final Identifier OVERLAY = new Identifier(ExistenceOrNothingness.MOD_ID, "eon_domain_overlay");
	public static final Identifier SOFT = new Identifier(ExistenceOrNothingness.MOD_ID, "eon_domain_soft");
	/** 1.20.68 信标域（pinned）：完整闭合球壳（eon_domain_sphere.json，几何 = 整球经纬网格，纹样与色板同穹顶/地面统一暖金）。 */
	public static final Identifier SPHERE = new Identifier(ExistenceOrNothingness.MOD_ID, "eon_domain_sphere");

	private static ShaderProgram dome;
	private static ShaderProgram ground;
	private static ShaderProgram glow;
	private static ShaderProgram sky;
	private static ShaderProgram overlay;
	private static ShaderProgram soft;
	private static ShaderProgram sphere;

	private static boolean registered;
	/** 某一帧用自定义管线画炸了（程序被关 / 驱动不吃）：之后固定走降级，直到下次资源重载重新注册成功。 */
	private static boolean broken;
	private static boolean loggedMissing;
	private static boolean loggedBroken;

	private GodDomainShaders() {
	}

	/** 客户端初始化时调用一次：把 5 个 core shader 挂进原版 ShaderProgram 注册回调。 */
	public static void register() {
		if (registered) {
			return;
		}
		registered = true;
		CoreShaderRegistrationCallback.EVENT.register(context -> {
			// 每次资源重载都会回到这里：清掉上次的损坏标记
			broken = false;
			dome = null;
			ground = null;
			glow = null;
			sky = null;
			overlay = null;
			soft = null;
			sphere = null;
			try {
				context.register(DOME, VertexFormats.POSITION_TEXTURE_COLOR, p -> dome = p);
				context.register(GROUND, VertexFormats.POSITION_TEXTURE_COLOR, p -> ground = p);
				context.register(GLOW, VertexFormats.POSITION_TEXTURE_COLOR, p -> glow = p);
				context.register(SKY, VertexFormats.POSITION_TEXTURE_COLOR, p -> sky = p);
				context.register(OVERLAY, VertexFormats.POSITION_TEXTURE_COLOR, p -> overlay = p);
				context.register(SOFT, VertexFormats.POSITION_TEXTURE_COLOR, p -> soft = p);
				context.register(SPHERE, VertexFormats.POSITION_TEXTURE_COLOR, p -> sphere = p);
				ExistenceOrNothingness.LOGGER.info("[{}] 神域着色器已登记：eon_domain_dome / ground / glow / sky / overlay / soft / sphere",
						ExistenceOrNothingness.MOD_ID);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 神域着色器登记失败，将走降级渲染：{}",
						ExistenceOrNothingness.MOD_ID, t.toString());
			}
		});
	}

	private static boolean forceFallback() {
		try {
			return Boolean.getBoolean("eon.domain.forceFallback");
		} catch (Throwable t) {
			return false;
		}
	}

	/** 7 个程序是否都已加载好（1.20.68 起含 eon_domain_sphere）。 */
	public static boolean loaded() {
		return dome != null && ground != null && glow != null && sky != null && overlay != null && soft != null
				&& sphere != null;
	}

	/** 这一帧能不能用自定义着色器管线（Iris 光影包开着 / 加载失败 / 被标记损坏 → false）。 */
	public static boolean ready() {
		if (forceFallback() || broken) {
			return false;
		}
		if (!loaded()) {
			if (!loggedMissing) {
				loggedMissing = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 神域着色器未全部就绪（dome={} ground={} glow={} sky={} overlay={} soft={} sphere={}），走降级渲染",
						ExistenceOrNothingness.MOD_ID, dome != null, ground != null, glow != null, sky != null, overlay != null, soft != null, sphere != null);
			}
			return false;
		}
		if (ShaderCompat.shaderPackActive()) {
			return false;
		}
		return true;
	}

	public static ShaderProgram dome() {
		return dome;
	}

	public static ShaderProgram ground() {
		return ground;
	}

	public static ShaderProgram glow() {
		return glow;
	}

	public static ShaderProgram sky() {
		return sky;
	}

	public static ShaderProgram overlay() {
		return overlay;
	}

	/** 软粒子程序（墨絮 / 墨黑灰烬，预乘 over）。 */
	public static ShaderProgram soft() {
		return soft;
	}

	/** 信标域闭合球壳程序（1.20.68；预乘 over）。 */
	public static ShaderProgram sphere() {
		return sphere;
	}

	// ------------------------------------------------------------------
	// 混合状态缓存复位（1.20.1 的 ShaderProgram.bind() → GlBlendState.enable() 带静态去重）
	// ------------------------------------------------------------------

	/**
	 * 1.20.1 的 {@code GlBlendState.enable()} 用一个静态 {@code activeBlendState} 做去重：
	 * 「目标状态 == 缓存」就直接返回，不再下发 GL 混合。而原版/模组里到处都有直接调
	 * {@code RenderSystem.blendFunc(...)} / {@code disableBlend()} 的地方（不会更新那个缓存），
	 * 于是缓存可能和真实 GL 状态脱节 —— 绑定 JSON 混合和缓存相同的程序时混合不会被设回去。
	 *
	 * <p>神域自绘管线<b>完全依赖</b>各程序 JSON 里的 blend（见 eon_domain_*.json），
	 * 所以每帧开画前 / 画完后把缓存清空一次，强制下一次 bind() 一定把 JSON 混合重新下发。
	 * 降级路径不调用本方法（{@link GodDomainFallback} 仍依赖 position_color 的旧混合缓存技巧）。
	 */
	public static void resetBlendCache() {
		try {
			resolveFields();
			if (activeBlendField != null) {
				activeBlendField.set(null, null);
			}
		} catch (Throwable ignored) {
			// 反射失败：退回「不复位」的旧行为（多程序交替时仍大部分正确）
		}
	}

	// ------------------------------------------------------------------
	// 1.20.69 生产环境反射修复：开发环境（Yarn 名）与生产整合包（intermediary 名）都能解析
	// ------------------------------------------------------------------
	// 1.20.66 的修复只在开发环境（projA，运行时字段名是 Yarn 的 blendState/activeProgramGlRef）
	// 生效；真实整合包跑的是 intermediary（field_29464 / field_29486 …），字符串字面量不会被
	// Loom 重映射，getDeclaredField("blendState") 直接抛 NoSuchFieldException 且被 catch 吞掉，
	// 于是「复位混合缓存 + 强制重新绑定」在真实包里全是空操作 —— 1.20.66 在 projA 通过、
	// 真实包仍整屏黑屏的根因就在这里。现在按「候选名（Yarn → intermediary → 混淆名）→ 按类型兜底」解析，
	// 并把解析结果打进日志，实机可直接核对。

	private static volatile boolean fieldsResolved;
	private static java.lang.reflect.Field shaderBlendField;
	private static boolean blendFieldChecked;
	private static java.lang.reflect.Field activeBlendField;
	private static boolean bindFieldsChecked;
	private static java.lang.reflect.Field fGlRef;
	private static java.lang.reflect.Field fActive;

	/** 先按候选名找字段，找不到再按「唯一匹配的类型 + 静态性」兜底。 */
	private static java.lang.reflect.Field findField(Class<?> owner, Class<?> type, boolean wantStatic, String... names) {
		java.util.HashSet<String> wanted = new java.util.HashSet<>(java.util.Arrays.asList(names));
		for (java.lang.reflect.Field f : owner.getDeclaredFields()) {
			if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) == wantStatic && f.getType() == type
					&& wanted.contains(f.getName())) {
				f.setAccessible(true);
				return f;
			}
		}
		java.lang.reflect.Field found = null;
		for (java.lang.reflect.Field f : owner.getDeclaredFields()) {
			if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) == wantStatic && f.getType() == type) {
				if (found != null) {
					return null; // 同类型不唯一，宁可不用也不猜错
				}
				found = f;
			}
		}
		if (found != null) {
			found.setAccessible(true);
		}
		return found;
	}

	private static synchronized void resolveFields() {
		if (fieldsResolved) {
			return;
		}
		fieldsResolved = true;
		try {
			activeBlendField = findField(net.minecraft.client.gl.GlBlendState.class,
					net.minecraft.client.gl.GlBlendState.class, true,
					"activeBlendState", "field_1484", "a");
			shaderBlendField = findField(ShaderProgram.class,
					net.minecraft.client.gl.GlBlendState.class, false,
					"blendState", "field_29464", "H");
			fActive = findField(ShaderProgram.class, ShaderProgram.class, true,
					"activeProgram", "field_29485", "w");
			fGlRef = findField(ShaderProgram.class, int.class, true,
					"activeProgramGlRef", "field_29486", "x");
			ExistenceOrNothingness.LOGGER.info("[{}] 神域 GL 反射解析：activeBlendState={} shaderBlendState={} activeProgram={} activeProgramGlRef={}",
					ExistenceOrNothingness.MOD_ID,
					activeBlendField == null ? "FAIL" : activeBlendField.getName(),
					shaderBlendField == null ? "FAIL" : shaderBlendField.getName(),
					fActive == null ? "FAIL" : fActive.getName(),
					fGlRef == null ? "FAIL" : fGlRef.getName());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域 GL 反射解析异常：{}", ExistenceOrNothingness.MOD_ID, String.valueOf(t));
		}
	}

	// ------------------------------------------------------------------
	// 1.20.66 修复：自绘结束后把混合缓存复位成「原版 core 着色器标准态」
	// ------------------------------------------------------------------
	//
	// 根因：GlBlendState.enable() 的静态去重缓存（activeBlendState）只在「缓存为 null」或
	// 「blendDisabled 变了」时才更新。神域自绘里有几支程序是预乘混合（dome / ground / glow / soft / sky：
	// srcrgb=one, dstrgb=1-srcalpha），把它们绑定 / 画完之后 activeBlendState 就停在预乘态。
	// 随后原版 core 程序（srcalpha / 1-srcalpha）来 bind() 时：既不算 equals（不会早退），
	// blendDisabled 又相同（不进更新分支）→ activeBlendState 一直停在预乘态，于是每一次原版 bind()
	// 都会重新下发 blendFunc(srcalpha, 1-srcalpha)，把原版自己在 draw 前设好的自定义混合冲掉。
	// 典型受害：InGameHud.renderVignetteOverlay —— 它先 blendFuncSeparate(ZERO, ONE_MINUS_SRC_COLOR, ...)
	// 再画整屏 vignette.png（乘法暗角：中心纯黑、边缘亮）；blendFunc 被冲成 alpha 混合后整屏直接变成
	// 那张暗角贴图 ⇒ 开关神域（幕 3 未亮起时最后绑的是预乘程序）后整屏发黑，且关域后仍残留。
	// 修法：每帧自绘 finally 里把 activeBlendState 指回原版标准态（eon_domain_overlay.json 的 blend 配置
	// 与所有原版 core 着色器一致），使随后原版 bind() 命中 equals 早退、不再动 blendFunc。

	private static boolean restoreLogged;

	public static void restoreVanillaBlendCache() {
		try {
			resolveFields();
			if (!restoreLogged) {
				restoreLogged = true;
				ExistenceOrNothingness.LOGGER.info("[{}] 神域混合缓存复位：{}（shaderBlend={}，overlay={}）",
						ExistenceOrNothingness.MOD_ID,
						(activeBlendField != null && shaderBlendField != null && overlay != null) ? "ACTIVE" : "INACTIVE",
						shaderBlendField == null ? "null" : shaderBlendField.getName(),
						overlay != null);
			}
			if (activeBlendField == null || shaderBlendField == null || overlay == null) {
				return;
			}
			Object std = shaderBlendField.get(overlay);
			if (std != null) {
				activeBlendField.set(null, std);
			}
		} catch (Throwable t) {
			if (!restoreLogged) {
				restoreLogged = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 神域混合缓存复位失败（反射异常）：{}",
						ExistenceOrNothingness.MOD_ID, String.valueOf(t));
			}
		}
	}

	// ------------------------------------------------------------------
	// 强制重新绑定（1.20.62 第 4 轮根因修复）
	// ------------------------------------------------------------------
	// 1.20.1 的 ShaderProgram.bind() 用静态字段 activeProgramGlRef 做「程序是否已绑定」的去重：
	//     if (this.glRef != activeProgramGlRef) { GlProgramManager.useProgram(glRef); activeProgramGlRef = glRef; }
	// 其它代码（Sodium / Iris / 任何直接 glUseProgram 的模组，甚至原版某些路径）切了 GL 程序却没更新这个静态字段时，
	// 我们的 bind() 会跳过 useProgram → uniform 传给了别人的程序、绘制也用别人的程序 → 画面逐帧抽风（棕/黑交替、米黄满屏、纯黑）。
	// 每次自绘前把两份静态缓存清成 -1/null，保证 bind() 一定真的调用 useProgram。

	private static boolean bindFixLogged;

	public static void forceBind() {
		try {
			resolveFields();
			if (!bindFixLogged) {
				bindFixLogged = true;
				ExistenceOrNothingness.LOGGER.info("[{}] 神域强制重绑：{}（activeProgram={}，activeProgramGlRef={}）",
						ExistenceOrNothingness.MOD_ID,
						(fGlRef != null && fActive != null) ? "ACTIVE" : "INACTIVE",
						fActive == null ? "null" : fActive.getName(),
						fGlRef == null ? "null" : fGlRef.getName());
			}
			if (fGlRef != null) {
				fGlRef.setInt(null, -1);
			}
			if (fActive != null) {
				fActive.set(null, null);
			}
		} catch (Throwable t) {
			if (!bindFixLogged) {
				bindFixLogged = true;
				ExistenceOrNothingness.LOGGER.warn("[{}] 神域强制重绑失败（反射异常）：{}",
						ExistenceOrNothingness.MOD_ID, String.valueOf(t));
			}
		}
	}

	/** 诊断用：读当前缓存的 activeBlendState（1.20.69 起开发/生产都能读到）。 */
	static Object debugActiveBlend() throws Exception {
		resolveFields();
		return activeBlendField == null ? null : activeBlendField.get(null);
	}

	/** 诊断用：读当前缓存的 activeProgramGlRef（1.20.69 起开发/生产都能读到）。 */
	static Integer debugActiveProgramGlRef() throws Exception {
		resolveFields();
		return fGlRef == null ? null : fGlRef.getInt(null);
	}

	/** 自定义管线某次绘制抛异常：标记损坏并转降级（只记一条日志）。 */
	public static void markBroken(Throwable why) {
		if (!broken) {
			broken = true;
			loggedBroken = true;
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域着色器管线异常，本帧起降级为原版着色器几何版：{}",
					ExistenceOrNothingness.MOD_ID, String.valueOf(why));
		}
	}

	/** 当前是不是降级态（诊断行用）。 */
	public static String modeText() {
		if (forceFallback()) {
			return "降级(强制)";
		}
		if (broken) {
			return "降级(管线异常)";
		}
		if (!loaded()) {
			return "降级(着色器未就绪)";
		}
		if (ShaderCompat.shaderPackActive()) {
			return "降级(Iris 光影包)";
		}
		return "自绘着色器管线";
	}

	/** 退出世界时复位一次性日志标记（程序本身由资源管理器管，不动）。 */
	public static void reset() {
		loggedMissing = false;
		loggedBroken = false;
	}

	// ------------------------------------------------------------------
	// uniform 工具（名字对不上 / 程序没加载都不抛，静默跳过）
	// ------------------------------------------------------------------

	public static void setMat(ShaderProgram program, String name, Matrix4f value) {
		GlUniform u = uniform(program, name);
		if (u != null) {
			u.set(value);
		}
	}

	public static void set1(ShaderProgram program, String name, float v) {
		GlUniform u = uniform(program, name);
		if (u != null) {
			u.set(v);
		}
	}

	public static void set3(ShaderProgram program, String name, float x, float y, float z) {
		GlUniform u = uniform(program, name);
		if (u != null) {
			u.set(x, y, z);
		}
	}

	private static GlUniform uniform(ShaderProgram program, String name) {
		if (program == null) {
			return null;
		}
		try {
			return program.getUniform(name);
		} catch (Throwable t) {
			return null;
		}
	}

	/** 给 RenderSystem.setShader(Supplier) 用的空安全取法。 */
	public static ShaderProgram orNull(ShaderProgram p) {
		return p;
	}

	/** 调试用：强制刷新 RenderSystem 的 shader 绑定（避免编译器优化未使用告警）。 */
	public static void noop() {
		RenderSystem.getShader();
	}
}