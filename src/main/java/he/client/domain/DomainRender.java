package he.client.domain;

import com.mojang.blaze3d.systems.RenderSystem;
import he.ExistenceOrNothingness;
import he.client.GodClientState;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.FogShape;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.List;
import java.util.Locale;

/**
 * 神域 · 渲染入口（工期：开合动画 / 雾 / 音效 / 粒子 / 诊断日志）。
 *
 * <h2>1.20.61 起的口径：画面主导权完全在本模组</h2>
 * <ul>
 *   <li><b>画面全部由本模组自绘</b>（{@link GodDomainVfx} 的专属 GLSL 管线；
 *       着色器不可用时自动降级到 {@link GodDomainFallback} 的原版着色器几何版）。
 *       不再因为 guiyu（鬼域附属）有任何状态而隐藏自己的穹顶 / 地面法阵 / 雾 / 压暗 / 屏幕色调；</li>
 *   <li>guiyu 只保留<b>逻辑 / 兼容层</b>（{@link he.compat.GuiyuDomainCompat}）：神域注册为真正的
 *       鬼域（黑域第 8 层）、shenyu 调色板、outline、setPlayerRange、层数表、冲突 / 压制；
 *       它画不画、形状有没有上传，都不再影响我们的画面；</li>
 *   <li>不再向 guiyu 上传「八芒神冕」形状（{@link DomainShapeBridge} 默认停用，
 *       只有 {@code -Deon.domain.guiyuShape=true} 才启用）；</li>
 *   <li>{@code -Deon.domain.selfrender} 调试开关保留：{@code auto}/{@code self}（默认，自绘）、
 *       {@code off}（完全不画）、{@code guiyu}（旧口径：本模组不画，留给 guiyu 试画，仅排障用）。</li>
 * </ul>
 *
 * <h2>分工</h2>
 * <ul>
 *   <li>{@link #afterSetup}：域内把雾压成暗琥珀黑，远处地形化进墨里；</li>
 *   <li>{@link #last}：调 {@link GodDomainVfx#render} 画整套神域（含屏幕后处理），
 *       每帧由 {@link GodDomainVfx} 自己备份 / 还原渲染状态；</li>
 *   <li>{@link #tick}：驱动 {@link DomainClientState}（网络包插值）、开合音效、少量原版金尘粒子；</li>
 *   <li>{@link #debugLog}：每 5 秒一条诊断行（含 guiyu 快照只读探针，方便核对有没有双画）。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class DomainRender {

	/** 触发开域音效的强度阈值。 */
	private static final float SOUND_ON = 0.55f;
	/** 触发收域音效的强度阈值。 */
	private static final float SOUND_OFF = 0.22f;

	/** 域内雾色：暗琥珀黑（不再是旧版的蓝黑）。 */
	public static final float FOG_R = 0.034f;
	public static final float FOG_G = 0.020f;
	public static final float FOG_B = 0.009f;
	/**
	 * 1.20.104：全维度天幕地平线同色雾。
	 *
	 * <p>与 {@code eon_domain_sky.fsh} 的地平线暗琥珀（实测截图中位色约 sRGB(33,21,11)）对齐：
	 * 天幕出现（α 从 0→1）时雾色也按同一条 {@code smoothstep(0, 0.20, openT)} 曲线从原版远景雾切到这组暗琥珀，
	 * 已加载区块边缘的远景地形化进天幕同色，而不是被原版天蓝雾（RGB≈120,167,255）染出一条亮蓝细线。</p>
	 */
	private static final float SKY_FOG_R = 0.135f;
	private static final float SKY_FOG_G = 0.084f;
	private static final float SKY_FOG_B = 0.042f;
	/** 天幕 α 完全显现的 openT 阈值（与 sky shader 的 smoothstep(0.0, 0.20, U_Open) 一致）。 */
	private static final float SKY_FOG_REVEAL_END = 0.20f;
	/**
	 * 1.20.68：正常（非全维度）神域的暗琥珀吞没雾只给「域心深处」的镜头 —— 镜头距域心 ≤ {@code R × 0.68} 才压雾。
	 *
	 * <p>真实包 1.20.67 会话反馈（fb_01）：神域半径 R=64，玩家站在域界附近（d=62.2 / 64，距域壁仅 1.8 格）
	 * 往外看时，视野里 99% 是<b>域外的世界</b>，但旧逻辑只看「镜头在球内」就套上 near=R×0.10=6.4 格、
	 * far=R×0.52=33.3 格、色 (0.034,0.020,0.009) ≈ sRGB(9,5,2) 的暗琥珀雾 —— 于是整个地平线以下被吞成一条
	 * 近黑雾墙 / 远景只剩黑色剪影，看起来就是「域外这些黑雾」。</p>
	 *
	 * <p>1.20.68 起：镜头在域界附近（d &gt; 0.68R）→ 不再压这层雾，直接还原原版远景雾（域外世界照常可见）；
	 * 只有真正身处域内深处才保留暗琥珀吞没雾，并且把起雾距离放宽（near R×0.30 → far R×0.95，原 0.10 / 0.52），
	 * 不再在眼前 6 格就开始发黑（也不能太近：q156 试过 0.22/0.80 会把域内地面法阵压暗）。全维度天幕（skyHere）的吞没雾与判据不变。</p>
	 */
	private static final float FOG_INNER_FRACTION = 0.68f;

	private static final float GOLD_R = 1.00f;
	private static final float GOLD_G = 0.74f;
	private static final float GOLD_B = 0.30f;

	private static float lastStrength;
	private static long lastErrorAt;
	private static long lastDebugAt;
	private static boolean loggedFirst;
	/**
	 * 1.20.69：本模组上一次正在接管神域画面的时刻（ms）。关闭后服务端会延迟 40 tick 才摘掉
	 * smfs 的黑域效果，这期间本模组要延续接管雾，避免 smfs 黑雾回潮，见 {@link #smfsFogGrace}。
	 */
	private static long lastOwnFogMs;
	private static final long SMFS_FOG_GRACE_MS = 5000L;
	private static String loggedMode = "";

	private DomainRender() {
	}

	public static void register() {
		WorldRenderEvents.AFTER_SETUP.register(context -> guarded("afterSetup", () -> afterSetup(context)));
		// 防双画（第二处）：AFTER_SETUP 严序晚于 guiyu 的 WorldRenderEvents.START 监听，
		// 在这里清掉 guiyu 黑域渲染器的 active，同帧 guiyu 就不会再给神自己画 legacy 黑域膜
		WorldRenderEvents.AFTER_SETUP.register(context -> guarded("antiDouble",
				() -> {
					if (!selfDrawEnabled()) {
						return;
					}
					// 1.20.70：只在「本模组神域正在自绘」的帧压 guiyu 黑槽渲染器（含关域后 smfs 效果
					// 尚未摘除的 5 秒宽限，口径同 smfsFogGrace）。此前只看 selfDrawEnabled()，
					// 默认配置下每帧都 reset BlackGhostDomainRenderer.INSTANCE → startTime/gameTime
					// 被反复清零，guiyu 黑槽（无闻无视黑域 / 其它黑域）的展开动画永远起不来。
					// 1.20.71：鬼母灰白域改走 guiyu 原生调色板渲染（不是黑槽，见 GuiyuDomainCompat.PALETTE_GUIMU），
					// 这里只压黑槽；guiyu 灰槽 / 鬼母调色板 / 其它玩家的鬼域一律放行，不压、不 reset。
					boolean godActive = DomainClientState.strength() > 0.01f || GodDomainVfx.active();
					if (godActive || smfsFogGrace(MinecraftClient.getInstance().player)) {
						he.compat.GuiyuDomainCompat.suppressClientBlackDomainRenderer();
					}
				}));
		WorldRenderEvents.LAST.register(context -> guarded("last", () -> last(context)));
			// 真正的画面绘制推迟到 WorldRenderer.render 的 RETURN（见 WorldRendererDomainOverlayMixin）：
			// guiyu 的「新鬼域」也注入在 RETURN（priority 1000），我们的 mixin 是 1500（后应用 → 后执行），
			// 所以整套神域自绘（穹顶/地面/天幕）一定画在 guiyu 鬼域层之上，不会被它的米黄膜盖掉。
		// 开始 + 结束各扫一次：guiyu 的快照包在客户端 tick 里落地，结束后扫一遍保证本帧渲染前已经摘掉
		ClientTickEvents.START_CLIENT_TICK.register(client -> guarded("tickStart", DomainRender::suppressGuiyuDoubleDraw));
		ClientTickEvents.END_CLIENT_TICK.register(client -> guarded("tick", () -> {
			suppressGuiyuDoubleDraw();
			tick(client);
		}));
	}

	/**
	 * 防双画（客户端）：本模组已自绘整套神域画面，guiyu 的客户端快照只保留服务端逻辑，
	 * 每 tick 把 shenyu 色号的快照从它的渲染缓存里摘掉（细节见
	 * {@link he.compat.GuiyuDomainCompat#suppressClientRenderedSnapshots(int)}）。
	 *
	 * <p>只在自绘开启时摘：{@code -Deon.domain.selfrender=guiyu} 排障模式要留给 guiyu 自己画。
	 */
	private static void suppressGuiyuDoubleDraw() {
		if (!selfDrawEnabled()) {
			return;
		}
		int idx = he.compat.GuiyuDomainCompat.paletteIndex();
		if (idx >= 0) {
			he.compat.GuiyuDomainCompat.suppressClientRenderedSnapshots(idx);
		}
		// 1.20.71：只摘神域（shenyu 色号）快照。鬼母灰白域的快照（GuiyuDomainCompat.PALETTE_GUIMU 色号）
		// 是 guiyu 原生渲染器的数据源，必须完整保留、放行。
	}

	/**
	 * 断线 / 退出世界 / 换存档时复位跨世界残留的静态状态。
	 * 由 {@code ExistenceOrNothingnessClient.resetClientState()} 统一调用。
	 */
	public static void reset() {
		lastStrength = 0.0f;
		lastOwnFogMs = 0L;
		loggedFirst = false;
		loggedMode = "";
		lastDebugAt = 0L;
		fogAssertOn = false;
		pendingDraw = false;
		pendingCtx = null;
		pendingCenters = java.util.Collections.emptyList();
		pendingStrength = 0.0f;
		GodDomainVfx.reset();
		GodDomainShaders.reset();
		he.compat.GuiyuDomainRenderProbe.reset();
	}

	/** 诊断用：1.20.61 起画面恒由本模组自绘（不再让位给 guiyu）。 */
	public static boolean ownershipDelegated() {
		return false;
	}

	/** 诊断用：当前渲染口径的一句话说明。 */
	public static String ownershipReasonText() {
		return "神域渲染：自绘着色器管线";
	}

	/**
	 * 渲染调试开关 {@code -Deon.domain.selfrender}：
	 * {@code auto} / {@code self}（默认，自绘）、{@code off}（不画）、{@code guiyu}（旧口径，本模组不画留给 guiyu 试画）。
	 */
	private static String selfRenderMode() {
		try {
			// ① 调试覆盖优先：-Deon.domain.selfrender=auto|self|off|guiyu（显式传了非空值才算）
			String v = System.getProperty("eon.domain.selfrender", "");
			if (v != null) {
				v = v.trim().toLowerCase(Locale.ROOT);
				if (!v.isEmpty()) {
					return v;
				}
			}
			// ② 玩家配置：config/existence_or_nothingness_client.json 的 domain_render_mode
			//    "eon"（默认）→ 自研管线；"guiyu" → 让位给鬼域附属 guiyu 原生鬼域渲染
			return he.client.EonClientConfig.isGuiyuDomainRenderMode() ? "guiyu" : "auto";
		} catch (Throwable t) {
			return "auto";
		}
	}

	private static boolean selfDrawEnabled() {
		String m = selfRenderMode();
		return !"off".equals(m) && !"guiyu".equals(m);
	}

	/** 渲染层任何异常都不能把游戏带崩：记一条（5 秒内只记一次）然后这一帧不画。 */
	private static void guarded(String where, Runnable action) {
		try {
			action.run();
		} catch (Throwable t) {
			long now = System.currentTimeMillis();
			if (now - lastErrorAt > 5000L) {
				lastErrorAt = now;
				ExistenceOrNothingness.LOGGER.error("[{}] 神域渲染异常（{}），这一帧跳过",
						ExistenceOrNothingness.MOD_ID, where, t);
			}
		}
	}

	// ------------------------------------------------------------------
	// 每 tick：状态 + 音效 + 少量原版金尘
	// ------------------------------------------------------------------

	private static void tick(MinecraftClient client) {
		DomainClientState.tick(client);
		ClientPlayerEntity player = client.player;
		ClientWorld world = client.world;
		if (player == null || world == null) {
			return;
		}
		float strength = DomainClientState.strength();
		boolean activeNow = strength > 0.01f || GodDomainVfx.active();
		if (selfDrawEnabled() && activeNow) {
			lastOwnFogMs = System.currentTimeMillis();
		}
		if (selfDrawEnabled() && (activeNow || smfsFogGrace(client.player))) {
			// 1.20.63：神域在播时，本机神身上挂着的本体第 8 层鬼域（smfs 遗留渲染）每 tick 重建的源列表立刻清掉，
			// 免得它在 LAST（神域画面之后/之前都算）画出一颗 160 格黑球 / 暗天穹（q132 s30/s31 实测）。
			// 1.20.69：关域后 smfs 效果延迟 40 tick 才摘，宽限期内同样清，避免黑球回潮。
			suppressLegacyGhostDomain();
		}
		if (strength >= SOUND_ON && lastStrength < SOUND_ON) {
			player.playSound(SoundEvents.BLOCK_BEACON_ACTIVATE, 0.65f, 0.34f);
		} else if (strength <= SOUND_OFF && lastStrength > SOUND_OFF) {
			player.playSound(SoundEvents.BLOCK_BEACON_DEACTIVATE, 0.55f, 0.45f);
		}
		lastStrength = strength;
		if (strength <= 0.05f || !selfDrawEnabled()) {
			return;
		}
		// 1.20.62：停用原版 DustParticle 补充金尘——它按 scale 生成 2~3 格的巨大柔边片，
		// 且被域内暗琥珀雾染成近黑、还写深度，会挡住自绘穹顶（竖黑条的根因）。
		// 金烬粒子改由 GodDomainVfx 的 soft 着色器自绘（圆点 billboard，不写深度）。
	}

	/** 少量原版金尘作为「自绘金烬」之外的补充（自绘粒子在 {@link GodDomainVfx} 里）。 */
	private static void spawnDust(ClientWorld world, ClientPlayerEntity player, float strength) {
		Vec3d eye = player.getEyePos();
		List<DomainClientState.Center> centers = DomainClientState.visible(world, eye);
		if (centers.isEmpty()) {
			return;
		}
		DomainClientState.Center center = centers.get(0);
		double radius = center.visualRadius();
		double distance = Math.sqrt(center.squaredDistanceTo(eye));
		if (distance > radius * 2.5 + 32.0) {
			return;
		}
		int count = MathHelper.clamp(Math.round(strength * 3.0f), 1, 3);
		for (int i = 0; i < count; i++) {
			double theta = world.random.nextDouble() * Math.PI * 2.0;
			double phi = Math.acos(2.0 * world.random.nextDouble() - 1.0);
			double spread = 4.0 + world.random.nextDouble() * 14.0;
			double sinPhi = Math.sin(phi);
			double x = eye.x + sinPhi * Math.cos(theta) * spread;
			double y = eye.y + Math.cos(phi) * spread;
			double z = eye.z + sinPhi * Math.sin(theta) * spread;
			double dx = center.rx - x;
			double dy = center.ry - y;
			double dz = center.rz - z;
			double length = Math.max(0.001, Math.sqrt(dx * dx + dy * dy + dz * dz));
			double speed = 0.012 + world.random.nextDouble() * 0.010;
			DustParticleEffect dust = new DustParticleEffect(
					new Vector3f(GOLD_R, GOLD_G, GOLD_B), 0.7f + world.random.nextFloat() * 0.6f);
			world.addParticle(dust, x, y, z,
					dx / length * speed, dy / length * speed + 0.004, dz / length * speed);
		}
	}

	// ------------------------------------------------------------------
	// 雾：域内把远处吞进暗琥珀黑里
	// ------------------------------------------------------------------

	private static void afterSetup(WorldRenderContext context) {
		if (!selfDrawEnabled()) {
			return;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		ClientWorld world = client.world;
		if (world == null) {
			return;
		}
		// 1.20.63 第 19 轮：guiyu 的 shenyu 快照在「全维度」段会被服务端持续重发（q134 实测 s15~s18 快照=true，
		// 快照一来 guiyu 的 DomainMeshRenderer 就在 WorldRenderer TAIL 画它自己的整屏金膜 → 全维度天幕变一片琥珀色）。
		// 只靠每 tick 摘一次不够：AFTER_SETUP 早于 guiyu 的域网格渲染，每帧再摘一次（和 tick 里同一个操作，只摘 shenyu 色号）。
		suppressGuiyuDoubleDraw();
		fogAssertOn = false;
		float strength = DomainClientState.strength();
		boolean vfxActive = GodDomainVfx.active();
		if (strength > 0.01f || vfxActive) {
			// 1.20.63：AFTER_SETUP 早于本体的 GhostDomainWorldRenderer（注册在 WorldRenderEvents.LAST），
			// 这里再清一次，保证本帧它画不出遗留黑球 / 暗天穹。
			suppressLegacyGhostDomain();
		}
		if (strength > 0.01f || vfxActive) {
			lastOwnFogMs = System.currentTimeMillis();
		}
		boolean smfsGrace = smfsFogGrace(client.player);
		if (strength <= 0.01f && !vfxActive && !smfsGrace) {
			// 1.20.68：这一帧本模组不再管雾（fogAssertOn 保持 false）→ 别的模组设什么就是什么。
			// 1.20.69：门槛从 0.05 收紧到 0.01 —— 真实包开域首帧日志正是「强度=0.04 开合=0.00」，
			// 旧门槛会在这里提前 return，把雾权交给 smfs EffectRenderHandler 的 0.05/0.05/0.05 黑雾；
			// 关域后 smfs 效果还会延迟 40 tick 才摘，由 smfsFogGrace 覆盖这段时间，继续用本模组的雾断言。
			if (GodDomainVfx.dbg("fog")) {
				fogDbg("skip", "str=" + fmt2(strength) + " vfx=0 smfs=0");
			}
			return;
		}
		if (strength <= 0.01f && !vfxActive && smfsGrace && GodDomainVfx.dbg("fog")) {
			fogDbg("grace", "str=" + fmt2(strength) + " vfx=0 smfs=1");
		}
		Camera camera = context.camera();
		Vec3d pos = camera.getPos();
		float tickDelta = context.tickDelta();
		DomainClientState.Center center = DomainClientState.containing(world, pos);
		float radius = -1.0f;
		boolean skyHere = false;
		// 1.20.68：记下本帧这座域的圆心（正常域用 Center.rx/ry/rz，淡出用冻结的 fade 圆心）——
		// 用来判「镜头在域心深处还是贴着域界」。
		double ccx = 0.0, ccy = 0.0, ccz = 0.0;
		if (center != null) {
			radius = (float) center.visualRadius();
			skyHere = DomainClientState.fullDimension() && !center.pinned;
			ccx = center.rx;
			ccy = center.ry;
			ccz = center.rz;
		} else if (vfxActive && GodDomainVfx.fadeValidNow()) {
			// 1.20.64：关域倒放（openT 1→0）期间 centers 已空 / strength 已归零 —— 用冻结的最后一座域判「相机在不在它的球里」，
			// 雾与天幕跟着同一条 openT 曲线退场（不会突然跳没）。
			double[] fs = GodDomainVfx.fadeSphere();
			double dx = pos.x - fs[0], dy = pos.y - fs[1], dz = pos.z - fs[2];
			// 1.20.105：全维度天幕退场不受相机位置限制（同维度任意高度/距离继续按 openT 退场）
			boolean fadeSky = GodDomainVfx.fadeSkyHere();
			if (fadeSky || dx * dx + dy * dy + dz * dz <= fs[3] * fs[3]) {
				radius = (float) fs[3];
				skyHere = fadeSky;
				ccx = fs[0];
				ccy = fs[1];
				ccz = fs[2];
			}
		}
		// 1.20.63 第 19 轮：全维度天幕 = 天空层。此刻原版刚清完屏、画完天空，地形 / 实体 / 粒子还没画 →
		// 在这里铺整屏天幕 quad，之后的地形与实体天然画在它上面（世界完整可见）。
		if (skyHere && radius > 0.0f) {
			try {
				GodDomainVfx.renderSkyLayer(context, DomainClientState.visible(world, pos), strength);
			} catch (Throwable t) {
				// 天幕层异常不影响其余渲染
			}
		}
		// 1.20.64 三幕开域：雾属于「幕 3 · 收束成型」—— 幕 1（脚底起阵）/ 幕 2（穹顶垂落）期间域内仍是原版远景雾
		// （照样走 applyFogOverride 压住 smfs 黑雾）；幕 3 进度 a3 把它平滑压成域内暗琥珀雾。关域倒放时 a3 先 1→0 → 雾先还原。
		float a3 = GodDomainVfx.act3Now();
		float[] vf = vanillaFogParams(client, world, pos, tickDelta);
		// 1.20.68：正常（非全维度）神域只在「域心深处」才压暗琥珀吞没雾；贴着域界（d > 0.68R）等同域外 → 还原原版远景雾。
		boolean deepInside = true;
		if (radius > 0.0f && !skyHere) {
			double ox = pos.x - ccx, oy = pos.y - ccy, oz = pos.z - ccz;
			double lim = radius * FOG_INNER_FRACTION;
			deepInside = ox * ox + oy * oy + oz * oz <= lim * lim;
		}
		// 1.20.104：全维度天幕出现时，雾色跟天幕 α 同步从原版远景雾过渡到天幕地平线暗琥珀。
		// 旧版幕 1/2 一直用原版天蓝远景雾直到幕 3（a3>0.0005），而天幕球壳此时早已不透明：
		// 已加载区块边缘的远景地形被原版天蓝雾染成亮蓝，在棕色天幕下露出「天边一线亮蓝」。
		if (skyHere && radius > 0.0f) {
			float reveal = MathHelper.clamp(GodDomainVfx.openT() / SKY_FOG_REVEAL_END, 0.0f, 1.0f);
			reveal = reveal * reveal * (3.0f - 2.0f * reveal);
			float k = MathHelper.clamp(a3, 0.0f, 1.0f);
			float fr = MathHelper.lerp(reveal, vf[0], SKY_FOG_R);
			float fg = MathHelper.lerp(reveal, vf[1], SKY_FOG_G);
			float fb = MathHelper.lerp(reveal, vf[2], SKY_FOG_B);
			float near = 10.0f;
			float far = 84.0f;
			float st = MathHelper.lerp(k, vf[3], near);
			float en = MathHelper.lerp(k, vf[4], Math.max(near + 1.0f, far));
			applyFogOverride(FogShape.SPHERE, MathHelper.clamp(fr, 0.0f, 1.0f), MathHelper.clamp(fg, 0.0f, 1.0f),
					MathHelper.clamp(fb, 0.0f, 1.0f), st, Math.max(st + 1.0f, en));
			if (GodDomainVfx.dbg("fog")) {
				fogDbg("sky", "r=" + fmt2(radius) + " sky=1 a3=" + fmt3(a3) + " rv=" + fmt2(reveal) + " k=" + fmt2(k)
						+ " want=" + fmt3(fr) + "," + fmt3(fg) + "," + fmt3(fb) + " " + fmt1(st) + "->" + fmt1(en));
			}
			return;
		}
		if (radius <= 0.0f || a3 <= 0.0005f || !deepInside) {
			// 域外 / 域界边缘 / 非幕 3（含 1.20.64 去掉 isGod 门槛后的任意本地玩家 / LAN 旁观者）：还原原版远景雾。
			// 真实包 1.20.63 实测：本地玩家身上挂着 smfs BLACK_GHOST_DOMAIN(_TARGET) 效果时，本体 EffectRenderHandler
			// 无条件把雾压成 0.5→16/48 格的 (0.05,0.05,0.05) 近黑雾（与离域多远无关）→ 一跨出域界整屏纯黑。
			applyFogOverride(FogShape.CYLINDER, vf[0], vf[1], vf[2], vf[3], vf[4]);
			if (GodDomainVfx.dbg("fog")) {
				fogDbg("vanilla", "r=" + fmt2(radius) + " sky=" + (skyHere ? 1 : 0) + " deep=" + (deepInside ? 1 : 0)
						+ " a3=" + fmt3(a3)
						+ " want=" + fmt3(vf[0]) + "," + fmt3(vf[1]) + "," + fmt3(vf[2]) + " " + fmt1(vf[3]) + "->" + fmt1(vf[4]));
			}
			return;
		}
		// 1.20.68：起雾距离放宽（旧 0.10 / 0.52 在 R=64 的真实包里 6.4 格就开始发黑、33 格外全黑 → 像一条黑雾墙；
		// 0.22 / 0.80 的中间档在 projA q156 里把域内地面法阵也压暗了 → 定为 0.30 / 0.95：域心仍见暗琥珀远雾，符阵不被吞掉）
		float near = radius * 0.30f;
		float far = radius * 0.95f;
		float k = MathHelper.clamp(a3, 0.0f, 1.0f);
		float fr = MathHelper.lerp(k, vf[0], FOG_R);
		float fg = MathHelper.lerp(k, vf[1], FOG_G);
		float fb = MathHelper.lerp(k, vf[2], FOG_B);
		float st = MathHelper.lerp(k, vf[3], near);
		float en = MathHelper.lerp(k, vf[4], Math.max(near + 1.0f, far));
		applyFogOverride(FogShape.SPHERE, MathHelper.clamp(fr, 0.0f, 1.0f), MathHelper.clamp(fg, 0.0f, 1.0f),
				MathHelper.clamp(fb, 0.0f, 1.0f), st, Math.max(st + 1.0f, en));
		if (GodDomainVfx.dbg("fog")) {
			fogDbg("domain", "r=" + fmt2(radius) + " sky=" + (skyHere ? 1 : 0) + " a3=" + fmt3(a3) + " k=" + fmt2(k)
					+ " want=" + fmt3(fr) + "," + fmt3(fg) + "," + fmt3(fb) + " " + fmt1(st) + "->" + fmt1(en));
		}
	}

	// ------------------------------------------------------------------
	// 1.20.68 调试探针（-Deon.domain.dbg=fog 才生效；默认关闭、零输出）
	// ------------------------------------------------------------------

	private static String fogDbgLast = "";
	private static long fogDbgAtMs;

	private static String fmt1(float v) {
		return String.format(Locale.ROOT, "%.1f", v);
	}

	private static String fmt2(float v) {
		return String.format(Locale.ROOT, "%.2f", v);
	}

	private static String fmt3(float v) {
		return String.format(Locale.ROOT, "%.3f", v);
	}

	private static void fogDbg(String tag, String detail) {
		try {
			long now = System.currentTimeMillis();
			String s = tag + " " + detail;
			if (s.equals(fogDbgLast) && now - fogDbgAtMs < 400L) {
				return;
			}
			fogDbgLast = s;
			fogDbgAtMs = now;
			System.out.println("[D68-FOG] " + s + " | openT=" + fmt3(GodDomainVfx.openT())
					+ " str=" + fmt2(DomainClientState.strength())
					+ " hits=" + fogReassertHits + " rescues=" + fogRescues);
		} catch (Throwable ignored) {
			// 探针失败不影响渲染
		}
	}

	// ------------------------------------------------------------------
	// 1.20.64：雾兜底重设（保证本模组的雾决定一定盖过 smfs EffectRenderHandler 的黑雾）
	// ------------------------------------------------------------------

	private static boolean fogAssertOn;
	private static FogShape fogAssertShape = FogShape.SPHERE;
	private static float fogAssertR;
	private static float fogAssertG;
	private static float fogAssertB;
	private static float fogAssertStart;
	private static float fogAssertEnd;
	/** 1.20.64 实测探针：reassertFogOverride 生效次数 / 其中「进 renderLayer 时发现雾已被别人（smfs 黑雾）改掉、被我们掰回来」的次数。 */
	private static int fogReassertHits;
	private static int fogRescues;

	public static int fogReassertHits() {
		return fogReassertHits;
	}

	public static int fogRescues() {
		return fogRescues;
	}

	/** 本帧的雾决定：立刻写入 RenderSystem，并记下来供 {@link #reassertFogOverride()} 在画地形前再写一次。 */
	private static void applyFogOverride(FogShape shape, float r, float g, float b, float start, float end) {
		fogAssertOn = true;
		fogAssertShape = shape;
		fogAssertR = r;
		fogAssertG = g;
		fogAssertB = b;
		fogAssertStart = start;
		fogAssertEnd = end;
		reassertFogOverride();
	}

	/**
	 * 由 {@code WorldRendererDomainOverlayMixin} 在 {@code WorldRenderer.renderLayer} 的 HEAD 调用
	 * （一定在所有 {@code WorldRenderEvents.AFTER_SETUP} 监听器之后、地形层真正绘制之前）。
	 *
	 * <p>1.20.64：本体 smfs 的 {@code EffectRenderHandler} 也挂在 {@code AFTER_SETUP}，只要本地玩家身上有
	 * {@code BLACK_GHOST_DOMAIN(_TARGET)} 就把雾设成 0.5→16/48 格的 (0.05,0.05,0.05) 黑雾；两个监听器谁后跑取决于
	 * mod 注册顺序（真实包实测它盖过了我们 → 出域界整屏纯黑）。这里不赌顺序：每帧由 {@link #afterSetup} 记下决定，
	 * 在真正画地形之前再写一次。</p>
	 */
	public static void reassertFogOverride() {
		if (!fogAssertOn) {
			return;
		}
		fogReassertHits++;
		float[] curBefore = null;
		float csBefore = 0f, ceBefore = 0f;
		try {
			float[] cur = RenderSystem.getShaderFogColor();
			if (cur != null && cur.length >= 3
					&& (Math.abs(cur[0] - fogAssertR) > 0.004f || Math.abs(cur[1] - fogAssertG) > 0.004f
							|| Math.abs(cur[2] - fogAssertB) > 0.004f)) {
				fogRescues++;
			}
			if (GodDomainVfx.dbg("fog") && cur != null && cur.length >= 3) {
				curBefore = new float[]{cur[0], cur[1], cur[2]};
				csBefore = RenderSystem.getShaderFogStart();
				ceBefore = RenderSystem.getShaderFogEnd();
			}
		} catch (Throwable ignored) {
			// 探针失败不影响写雾
		}
		RenderSystem.setShaderFogShape(fogAssertShape);
		RenderSystem.setShaderFogColor(fogAssertR, fogAssertG, fogAssertB, 1.0f);
		RenderSystem.setShaderFogStart(fogAssertStart);
		RenderSystem.setShaderFogEnd(fogAssertEnd);
		if (curBefore != null) {
			fogDbg("assert", "want=" + fmt3(fogAssertR) + "," + fmt3(fogAssertG) + "," + fmt3(fogAssertB)
					+ " " + fmt1(fogAssertStart) + "->" + fmt1(fogAssertEnd)
					+ " curBefore=" + fmt3(curBefore[0]) + "," + fmt3(curBefore[1]) + "," + fmt3(curBefore[2])
					+ " " + fmt1(csBefore) + "->" + fmt1(ceBefore));
		}
	}

	/**
	 * 域外还原「原版远景雾」（近似 {@code FogRenderer.updateFogColor} / {@code setupFog} 的晴朗口径）。
	 *
	 * <p>1.20.63：本地神挂着本体第 8 层鬼域效果时，本体每帧在 AFTER_SETUP 把雾压成 0.5→16 格的本体域雾；
	 * 域内我们用暗琥珀雾覆盖它，域外则必须把它还原成原版远景雾，否则域外 70 格 / 高空俯视整片世界都是单色雾。</p>
	 */
	private static void neutralizeGodFog(MinecraftClient client, ClientWorld world, Vec3d cam, float tickDelta) {
		float[] vf = vanillaFogParams(client, world, cam, tickDelta);
		applyFogOverride(FogShape.CYLINDER, vf[0], vf[1], vf[2], vf[3], vf[4]);
	}

	/**
	 * 原版远景雾参数 {r, g, b, start, end}（近似 {@code FogRenderer.updateFogColor} / {@code setupFog} 的晴朗口径）。
	 * 1.20.64：域外还原与「幕 3 雾从远景雾渐变到域内暗琥珀雾」共用这一份。
	 */
	private static float[] vanillaFogParams(MinecraftClient client, ClientWorld world, Vec3d cam, float tickDelta) {
		float rd = Math.max(2, client.options.getViewDistance().getValue()) * 16.0f;
		float start = rd * 0.75f;
		float end = rd;
		Vec3d sky = world.getSkyColor(cam, tickDelta);
		float day = MathHelper.clamp(
				MathHelper.cos(world.getSkyAngle(tickDelta) * ((float) Math.PI * 2.0F)) * 2.0F + 0.5F, 0.0F, 1.0F);
		float r = (float) sky.x * (day * 0.94f + 0.06f);
		float g = (float) sky.y * (day * 0.94f + 0.06f);
		float b = (float) sky.z * (day * 0.94f + 0.06f);
		float rain = world.getRainGradient(tickDelta);
		if (rain > 0.0f) {
			float inv = 1.0f - rain * 0.5f;
			r = MathHelper.lerp(rain * 0.25f, r * inv, 0.5f);
			g = MathHelper.lerp(rain * 0.25f, g * inv, 0.5f);
			b = MathHelper.lerp(rain * 0.25f, b * inv, 0.5f);
			start = Math.max(0.5f, start - rain * 32.0f);
			end = Math.max(start + 1.0f, end - rain * 48.0f);
		}
		return new float[]{MathHelper.clamp(r, 0.0f, 1.0f), MathHelper.clamp(g, 0.0f, 1.0f),
				MathHelper.clamp(b, 0.0f, 1.0f), start, Math.max(start + 1.0f, end)};
	}

	// ------------------------------------------------------------------
	// 1.20.63：神域在播时，抑制本体（smfs）遗留的鬼域世界渲染
	// ------------------------------------------------------------------

	private static java.lang.reflect.Field legacyGhostDomainActiveField;
	private static boolean legacyGhostDomainUnavailable;

	/**
	 * 神域在播时，清空本体（smfs）遗留鬼域渲染的「在播源列表」（{@code GhostDomainClientTracker.ACTIVE}）。
	 *
	 * <h2>为什么</h2>
	 * 本机神身上挂着本体第 8 层鬼域（黑域）效果。本体的 {@code GhostDomainWorldRenderer}（注册在
	 * {@code WorldRenderEvents.LAST}）在 {@code irisCompatibilityMode == 2} 下会按这个列表给自己的鬼域
	 * 画一颗世界空间黑球 + 暗天穹（半径 = 32 + (层数−1)×16，合并后可达 160 格以上）。
	 * 1.20.63 恢复正确深度后，这颗黑球在域外高空俯视 / 斜俯视时会把整个世界盖成纯黑（q132 s30/s31 实测），
	 * 域外 70 格时把天空染成暗褐（q133 s07 实测）—— 和神域自绘完全是两套画面在打架。
	 *
	 * <h2>怎么抑制</h2>
	 * 只在本模组自绘开启、且神域正在显示（强度 &gt; 0.01 或淡出中）时，把该列表清空（{@code clear()}）。
	 * 本体每个客户端 tick（END_CLIENT_TICK）都会按实体 / 玩家状态整表重建，所以：
	 * 神域开着 → 每帧 / 每 tick 清一次，本体画不出黑球；
	 * 神域关掉 → 不再清，本体下一 tick 自己就恢复了。
	 * 不改本体任何配置 / 类结构（只反射一个私有静态字段，取不到就当没装本体，静默跳过）；
	 * 不碰 guiyu 兼容层（{@link he.compat.GuiyuDomainCompat} 的各条抑制 / 委派逻辑原样保留）。
	 * 调试开关：{@code -Deon.domain.keepLegacyGhostDomain=true} 时不做抑制（排障用）。
	 */
	private static void suppressLegacyGhostDomain() {
		if (legacyGhostDomainUnavailable || Boolean.getBoolean("eon.domain.keepLegacyGhostDomain")) {
			return;
		}
		try {
			if (legacyGhostDomainActiveField == null) {
				Class<?> tracker = Class.forName("com.xie.smfs.client.render.GhostDomainClientTracker");
				java.lang.reflect.Field f = tracker.getDeclaredField("ACTIVE");
				f.setAccessible(true);
				legacyGhostDomainActiveField = f;
			}
			Object value = legacyGhostDomainActiveField.get(null);
			if (value instanceof java.util.List<?> list && !list.isEmpty()) {
				list.clear();
			}
		} catch (ClassNotFoundException | NoSuchFieldException e) {
			// 没装本体（或本体改了内部字段名）：正常情况，静默停用
			legacyGhostDomainUnavailable = true;
		} catch (Throwable t) {
			legacyGhostDomainUnavailable = true;
			ExistenceOrNothingness.LOGGER.warn("[{}] 神域：抑制本体遗留鬼域渲染失败（忽略，仅排障用）: {}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	/**
	 * 1.20.69：本机玩家身上是否还挂着神域注册给 guiyu/smfs 的黑域效果（或 TARGET 版本）。
	 * 按注册表 ID 取效果对象，不直接链接 smfs 类 —— 没装 smfs 时返回 false。
	 */
	private static boolean hasSmfsBlackEffect(ClientPlayerEntity player) {
		if (player == null) {
			return false;
		}
		try {
			net.minecraft.entity.effect.StatusEffect a = net.minecraft.registry.Registries.STATUS_EFFECT
					.get(new net.minecraft.util.Identifier("smfs", "black_ghost_domain"));
			if (a != null && player.hasStatusEffect(a)) {
				return true;
			}
			net.minecraft.entity.effect.StatusEffect b = net.minecraft.registry.Registries.STATUS_EFFECT
					.get(new net.minecraft.util.Identifier("smfs", "black_ghost_domain_target"));
			return b != null && player.hasStatusEffect(b);
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * 1.20.69：神域刚刚还在显示（5 秒内）且玩家身上仍带 smfs 黑域效果 → 处于关域后的效果宽限期。
	 * smfs 的 {@code EffectRenderHandler} 见到这个效果就会把雾设成 0.5→16 格的 0.05 黑雾；
	 * 本模组在这段时间继续用 {@link #applyFogOverride} 断言雾参数（原版雾），不让黑雾回潮。
	 */
	private static boolean smfsFogGrace(ClientPlayerEntity player) {
		if (lastOwnFogMs <= 0L || !hasSmfsBlackEffect(player)) {
			return false;
		}
		long dt = System.currentTimeMillis() - lastOwnFogMs;
		return dt >= 0L && dt <= SMFS_FOG_GRACE_MS;
	}

	// ------------------------------------------------------------------
	// 世界渲染末尾：LAST 只做状态快照，真正的自绘推迟到 WorldRenderer.render 的 RETURN
	// （见 WorldRendererDomainOverlayMixin：priority 1500 晚于 guiyu 的 1000，
	//  保证 guiyu 鬼域层先画、我们的穹顶/地面/天幕后画 → 不被它的米黄膜盖掉）
	// ------------------------------------------------------------------

	private static boolean pendingDraw;
	private static WorldRenderContext pendingCtx;
	private static List<DomainClientState.Center> pendingCenters = java.util.Collections.emptyList();
	private static float pendingStrength;

	private static void deferDraw(WorldRenderContext context, List<DomainClientState.Center> centers, float strength) {
		pendingDraw = true;
		pendingCtx = context;
		pendingCenters = centers;
		pendingStrength = strength;
	}

	/** 由 {@code WorldRendererDomainOverlayMixin}（WorldRenderer.render 的 RETURN，priority 1500）调用。 */
	public static void drawDeferred() {
		if (!pendingDraw) {
			return;
		}
		pendingDraw = false;
		WorldRenderContext ctx = pendingCtx;
		List<DomainClientState.Center> centers = pendingCenters;
		float strength = pendingStrength;
		pendingCtx = null;
		pendingCenters = java.util.Collections.emptyList();
		if (ctx == null) {
			return;
		}
		guarded("drawDeferred", () -> GodDomainVfx.render(ctx, centers, strength));
	}

	private static void last(WorldRenderContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		ClientWorld world = client.world;
		ClientPlayerEntity player = client.player;
		if (world == null || player == null) {
			return;
		}
		float strength = DomainClientState.strength();
		if (strength <= 0.01f) {
			// 强度归零后仍要让自绘管线把开合进度退完（淡出），由 GodDomainVfx 自己判断
			if (selfDrawEnabled() && GodDomainVfx.active()) {
				deferDraw(context, java.util.Collections.emptyList(), 0.0f);
			}
			return;
		}
		Camera camera = context.camera();
		Vec3d cam = camera.getPos();
		List<DomainClientState.Center> centers = DomainClientState.visible(world, cam);
		boolean fullDimension = DomainClientState.fullDimension();
		if (!loggedFirst && !centers.isEmpty()) {
			loggedFirst = true;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 神域渲染已介入：{} 座中心，强度 {}，全维度 {}，神域渲染：自绘着色器管线（{}）",
					ExistenceOrNothingness.MOD_ID, centers.size(),
					String.format(Locale.ROOT, "%.2f", strength), fullDimension, GodDomainShaders.modeText());
		}
		if (!selfDrawEnabled()) {
			// -Deon.domain.selfrender=off|guiyu：本模组不画（仅排障用）
			debugLog(world, cam, centers, strength, false);
			return;
		}
		deferDraw(context, centers, strength);

		boolean inside = false;
		for (DomainClientState.Center c : centers) {
			if (c.contains(cam.x, cam.y, cam.z)) {
				inside = true;
				break;
			}
		}
		if (fullDimension && DomainClientState.followingIn(DomainClientState.dimensionId(world))) {
			inside = true;
		}
		debugLog(world, cam, centers, strength, inside);
	}

	// ------------------------------------------------------------------
	// 诊断日志（每 5 秒一条）
	// ------------------------------------------------------------------

	private static void debugLog(ClientWorld world, Vec3d cam, List<DomainClientState.Center> centers,
								 float strength, boolean inside) {
		long now = System.currentTimeMillis();
		if (now - lastDebugAt < 5000L) {
			return;
		}
		if (!GodClientState.isGod() && centers.isEmpty() && !GodDomainVfx.active()) {
			return;
		}
		lastDebugAt = now;
		StringBuilder sb = new StringBuilder();
		sb.append("[神域] cam=(").append((int) cam.x).append(',').append((int) cam.y).append(',').append((int) cam.z).append(')');
		if (!centers.isEmpty()) {
			DomainClientState.Center c = centers.get(0);
			double d = Math.sqrt(c.squaredDistanceTo(cam));
			sb.append(" 最近域 d=").append(String.format(Locale.ROOT, "%.1f", d))
					.append(" r=").append(String.format(Locale.ROOT, "%.1f", c.visualRadius()))
					.append(c.pinned ? "(锚)" : "(随身)");
		} else {
			sb.append(" 最近域 无");
		}
		sb.append(" 强度=").append(String.format(Locale.ROOT, "%.2f", strength))
				.append(" 内=").append(inside)
				.append(" 全维度=").append(DomainClientState.fullDimension())
				.append(" 座数=").append(centers.size())
				.append(" 开合=").append(String.format(Locale.ROOT, "%.2f", GodDomainVfx.openT()))
				.append(" 渲染=").append(selfDrawEnabled() ? "神域渲染：自绘着色器管线(" + GodDomainShaders.modeText() + ")"
						: ("guiyu".equals(selfRenderMode())
								? "神域渲染：鬼域附属 guiyu 原生渲染（domain_render_mode=guiyu）"
								: "神域渲染：已关闭(调试开关 " + selfRenderMode() + ")"));
		// guiyu 兼容层只读探针：核对「shenyu 调色板 / 快照 / 形状」是否还在、是否仍有双画风险
		try {
			String godId = GodClientState.godId;
			if (godId != null && !godId.isEmpty()) {
				java.util.UUID id = java.util.UUID.fromString(godId);
				sb.append(" | guiyu兼容:配色号=").append(he.compat.GuiyuDomainCompat.paletteIndex())
						.append(" 快照=").append(he.compat.GuiyuDomainCompat.hasPlayerDomainSnapshot(id))
						.append(" 域色=").append(he.compat.GuiyuDomainCompat.playerDomainColor(id))
						.append(" 域形状=").append(he.compat.GuiyuDomainCompat.playerDomainHasShape(id))
						.append(" 形状桥=").append(DomainShapeBridge.isActive() ? "开" : "关")
						.append(" 本地注入=").append(DomainShapeBridge.isInjectedNow());
			}
		} catch (Throwable ignored) {
			// 诊断字段失败不影响渲染
		}
		String msg = sb.toString();
		if (!msg.equals(loggedMode)) {
			// 状态变化必打一条；其余每 5 秒一条
			loggedMode = msg;
			ExistenceOrNothingness.LOGGER.info("[{}] {}", ExistenceOrNothingness.MOD_ID, msg);
		} else {
			ExistenceOrNothingness.LOGGER.info("[{}] {}", ExistenceOrNothingness.MOD_ID, msg);
		}
	}
}