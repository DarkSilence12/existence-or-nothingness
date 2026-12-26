package he.compat;

import com.xie.smfs.registry.ModEffects;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import he.god.GodStore;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * 鬼域附属（guiyu）的接入层。
 *
 * <h2>它做四件事</h2>
 * <ol>
 *   <li><b>层数</b>：把本模组各座鬼域的层数写进 guiyu ——
 *       只有无闻 / 只有无视 → 第 2 层；两只都有 → 第 4 层；神域 → 第 8 层。</li>
 *   <li><b>半径</b>：神域的随身域半径跟面板走（{@code setPlayerDomainRange}）。</li>
 *   <li><b>神域调色板</b>：用 {@code GuiyuDomainAPI#registerColor} 注册一套
 *       「黑底金边」的专属调色板（{@link #PALETTE_ID}），锚实体和玩家域都能引用它。
 *       0.9 起还有公开的 {@code setPlayerDomainColor / clearPlayerDomainColor}，
 *       玩家域的颜色可以直接在服务端钉住，不再必须改客户端快照（旧版仍保留兜底）。</li>
 *   <li><b>真域身份</b>：给锚实体写层数 / 对抗值（{@code setGhostLevel} /
 *       {@code setGhostAdversarial} / {@code clearGhost}），并给神的随身域开 outline
 *       让别的玩家在域外也看得到。</li>
 * </ol>
 *
 * <h2>0.9 的层数语义变了</h2>
 * 0.9 的 {@code GuiyuDomainAPI#setPlayerDomainLevel} 不再写「域层数表」，改写
 * {@code GhostDomainTier} 的显式等级；而 guiyu 自己算非鬼眼玩家的域级时，会把
 * 这个显式等级再走一遍「鬼物等级 → 域等级」的换算（{@code -1 + (1/9)×(开域鬼等级-1)}），
 * 所以传 2/4/8 进去，实际拿到的是 1/3/7（或 7.9）。更麻烦的是：没有开域鬼时
 * guiyu 会用默认的 3.0 兜底，直接算出第 2 层。本层因此同时做两件事：
 * <ol>
 *   <li>直接写 guiyu 仍在用的 {@code TenLevelDomainSkill.SERVER_DOMAIN_LAYER}
 *       （旧版公开 API 写的也是这张表），保住 {@code layerOf} 的整数层数；</li>
 *   <li>按开域鬼等级反算 {@code GhostDomainTier} 的显式等级，让 {@code domainLevelOf}
 *       也正好落回目标层数（神域 8 层要写 9.0，绕过公开 API 的 8.0 上限）。</li>
 * </ol>
 * 没有这张表的版本才退回 {@code setPlayerDomainLevel}。
 *
 * <h2>API 优先，反射只补 API 没覆盖的内部态</h2>
 * 鬼域附属仍是<b>可选</b>模组：编译期用 {@code modCompileOnly} 对着 0.9 的
 * {@code com.bai.guiyu.api} 直接写调用，运行期由 {@code FabricLoader#isModLoaded}
 * 门住；guiyu 不在场时桥接类加载失败会被捕获，整层静默降级。
 * 只有公开 API 确实没有等价入口的内部实现（整数层数表、显式等级上限、
 * 开域鬼槽等级、outline、客户端新渲染开关）才用反射。
 *
 * <p>本层不 mixin、不改 guiyu 的配置，也不在客户端改它的快照缓存。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiyuDomainCompat {

	/** 单只附属鬼（无闻 / 无视）的鬼域层数。 */
	public static final int LEVEL_SINGLE = 2;
	/** 无闻 + 无视同时驾驭时的鬼域层数。 */
	public static final int LEVEL_BOTH = 4;
	/** 神域的层数（guiyu 上限）。 */
	public static final int LEVEL_GOD = 8;

	/**
	 * guiyu 的域级尾数步长：{@code 1/9}，不是 {@code 0.1}。
	 *
	 * <p>{@code DomainConflict#domainLevelOf} 用的是
	 * {@code -1 + (1/9) × (开域鬼等级 - 1)}；写回时也必须用同一个步长，
	 * 否则开域鬼等级 &gt; 1 时 5.5 会漂成 5.51~5.60。
	 */
	private static final float OPENER_STEP = 1.0f / 9.0f;

	/**
	 * 神域调色板在 guiyu 里的 id。
	 *
	 * <p>锚实体的 {@code getGhostDomainColor()} 返回它，服务端
	 * {@code GhostDomainSync} 会先 {@code indexOf(id)} 再回落到内置色；
	 * 所以这个 id 必须在<b>服务端和客户端</b>都注册过，否则会悄悄变成黑的。
	 */
	public static final String PALETTE_ID = "shenyu";

	/**
	 * 鬼母灰白域调色板在 guiyu 里的 id（1.20.71）。
	 *
	 * <p>不走内置 {@code gray}（index 4，配色为暗灰：skyTop 0.05 近黑、tint 0.55，展开前段发黑），
	 * 而是用 guiyu 公开 API {@code registerColor} 注册一套<b>白雾模式（mode = 1）+ 灰白配色</b>的
	 * 调色板：guiyu 原生 {@code RedGhostDomainRenderHandler} 按快照颜色号取
	 * {@code DomainPalette.of(色号)}，用 ghost_domain 着色器的白雾分支画灰白域（灰白天空 / 灰白雾 /
	 * 灰白域膜 + guiyu 自己的展开 / 收起动画）。必须在服务端和客户端都注册（注册顺序一致）。
	 */
	public static final String PALETTE_GUIMU = "guimu_gray";

	/** guiyu 调色板 {@code Entry.mode}：白雾（= shader 的 {@code U_FogMode = 1}，与内置 fog 同款）。 */
	public static final float MODE_FOG = 1.0f;

	/** 重登 / 换存档后补写层数的间隔（tick）。 */
	private static final int SYNC_INTERVAL = 20;

	private static boolean checked;
	private static boolean available;
	private static int ticks;

	// --- 公开 API 没有等价入口的内部能力：单独反射，缺一个不影响别的 ---
	private static Method openerLevelMethod;
	private static Method outlineSetMethod;
	private static boolean outlineTried;

	// --- 域层数表（guiyu 内部仍在用；公开 API 没有整数层写入口）---
	private static boolean layerTableTried;
	private static java.util.Map<UUID, Integer> layerTable;

	// --- 显式等级表（0.9 的 GhostDomainTier.LEVELS；公开 API 夹到 8.0）---
	private static boolean explicitLevelsTried;
	private static java.util.Map<UUID, Float> explicitLevels;

	private static boolean paletteTried;
	private static int paletteIndex = -1;

	private static boolean guimuPaletteTried;
	private static int guimuPaletteIndex = -1;

	/** 鬼相域的来源标记刷新时间；guiyu 的 SourceOverride 有效期 120 秒。 */
	private static final long SOURCE_REFRESH_MS = 60_000L;
	private static final java.util.Map<UUID, Long> SOURCE_REFRESH = new java.util.HashMap<>();

	private GuiyuDomainCompat() {
	}

	public static void init() {
		resolve();
		// 调色板必须在任何一帧快照之前注册：服务端算颜色号、客户端按号取色，
		// 两边都靠这个「注册顺序」对齐。
		ensurePalette();
		// 1.20.71：鬼母灰白域调色板（白雾模式 + 灰白配色），紧跟在 shenyu 之后注册，
		// 同样依赖「两端注册顺序一致」；guiyu 原生渲染器按快照色号取它来画灰白域。
		ensureGuimuPalette();
		ServerTickEvents.END_SERVER_TICK.register(GuiyuDomainCompat::tick);
		// 神域配色是服务端按 UUID 钉的：玩家下线时清掉，避免换人 / 退位后
		// 这位玩家下次开本体鬼域还带着 shenyu 的金色。
		net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT.register(
				(handler, server) -> clearPlayerColor(handler.getPlayer()));
	}

	/** 鬼域附属在不在、核心 API 有没有对上。 */
	public static boolean available() {
		resolve();
		return available;
	}

	private static void resolve() {
		if (checked) {
			return;
		}
		checked = true;
		boolean loaded;
		try {
			loaded = FabricLoader.getInstance().isModLoaded("guiyu");
		} catch (Throwable t) {
			loaded = false;
		}
		if (!loaded) {
			return;
		}
		try {
			// 直接触碰公开 API。guiyu 不在场时这里会抛 NoClassDefFoundError，
			// 被捕获后整层降级；不会影响本模组其它功能。
			GuiyuDomainApiBridge.ping();
			available = true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 鬼域附属 API 对不上，鬼域层数保持 guiyu 默认值（功能不受影响）",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		// 以下是公开 API 没有等价入口的内部能力：旧版 guiyu 没有就静默跳过
		try {
			openerLevelMethod = optional(
					Class.forName("com.bai.guiyu.patch.feature.DomainConflict"),
					"openerGhostLevel", PlayerEntity.class);
		} catch (Throwable ignored) {
			openerLevelMethod = null;
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 已接入鬼域附属 API（guiyu {}）：无闻/无视 第 {} 层，双鬼 第 {} 层，神域 第 {} 层，"
						+ "层数表={} 玩家色=公开 API",
				ExistenceOrNothingness.MOD_ID, guiyuVersion(),
				LEVEL_SINGLE, LEVEL_BOTH, LEVEL_GOD,
				layerTable() != null ? "可用" : "无");
	}

	/** guiyu 的版本号，只用于日志（拿不到就返回 "?"）。 */
	private static String guiyuVersion() {
		try {
			return FabricLoader.getInstance().getModContainer("guiyu")
					.map(container -> container.getMetadata().getVersion().getFriendlyString())
					.orElse("?");
		} catch (Throwable ignored) {
			return "?";
		}
	}

	/**
	 * guiyu 的「域层数表」。
	 *
	 * <p>{@code TenLevelDomainSkill.SERVER_DOMAIN_LAYER} 从旧版到现在一直是
	 * {@code DomainConflict#layerOf} 的唯一来源，旧版的 {@code setPlayerDomainLevel}
	 * 就是往这里写。0.9 把公开 API 改成写 {@code GhostDomainTier} 之后，这张表反而
	 * 成了唯一能精确表达「第 2/4/8 层」的入口，所以这里单独解析一次。
	 *
	 * @return 可写的表；版本对不上返回 {@code null}
	 */
	@SuppressWarnings("unchecked")
	private static java.util.Map<UUID, Integer> layerTable() {
		if (layerTableTried) {
			return layerTable;
		}
		layerTableTried = true;
		try {
			Class<?> skill = Class.forName("com.bai.guiyu.patch.feature.TenLevelDomainSkill");
			java.lang.reflect.Field field = skill.getDeclaredField("SERVER_DOMAIN_LAYER");
			field.setAccessible(true);
			Object value = field.get(null);
			if (value instanceof java.util.Map<?, ?> map) {
				layerTable = (java.util.Map<UUID, Integer>) map;
			}
		} catch (Throwable ignored) {
			layerTable = null;
		}
		return layerTable;
	}

	private static Method optional(Class<?> owner, String name, Class<?>... params) {
		try {
			return owner.getMethod(name, params);
		} catch (Throwable ignored) {
			return null;
		}
	}

	// ------------------------------------------------------------------
	// 玩家域
	// ------------------------------------------------------------------

	/**
	 * 写一个玩家当前鬼域的层数。
	 *
	 * <p>0.9 的 {@code setPlayerDomainLevel} 写的是 {@code GhostDomainTier}，而 guiyu
	 * 计算非鬼眼玩家的域级时会把它再按「鬼物等级」换算一次：
	 * <pre>
	 *   域级 = 显式等级 - 1 + (1/9) × (开域鬼槽等级 - 1)
	 * </pre>
	 * 直接传 2/4/8 会得到 1/3/7（或 7.9）。所以这里做两件事：
	 * <ol>
	 *   <li>把 {@code TenLevelDomainSkill.SERVER_DOMAIN_LAYER} 写成目标层数 ——
	 *       旧版公开 API 写的就是这张表，{@code DomainConflict#layerOf} 也只认它；</li>
	 *   <li>按开域鬼槽的等级反算显式等级，让上面那条换算正好落回目标层数
	 *       （没有开域鬼时按 1 算，仍然要写显式等级去覆盖默认的 3.0）。</li>
	 * </ol>
	 *
	 * <p>注意：0.9 的 {@code domainLevelOf} 即使玩家没有开域鬼，也会拿
	 * {@code GhostDomainTier.levelOfItem(null)} 的默认 3.0 算出第 2 层，所以
	 * 显式等级<b>每次都要写</b>，不能清掉。神域 8 层需要写 9.0（公开 API 会夹到
	 * 8.0），所以超过 8 的值直接写 guiyu 内部的显式等级表；读不到内部表时才退回
	 * 公开 API，此时神域退成 7.9（四舍五入仍是第 8 层）。
	 *
	 * @param level 1~8，超出夹到边界
	 */
	public static void setPlayerLevel(PlayerEntity player, int level) {
		if (player == null || !available()) {
			return;
		}
		// 1.20.71：guiyu 的域级上限就是 8（GhostDomainTier.MAX_LEVEL），9 层写进去只会被夹回 8 → 域级 7.0，
		// 所以这里按 1~8 夹紧，不再允许 9。
		int wanted = Math.max(1, Math.min(8, level));
		try {
			java.util.Map<UUID, Integer> layers = layerTable();
			if (layers == null) {
				// 未来版本可能删了这张表：退回公开 API，至少让 guiyu 知道我们想要的层数
				GuiyuDomainApiBridge.setPlayerLevel(player, wanted);
				GuiyuDomainApiBridge.setPlayerAdversarial(player.getUuid(), wanted);
				return;
			}
			int opener = openerLevel(player);
			// 0.9 的 domainLevelOf 即使没有开域鬼也会拿「默认鬼物 3.0」算出第 2 层，
			// 所以显式等级必须每次都写，不能清。反算公式（步长 1/9，不是 0.1）：
			//   wanted + 1 - (1/9)×(opener-1)，opener 为 0 时按 1 算
			// 经 guiyu 的「-1 + (1/9)×(opener-1)」正好落回 wanted。
			int openerSlot = Math.max(1, Math.min(10, opener));
			setExplicitLevel(player.getUuid(), resolveExplicit(wanted, openerSlot));
			// 1.20.71：对抗度 = 域级。guiyu 对「鬼眼域」玩家 playerAr = 层数（= domainLevelOf），
			// 对非鬼眼玩家默认 playerAr = 显式等级 - 2 —— 这会让我们的域凭空低 2 级对抗度，
			// 被同层甚至更低层的鬼眼域用 scale() 判定成「压制」。这里对齐成「对抗度 = 域级」。
			GuiyuDomainApiBridge.setPlayerAdversarial(player.getUuid(), wanted);
			layers.put(player.getUuid(), wanted);
		} catch (Throwable t) {
			// 单次失败不刷屏：API 在就说明版本对得上，失败多半是玩家已经下线
		}
	}

	/**
	 * 写一个玩家的浮点鬼域层数（鬼母 5.5 层）。
	 *
	 * <p>guiyu 的显式等级表本来就是 float，只是公开的整数入口会把 5.5 抹平。
	 * 这里按「层数 → 开域鬼等级反算」写显式等级，让 guiyu 的
	 * {@code DomainConflict#domainLevelOf} 换算后正好落回目标浮点层；
	 * 整数层数表按设计 §三「整数层写 5 兜底」<b>向下取整</b>写入
	 * （5.5 → 5，不能四舍五入成 6，否则只读整数表的老逻辑会把鬼母域误判成 6 层）。
	 *
	 * @param level 1.0~8.0，超出夹到边界
	 */
	public static void setPlayerLevelFloat(PlayerEntity player, float level) {
		if (player == null || !available()) {
			return;
		}
		float wanted = Math.max(1.0f, Math.min(8.0f, level));
		try {
			int opener = openerLevel(player);
			int openerSlot = Math.max(1, Math.min(10, opener));
			setExplicitLevel(player.getUuid(), resolveExplicit(wanted, openerSlot));
			// 1.20.71：对抗度与域级对齐（见 setPlayerLevel 注释），不再被同层 / 更低层的域 scale() 压成 0
			GuiyuDomainApiBridge.setPlayerAdversarial(player.getUuid(), wanted);
			java.util.Map<UUID, Integer> layers = layerTable();
			if (layers != null) {
				// 设计 §三：整数层按 5 兜底，5.5 向下取整为 5（Math.round 会得 6）
				layers.put(player.getUuid(), (int) Math.floor(wanted));
			}
		} catch (Throwable t) {
			// 同 setPlayerLevel：单次失败不刷屏
		}
	}

	/**
	 * 按开域鬼等级反算要写进 guiyu 的显式等级（1.20.71 修正版）。
	 *
	 * <p>guiyu 的 {@code GhostDomainTier.explicitLevel()} 会把显式等级<b>夹到 8.0</b>，
	 * 所以旧实现给神域 8 层写 9.0 实际被读成 8.0 → {@code domainLevelOf} 算出来是
	 * {@code 8 - 1 + (opener-1)/9 = 7.0}（整整低一层）。撞上夹紧（只有「8 层且开域鬼
	 * 不是 10 级」）时改写 0：guiyu 的 {@code domainLevelOf} 见到显式等级 ≤0 会退回
	 * {@code layerOf()}，直接读整数层表里的 8。
	 */
	private static float resolveExplicit(float wanted, int openerSlot) {
		float explicit = wanted + 1.0f - OPENER_STEP * (openerSlot - 1);
		if (explicit > 8.0f + 1.0e-4f) {
			return Math.abs(wanted - 8.0f) < 1.0e-4f ? 0.0f : 8.0f;
		}
		return explicit;
	}

	/**
	 * 把当前鬼域标记成「鬼相开的」，不是鬼眼域。
	 *
	 * <p>guiyu 0.9 的新 {@code setPlayerDomainSource} 会在 120 秒内让
	 * {@code ghostEyeSource} 直接返回 false。鬼相红域和鬼眼红域共用
	 * {@code RED_GHOST_DOMAIN} 效果，不标这一下，guiyu 会把鬼相的 8 层红域
	 * 误判成鬼眼域，从而放出鬼眼的范围重启。
	 *
	 * @param player 玩家
	 */
	public static void setGuiXiangSource(PlayerEntity player) {
		if (player == null || !available()) {
			return;
		}
		int slot = -1;
		try {
			slot = MainGhostManager.getMainGhostSlot(player);
		} catch (Throwable ignored) {
			// 读不到槽位就传 -1；guiyu 仍然能靠标记把“鬼眼来源”压成 false
		}
		setPlayerSource(player, slot);
	}

	/** 续一次来源标记；60 秒内只发一次，避免每个 tick 都同步客户端。 */
	public static void refreshGuiXiangSource(PlayerEntity player) {
		if (player == null) {
			return;
		}
		long now = System.currentTimeMillis();
		Long last = SOURCE_REFRESH.get(player.getUuid());
		if (last == null || now - last >= SOURCE_REFRESH_MS) {
			setGuiXiangSource(player);
		}
	}

	/** 底层标记入口：sourceGhostId 传 null，玩家驾驭物没有实体 UUID。 */
	private static void setPlayerSource(PlayerEntity player, int slot) {
		try {
			GuiyuDomainApiBridge.setPlayerDomainSource(player, null, slot);
			SOURCE_REFRESH.put(player.getUuid(), System.currentTimeMillis());
		} catch (Throwable ignored) {
			// 旧版 guiyu 没有这个方法：保持原行为，不让兼容层崩
		}
	}

	/** 关鬼相域时清掉来源标记，避免影响玩家之后开自己的鬼眼域。 */
	public static void clearPlayerSource(PlayerEntity player) {
		if (player == null) {
			return;
		}
		Long last = SOURCE_REFRESH.remove(player.getUuid());
		if (last == null) {
			return;
		}
		if (!available()) {
			return;
		}
		try {
			GuiyuDomainApiBridge.clearPlayerDomainSource(player);
		} catch (Throwable ignored) {
			// 旧版没有这个入口
		}
	}

	/**
	 * guiyu 认为当前域是鬼眼域吗？
	 *
	 * <p>新 API 的 {@code isGhostEye} 会读 {@code SourceOverride}：鬼相开域时
	 * 已经用 {@link #setGuiXiangSource(PlayerEntity)} 标记成非鬼眼源，所以这里
	 * 返回 false。旧版 guiyu 没有这个方法时返回 true（不改变原行为）。
	 */
	public static boolean isGhostEyeSource(PlayerEntity player) {
		if (player == null || !available()) {
			return true;
		}
		try {
			return GuiyuDomainApiBridge.isGhostEye(player);
		} catch (Throwable ignored) {
			return true;
		}
	}

	/**
	 * 收起本模组的域：把层数表写回 1，并清掉 0.9 的显式等级。
	 *
	 * <p>不能直接调 {@link #setPlayerLevel(PlayerEntity, int)} 传 1 —— 那会写一个
	 * 1 层用的显式等级（2.0），玩家之后开本体鬼域时会被这个残留值算成 1 层。
	 * 清掉显式等级，guiyu 才会重新按本体鬼物自己的等级算。
	 */
	public static void clearPlayerLevel(PlayerEntity player) {
		if (player == null || !available()) {
			return;
		}
		try {
			GuiyuDomainApiBridge.clearPlayerLevel(player);
			// 1.20.71：对抗度也一起清，免得残留的「对抗度 = 旧域级」影响玩家之后开的本体鬼域
			GuiyuDomainApiBridge.clearPlayerAdversarial(player.getUuid());
			java.util.Map<UUID, Integer> layers = layerTable();
			if (layers != null) {
				layers.put(player.getUuid(), 1);
			}
		} catch (Throwable ignored) {
			// 清不掉最多留一份旧层数，下次开域会重新写
		}
	}

	/**
	 * 玩家「开域鬼」的槽位等级：guiyu 用它给非鬼眼玩家的域级加 (1/9) 的尾数。
	 *
	 * @return 0 = 没有开域鬼；否则 1~10
	 */
	private static int openerLevel(PlayerEntity player) {
		if (openerLevelMethod == null) {
			return 0;
		}
		try {
			Object value = openerLevelMethod.invoke(null, player);
			if (value instanceof Integer level) {
				return Math.max(0, Math.min(10, level));
			}
		} catch (Throwable ignored) {
			// 读不到就当作没有开域鬼
		}
		return 0;
	}

	/**
	 * 写 {@code GhostDomainTier} 的显式等级。
	 *
	 * <p>公开的 {@code setGhostLevel} 会把值夹到 0~8；神域 8 层在开域鬼等级较低时
	 * 需要写略高于 8 的显式值（最高 9.0），才能把 guiyu 的「-1 + (1/9)×复苏」
	 * 抵消回 8，所以超过 8 的值直接写它内部那张 {@code LEVELS} 表。读不到内部表时
	 * 才退回公开 API，此时神域会退成 8.0（仍落在第 8 层）。
	 */
	private static void setExplicitLevel(UUID id, float explicit) {
		if (explicit > 8.0f) {
			java.util.Map<UUID, Float> levels = explicitLevels();
			if (levels != null) {
				levels.put(id, explicit);
				return;
			}
		}
		GuiyuDomainApiBridge.setGhostLevel(id, explicit);
	}

	/** guiyu 的显式等级表（{@code GhostDomainTier.LEVELS}）；读不到返回 {@code null}。 */
	@SuppressWarnings("unchecked")
	private static java.util.Map<UUID, Float> explicitLevels() {
		if (explicitLevelsTried) {
			return explicitLevels;
		}
		explicitLevelsTried = true;
		try {
			Class<?> tier = Class.forName("com.bai.guiyu.patch.feature.GhostDomainTier");
			java.lang.reflect.Field field = tier.getDeclaredField("LEVELS");
			field.setAccessible(true);
			Object value = field.get(null);
			if (value instanceof java.util.Map<?, ?> map) {
				explicitLevels = (java.util.Map<UUID, Float>) map;
			}
		} catch (Throwable ignored) {
			explicitLevels = null;
		}
		return explicitLevels;
	}

	/**
	 * 读一个玩家当前鬼域的层数（拿不到时按 1 算）。
	 *
	 * <p>0.9 的 {@code playerDomainLevel} 返回的是换算后的「域级」，可能带上复苏小数；
	 * 有 {@code playerDomainLayer} 时优先读它，拿到的是 {@code layerOf} 的整层数，
	 * 和我们写进去的 2/4/8 一一对应。
	 */
	public static int playerLevel(PlayerEntity player) {
		if (player == null || !available()) {
			return 1;
		}
		try {
			int level = GuiyuDomainApiBridge.playerDomainLayer(player);
			return Math.max(1, Math.min(9, level));
		} catch (Throwable ignored) {
			// 同上
		}
		return 1;
	}

	/**
	 * 读一只鬼当前的鬼域等级（float）。
	 *
	 * <p>guiyu 不在场 / 版本对不上时返回 {@code -1}，调用方退回本体整数等级。
	 * 这样鬼母 V 的「低于 5.5 才永久死机」在没装 guiyu 时也能有一个合理判定。
	 */
	public static float ghostLevel(net.minecraft.entity.Entity entity) {
		if (entity == null || !available()) {
			return -1f;
		}
		try {
			return GuiyuDomainApiBridge.ghostLevel(entity);
		} catch (Throwable ignored) {
			return -1f;
		}
	}

	/**
	 * 写玩家的自定义鬼域半径（本体 API）。
	 *
	 * <p>神域的面板半径是 16~256，而 8 层默认半径是 288；
	 * 不写这一笔 guiyu 会按 288 画、按 288 算域冲突。传 0 表示恢复默认。
	 */
	public static void setPlayerRange(PlayerEntity player, int range) {
		if (player == null) {
			return;
		}
		try {
			com.xie.smfs.manager.GhostDomainManager.setPlayerDomainRange(player, range);
		} catch (Throwable ignored) {
			// 旧版本体没有这个方法：不影响鬼域本身
		}
	}

	/**
	 * 把某个玩家的鬼域颜色钉成指定调色板 id。
	 *
	 * <p>0.9 的公开 API。服务端写进 {@code GhostDomainSync.PLAYER_COLOR} 后，
	 * 下一次快照就会带这个颜色号；客户端只要注册过同名调色板就能直接画，
	 * 不再需要在客户端每 tick 改 guiyu 的快照缓存。
	 *
	 * @return 真的写进去了（旧版没有这个方法 / 调色板还没注册 → false）
	 */
	public static boolean setPlayerColor(PlayerEntity player, String colorId) {
		if (player == null || colorId == null || !available()) {
			return false;
		}
		// 1.20.71：神域调色板（shenyu）或鬼母灰白域调色板（guimu_gray）任一已注册即可写色号
		if (paletteIndex < 0 && guimuPaletteIndex < 0) {
			return false;
		}
		try {
			GuiyuDomainApiBridge.setPlayerColor(player, colorId);
			return true;
		} catch (Throwable t) {
			return false;
		}
	}

	/** 清掉 {@link #setPlayerColor} 钉的颜色，回到本体按效果算色。 */
	public static void clearPlayerColor(PlayerEntity player) {
		if (player == null || !available()) {
			return;
		}
		try {
			GuiyuDomainApiBridge.clearPlayerColor(player);
		} catch (Throwable ignored) {
			// 清不掉也只是一直用神域配色，下次进服会重新算
		}
	}

	/**
	 * 开 / 关某个 UUID 的域「外发光轮廓」。
	 *
	 * <p>guiyu 默认只画「自己的域」和「自己正站在里面的域」；别人的域要
	 * {@code outline} 开着才画。神域是给所有人看的，所以神自己的随身域要打开它。
	 */
	public static void setOutline(UUID owner, boolean on) {
		if (owner == null || !outlineMethod()) {
			return;
		}
		try {
			outlineSetMethod.invoke(null, owner, on);
		} catch (Throwable ignored) {
			// 关不掉也就是多画一层，不影响玩法
		}
	}

	private static boolean outlineMethod() {
		if (!outlineTried) {
			outlineTried = true;
			try {
				outlineSetMethod = Class.forName("com.bai.guiyu.patch.network.DomainOutlineState")
						.getMethod("set", UUID.class, boolean.class);
			} catch (Throwable ignored) {
				outlineSetMethod = null;
			}
		}
		return outlineSetMethod != null;
	}

	// ------------------------------------------------------------------
	// 锚实体（信标域 / 全维度）
	// ------------------------------------------------------------------

	/** 把一个锚实体写进 guiyu 的层数与对抗值。 */
	public static void setEntityTier(UUID id, float tier) {
		if (id == null || !available()) {
			return;
		}
		try {
			GuiyuDomainApiBridge.setEntityTier(id, tier);
		} catch (Throwable ignored) {
			// 层数写不进去只是对抗表现弱一点
		}
	}

	/** 锚实体消失：把 guiyu 里那份层数一起清掉。 */
	public static void clearEntityTier(UUID id) {
		if (id == null || !available()) {
			return;
		}
		try {
			GuiyuDomainApiBridge.clearEntityTier(id);
		} catch (Throwable ignored) {
			// 清不掉也只是一条残留层数
		}
	}

	// ------------------------------------------------------------------
	// 本模组厉鬼实体的鬼域等级（1.20.70）
	// ------------------------------------------------------------------

	/**
	 * 已写过 guiyu 实体等级表的记录（UUID → 等级），只用于「首次 / 变化时」打一条日志。
	 * guiyu 的 {@code GhostDomainTier.LEVELS} 是纯内存表，实体重载后会由 20 tick 兜底再写回。
	 */
	private static final java.util.Map<UUID, Float> LOGGED_ENTITY_TIERS = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * 把本模组一只厉鬼实体的鬼域等级写进 guiyu（1.20.70）。
	 *
	 * <p>guiyu 0.9 的 {@code GhostDomainTier.levelOf} 只读自己的 {@code LEVELS} 表：
	 * 表里没有条目的实体一律按默认 3.0 / 对抗 1.0 处理，<b>不会</b>去读 smfs 实体的
	 * {@code ghostDomainLevel}。所以本模组的无闻 / 无视 / 张和 / 鬼相必须由这里显式写入。
	 * 无鬼域的鬼（{@code ghostDomainLevel <= 0}）不写，保持 guiyu 资格门之外。
	 *
	 * <p>调用时机：实体服务端 tick 每 20 tick 一次 + 出生当帧（{@code age == 0}），
	 * 这样重登 / 区块重载后 guiyu 内存表丢了也能自动补回。同值不重复打日志。
	 */
	public static void syncGhostEntityTier(net.minecraft.entity.Entity entity, int level) {
		if (entity == null || entity.getWorld() == null || entity.getWorld().isClient() || level <= 0) {
			return;
		}
		Float prev = LOGGED_ENTITY_TIERS.put(entity.getUuid(), (float) level);
		if (prev == null || prev != (float) level) {
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 厉鬼鬼域等级已接入 guiyu：{}（{}）等级 {}",
					ExistenceOrNothingness.MOD_ID,
					entity.getName().getString(), entity.getClass().getSimpleName(), level);
		}
		setEntityTier(entity.getUuid(), level);
	}

	/** 厉鬼实体被移除 / 卸载 / 死亡：把 guiyu 里的实体等级清掉，避免残留 UUID。 */
	public static void clearGhostEntityTier(net.minecraft.entity.Entity entity) {
		if (entity == null || (entity.getWorld() != null && entity.getWorld().isClient())) {
			return;
		}
		LOGGED_ENTITY_TIERS.remove(entity.getUuid());
		clearEntityTier(entity.getUuid());
	}

	// ------------------------------------------------------------------
	// 神域调色板
	// ------------------------------------------------------------------

	/** 占位调色板的 id 前缀：只为把 shenyu 挤到 guiyu 的「黑域渲染器」槽位上。 */
	private static final String PAD_PALETTE_PREFIX = "eon_palette_pad_";
	/** 旧版（8 槽）guiyu 的 COLOR_RENDERERS 下标：0 红 1 金 2 绿 3 蓝 4 灰 5 紫 <b>6 黑</b> 7 青。 */
	private static final int BLACK_RENDERER_SLOT_FALLBACK = 6;
	/** 旧版（8 槽）guiyu 的渲染器槽数。新版 0.9.0 为 10 槽（多了雾 / 烟）。 */
	private static final int RENDERER_SLOTS_FALLBACK = 8;

	// 1.20.61：槽数 / 黑槽下标按运行期 guiyu 的 COLOR_RENDERERS / COLOR_NAMES 动态解析（缺失回落旧 8 槽）。
	// 仍保留「垫占位 → shenyu 落到黑槽」的逻辑：它是 guiyu 逻辑兼容的一部分（开域计时 / 快照颜色号对齐），
	// 只是不再决定我们画不画。
	private static boolean slotsTried;
	private static int rendererSlots = RENDERER_SLOTS_FALLBACK;
	private static int blackSlot = BLACK_RENDERER_SLOT_FALLBACK;

	/** 已经垫了几个占位调色板（诊断用）。 */
	private static int padPaletteCount;
	/** shenyu 是不是成功落到了黑域槽位（% slots == blackSlot）。 */
	private static boolean paletteAligned;

	private static void resolveSlots() {
		if (slotsTried) {
			return;
		}
		slotsTried = true;
		try {
			Class<?> handler = Class.forName("com.bai.guiyu.patch.client.render.RedGhostDomainRenderHandler");
			int slots = -1;
			int black = -1;
			try {
				java.lang.reflect.Field namesF = handler.getDeclaredField("COLOR_NAMES");
				namesF.setAccessible(true);
				Object names = namesF.get(null);
				if (names instanceof String[]) {
					String[] arr = (String[]) names;
					slots = arr.length;
					for (int i = 0; i < arr.length; i++) {
						if ("black".equalsIgnoreCase(arr[i])) {
							black = i;
							break;
						}
					}
				}
			} catch (Throwable ignored) {
				// 旧版没有 COLOR_NAMES：看 COLOR_RENDERERS
			}
			try {
				java.lang.reflect.Field rendF = handler.getDeclaredField("COLOR_RENDERERS");
				rendF.setAccessible(true);
				Object rend = rendF.get(null);
				if (rend instanceof Object[]) {
					Object[] arr = (Object[]) rend;
					if (slots <= 0) {
						slots = arr.length;
					}
					if (black < 0) {
						for (int i = 0; i < arr.length; i++) {
							if (arr[i] != null && arr[i].getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("black")) {
								black = i;
								break;
							}
						}
					}
				}
			} catch (Throwable ignored) {
				// 反射不到：回落旧 8 槽
			}
			if (slots > 0) {
				rendererSlots = slots;
			}
			if (black >= 0 && black < rendererSlots) {
				blackSlot = black;
			}
		} catch (Throwable ignored) {
			// 没有 guiyu 的类：保留旧 8 槽默认值
		}
	}

	/**
	 * 注册「黑底金边」的神域调色板，返回 guiyu 分配给它的颜色号。
	 *
	 * <h3>为什么前面要垫占位调色板</h3>
	 * guiyu 0.9 的 {@code DomainMeshRenderer} / {@code RedGhostDomainRenderHandler.meshOpeningTime}
	 * 按 {@code COLOR_RENDERERS[Math.floorMod(colorIndex, COLOR_RENDERERS.length)]} 取渲染器。
	 * 神身上挂的是 {@code black_ghost_domain}（第 8 层），客户端只会点着 {@code BlackGhostDomainRenderer}；
	 * 所以注册 shenyu 之前先垫若干个「占位调色板」（唯一 id、复用 shenyu 配色），
	 * 垫到「下一个号 % 槽数 == 黑槽」时再注册 shenyu，让它与黑域渲染器对齐。
	 *
	 * <p><b>1.20.61 起</b>：槽数不再硬编码 8 —— guiyu 0.9.0 的 COLOR_RENDERERS 实际是 10 槽
	 * （多了雾 / 烟），旧的写死 8 会让 shenyu 落到 {@code floorMod(14, 10) = 4} 的「灰」槽。
	 * 现在运行期反射 {@code COLOR_RENDERERS.length / COLOR_NAMES}（旧版无此字段回落 8），动态对齐。
	 * 对齐只是逻辑兼容的一部分（快照颜色号 / guiyu 自身逻辑不闪不飘）；画面已由本模组自绘，
	 * 不对齐也不会导致神域不画。
	 *
	 * @return 颜色号；没装 / 注册失败返回 -1（调用方按黑域兜底）
	 */
	public static int ensurePalette() {
		if (paletteTried) {
			return paletteIndex;
		}
		paletteTried = true;
		if (!available()) {
			return -1;
		}
		try {
			resolveSlots();
			int slots = Math.max(1, rendererSlots);
			int black = blackSlot;
			int pads = 0;
			int lastPad = -1;
			for (int i = 0; i < slots; i++) {
				lastPad = registerShenyuPalette(PAD_PALETTE_PREFIX + i);
				if (lastPad < 0) {
					break;
				}
				pads++;
				// 下一个号就是 shenyu 将要拿到的号：它在黑域槽位就停
				if (Math.floorMod(lastPad + 1, slots) == black) {
					break;
				}
			}
			paletteIndex = registerShenyuPalette(PALETTE_ID);
			padPaletteCount = pads;
			paletteAligned = paletteIndex >= 0 && Math.floorMod(paletteIndex, slots) == black;
			if (paletteAligned) {
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 神域调色板已注册：id={} 颜色号={}（%{}={} → 黑域渲染器槽位 {}，与黑域对齐）；"
								+ "前置占位调色板 {} 个（{}{}..{}）",
						ExistenceOrNothingness.MOD_ID, PALETTE_ID, paletteIndex, slots,
						Math.floorMod(paletteIndex, slots), black,
						padPaletteCount, PAD_PALETTE_PREFIX, 0, padPaletteCount - 1);
			} else {
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 神域调色板已注册：id={} 颜色号={}（%{}={}）—— 没能垫到黑域渲染器槽位 {}"
								+ "（垫了 {} 个，最后一个占位号 {}）；不崩，画面由本模组自绘不依赖此槽位",
						ExistenceOrNothingness.MOD_ID, PALETTE_ID, paletteIndex, slots,
						paletteIndex < 0 ? -1 : Math.floorMod(paletteIndex, slots),
						black, padPaletteCount, lastPad);
			}
		} catch (Throwable t) {
			paletteIndex = -1;
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 神域调色板注册失败，回落内置黑域配色", ExistenceOrNothingness.MOD_ID, t);
		}
		return paletteIndex;
	}

	/**
	 * 用「黑底金边」的同一套配色注册一个调色板 id，返回 guiyu 分配的颜色号。
	 *
	 * <p>调色板分两层看：底色（tint / sky / wall / bloom / flame）决定「整座域有多黑」，
	 * 金边（edge / scan / scanBoost）只负责域界与掠射高光。
	 * 之前 tint 给到 0.80 时整片地形都被染成金色；现在把底色压到 ~40%，金只留在边沿：
	 *   底色 0.34 → 地形 ≈ 0.18~0.25（深琥珀，接近黑）
	 *   金边 1.00 → 只在掠射角和域界上出现，不再铺满屏。
	 * 还想更黑就继续压 tint（0.34 → 0.20 → 0.12），别动 edge/scan。
	 */
	private static int registerShenyuPalette(String id) {
		return GuiyuDomainApiBridge.registerPalette(
				id,
				rgb(0.34f, 0.245f, 0.080f),  // tint：暗金底
				rgb(0.008f, 0.006f, 0.003f), // skyTop：天顶近黑
				rgb(0.028f, 0.019f, 0.006f), // skyBottom：地平线只透一点暖
				rgb(1.00f, 0.72f, 0.19f),    // edge：金边（掠射高光）
				rgb(0.34f, 0.235f, 0.060f),  // wall：金墙
				rgb(0.85f, 0.60f, 0.16f),    // scan：域界扫描线
				rgb(1.15f, 0.82f, 0.20f),    // scanBoost：贴在墙上的扫描光
				rgb(0.42f, 0.29f, 0.070f),   // bloom：域界外的宽光晕
				rgb(0.55f, 0.36f, 0.070f));  // flame：贴地火舌
	}

	/** 已经在 guiyu 里拿到的神域颜色号；-1 = 没有专属调色板。 */
	public static int paletteIndex() {
		return paletteIndex;
	}

	/**
	 * 注册鬼母灰白域调色板（1.20.71）：guiyu 公开 API {@code registerColor}，
	 * 白雾模式（mode = 1）+ 灰白配色（与 guiyu 内置 {@code fog} 同构，略更中性、略亮）。
	 *
	 * <p>为什么用「白雾模式 + 新 id」而不是内置 {@code gray}（index 4）：
	 * <ul>
	 *   <li>内置 {@code gray} 的配色是暗灰（skyTop (0.05,0.05,0.05)、tint 0.55）→ 展开前段发黑，
	 *       正是用户否掉的「黑色鬼域」；它的 {@code GrayGhostDomainRenderer} 还带「暗色开局 → 蓝夜空 → 灰白」曲线；</li>
	 *   <li>白雾模式（{@code U_FogMode = 1}）是 guiyu 自己「鬼雾 / 白雾」鬼域的渲染分支：
	 *       天空 = {@code mix(U_SkyBottom, U_SkyTop, uv)} 整块雾化、域内 = 灰白雾团（按视线弦长积光学厚度）、
	 *       展开 = {@code smoothstep(0, 1, U_GameTime)} 淡入 + 主半径 0→5 生长、收起 = 1.2s 收拢；
	 *       全部由 guiyu 原生 {@code RedGhostDomainRenderHandler} → {@code ghost_domain} 着色器完成；</li>
	 *   <li>新 id 的颜色号 ≥ COLOR_RENDERERS.length（10），guiyu 那边 {@code renderer = null}，
	 *       开域计时走 {@code otherGameTime(域主)}（快照到达起 0→5 秒，按 domainOpenSpeed），
	 *       关域走 {@code closeStartGameTime × (1 - goneAge / closeSeconds)} 回落。</li>
	 * </ul>
	 *
	 * @return guiyu 分配的颜色号；没装 guiyu / 注册失败返回 -1
	 */
	public static int ensureGuimuPalette() {
		if (guimuPaletteTried) {
			return guimuPaletteIndex;
		}
		guimuPaletteTried = true;
		if (!available()) {
			return -1;
		}
		try {
			guimuPaletteIndex = GuiyuDomainApiBridge.registerPalette(
					PALETTE_GUIMU,
					rgb(0.93f, 0.94f, 0.96f),  // tint：灰白（域内雾 / 膜主色）
					rgb(0.80f, 0.81f, 0.83f),  // skyTop：天顶灰白
					rgb(0.62f, 0.63f, 0.66f),  // skyBottom：地平线灰白
					rgb(0.95f, 0.96f, 0.98f),  // edge：域界亮边
					rgb(0.40f, 0.41f, 0.43f),  // wall：域壁（白雾模式不画墙，仅作兜底）
					rgb(0.12f, 0.12f, 0.13f),  // scan：域界扫描线
					rgb(0.16f, 0.16f, 0.18f),  // scanBoost：贴墙扫描光
					rgb(0.12f, 0.12f, 0.14f),  // bloom：域界外光晕
					rgb(0.09f, 0.09f, 0.10f),  // flame：贴地火舌
					MODE_FOG);
			if (guimuPaletteIndex >= 0) {
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 鬼母灰白域调色板已注册：id={} 颜色号={}（mode={} 白雾 + 灰白配色；"
								+ "guiyu 原生渲染器按此色号绘制）",
						ExistenceOrNothingness.MOD_ID, PALETTE_GUIMU, guimuPaletteIndex, MODE_FOG);
			} else {
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 鬼母灰白域调色板注册失败（registerColor 返回 -1）：鬼母域将回落 guiyu 内置灰槽配色",
						ExistenceOrNothingness.MOD_ID);
			}
		} catch (Throwable t) {
			guimuPaletteIndex = -1;
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 鬼母灰白域调色板注册失败：鬼母域将回落 guiyu 内置灰槽配色",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return guimuPaletteIndex;
	}

	/** 鬼母灰白域调色板的颜色号；-1 = 没注册上（回落内置 gray）。 */
	public static int guimuPaletteIndex() {
		return guimuPaletteIndex;
	}

	private static float[] rgb(float r, float g, float b) {
		return new float[]{r, g, b};
	}

	/**
	 * 客户端手里有没有 guiyu 发来的「某个玩家的域」快照。
	 *
	 * <p>这是「guiyu 真的会画这座域」的最低判据：它连快照都没收到的话，
	 * 球壳肯定画不出来 —— 那种情况下画面必须由我们兜底，不能傻等。
	 */
	public static boolean hasPlayerDomainSnapshot(UUID owner) {
		if (owner == null || !available()) {
			return false;
		}
		try {
			return GuiyuDomainClientBridge.hasPlayerDomainSnapshot(owner);
		} catch (Throwable ignored) {
			// 客户端 API 改名 / 掉线：当作没有，画面自己兜底
			return false;
		}
	}

	/**
	 * 客户端防双画：把 shenyu 色号的 guiyu 客户端域快照从它的渲染缓存里摘掉。
	 *
	 * <p>画面已经全部由本模组自绘（{@link he.client.domain.GodDomainVfx}），guiyu 的客户端
	 * 快照只剩「会不会再画一遍」这一个副作用，所以每 tick 调一次。guiyu 服务端的逻辑
	 * （真鬼域 / 冲突 / 压制 / 层数）一点都不受影响；其它玩家的鬼域（其它颜色号）也不受影响。
	 *
	 * @param colorIndex shenyu 调色板颜色号（&lt;0 忽略）
	 * @return 本次摘掉的快照条数
	 */
	public static int suppressClientRenderedSnapshots(int colorIndex) {
		if (!available() || colorIndex < 0) {
			return 0;
		}
		try {
			return GuiyuDomainClientBridge.suppressRenderedSnapshots(colorIndex);
		} catch (Throwable ignored) {
			return 0;
		}
	}

	/**
	 * 客户端防双画（第二处）：把 guiyu 的黑域渲染器 {@code BlackGhostDomainRenderer.INSTANCE}
	 * 的 active 清掉。
	 *
	 * <p>神域挂在黑域第 8 层，神身上带着 {@code black_ghost_domain} 效果；guiyu 客户端每帧
	 * （{@code WorldRenderEvents.START}）看到这个效果就会 start 黑域渲染器，然后在没有黑域快照时
	 * 走 legacy 分支（{@code player.hasStatusEffect(mainEffect)}）给神自己画一张黑域遗产膜
	 * —— 整屏压灰 / 压暗，把自绘神域盖掉。自绘接管后这张膜必须关掉：
	 * 在 {@code AFTER_SETUP}（严序晚于 guiyu 的 START 监听）调用本方法即可让同一帧的
	 * {@code renderBlockDomain} 对黑槽整块跳过。其它真有黑域的玩家有快照（color == 6）走快照分支，不受影响。
	 *
	 * @return true = 已清（或反射不可用）
	 */
	public static boolean suppressClientBlackDomainRenderer() {
		if (!available()) {
			return true;
		}
		try {
			return GuiyuDomainClientBridge.suppressBlackDomainRenderer();
		} catch (Throwable ignored) {
			return true;
		}
	}

	/** 这座玩家域快照的颜色档位（没有快照返回 -1）。 */
	public static int playerDomainColor(UUID owner) {
		if (owner == null || !available()) {
			return -1;
		}
		try {
			return GuiyuDomainClientBridge.playerDomainColor(owner);
		} catch (Throwable ignored) {
			return -1;
		}
	}

	/** 这座玩家域在 guiyu 客户端有没有可解析的形状（圆形算没有）。 */
	public static boolean playerDomainHasShape(UUID owner) {
		if (owner == null || !available()) {
			return false;
		}
		try {
			return GuiyuDomainClientBridge.playerDomainHasShape(owner);
		} catch (Throwable ignored) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 无闻 / 无视
	// ------------------------------------------------------------------

	/**
	 * 无闻 / 无视鬼域在现在这个玩家身上应该是第几层。
	 *
	 * @return 双鬼 4、单鬼 2、一只都没有 0
	 */
	public static int addonLevel(PlayerEntity player) {
		if (player == null) {
			return 0;
		}
		boolean wuwen = hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST);
		boolean wushi = hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST);
		if (wuwen && wushi) {
			return LEVEL_BOTH;
		}
		if (wuwen || wushi) {
			return LEVEL_SINGLE;
		}
		return 0;
	}

	private static boolean hasTamed(PlayerEntity player, String ghostType) {
		var api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ghostType);
		} catch (Throwable t) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 重登 / 换存档：层数是 guiyu 的内存态，存档不保存，这里按域补写
	// ------------------------------------------------------------------

	/**
	 * 当前黑域是不是「无闻 / 无视」这只附属鬼开的。
	 *
	 * <p>优先问 {@code AddonDomainExtension.isAddonDomainSource}（反射，旧本体没有
	 * 扩展点时不加载那个类）；问不到才退回内存里的 {@code OPENED} 表。
	 * 后者重登后会丢，前者能靠主鬼和已驾驭鬼重新算出来。
	 */
	private static boolean isAddonDomainSource(ServerPlayerEntity player) {
		try {
			return he.skill.AddonDomainExtension.isAddonDomainSource(player);
		} catch (Throwable t) {
			return he.skill.DomainExtensionState.isOpenByExtension(player);
		}
	}

	// ------------------------------------------------------------------
	// 1.20.71：域级 / 对抗度 / 压制 审计（只读 guiyu 内部状态，打日志用）
	// ------------------------------------------------------------------

	private static Class<?> domainConflictClass() {
		try {
			return Class.forName("com.bai.guiyu.patch.feature.DomainConflict");
		} catch (Throwable t) {
			return null;
		}
	}

	/** guiyu 实际算出来的域级 {@code DomainConflict.domainLevelOf(player)}。 */
	public static float auditDomainLevel(PlayerEntity player) {
		return invokeStaticFloat("com.bai.guiyu.patch.feature.DomainConflict",
				"domainLevelOf", new Class<?>[]{PlayerEntity.class}, player);
	}

	/** guiyu 实际算出来的对抗度 {@code DomainConflict.playerAr(player)}。 */
	public static float auditPlayerAr(PlayerEntity player) {
		return invokeStaticFloat("com.bai.guiyu.patch.feature.DomainConflict",
				"playerAr", new Class<?>[]{PlayerEntity.class}, player);
	}

	/** guiyu 实际算出来的整数层数 {@code DomainConflict.layerOf(player)}。 */
	public static int auditLayer(PlayerEntity player) {
		float v = invokeStaticFloat("com.bai.guiyu.patch.feature.DomainConflict",
				"layerOf", new Class<?>[]{PlayerEntity.class}, player);
		return v < 0f ? -1 : (int) v;
	}

	/** 开域鬼槽等级（guiyu 的 {@code openerGhostLevel}）。 */
	public static int auditOpener(PlayerEntity player) {
		return openerLevel(player);
	}

	/** guiyu 的压制系数 {@code DomainConflict.scaleForPlayer(world, player)}：0 = 被压制（会被强制关域）。 */
	public static float auditScale(PlayerEntity player) {
		if (player == null || !(player.getWorld() instanceof net.minecraft.server.world.ServerWorld world)) {
			return -1f;
		}
		return invokeStaticFloat("com.bai.guiyu.patch.feature.DomainConflict",
				"scaleForPlayer",
				new Class<?>[]{net.minecraft.server.world.ServerWorld.class, PlayerEntity.class},
				world, player);
	}

	/** 压制判定里「当前最强对手」一行摘要（domainLevel / adversarial / radius / dist）。 */
	public static String auditOpponent(PlayerEntity player) {
		if (player == null || !(player.getWorld() instanceof net.minecraft.server.world.ServerWorld world)) {
			return "n/a";
		}
		try {
			Class<?> c = domainConflictClass();
			if (c == null) {
				return "n/a";
			}
			Method m = c.getMethod("opponentForPlayer",
					net.minecraft.server.world.ServerWorld.class, PlayerEntity.class);
			Object opp = m.invoke(null, world, player);
			if (opp == null) {
				return "none";
			}
			Class<?> oc = opp.getClass();
			float dl = ((Number) oc.getMethod("domainLevel").invoke(opp)).floatValue();
			float adv = ((Number) oc.getMethod("adversarial").invoke(opp)).floatValue();
			float r = ((Number) oc.getMethod("radius").invoke(opp)).floatValue();
			double d = ((Number) oc.getMethod("distance").invoke(opp)).doubleValue();
			return String.format(java.util.Locale.ROOT,
					"{dl=%.2f,adv=%.2f,r=%.0f,dist=%.1f}", dl, adv, r, d);
		} catch (Throwable t) {
			return "err:" + t.getClass().getSimpleName();
		}
	}

	/** 一行审计：guiyu 眼里的域级 / 对抗度 / 层数 / 来源 / 压制系数 / 最强对手。 */
	public static String auditLine(PlayerEntity player) {
		if (player == null) {
			return "n/a";
		}
		boolean eye;
		try {
			eye = isGhostEyeSource(player);
		} catch (Throwable t) {
			eye = false;
		}
		return String.format(java.util.Locale.ROOT,
				"dl=%.3f ar=%.3f layer=%d eye=%s opener=%d scale=%.0f opp=%s",
				auditDomainLevel(player), auditPlayerAr(player), auditLayer(player),
				eye, auditOpener(player), auditScale(player), auditOpponent(player));
	}

	/** 审计反射方法缓存：Class.forName + getMethod 一次性解析，失败缓存 null 避免每 20 tick 重扫。 */
	private static final java.util.Map<String, java.lang.reflect.Method> AUDIT_METHOD_CACHE =
			new java.util.HashMap<>();

	private static float invokeStaticFloat(String className, String method,
										 Class<?>[] params, Object... args) {
		String key = className + "#" + method + "#" + java.util.Arrays.toString(params);
		java.lang.reflect.Method methodRef;
		if (!AUDIT_METHOD_CACHE.containsKey(key)) {
			try {
				Class<?> c = Class.forName(className);
				methodRef = c.getMethod(method, params);
			} catch (Throwable ignored) {
				methodRef = null;
			}
			AUDIT_METHOD_CACHE.put(key, methodRef);
		} else {
			methodRef = AUDIT_METHOD_CACHE.get(key);
		}
		if (methodRef == null) {
			return -1f;
		}
		try {
			Object v = methodRef.invoke(null, args);
			return v instanceof Number n ? n.floatValue() : -1f;
		} catch (Throwable t) {
			return -1f;
		}
	}

	/** 每个玩家上一次的压制状态（true=被压制），用于只在变化时打日志。 */
	private static final java.util.Map<UUID, Boolean> SUPPRESSED_STATE = new java.util.HashMap<>();

	/**
	 * 1.20.71 压制审计：每 20 tick 看一遍挂着鬼域效果的玩家，
	 * guiyu 判定「被压制」（{@code scaleForPlayer <= 0}，下一帧就会被 forceCloseSuppressed）时打日志：
	 * 自己的 dl/ar/layer/对手 dl/adv —— 用来核对「高等级域不被低级域压制」。
	 */
	private static void auditSuppression(MinecraftServer server) {
		try {
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				boolean active = player.hasStatusEffect(ModEffects.BLACK_GHOST_DOMAIN)
						|| player.hasStatusEffect(ModEffects.RED_GHOST_DOMAIN)
						|| player.hasStatusEffect(ModEffects.GRAY_GHOST_DOMAIN)
						|| player.hasStatusEffect(ModEffects.GOLDEN_GHOST_DOMAIN);
				Boolean prev = SUPPRESSED_STATE.get(player.getUuid());
				if (!active) {
					SUPPRESSED_STATE.remove(player.getUuid());
					continue;
				}
				float scale = auditScale(player);
				if (scale < 0f) {
					continue;
				}
				boolean now = scale <= 0f;
				if (prev == null || prev != now) {
					SUPPRESSED_STATE.put(player.getUuid(), now);
					ExistenceOrNothingness.LOGGER.info(
							"[{}] DOMAIN-AUDIT {} 压制判定={} | {}",
							ExistenceOrNothingness.MOD_ID, player.getName().getString(),
							now ? "被压制(scale=0)" : "未被压制(scale=1)", auditLine(player));
				}
			}
		} catch (Throwable ignored) {
			// 审计永远不能影响主流程
		}
	}

	private static void tick(MinecraftServer server) {
		if (server == null || !available()) {
			return;
		}
		if (++ticks % SYNC_INTERVAL != 0) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			// 1.20.93：开域前域力预置 —— 未开域也把「这座域的真实等级」写进 guiyu，
			// 让 guiyu 的开域门禁（scaleForPlayer）按真实域级判定，而不是回落到开域鬼兜底 ar 1.0。
			// 神 / 已开域玩家 / K 不走我们域的玩家由 DomainPreArm 自己跳过或撤销。
			he.skill.DomainPreArm.tick(player);
			// 神域的层数由 DomainServer 维护（它还要处理开关 / 半径 / 真域注册）
			if (GodStore.isGod(player.getUuid())) {
				continue;
			}
			// 只有挂着本体黑域（= 无闻 / 无视）的玩家才需要补层数；
			// 1.20.70 起鬼母灰白域走本体灰域效果 GRAY_GHOST_DOMAIN（见 GuimuDomain），不在这张黑域表里，
			// 它的 5.5 浮点层数与灰槽钉色由 GuimuDomain.refresh 自己续。
			if (!player.hasStatusEffect(ModEffects.BLACK_GHOST_DOMAIN)) {
				continue;
			}
			// 鬼母域若是旧版黑域底子残留（迁移前夕），不能被下面的 2/4 层整数逻辑改写
			if (he.skill.GuimuDomain.isActive(player)) {
				continue;
			}
			// 本体其他鬼开的域不能被改写成附属鬼的 2/4 层
			if (!isAddonDomainSource(player)) {
				continue;
			}
			int want = addonLevel(player);
			if (want <= 0) {
				continue;
			}
			if (playerLevel(player) != want) {
				setPlayerLevel(player, want);
			}
		}
		// 1.20.71：压制审计（只读，变化时打一行）
		auditSuppression(server);
	}
}
