package he.god.domain;

import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.entity.GhostMasterEntity;
import he.ExistenceOrNothingness;
import he.compat.GuiyuDomainCompat;
import he.god.GodBeacon;
import he.god.GodRoute;
import he.god.GodStore;
import he.registry.ModEffects;
import net.minecraft.block.BeaconBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/**
 * 神域的服务端：算中心、发同步、挂五无、压鬼、收别人的域，并把随身域注册成真鬼域。
 *
 * <h2>它做什么</h2>
 * <ol>
 *   <li>算出神域现在长在哪（随身域 + 钉在信标上的域）；</li>
 *   <li>每 5 tick 把几何发给客户端（信标域由客户端自己画）；</li>
 *   <li>每 10 tick 检查并给域内生物补五无（效果 10 秒、剩余 ≤5 秒时原地补满、缺失立即补），
 *       把域内厉鬼压成棺材钉级（{@link DomainSuppression}）；</li>
 *   <li>每 20 tick 收掉域内玩家的鬼域；</li>
 *   <li>随身域通过 {@link he.compat.GuiyuDomainCompat} 注册成<b>真正的玩家鬼域</b>
 *       （本体黑域第 8 层，半径跟面板），画面与域冲突都交给鬼域附属。</li>
 * </ol>
 *
 * <h2>边界</h2>
 * 主包的鬼域系统在这里只有三种用法：<b>压制一只鬼</b>、<b>收掉一个玩家的鬼域</b>、
 * <b>给神自己挂一座真域</b>。它<b>不</b>摆放域、<b>不</b> forceOpen、不动别的玩家的鬼域等级 ——
 * 上一版神域就是反射去动 guiyu 的摆放域，结果把玩家身上别的鬼的域也点亮了；
 * 这一版只改「神自己」这一份状态，而且是走 guiyu 的公开 API。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainServer {

	/** 五无缺失检查 / 全量扫描的间隔（tick）。 */
	private static final int PASSIVE_INTERVAL = 10;
	/** 五无单次施加的持续时间：10 秒（200 tick）。 */
	private static final int PASSIVE_DURATION = 200;
	/** 剩余时长 ≤ 该值（5 秒 / 100 tick）时补满回 10 秒，因此正常节奏是每 5 秒补一次。 */
	private static final int PASSIVE_REFRESH_BELOW = 100;
	/** 收域 / 压制对账的间隔（tick）。 */
	private static final int AUTHORITY_INTERVAL = 20;
	/** 同步间隔（tick）：10 次/秒。 */
	private static final int SYNC_INTERVAL = 5;
	/** 钉住域的上限，和面板一致。 */
	public static final int MAX_PINNED = 12;

	/** 非神阶段：锚对账降频（那次对账要遍历所有世界的实体表，而"不是神"是长期状态）。 */
	private static final int NON_GOD_ANCHOR_INTERVAL = 10;

	private static int ticks;
	private static int nonGodTicks;
	private static boolean lastOpen;

	private DomainServer() {
	}

	public static void init() {
		DomainAnchors.init();
		ExistenceOrNothingness.LOGGER.info("[{}] 神域（自有）已挂载：无主包鬼域依赖",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	public static void tick(MinecraftServer server) {
		if (GodStore.stage() != GodStore.STAGE_GOD) {
			DomainState.tick(false);
			purgeRealDomain(server);
			// 不再是神：信标域 / 无边域的锚一只都不该留。
			// 这一步每 tick 都要遍历所有世界找锚实体，而「不是神」是长期状态，
			// 所以按 10 tick 对账一次：锚的收尾允许慢 0.5 秒，换来每 tick 的全维扫描省下来。
			if (++nonGodTicks % NON_GOD_ANCHOR_INTERVAL == 0) {
				DomainAnchors.apply(server, List.of());
			}
			return;
		}
		nonGodTicks = 0;
		// 第 9 天：神域失去边界，自动扩到整个维度
		if (GodStore.remaining() <= GodStore.FULL_DOMAIN_AT && !DomainState.fullDimension()) {
			DomainState.setFullDimension(true);
			GodRoute.announce(server, "神域正在失去边界。");
		}

		ServerPlayerEntity god = GodRoute.godPlayer(server);
		// guiyu 的「超层惩罚」会每秒往鬼眼 / 主鬼槽写复苏（神域固定 8 层，
		// 而精神力只够 4 层 → 每秒 +200）。神域不是鬼域，神也不该被自己的域熬出复苏。
		purgeRevival(god);
		// 随身域跟着总开关；信标域是钉死的 —— 神关掉神域，信标域照样展开
		boolean want = !GodRoute.isEnding()
				&& ((DomainState.enabled() && god != null) || !GodStore.pinned().isEmpty());
		DomainState.tick(want);

		// 收域 / 压制每 20 tick 一次；和神域开没开无关 —— 神身上不该挂着任何鬼域
		if (god != null && server.getTicks() % AUTHORITY_INTERVAL == 0) {
			DomainSuppression.enforce(server, god);
		}

		boolean open = DomainState.open();
		// 随身域是<b>玩家域</b>：神本人就是域主，跟着神走，第 8 层，半径跟面板。
		// 判据 = 「还是神」+「总开关开着」：关掉总开关要真的把域收起来
		// （buff 留着的话 guiyu 那边会一直有这座域，看起来就是「关不掉」）。
		// 抖动容忍在 syncRealDomain 里：连续 40 tick 才真摘，闪一下不算。
		syncRealDomain(god, GodRoute.isGod(god) && DomainState.enabled() && !GodRoute.isEnding());
		// 信标域 / 失去边界的随身域：各立一只锚，让它们在 guiyu 眼里也是真鬼域
		DomainAnchors.tick(server, realDomains(server));
		if (open != lastOpen) {
			lastOpen = open;
			ExistenceOrNothingness.LOGGER.info("[{}] 神域{}（强度 {}，中心 {} 座）开关={} 终局={} 神在线={}",
					ExistenceOrNothingness.MOD_ID, open ? "展开" : "收敛",
					String.format(java.util.Locale.ROOT, "%.2f", DomainState.strength()),
					centers(server).size(), DomainState.enabled(), GodRoute.isEnding(), god != null);
			// 开 / 关的瞬间补一帧：客户端不会留一座幽灵球
			DomainNet.broadcast(server);
		}
		if (!open) {
			return;
		}

		ticks++;
		if (ticks % SYNC_INTERVAL == 0) {
			DomainNet.broadcast(server);
		}
		// 在线玩家每 tick 优先检查：效果被清掉（牛奶 / 死亡 / 外模组）或刚进域时 1 tick 内补上；
		// 不会因此提高施加频率 —— ensureDomainEffect 只在缺失或剩余 ≤5 秒时才真正 add。
		ensurePlayers(server, god);
		if (god != null && ticks % PASSIVE_INTERVAL == 0) {
			applyPassives(server, god);
		}
	}

	// ------------------------------------------------------------------
	// 真正的鬼域：把随身神域注册进鬼域附属
	// ------------------------------------------------------------------

	/** 随身神域现在是不是已经以「本体黑域」的形式挂在神身上。 */
	private static boolean realDomain;
	/** 上一次写给本体的域半径；-1 = 还没写。 */
	private static int realRadius = -1;
	/** 随身域的颜色是不是已经交给 guiyu 的公开 API 钉住（0.9+）。 */
	private static boolean realColor;
	/**
	 * 连续「不该有域」的 tick 数。
	 *
	 * <p>神域效果一旦被摘掉，guiyu 那边的这座域就进入收拢动画、开域计时归零，
	 * 再挂回来又从头长一遍。只要中间抖一下，画面就永远停在「刚开」的那一帧，
	 * 看起来就是「根本没展开」。所以这里给 2 秒的容忍：连着 40 tick 都不要了才真摘。
	 */
	private static int offTicks;
	private static final int OFF_GRACE_TICKS = 40;
	/** 复苏压制第一次真的抹掉一笔时记一条日志，方便确认它在干活。 */
	private static boolean revivalSwept;

	/**
	 * 把随身神域注册成 guiyu 认得的<b>真正鬼域</b>。
	 *
	 * <p>guiyu 只认「身上挂着本体 {@code *_ghost_domain} 效果的玩家」。
	 * 所以这里给神挂 {@code black_ghost_domain}（第 8 层）+
	 * {@code black_ghost_domain_target}（跳过黑域的夜视补偿），
	 * 再用 {@code setPlayerDomainLevel} 把层数拉到上限、用
	 * {@code setPlayerDomainRange} 把半径钉成面板上的值。
	 *
	 * <p><b>这份 buff 是神格的一部分，不是开关</b>：只要还是神就一直挂着，
	 * 面板上的总开关只决定「我们这套五无 / 压制 / 画面开不开」，不决定
	 * 「神身上有没有这座域」。否则一关开关 buff 就消失，guiyu 那边等于没有域，
	 * 玩家看到的就是「域没了」。
	 *
	 * <p><b>随身域永远是玩家域</b>：跟着神走、神本人就是域主。失去边界（第 9 天）
	 * 也不换成锚实体 —— 玩家域半径有 288 的硬上限，无边界的观感由我们自己的
	 * 压黑 / 吞没雾负责，域本身还是神身上这一座。
	 */
	private static void syncRealDomain(ServerPlayerEntity god, boolean want) {
		if (god == null) {
			offTicks = 0;
			// 神下线：颜色钉在 UUID 上，下一位神上来必须重新写一次
			realColor = false;
			return;
		}
		boolean supported = GuiyuDomainCompat.available();
		if (want) {
			offTicks = 0;
		} else {
			offTicks++;
		}
		if (!want || !supported) {
			// 抖动容忍：短暂失败不动真域，连续 40 tick 才摘
			if (offTicks < OFF_GRACE_TICKS && realDomain) {
				return;
			}
			if (realDomain || isGodDomainEffect(god)) {
				clearRealDomain(god);
				if (realDomain) {
					ExistenceOrNothingness.LOGGER.info(
							"[{}] 神域已从鬼域附属注销（{}；want={} 神在线={} 终局={}）",
							ExistenceOrNothingness.MOD_ID,
							supported ? "已不是神 / 关服" : "未装 guiyu",
							want, god != null, GodRoute.isEnding());
				}
				realDomain = false;
			}
			return;
		}
		// 半径跟面板走：8 层的默认半径是 288，神域最大 256，必须写死
		int radius = DomainState.radius();
		if (realRadius != radius) {
			GuiyuDomainCompat.setPlayerRange(god, radius);
			realRadius = radius;
		}
		GuiyuDomainCompat.setPlayerLevel(god, GuiyuDomainCompat.LEVEL_GOD);
		// 0.9 起可以把玩家域颜色直接钉在服务端：快照里就带 shenyu 颜色号，
		// 客户端不用再每 tick 改缓存。旧版没有这个 API，仍由 DomainRender 兜底。
		// 每 tick 重写一次：guiyu 自己可能在某些时机清掉玩家色，重写比猜它的时机可靠。
		boolean colored = GuiyuDomainCompat.setPlayerColor(god, GuiyuDomainCompat.PALETTE_ID);
		if (colored && !realColor) {
			realColor = true;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 神域随身域已套用 shenyu 调色板（guiyu 颜色号 {}）",
					ExistenceOrNothingness.MOD_ID, GuiyuDomainCompat.paletteIndex());
		}
		// guiyu 默认只画自己的域 / 自己正站在里面的域；神域是给所有人看的，
		// 给神开 outline，别的玩家在域外也能看到这座域壳
		GuiyuDomainCompat.setOutline(god.getUuid(), true);
		ensureRealDomainEffect(god);
		if (!realDomain) {
			realDomain = true;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 神域已注册为真正的鬼域：黑域第 {} 层，半径 {}",
					ExistenceOrNothingness.MOD_ID, GuiyuDomainCompat.LEVEL_GOD, radius);
		}
	}

	/**
	 * 神的鬼槽复苏必须一直是 0。
	 *
	 * <p>guiyu 的 {@code DomainLayerPenalty} 每 20 tick 跑一次：只要玩家的
	 * <b>域层数</b>高于「精神力允许的层数」，就按 {@code 25 << (超层-1)} 往
	 * <b>鬼眼槽 / 主鬼槽</b>写复苏。神域为了对抗强度固定挂第 8 层，这个人的
	 * maxSpirit 是 1250（只够 4 层）—— 于是每秒 +200，几秒就把槽位顶到 1000。
	 *
	 * <p>神域不是鬼域，神也不该被自己的域熬出复苏，所以每 tick 把非 0 的槽压回 0。
	 * 只在神域那份黑域（第 8 层）挂着时扫：没开域的时候一个字节都不动。
	 *
	 * <p>不拦「写入」而是「写回」：guiyu 那个惩罚是按 tick 相位调用的，
	 * 谁先谁后取决于模组加载顺序；每 tick 扫一遍，最多闪一 tick（50ms），
	 * 面板上看不出来。
	 */
	private static void purgeRevival(ServerPlayerEntity god) {
		// 只在神域那份黑域（第 8 层）挂着时扫：没开域的时候一个字节都不动
		if (!isGodDomainEffect(god)) {
			return;
		}
		var api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		for (int slot = 0; slot < 10; slot++) {
			try {
				int revival = api.getGhostSlotRevivalDegree(god, slot);
				if (revival > 0) {
					api.setGhostSlotRevivalDegree(god, slot, 0);
					if (!revivalSwept) {
						revivalSwept = true;
						ExistenceOrNothingness.LOGGER.info(
								"[{}] 神域复苏压制已生效：{} 号槽 {} → 0（guiyu 超层惩罚）",
								ExistenceOrNothingness.MOD_ID, slot, revival);
					}
				}
			} catch (Throwable ignored) {
				// 槽位读不到：跳过
			}
		}
	}

	/**
	 * 保证神身上挂着第 8 层的黑域。
	 *
	 * <p><b>只补不剥</b>：已经挂着、层数够、时间还长，就一个字节都不动。
	 * 以前这里写着「层数不等于 8 就摘掉重挂」，结果每 tick 摘一次挂一次，
	 * 玩家看到的就是 buff 一直在闪、guiyu 的开域动画永远从头开始。
	 */
	private static void ensureRealDomainEffect(ServerPlayerEntity god) {
		// 先 TARGET 再黑域：BlackGhostDomainEffect 挂上的瞬间会检查 TARGET，
		// 没有就补 5 秒夜视。顺序反了神域一开就先亮一下。
		if (!god.hasStatusEffect(com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET)) {
			god.addStatusEffect(new StatusEffectInstance(
					com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET,
					Integer.MAX_VALUE, GuiyuDomainCompat.LEVEL_GOD - 1,
					false, false, false));
		}
		StatusEffectInstance black = god.getStatusEffect(
				com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN);
		if (black == null) {
			god.addStatusEffect(new StatusEffectInstance(
					com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN,
					Integer.MAX_VALUE, GuiyuDomainCompat.LEVEL_GOD - 1,
					false, false, false));
			return;
		}
		// 层数够了就别动；只有真的低了 / 快过期了，才在原效果上补一次
		if (black.getAmplifier() >= GuiyuDomainCompat.LEVEL_GOD - 1 && black.getDuration() > 200) {
			return;
		}
		// 只补不剥：addStatusEffect 会在原实例上直接升级等级 / 延长时长；先 remove 再 add 会让
		// guiyu 把这座域当成收域重开（开域动画归零、域短暂消失）。
		god.addStatusEffect(new StatusEffectInstance(
				com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN,
				Integer.MAX_VALUE, GuiyuDomainCompat.LEVEL_GOD - 1,
				false, false, false));
	}

	/** 这个玩家身上挂的是不是神域那一份黑域（第 8 层）。 */
	private static boolean isGodDomainEffect(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		StatusEffectInstance effect = player.getStatusEffect(
				com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN);
		return effect != null && effect.getAmplifier() >= GuiyuDomainCompat.LEVEL_GOD - 1;
	}

	private static void clearRealDomain(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		try {
			player.removeStatusEffect(com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN);
			player.removeStatusEffect(com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET);
		} catch (Throwable ignored) {
			// 效果不存在时 removeStatusEffect 本身就是 no-op
		}
		GuiyuDomainCompat.clearPlayerLevel(player);
		GuiyuDomainCompat.setPlayerRange(player, 0);
		GuiyuDomainCompat.setOutline(player.getUuid(), false);
		// 颜色是服务端钉住的（0.9+）：退位 / 关域时必须清，否则下次开普通黑域还是金色
		GuiyuDomainCompat.clearPlayerColor(player);
		realColor = false;
		realRadius = -1;
	}

	/**
	 * 能合法挂上 {@code BLACK_GHOST_DOMAIN}（本体黑域）的鬼：smfs {@code GhostDomainManager}
	 * 里 {@code addStatusEffect(BLACK_GHOST_DOMAIN)} 的五只（鬼差 / 方块鬼 / 食鬼 / 巧门鬼 / 村民鬼）。
	 */
	private static final List<String> BLACK_DOMAIN_GHOSTS = List.of(
			"ghost_officer", "block_ghost", "food_ghost", "qiaomen_ghost", "villager_ghost");

	/**
	 * 玩家自己有没有「能合法产生黑域」的鬼（或正化相成这样的鬼）。
	 *
	 * <p>1.20.76：鬼相化相成任意黑域鬼（鬼差、方块鬼、食鬼、巧门鬼、村民鬼）按 K 开域时，本体
	 * {@code enableXxxGhostDomain} 挂的同样是 {@code BLACK_GHOST_DOMAIN}，放大器 = 等级 - 1；
	 * 化相等级 10 → 放大器 9，与神域第 8 层（放大器 7）一样满足 {@link #isGodDomainEffect}
	 * 的判据，结果会被 {@link #purgeRealDomain} 当成「残留神域」每 tick 清掉
	 * （日志「已清理 xx 身上残留的神域」）—— 化相后按 K 永远开不出目标鬼的鬼域。
	 * 所以清残域之前先排除「玩家自己有黑域来源」：化相目标是黑域鬼，或真实驾驭着其中任意一只
	 * （真实驾驭 8 级以上同样会被 {@link #isGodDomainEffect} 命中，一并豁免）。
	 */
	private static boolean hasOwnBlackDomainSource(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		try {
			String xiangType = he.skill.GuiXiangState.activeType(player);
			if (xiangType != null && BLACK_DOMAIN_GHOSTS.contains(xiangType)) {
				return true;
			}
			for (String type : BLACK_DOMAIN_GHOSTS) {
				if (he.skill.GuiXiangState.hasTamed(player, type)) {
					return true;
				}
			}
			return false;
		} catch (Throwable ignored) {
			return false;
		}
	}

	private static void purgeRealDomain(MinecraftServer server) {
		if (server == null) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			if (isGodDomainEffect(player) && GuiyuDomainCompat.addonLevel(player) == 0
					&& !hasOwnBlackDomainSource(player)) {
				clearRealDomain(player);
				ExistenceOrNothingness.LOGGER.info("[{}] 已清理 {} 身上残留的神域",
						ExistenceOrNothingness.MOD_ID, player.getName().getString());
			}
		}
		realDomain = false;
		realColor = false;
		realRadius = -1;
	}

	// ------------------------------------------------------------------
	// 几何
	// ------------------------------------------------------------------

	/**
	 * 这一 tick 神域的中心。
	 *
	 * <p>随身域要神在线才有；<b>钉在信标上的域是永久的</b>，神下线也还在 ——
	 * 所以这里允许 {@code god == null}，只返回信标域。
	 *
	 * <p>注意：<b>强度为 0 时也返回几何</b>，客户端要靠它把残余的域收干净。
	 */
	public static List<DomainCenter> centers(MinecraftServer server) {
		List<DomainCenter> list = new ArrayList<>();
		if (server == null || GodStore.stage() != GodStore.STAGE_GOD || GodRoute.isEnding()) {
			return list;
		}
		int radius = DomainState.radius();
		ServerPlayerEntity god = GodRoute.godPlayer(server);
		// 随身域才看总开关；信标域是钉死的，神关掉神域也照样在
		if (god != null && DomainState.enabled() && god.getWorld() instanceof ServerWorld world) {
			String godDim = world.getRegistryKey().getValue().toString();
			list.add(DomainCenter.follow(godDim, god.getX(), god.getY(), god.getZ(), radius));
		}

		// 钉住的信标域：在哪座维度就在哪座维度，不跟着神走
		int pinned = 0;
		for (String key : GodStore.pinned()) {
			if (pinned >= MAX_PINNED) {
				break;
			}
			BlockPos pos = GodBeacon.parsePos(key);
			String dim = GodBeacon.parseDim(key);
			if (pos == null || dim.isEmpty()) {
				continue;
			}
			ServerWorld pinWorld = worldOf(server, dim);
			if (pinWorld == null || !isStillBeacon(pinWorld, pos)) {
				continue;
			}
			list.add(new DomainCenter(dim, pos.getX() + 0.5, pos.getY() + 0.5,
					pos.getZ() + 0.5,
					GodStore.pinnedRadius(key, DomainState.beaconRadius()), true));
			pinned++;
		}
		return list;
	}

	/**
	 * 现在应该以「锚实体」形式存在的那些真域中心。
	 *
	 * <p><b>只有信标域</b>：钉死在坐标上的那几座，guiyu 没有对应的玩家域 API，
	 * 所以用锚实体把它们变成「真鬼域」。
	 *
	 * <p>随身域（包括失去边界之后）<b>永远不在这里</b> —— 它挂在神身上，
	 * 神本人就是域主，绝不会换成实体。
	 */
	public static List<DomainCenter> realDomains(MinecraftServer server) {
		List<DomainCenter> list = new ArrayList<>();
		if (server == null || GodStore.stage() != GodStore.STAGE_GOD || GodRoute.isEnding()) {
			return list;
		}
		for (DomainCenter center : centers(server)) {
			if (center.pinned()) {
				list.add(center);
			}
		}
		return list;
	}

	/**
	 * 信标还在不在。
	 *
	 * <p>只查<b>已加载</b>的区块：{@code world.getBlockState} 会顺手把没加载的区块
	 * 同步加载出来，而 {@link #centers} 是每 5 tick 调一次的 —— 只要神在别处钉过信标，
	 * 这就等于每 5 tick 去把那个区块生成一遍，能把服务端拖死。
	 * 区块没加载时先当作「还在」，等有人过去再做判断。
	 */
	private static boolean isStillBeacon(ServerWorld world, BlockPos pos) {
		try {
			var chunk = world.getChunkManager().getWorldChunk(pos.getX() >> 4, pos.getZ() >> 4, false);
			if (chunk == null) {
				return true;
			}
			return chunk.getBlockState(pos).getBlock() instanceof BeaconBlock;
		} catch (Throwable t) {
			return true;
		}
	}

	/** 某个点是不是在神域里（给别的系统问一句用）。 */
	public static boolean inDomain(World world, Vec3d pos) {
		if (world == null || pos == null || !DomainState.open()) {
			return false;
		}
		String dim = world.getRegistryKey().getValue().toString();
		// 全维度：所有维度都算神域（未加载区块仍无法遍历实体，但位置判定不再只看神所在世界）
		if (DomainState.enabled() && DomainState.fullDimension()
				&& GodStore.stage() == GodStore.STAGE_GOD && !GodRoute.isEnding()) {
			return true;
		}
		for (DomainCenter center : centers(world.getServer())) {
			if (center.sameDimension(dim) && center.contains(pos.x, pos.y, pos.z)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 神域白名单庇护：玩家在白名单里、且正处在展开中的神域内时返回 true。
	 *
	 * <p>给无视 / 无闻的失明 / 失聪来源共用：驾驭物的被动 / 鬼域技能、
	 * 野生 / 继承鬼实体的感官光环，以及别的玩家的无视 / 无闻鬼域技能，
	 * 遇到受庇护的白名单玩家一律不生效。
	 */
	public static boolean isSanctuaryPlayer(PlayerEntity player) {
		if (player == null || !DomainState.open()) {
			return false;
		}
		if (!GodStore.playerAllowed(player.getUuid())) {
			return false;
		}
		return inDomain(player.getWorld(), player.getPos());
	}

	/**
	 * 神域当前是否正持续给该实体供应第 {@code toggleIndex} 项五无（0 失明 / 1 失聪 / 2 断念）。
	 *
	 * <p>给 {@code WushiSkillController} / {@code WuwenSkillController} 用：它们在玩家没驾驭
	 * 对应鬼时每秒会清掉该效果，若不跳过，神域的满级失明/失聪会被每秒清一次再补一次。
	 * 白名单玩家、神自己、杨戬豁免、回放体、未开域 / 神不在线时都返回 false。
	 */
	public static boolean suppliesDebuff(LivingEntity living, int toggleIndex) {
		if (living == null || !living.isAlive() || !DomainState.open()
				|| !GodStore.toggleOn(toggleIndex) || GodRoute.isEnding()) {
			return false;
		}
		MinecraftServer server = living.getWorld() == null ? null : living.getWorld().getServer();
		ServerPlayerEntity god = GodRoute.godPlayer(server);
		if (god == null || god == living) {
			return false;
		}
		if (he.compat.YangJianGuard.isProtected(living) || he.entity.EchoEntity.isMemoryReplay(living)) {
			return false;
		}
		if (living instanceof ServerPlayerEntity player && GodStore.playerAllowed(player.getUuid())) {
			return false;
		}
		return inDomain(living.getWorld(), living.getPos());
	}

	// ------------------------------------------------------------------
	// 五无
	// ------------------------------------------------------------------

	private static void applyPassives(MinecraftServer server, ServerPlayerEntity god) {
		// 「全维度」不是只覆盖神脚下这一层：所有已加载世界都扫一遍。
		// 未加载区块没法凭空遍历，但已加载的每个维度都会吃到五无 / 压制。
		if (DomainState.enabled() && DomainState.fullDimension()
				&& !GodRoute.isEnding() && god != null) {
			for (ServerWorld world : server.getWorlds()) {
				for (Entity entity : world.iterateEntities()) {
					if (entity instanceof LivingEntity) {
						applyOne(entity, god);
					}
				}
			}
			return;
		}
		List<DomainCenter> centers = centers(server);
		if (centers.isEmpty()) {
			return;
		}
		for (DomainCenter center : centers) {
			ServerWorld world = worldOf(server, center.dim());
			if (world == null) {
				continue;
			}
			int r = center.radius();
			Box box = new Box(center.x() - r, center.y() - r, center.z() - r,
					center.x() + r, center.y() + r, center.z() + r);
			for (LivingEntity entity : world.getEntitiesByClass(LivingEntity.class, box,
					e -> e.isAlive() && !he.entity.EchoEntity.isMemoryReplay(e))) {
				if (center.contains(entity.getX(), entity.getY(), entity.getZ())) {
					applyOne(entity, god);
				}
			}
		}
	}

	/** 在线玩家每 tick 兜底检查：进域 / 效果被清掉时下一 tick 立刻补上，不等 10 tick 全量扫描。 */
	private static void ensurePlayers(MinecraftServer server, ServerPlayerEntity god) {
		if (server == null || god == null) {
			return;
		}
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			if (player == god) {
				continue;
			}
			if (GodStore.playerAllowed(player.getUuid())) {
				// 白名单玩家在域内不受无视/无闻任何来源的失明/失聪影响（驾驭物被动、鬼域技能、
				// 野生/继承鬼实体光环都已在源头跳过）；这里顺手把此前残留的感官负面清干净，
				// 虚无异类的固定 8 级听力体质保留，只把被顶高的等级压回 8 级。
				if (inDomain(player.getWorld(), player.getPos())) {
					sanitizeWhitelistedSensory(player);
				}
				continue;
			}
			if (!inDomain(player.getWorld(), player.getPos())) {
				continue;
			}
			applyOne(player, god);
		}
	}

	/**
	 * 玩家刚被加入神域白名单时，立刻摘掉神域此前施加的三类负面效果。
	 *
	 * <p>白名单玩家在域内受庇护，无视/无闻的驾驭物被动、野生/继承鬼实体光环和别的玩家
	 * 鬼域技能都不会再挂回来；虚无异类自身的固定 8 级听力体质保留。
	 */
	public static void clearWhitelistedDebuffs(ServerPlayerEntity player) {
		if (player == null || !GodStore.playerAllowed(player.getUuid())) {
			return;
		}
		sanitizeWhitelistedSensory(player);
		if (player.hasStatusEffect(ModEffects.WUNIAN_THOUGHT_SEVERED)) {
			player.removeStatusEffect(ModEffects.WUNIAN_THOUGHT_SEVERED);
		}
	}

	/**
	 * 清理白名单玩家身上的失明 / 失聪残留。
	 *
	 * <p>非异类：两种感官负面整条清掉；虚无异类：视力本来就是黑白视觉（不保留失明效果），
	 * 但听力固定 8 级是体质，只把 9~10 级压回 8 级，不能整条清空。
	 */
	private static void sanitizeWhitelistedSensory(ServerPlayerEntity player) {
		// 委托统一来源账本：清掉全部失明 / 失聪来源；虚无异类仍由账本保留固定 8 级听力体质
		he.skill.SenseState.sanitizeForSanctuary(player);
	}

	/**
	 * 神域五无对玩家只登记神域自己的来源键，不再直接覆盖 WUSHI/WUWEN 效果；
	 * 与驾驭物被动、鬼域技能、野生鬼、异类体质按最高等级仲裁。
	 */
	private static void applyGodSensorySource(ServerPlayerEntity player) {
		if (GodStore.toggleOn(0)) {
			he.skill.SenseState.applyVisionSource(
					player, he.skill.SenseState.SOURCE_WUSHI_GOD, 10, false);
		}
		if (GodStore.toggleOn(1)) {
			he.skill.SenseState.applyHearingSource(
					player, he.skill.SenseState.SOURCE_WUWEN_GOD, 10, false);
		}
	}

	private static void applyOne(Entity entity, ServerPlayerEntity god) {
		if (entity == god) {
			return;
		}
		// 杨戬豁免：神域五无、棺材钉压制、失明/失聪/断念全部跳过。
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return;
		}
		// 记忆回放体不进神域五无：不压制、不挂失明/失聪/断念（全维度 iterateEntities 路径也走这里）
		if (he.entity.EchoEntity.isMemoryReplay(entity)) {
			return;
		}
		// 进域的厉鬼一律压到棺材钉级（神自己的鬼按类型跳过）
		DomainSuppression.suppress(god, entity);
		if (!(entity instanceof LivingEntity living) || !living.isAlive()) {
			return;
		}
		// 神域白名单玩家：失明 / 失聪 / 断念全部跳过（以前只跳过了额外的断念块，
		// 导致白名单玩家仍被五无负面效果罩住）。
		if (entity instanceof ServerPlayerEntity player && GodStore.playerAllowed(player.getUuid())) {
			return;
		}
		// 神自己驾驭的鬼：与上面的棺材钉压制复用同一归属判定，五无三效果一并豁免
		// （1.19.73 前神自己的鬼进域仍会被挂十级失明/失聪/断念）。
		// 只对鬼实体做 tameable API 查询，避免给玩家/动物多一次归属判定；
		// 非神的鬼、玩家与其他生物的判定结果与 1.19.73 完全一致。
		boolean godsGhost = (entity instanceof GhostEntity || entity instanceof GhostMasterEntity)
				&& DomainSuppression.isGodsGhost(god, entity);
		if (living instanceof ServerPlayerEntity player) {
			// 玩家五无走来源账本；非白名单在域内的玩家仍吃神域五无（白名单与神自己已在上方跳过）
			applyGodSensorySource(player);
		} else {
			if (!godsGhost && GodStore.toggleOn(0)) {
				ensureDomainEffect(living, ModEffects.WUSHI_BLINDNESS, 9);
			}
			if (!godsGhost && GodStore.toggleOn(1)) {
				ensureDomainEffect(living, ModEffects.WUWEN_DEAFNESS, 9);
			}
		}
		if (!godsGhost && GodStore.toggleOn(2)) {
			ensureDomainEffect(living, ModEffects.WUNIAN_THOUGHT_SEVERED, 0);
		}
		// 非白名单玩家：在神域里开不了鬼域、用不了鬼技能（我们自己的封印效果）
		if (living instanceof ServerPlayerEntity) {
			ensureDomainEffect(living, ModEffects.WUNIAN_THOUGHT_SEVERED, 0);
		}
	}

	/**
	 * 只补不剥地维持五无效果：每次给 10 秒（200 tick），剩余 ≤5 秒（100 tick）时补满，
	 * 已不存在时立即补；<b>绝不先 remove 再 add</b>（那会产生空档期，客户端也会看到效果闪断）。
	 *
	 * <p>原版 {@code addStatusEffect} 对同类型效果会原地升级 / 延长：同级且更长时长直接
	 * 延长，更高等级直接替换；这里仅在已有更高等级（别的来源）时不降级。
	 */
	private static void ensureDomainEffect(LivingEntity living, StatusEffect effect, int amplifier) {
		StatusEffectInstance current = living.getStatusEffect(effect);
		if (current != null) {
			if (current.getAmplifier() > amplifier) {
				return;
			}
			if (current.getAmplifier() == amplifier && current.getDuration() > PASSIVE_REFRESH_BELOW) {
				return;
			}
		}
		living.addStatusEffect(new StatusEffectInstance(
				effect, PASSIVE_DURATION, amplifier, false, false, false));
	}

	private static ServerWorld worldOf(MinecraftServer server, String dim) {
		for (ServerWorld world : server.getWorlds()) {
			if (world.getRegistryKey().getValue().toString().equals(dim)) {
				return world;
			}
		}
		return null;
	}
}
