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

	/** 重登 / 换存档后补写层数的间隔（tick）。 */
	private static final int SYNC_INTERVAL = 20;

	private static boolean checked;
	private static boolean available;
	private static int ticks;

	// --- 公开 API 没有等价入口的内部能力：单独反射，缺一个不影响别的 ---
	private static Method openerLevelMethod;
	private static Method outlineSetMethod;
	private static Method newDomainMethod;
	private static boolean outlineTried;
	private static boolean newDomainTried;

	// --- 域层数表（guiyu 内部仍在用；公开 API 没有整数层写入口）---
	private static boolean layerTableTried;
	private static java.util.Map<UUID, Integer> layerTable;

	// --- 显式等级表（0.9 的 GhostDomainTier.LEVELS；公开 API 夹到 8.0）---
	private static boolean explicitLevelsTried;
	private static java.util.Map<UUID, Float> explicitLevels;

	private static boolean paletteTried;
	private static int paletteIndex = -1;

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
		int wanted = Math.max(1, Math.min(9, level));
		try {
			java.util.Map<UUID, Integer> layers = layerTable();
			if (layers == null) {
				// 未来版本可能删了这张表：退回公开 API，至少让 guiyu 知道我们想要的层数
				GuiyuDomainApiBridge.setPlayerLevel(player, wanted);
				return;
			}
			int opener = openerLevel(player);
			// 0.9 的 domainLevelOf 即使没有开域鬼也会拿「默认鬼物 3.0」算出第 2 层，
			// 所以显式等级必须每次都写，不能清。反算公式（步长 1/9，不是 0.1）：
			//   wanted + 1 - (1/9)×(opener-1)，opener 为 0 时按 1 算
			// 经 guiyu 的「-1 + (1/9)×(opener-1)」正好落回 wanted。
			int openerSlot = Math.max(1, Math.min(10, opener));
			setExplicitLevel(player.getUuid(), wanted + 1.0f - OPENER_STEP * (openerSlot - 1));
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
			setExplicitLevel(player.getUuid(), wanted + 1.0f - OPENER_STEP * (openerSlot - 1));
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
			if (paletteIndex < 0) {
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
			paletteIndex = GuiyuDomainApiBridge.registerPalette(
					PALETTE_ID,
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
	 * 旧版 guiyu 的客户端快照补色入口。
	 *
	 * <p>0.9 起服务端 {@code setPlayerDomainColor} 已经把 shenyu 颜色号写进快照，
	 * 客户端不再需要改 {@code GhostDomainSyncClient.cache}。本方法保留为空实现，
	 * 只为兼容旧调用点；旧版 guiyu 的随身域会继续使用本体黑域配色。
	 *
	 * @return 恒为 false（不再改写客户端缓存）
	 */
	public static boolean repaintGodDomain(UUID godId) {
		return false;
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
		try {
			return GuiyuDomainClientBridge.hasPlayerDomainSnapshot(owner);
		} catch (Throwable ignored) {
			// 客户端 API 改名 / 掉线：当作没有，画面自己兜底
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

	/** 无闻 / 无视鬼域现在是不是该按「双鬼 4 层」算。 */
	public static boolean bothTamed(PlayerEntity player) {
		return hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST);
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

	private static void tick(MinecraftServer server) {
		if (server == null || !available()) {
			return;
		}
		if (++ticks % SYNC_INTERVAL != 0) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			// 神域的层数由 DomainServer 维护（它还要处理开关 / 半径 / 真域注册）
			if (GodStore.isGod(player.getUuid())) {
				continue;
			}
			// 只有挂着本体黑域（= 无闻 / 无视 / 鬼母域）的玩家才需要补层数
			if (!player.hasStatusEffect(ModEffects.BLACK_GHOST_DOMAIN)) {
				continue;
			}
			// 鬼母域是 5.5 级，不能被下面的 2/4 层整数逻辑改写成无闻 / 无视层数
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
	}
}
