package he.compat;

import com.xie.smfs.registry.ModEffects;
import he.ExistenceOrNothingness;
import he.god.GodStore;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.class_1657;
import net.minecraft.class_3222;
import net.minecraft.server.MinecraftServer;
import java.lang.reflect.Constructor;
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
 * 这个显式等级再走一遍「鬼物等级 → 域等级」的换算（{@code -1 + 0.1×(开域鬼等级-1)}），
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
 * <h2>为什么用反射</h2>
 * 鬼域附属是<b>可选</b>模组（只在 {@code suggests} 里），编译期不能依赖它。
 * 类名 / 方法名对不上时整层静默降级：域照开、技能照用，只是 guiyu 那边
 * 保持默认值，不会崩。每个方法单独解析，缺一个不影响其它。
 *
 * <p>本层不碰渲染、不 mixin、不改 guiyu 的配置。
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
	 * 神域调色板在 guiyu 里的 id。
	 *
	 * <p>锚实体的 {@code getGhostDomainColor()} 返回它，服务端
	 * {@code GhostDomainSync} 会先 {@code indexOf(id)} 再回落到内置色；
	 * 所以这个 id 必须在<b>服务端和客户端</b>都注册过，否则会悄悄变成黑的。
	 */
	public static final String PALETTE_ID = "shenyu";

	/** 重登 / 换存档后补写层数的间隔（tick）。 */
	private static final int SYNC_INTERVAL = 20;

	private static boolean checked;
	private static boolean available;
	private static Method setLevelMethod;
	private static Method levelMethod;
	private static int ticks;

	// --- 可选方法：各自单独解析，缺一个不影响别的 ---
	private static Method setGhostLevelMethod;
	private static Method setGhostAdversarialMethod;
	private static Method clearGhostMethod;
	private static Method setPlayerColorMethod;
	private static Method clearPlayerColorMethod;
	private static Method clearPlayerLevelMethod;
	private static Method playerLayerMethod;
	private static Method openerLevelMethod;
	private static Method outlineSetMethod;
	private static Method newDomainMethod;
	private static Method domainsMethod;
	private static Method snapshotOwner;
	private static Method snapshotPlayer;
	private static boolean outlineTried;
	private static boolean newDomainTried;
	private static boolean domainsTried;

	// --- 域层数表（guiyu 内部仍在用；旧版 setPlayerDomainLevel 写的就是它）---
	private static boolean layerTableTried;
	private static java.util.Map<UUID, Integer> layerTable;

	// --- 显式等级表（0.9 的 GhostDomainTier.LEVELS；补偿换算用）---
	private static boolean explicitLevelsTried;
	private static java.util.Map<UUID, Float> explicitLevels;

	private static boolean paletteTried;
	private static int paletteIndex = -1;

	// --- 随身域调色板接管（客户端改 guiyu 快照颜色号）---
	private static boolean repaintTried;
	private static boolean repaintReady;
	private static boolean repaintApplied;
	private static String lastSnapshotInfo;
	private static Class<?> snapshotClass;
	private static Constructor<?> snapshotCtor;
	private static Method snapshotColor;
	private static Method snapshotX;
	private static Method snapshotY;
	private static Method snapshotZ;
	private static Method snapshotRadius;
	private static Method snapshotLayer;
	private static Method snapshotAge;
	private static Method snapshotOutline;
	private static Method snapshotPlaced;
	private static java.lang.reflect.Field clientCacheField;

	private GuiyuDomainCompat() {
	}

	public static void init() {
		resolve();
		// 调色板必须在任何一帧快照之前注册：服务端算颜色号、客户端按号取色，
		// 两边都靠这个「注册顺序」对齐。
		ensurePalette();
		ServerTickEvents.END_SERVER_TICK.register(GuiyuDomainCompat::tick);
		// 神域配色是服务端按 UUID 钉的：玩家下线时清掉，避免换人 / 退位后
		// 这位玩家下次开本体鬼域还带着 shenyu 的金色。
		net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT.register(
				(handler, server) -> clearPlayerColor(handler.method_32311()));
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
			Class<?> api = Class.forName("com.bai.guiyu.api.GuiyuDomainAPI");
			setLevelMethod = api.getMethod("setPlayerDomainLevel", class_1657.class, int.class);
			levelMethod = api.getMethod("playerDomainLevel", class_1657.class);
			available = true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 鬼域附属 API 对不上，鬼域层数保持 guiyu 默认值（功能不受影响）",
					ExistenceOrNothingness.MOD_ID, t);
			return;
		}
		// 以下是可选能力：旧版 guiyu 没有就静默跳过
		Class<?> api = null;
		try {
			api = Class.forName("com.bai.guiyu.api.GuiyuDomainAPI");
		} catch (Throwable ignored) {
			// available 都为 true 了，这里不可能失败
		}
		if (api != null) {
			setGhostLevelMethod = optional(api, "setGhostLevel", UUID.class, float.class);
			setGhostAdversarialMethod = optional(api, "setGhostAdversarial", UUID.class, float.class);
			clearGhostMethod = optional(api, "clearGhost", UUID.class);
			// 0.9 新增：玩家域颜色 / 层数清理 / 实际层数（旧版没有，静默跳过）
			setPlayerColorMethod = optional(api, "setPlayerDomainColor", class_1657.class, String.class);
			clearPlayerColorMethod = optional(api, "clearPlayerDomainColor", class_1657.class);
			clearPlayerLevelMethod = optional(api, "clearPlayerDomainLevel", class_1657.class);
			playerLayerMethod = optional(api, "playerDomainLayer", class_1657.class);
			// 0.9 的内部换算要用「开域鬼槽的等级」补偿，公开静态方法，直接解析
			try {
				openerLevelMethod = optional(
						Class.forName("com.bai.guiyu.patch.feature.DomainConflict"),
						"openerGhostLevel", class_1657.class);
			} catch (Throwable ignored) {
				openerLevelMethod = null;
			}
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 已接入鬼域附属 API（guiyu {}）：无闻/无视 第 {} 层，双鬼 第 {} 层，神域 第 {} 层，"
						+ "层数表={} 玩家色={}",
				ExistenceOrNothingness.MOD_ID, guiyuVersion(),
				LEVEL_SINGLE, LEVEL_BOTH, LEVEL_GOD,
				layerTable() != null ? "可用" : "无",
				setPlayerColorMethod != null ? "可写" : "旧版/无");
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
			Object value = skill.getField("SERVER_DOMAIN_LAYER").get(null);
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
	 *   域级 = 显式等级 - 1 + 0.1 × (开域鬼槽等级 - 1)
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
	public static void setPlayerLevel(class_1657 player, int level) {
		if (player == null || !available()) {
			return;
		}
		int wanted = Math.max(1, Math.min(LEVEL_GOD, level));
		try {
			java.util.Map<UUID, Integer> layers = layerTable();
			if (layers == null) {
				// 未来版本可能删了这张表：退回公开 API，至少让 guiyu 知道我们想要的层数
				setLevelMethod.invoke(null, player, wanted);
				return;
			}
			int opener = openerLevel(player);
			if (clearPlayerLevelMethod != null) {
				// 0.9 的 domainLevelOf 即使没有开域鬼也会拿「默认鬼物 3.0」算出第 2 层，
				// 所以显式等级必须每次都写，不能清。反算公式：
				//   wanted + 1 - 0.1×(opener-1)，opener 为 0 时按 1 算
				// 经 guiyu 的「-1 + 0.1×(opener-1)」正好落回 wanted。
				int openerSlot = Math.max(1, Math.min(10, opener));
				setExplicitLevel(player.method_5667(), wanted + 1.0f - 0.1f * (openerSlot - 1));
			}
			layers.put(player.method_5667(), wanted);
		} catch (Throwable t) {
			// 单次失败不刷屏：API 在就说明版本对得上，失败多半是玩家已经下线
		}
	}

	/**
	 * 收起本模组的域：把层数表写回 1，并清掉 0.9 的显式等级。
	 *
	 * <p>不能直接调 {@link #setPlayerLevel(class_1657, int)} 传 1 —— 那会写一个
	 * 1 层用的显式等级（2.0），玩家之后开本体鬼域时会被这个残留值算成 1 层。
	 * 清掉显式等级，guiyu 才会重新按本体鬼物自己的等级算。
	 */
	public static void clearPlayerLevel(class_1657 player) {
		if (player == null || !available()) {
			return;
		}
		try {
			if (clearPlayerLevelMethod != null) {
				clearPlayerLevelMethod.invoke(null, player);
			}
			java.util.Map<UUID, Integer> layers = layerTable();
			if (layers != null) {
				layers.put(player.method_5667(), 1);
			} else {
				setLevelMethod.invoke(null, player, 1);
			}
		} catch (Throwable ignored) {
			// 清不掉最多留一份旧层数，下次开域会重新写
		}
	}

	/**
	 * 玩家「开域鬼」的槽位等级：guiyu 用它给非鬼眼玩家的域级加 0.1 的尾数。
	 *
	 * @return 0 = 没有开域鬼；否则 1~10
	 */
	private static int openerLevel(class_1657 player) {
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
	 * <p>公开的 {@code setGhostLevel} 会把值夹到 0~8；神域 8 层需要写 9.0
	 * （没有开域鬼）或 8.1~9.0（有开域鬼）才能把 guiyu 的「-1 + 0.1×复苏」
	 * 抵消回 8，所以超过 8 的值直接写它内部那张 {@code LEVELS} 表。读不到内部表时
	 * 才退回公开 API，此时神域会退成 7.9（仍四舍五入到第 8 层）。
	 */
	private static void setExplicitLevel(UUID id, float explicit) {
		if (explicit > 8.0f) {
			java.util.Map<UUID, Float> levels = explicitLevels();
			if (levels != null) {
				levels.put(id, explicit);
				return;
			}
		}
		if (setGhostLevelMethod == null) {
			return;
		}
		try {
			setGhostLevelMethod.invoke(null, id, explicit);
		} catch (Throwable ignored) {
			// 写不进去就保持层数表，最多差 0.1
		}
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
	public static int playerLevel(class_1657 player) {
		if (player == null || !available()) {
			return 1;
		}
		try {
			Method reader = playerLayerMethod != null ? playerLayerMethod : levelMethod;
			Object value = reader.invoke(null, player);
			if (value instanceof Integer level) {
				return Math.max(1, Math.min(LEVEL_GOD, level));
			}
		} catch (Throwable ignored) {
			// 同上
		}
		return 1;
	}

	/**
	 * 写玩家的自定义鬼域半径（本体 API）。
	 *
	 * <p>神域的面板半径是 16~256，而 8 层默认半径是 288；
	 * 不写这一笔 guiyu 会按 288 画、按 288 算域冲突。传 0 表示恢复默认。
	 */
	public static void setPlayerRange(class_1657 player, int range) {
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
	public static boolean setPlayerColor(class_1657 player, String colorId) {
		if (player == null || colorId == null || !available()) {
			return false;
		}
		if (setPlayerColorMethod == null || paletteIndex < 0) {
			// 旧版没有公开 API，或调色板没注册成功：让客户端兜底去改快照
			return false;
		}
		try {
			setPlayerColorMethod.invoke(null, player, colorId);
			return true;
		} catch (Throwable t) {
			return false;
		}
	}

	/** 清掉 {@link #setPlayerColor} 钉的颜色，回到本体按效果算色。 */
	public static void clearPlayerColor(class_1657 player) {
		if (player == null || !available() || clearPlayerColorMethod == null) {
			return;
		}
		try {
			clearPlayerColorMethod.invoke(null, player);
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
			if (setGhostLevelMethod != null) {
				setGhostLevelMethod.invoke(null, id, tier);
			}
			if (setGhostAdversarialMethod != null) {
				setGhostAdversarialMethod.invoke(null, id, tier);
			}
		} catch (Throwable ignored) {
			// 层数写不进去只是对抗表现弱一点
		}
	}

	/** 锚实体消失：把 guiyu 里那份层数一起清掉。 */
	public static void clearEntityTier(UUID id) {
		if (id == null || !available() || clearGhostMethod == null) {
			return;
		}
		try {
			clearGhostMethod.invoke(null, id);
		} catch (Throwable ignored) {
			// 清不掉也只是一条残留层数
		}
	}

	// ------------------------------------------------------------------
	// 神域调色板
	// ------------------------------------------------------------------

	/**
	 * 注册「黑底金边」的神域调色板，返回 guiyu 分配给它的颜色号。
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
			Class<?> entryClass = Class.forName("com.bai.guiyu.patch.client.render.DomainPalette$Entry");
			Constructor<?> ctor = entryClass.getConstructor(
					float[].class, float[].class, float[].class, float[].class, float[].class,
					float[].class, float[].class, float[].class, float[].class);
			Object entry = ctor.newInstance(
					// 调色板分两层看：底色（tint / sky / wall / bloom / flame）决定「整座域有多黑」，
					// 金边（edge / scan / scanBoost）只负责域界与掠射高光。
					//
					// 上一版 tint 给到 0.80（照抄「暗金」的直觉），实际着色器里
					// world = tint × shade × 0.88，整片地形都被染成金色，域里看什么都金。
					// 这一版把底色压到 ~40%，金只留在边沿：
					//   底色 0.34 → 地形 ≈ 0.18~0.25（深琥珀，接近黑）
					//   金边 1.00 → 只在掠射角和域界上出现，不再铺满屏。
					// 还想更黑就继续压 tint（0.34 → 0.20 → 0.12），别动 edge/scan。
					rgb(0.34f, 0.245f, 0.080f),  // tint：暗金底（原来 0.80/0.58/0.18）
					rgb(0.008f, 0.006f, 0.003f), // skyTop：天顶近黑
					rgb(0.028f, 0.019f, 0.006f), // skyBottom：地平线只透一点暖
					rgb(1.00f, 0.72f, 0.19f),    // edge：金边（掠射高光）
					rgb(0.34f, 0.235f, 0.060f),  // wall：金墙（原来 0.95/0.68/0.20）
					rgb(0.85f, 0.60f, 0.16f),    // scan：域界扫描线
					rgb(1.15f, 0.82f, 0.20f),    // scanBoost：贴在墙上的扫描光
					rgb(0.42f, 0.29f, 0.070f),   // bloom：域界外的宽光晕
					rgb(0.55f, 0.36f, 0.070f));  // flame：贴地火舌
			Class<?> api = Class.forName("com.bai.guiyu.api.GuiyuDomainAPI");
			Method register = api.getMethod("registerColor", String.class, entryClass);
			Object result = register.invoke(null, PALETTE_ID, entry);
			if (result instanceof Integer index) {
				paletteIndex = index;
			}
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 神域调色板已注册：id={} 颜色号={}",
					ExistenceOrNothingness.MOD_ID, PALETTE_ID, paletteIndex);
		} catch (Throwable t) {
			paletteIndex = -1;
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 神域调色板注册失败，回落内置黑域配色", ExistenceOrNothingness.MOD_ID, t);
		}
		return paletteIndex;
	}

	/**
	 * 让神的随身域用上「黑底金边」调色板（<b>旧版 guiyu 的兜底</b>）。
	 *
	 * <p>0.9 起服务端可以直接 {@link #setPlayerColor}，快照本身就带 shenyu 颜色号；
	 * 这个方法主要留给没有 {@code setPlayerDomainColor} 的旧版。
	 *
	 * <p>旧版 guiyu 的<b>玩家域</b>颜色只能跟本体那 8 种效果走（黑域 = 颜色号 6），
	 * 自定义调色板只有「实体域源」能直接返回。所以随身域要在客户端绕一下：
	 * 把 guiyu 发给我们的那份快照里、owner 是神的那一条改成
	 * {@code paletteIndex}（= shenyu），它下一帧就会用我们的调色板画。
	 *
	 * <p>改的是客户端缓存（{@code GhostDomainSyncClient.cache}），而 guiyu
	 * <b>每 2 tick 就用新包把整张缓存换掉一次</b>（服务端 tick%2==0 发一轮）。
	 * 谁先谁后取决于包什么时候被客户端主线程取走，所以「每 2 tick 补一次」
	 * 只会和它错相：那一帧画到的还是黑域配色，下一帧又变回 shenyu ——
	 * 画面上就是整座域在「黑 / 金」之间闪。这里改成<b>每个 tick 补一次</b>，
	 * 再加上 {@code DomainRender#last} 里画 guiyu 之前再补一次，
	 * 保证它读缓存的那一刻颜色号一定是 shenyu。
	 *
	 * @return 这一次真的改写了缓存（调用方可以拿它统计「补了几帧」）
	 */
	public static boolean repaintGodDomain(UUID godId) {
		if (godId == null || !available() || paletteIndex < 0) {
			return false;
		}
		if (!repaintReady && !resolveRepaint()) {
			return false;
		}
		if (!repaintReady) {
			return false;
		}
		try {
			Object cache = clientCacheField.get(null);
			if (!(cache instanceof java.util.List<?> list) || list.isEmpty()) {
				return false;
			}
			boolean need = false;
			String info = null;
			for (Object snapshot : list) {
				if (snapshot == null || !isGodSnapshot(snapshot, godId)) {
					continue;
				}
				Object color = snapshotColor.invoke(snapshot);
				info = "layer=" + snapshotLayer.invoke(snapshot)
						+ " radius=" + snapshotRadius.invoke(snapshot)
						+ " color=" + color;
				if (!(color instanceof Integer value) || value != paletteIndex) {
					need = true;
				}
				break;
			}
			if (info != null && !info.equals(lastSnapshotInfo)) {
				lastSnapshotInfo = info;
				ExistenceOrNothingness.LOGGER.info(
						"[{}] guiyu 随身域快照：{}（目标颜色号 {}）",
						ExistenceOrNothingness.MOD_ID, info, paletteIndex);
			}
			if (!need) {
				return false;
			}
			java.util.List<Object> next = new java.util.ArrayList<>(list.size());
			for (Object snapshot : list) {
				if (snapshot == null || !isGodSnapshot(snapshot, godId)) {
					next.add(snapshot);
					continue;
				}
				next.add(snapshotCtor.newInstance(
						snapshotOwner.invoke(snapshot),
						snapshotX.invoke(snapshot),
						snapshotY.invoke(snapshot),
						snapshotZ.invoke(snapshot),
						snapshotRadius.invoke(snapshot),
						paletteIndex,
						snapshotLayer.invoke(snapshot),
						Boolean.TRUE,
						snapshotAge.invoke(snapshot),
						snapshotOutline.invoke(snapshot),
						snapshotPlaced.invoke(snapshot)));
			}
			clientCacheField.set(null, next);
			if (!repaintApplied) {
				repaintApplied = true;
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 随身域已改用 shenyu 调色板（guiyu 快照颜色号 → {}）",
						ExistenceOrNothingness.MOD_ID, paletteIndex);
			}
			return true;
		} catch (Throwable t) {
			// 类名对不上 / 结构变了：只画黑域，不刷屏
			if (repaintReady) {
				repaintReady = false;
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 随身域调色板接管失败，回落黑域配色", ExistenceOrNothingness.MOD_ID, t);
			}
			return false;
		}
	}

	private static boolean isGodSnapshot(Object snapshot, UUID godId) throws Exception {
		Object owner = snapshotOwner.invoke(snapshot);
		Object isPlayer = snapshotPlayer.invoke(snapshot);
		return godId.equals(owner) && Boolean.TRUE.equals(isPlayer);
	}

	private static boolean resolveRepaint() {
		if (repaintTried) {
			return repaintReady;
		}
		repaintTried = true;
		try {
			Class<?> snapshotClass = Class.forName("com.bai.guiyu.patch.network.GhostDomainSync$Snapshot");
			snapshotCtor = snapshotClass.getConstructor(
					UUID.class, double.class, double.class, double.class, float.class,
					int.class, int.class, boolean.class, float.class, boolean.class, boolean.class);
			snapshotOwner = snapshotClass.getMethod("owner");
			snapshotPlayer = snapshotClass.getMethod("player");
			snapshotColor = snapshotClass.getMethod("color");
			snapshotX = snapshotClass.getMethod("x");
			snapshotY = snapshotClass.getMethod("y");
			snapshotZ = snapshotClass.getMethod("z");
			snapshotRadius = snapshotClass.getMethod("radius");
			snapshotLayer = snapshotClass.getMethod("layer");
			snapshotAge = snapshotClass.getMethod("age");
			snapshotOutline = snapshotClass.getMethod("outline");
			snapshotPlaced = snapshotClass.getMethod("placed");
			clientCacheField = Class.forName("com.bai.guiyu.patch.network.GhostDomainSyncClient")
					.getDeclaredField("cache");
			clientCacheField.setAccessible(true);
			repaintReady = true;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 随身域调色板接管已就绪：guiyu 快照颜色号 {}",
					ExistenceOrNothingness.MOD_ID, paletteIndex);
		} catch (Throwable t) {
			repaintReady = false;
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 无法接管随身域调色板（随域仍是黑域配色）",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return repaintReady;
	}

	/** 已经在 guiyu 里拿到的神域颜色号；-1 = 没有专属调色板。 */
	public static int paletteIndex() {
		return paletteIndex;
	}

	private static float[] rgb(float r, float g, float b) {
		return new float[]{r, g, b};
	}

	// ------------------------------------------------------------------
	// 「新鬼域」渲染开关（客户端）
	// ------------------------------------------------------------------

	/** 客户端有没有打开 guiyu 的「新鬼域」渲染。服务端恒为 false。 */
	public static boolean newDomainRendering() {
		if (!newDomainTried) {
			newDomainTried = true;
			try {
				newDomainMethod = Class.forName("com.bai.guiyu.patch.client.render.GhostDomainConfig")
						.getMethod("isNewDomainEnabled");
			} catch (Throwable ignored) {
				newDomainMethod = null;
			}
		}
		if (newDomainMethod == null) {
			return false;
		}
		try {
			return Boolean.TRUE.equals(newDomainMethod.invoke(null));
		} catch (Throwable ignored) {
			return false;
		}
	}

	/**
	 * 神域画面是不是<b>整座</b>交给 guiyu 画。
	 *
	 * <p>只有「装了 guiyu + 客户端开了新鬼域」两条都成立才算：这时候
	 * 随身域（玩家域）的球壳 / 地面环 / 压黑 / 域界环都不该再由我们画，
	 * 否则同一座域会被画两遍。信标域（锚实体）不在此列 —— guiyu 的新鬼域
	 * 网格渲染会跳过「非玩家、非摆放」的域源，锚实体只剩雾墙，所以外壳仍由我们补。
	 */
	public static boolean delegatesRendering() {
		return available() && newDomainRendering();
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
		if (!domainsTried) {
			domainsTried = true;
			try {
				domainsMethod = Class.forName("com.bai.guiyu.api.GuiyuDomainClientAPI")
						.getMethod("domains");
			} catch (Throwable ignored) {
				domainsMethod = null;
			}
		}
		if (domainsMethod == null) {
			return false;
		}
		try {
			Object value = domainsMethod.invoke(null);
			if (!(value instanceof java.util.List<?> list)) {
				return false;
			}
			for (Object snapshot : list) {
				if (snapshot == null) {
					continue;
				}
				Class<?> type = snapshot.getClass();
				if (snapshotOwner == null) {
					snapshotOwner = type.getMethod("owner");
					snapshotPlayer = type.getMethod("player");
				}
				Object id = snapshotOwner.invoke(snapshot);
				Object isPlayer = snapshotPlayer.invoke(snapshot);
				if (owner.equals(id) && Boolean.TRUE.equals(isPlayer)) {
					return true;
				}
			}
		} catch (Throwable ignored) {
			// 快照类改名 / 掉线：当作没有，画面自己兜底
		}
		return false;
	}

	// ------------------------------------------------------------------
	// 无闻 / 无视
	// ------------------------------------------------------------------

	/**
	 * 无闻 / 无视鬼域在现在这个玩家身上应该是第几层。
	 *
	 * @return 双鬼 4、单鬼 2、一只都没有 0
	 */
	public static int addonLevel(class_1657 player) {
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

	/** 无闻 / 无视鬼域现在是不是该按「双鬼 4 层」算。 */
	public static boolean bothTamed(class_1657 player) {
		return hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST);
	}

	private static boolean hasTamed(class_1657 player, String ghostType) {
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

	private static void tick(MinecraftServer server) {
		if (server == null || !available()) {
			return;
		}
		if (++ticks % SYNC_INTERVAL != 0) {
			return;
		}
		for (class_3222 player : server.method_3760().method_14571()) {
			// 神域的层数由 DomainServer 维护（它还要处理开关 / 半径 / 真域注册）
			if (GodStore.isGod(player.method_5667())) {
				continue;
			}
			// 只有挂着本体黑域（= 无闻 / 无视域）的玩家才需要补层数
			if (!player.method_6059(ModEffects.BLACK_GHOST_DOMAIN)) {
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
	}
}
