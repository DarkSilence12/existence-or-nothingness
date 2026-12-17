package he.skill;

import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellEnergy;
import he.player.SelfCarrier;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.class_1799;
import net.minecraft.class_1937;
import net.minecraft.class_2338;
import net.minecraft.class_2561;
import net.minecraft.class_2680;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_5321;
import net.minecraft.class_7924;

/**
 * 无我之境 —— 虚无异类「完全丢失自我」之后去的地方。
 *
 * <h2>流程（第一版）</h2>
 * <ol>
 *   <li>异类自我值归零：铃掉在原地，异类被送进 {@code existence_or_nothingness:wuwo_realm}；</li>
 *   <li>持铃的人能在死档点看见一个虚影（回声实体）；</li>
 *   <li>用「铃 + 写着异类名字的照片」对准虚影 → 开门，5 分钟窗口；</li>
 *   <li>双方互相奔赴，8 格内汇合后由活人带出去。</li>
 * </ol>
 *
 * <p>这一版先落地「进维度 + 铃掉落」，唤回流程见 {@link WuwoRealmRescue}。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoRealm {

	/** 无我之境的维度 key。 */
	public static final class_5321<class_1937> REALM = class_5321.method_29179(
			class_7924.field_41223, new class_2960(ExistenceOrNothingness.MOD_ID, "wuwo_realm"));

	/** 出生点：站在 y=64 的屏障平台上。 */
	public static final double SPAWN_X = 0.5;
	public static final double SPAWN_Y = 65.0;
	public static final double SPAWN_Z = 0.5;

	/** 站立高度的整数形式（铺墙 / 铺门用）。 */
	public static final int SPAWN_Y_I = 65;

	/** 平台高度（屏障方块）。 */
	public static final int PLATFORM_Y = 64;

	/**
	 * 出生台半径（格）。
	 *
	 * <p>以前是 2（5×5 的屏障台），神胎战里被击退两下就掉进虚空，所以放大。
	 */
	public static final int ARENA_RADIUS = 16;

	/**
	 * 台面 / 桥面用的方块：可见、自带光。
	 *
	 * <p>这个维度 {@code ambient_light = 0}、没有天光，铺屏障就是一片纯黑，玩家根本看不见路。
	 * 现在按 4 格网格嵌海晶灯（光照 15），其余用平滑石英。
	 */
	private static class_2680 floorAt(int x, int z) {
		boolean lantern = Math.floorMod(x, 4) == 0 && Math.floorMod(z, 4) == 0;
		return (lantern ? net.minecraft.class_2246.field_10174
				: net.minecraft.class_2246.field_9978).method_9564();
	}

	/** 唤回时两人相隔的距离（格）。 */
	public static final int RESCUE_DISTANCE = 1024;

	/** 桥面半宽：dz ∈ [-2, 2]。 */
	public static final int BRIDGE_HALF = 2;

	/** 铃门所在的 x。 */
	public static final int GATE_X = 512;

	/** 铃门开启时长（tick）。 */
	public static final int GATE_OPEN_TICKS = 300;

	/**
	 * 断口：{起始 x, 末 x}，都是无地板段，需要冲刺跳过去。
	 *
	 * <p>宽度取 2 格：从边缘起跳要跨 3 格水平距离，冲刺跳能过、走跳过不去。
	 * 3 格宽就要跨 4 格，很多人会连跳几次都过不了，救援窗口撑不住。
	 */
	private static final int[][] GAPS = {
			{160, 161},
			{480, 481},
			{800, 801}
	};

	/** 错位墙：{x, 缺口 dz}，缺口宽 2、高 2，都留在桥面范围内。 */
	private static final int[][] WALLS = {
			{320, -2},
			{640, 0},
			{896, -1}
	};

	/** 残影的 x 坐标（六只）。 */
	private static final double[] ECHO_X = {240.5, 400.5, 560.5, 720.5, 880.5, 980.5};

	/** 检查点：掉下去回到身后最近的一个。 */
	private static final int[] CHECKPOINTS = {
			0, 64, 128, 192, 256, 320, 384, 448, 512, 576, 640, 704, 768, 832, 896, 960, 1024
	};

	/** 迷雾段：{起 x, 止 x}，特意避开错位墙，免得摸黑找 2 格缝。 */
	private static final int[][] MIST = {
			{560, 620},
			{840, 880}
	};

	/** 已经丢失的玩家：uuid -> 记录。 */
	private static final Map<UUID, Lost> LOST = new HashMap<>();

	/** 允许「离开无我之境」一次的白名单（救援 / 管理员 restore 用）。 */
	private static final java.util.Set<UUID> ESCAPE_ALLOWED = new java.util.HashSet<>();

	/** 本进程里已经铺好唤回桥的维度（重启即作废，靠近端抽查重新确认）。 */
	private static final java.util.Set<class_5321<class_1937>> BRIDGE_BUILT = new java.util.HashSet<>();

	private WuwoRealm() {
	}

	/** 异类完全丢失自我。 */
	public static void loseAnomaly(class_3222 player) {
		if (confine(player, false)) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.realm_enter"), false);
		}
	}

	/**
	 * 把玩家流放进无我之境：铃掉在原地、死档点留一个虚影、记录坐标。
	 *
	 * <p>普通人「永久死档」也走这里：不再切旁观、不锁 UI，
	 * 只是把人关进另一个维度并锁住模式切换，等别人用铃 + 照片带回去。
	 *
	 * @param markDead 是否标记永久死档（普通人 true，异类 false）
	 * @return 是否是第一次流放
	 */
	public static boolean confine(class_3222 player, boolean markDead) {
		if (player == null) {
			return false;
		}
		// 神格免疫 · 五无归一：无我之境关不住神
		if (!markDead && he.god.GodImmunity.active(player)) {
			he.skill.WuwoSelf.set(player, he.skill.WuwoSelf.MAX);
			return false;
		}
		if (markDead && player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoDead(true);
		}
		if (LOST.containsKey(player.method_5667())) {
			// 已经流放过：只保证人还在维度里（重登 / 换维度兜底）
			ensureInRealm(player);
			return false;
		}
		class_3218 overworld = player.method_5682() == null ? null
				: player.method_5682().method_30002();
		class_2338 spot = player.method_24515();
		class_5321<class_1937> fromKey = player.method_37908().method_27983();
		boolean fromRealm = fromKey.equals(REALM);

		// 铃掉在原地（先把铃从背包里取出来）
		if (!fromRealm) {
			class_1799 bell = BellActions.takeBell(player);
			if (!bell.method_7960() && player.method_37908() instanceof class_3218 world) {
				net.minecraft.class_1542 drop = new net.minecraft.class_1542(
						world, player.method_23317(), player.method_23323(0.5), player.method_23321(), bell);
				drop.method_35190();
				world.method_8649(drop);
			}
		}
		LOST.put(player.method_5667(), new Lost(player.method_5477().getString(), fromKey,
				spot.method_10263(), spot.method_10264(), spot.method_10260()));
		if (!fromRealm) {
			spawnEcho(player, spot);
		}
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoSelf(0);
			carrier.eon$setWuwoLostSpot(fromKey.method_29177().toString(),
					spot.method_10263(), spot.method_10264(), spot.method_10260());
		}
		// 流放期间锁定生存：创造能敲屏障 / 飞行，不能让他待在里面
		WuwoCollapse.forceSurvival(player);
		ensureInRealm(player);
		if (overworld != null && !fromRealm) {
			overworld.method_8396(null, spot, class_3417.field_38830,
					class_3419.field_15248, 1.0f, 0.3f);
		}
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.confine"), false);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 被流放进无我之境（死档点 {} {} {}，标记死档={}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				spot.method_10263(), spot.method_10264(), spot.method_10260(), markDead);
		return true;
	}

	/** 把人送回维度出生点（不在维度里才传送），并在脚下铺一层屏障。 */
	private static void ensureInRealm(class_3222 player) {
		class_3218 realm = player.method_5682() == null ? null : player.method_5682().method_3847(REALM);
		if (realm == null) {
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.realm_missing"), false);
			return;
		}
		if (player.method_37908() == realm) {
			return;
		}
		buildPlatform(realm);
		player.method_14251(realm, SPAWN_X, SPAWN_Y, SPAWN_Z, 0f, 0f);
		realm.method_43128(null, SPAWN_X, SPAWN_Y, SPAWN_Z,
				class_3417.field_38070, class_3419.field_15256, 1.0f, 0.4f);
	}

	/**
	 * 在出生点铺 {@link #ARENA_RADIUS} 格半径的圆台（不依赖维度生成器的地板）。
	 *
	 * <p>地面用可见的亮方块铺，边沿一圈两格高的屏障挡击退（+X 方向留唤回桥的口子）。
	 */
	public static void buildPlatform(class_3218 realm) {
		// contain() 是<b>每 tick</b> 调的：只要流放中的人一旦在外面，就会走这里。
		// 以前每次都无条件重铺 1000+ 格（还会把没加载的区块一起拉起来），
		// 先抽查几个点，已经铺好就直接返回。
		if (platformIntact(realm)) {
			return;
		}
		try {
			class_2338.class_2339 pos = new class_2338.class_2339();
			int r = ARENA_RADIUS;
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					if (dx * dx + dz * dz > r * r) {
						continue;
					}
					pos.method_10103(dx, PLATFORM_Y, dz);
					realm.method_8652(pos, floorAt(dx, dz), 2);
					// 垫一层石头，边上看过去才不是一张纸
					pos.method_10103(dx, PLATFORM_Y - 1, dz);
					realm.method_8652(pos,
							net.minecraft.class_2246.field_10360.method_9564(), 2);
				}
			}
			// 边沿：半径 r 到 r+1 之间那一圈，两格高屏障，挡击退
			for (int dx = -r - 1; dx <= r + 1; dx++) {
				for (int dz = -r - 1; dz <= r + 1; dz++) {
					int d2 = dx * dx + dz * dz;
					if (d2 <= r * r || d2 > (r + 1) * (r + 1)) {
						continue;
					}
					if (dx > 0 && Math.abs(dz) <= BRIDGE_HALF + 1) {
						continue;   // 唤回桥出口
					}
					for (int y = SPAWN_Y_I; y <= SPAWN_Y_I + 1; y++) {
						pos.method_10103(dx, y, dz);
						if (!realm.method_8320(pos).method_27852(net.minecraft.class_2246.field_10499)) {
							realm.method_8652(pos,
									net.minecraft.class_2246.field_10499.method_9564(), 2);
						}
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 铺设无我之境平台失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/**
	 * 平台是否已经铺好：抽查 9 个点就够（别为了省事整片读一遍）。
	 */
	private static boolean platformIntact(class_3218 realm) {
		int r = ARENA_RADIUS;
		int[] samples = {0, r / 2, -r / 2};
		class_2338.class_2339 pos = new class_2338.class_2339();
		for (int dx : samples) {
			for (int dz : samples) {
				// 没加载就先当没铺：读一次未加载区块会把它同步生成出来
				if (!realm.method_8393(dx >> 4, dz >> 4)) {
					return false;
				}
				pos.method_10103(dx, PLATFORM_Y, dz);
				if (!realm.method_8320(pos).method_27852(floorAt(dx, dz).method_26204())) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * 唤醒时铺一条 {@link #RESCUE_DISTANCE} 格长的「捞人路」。
	 *
	 * <p>不是一条空桥——路上有三类阻拦：
	 * <ol>
	 *   <li><b>断口</b>（{@link #GAPS}）：3 格宽的无地板段，得跳过去，掉下去回身后检查点；</li>
	 *   <li><b>错位墙</b>（{@link #WALLS}）：横跨桥面 7 格宽的屏障墙，只留 2×2 的缝，
	 *       左 / 中 / 右交替，得找缝钻；</li>
	 *   <li><b>铃门</b>（{@link #GATE_X}）：横死的屏障门，救援者带铃靠近才开，
	 *       开 15 秒，没铃不开；异类自己走过去不受拦。</li>
	 * </ol>
	 *
	 * <p>一次性铺 5000 多块；用 flag=2 不触发邻块更新，避免卡顿。
	 */
	public static void buildRescuePath(class_3218 realm) {
		try {
			long started = net.minecraft.class_156.method_658();
			// 已经铺好就不再重铺：这一趟是 5000+ 格、横跨 64 个区块的同步写入，
			// 每次救人都重来一遍就是一次几秒的卡顿 + 一大片区块生成。
			if (!bridgeBuilt(realm)) {
				class_2338.class_2339 pos = new class_2338.class_2339();
				// 0) 先挖掉断口：老存档可能已经被旧版「整条实心桥」铺满了
				for (int[] gap : GAPS) {
					for (int x = gap[0]; x <= gap[1]; x++) {
						for (int dz = -BRIDGE_HALF; dz <= BRIDGE_HALF; dz++) {
							pos.method_10103(x, PLATFORM_Y, dz);
							if (!realm.method_8320(pos).method_26215()) {
								realm.method_8652(pos,
										net.minecraft.class_2246.field_10124.method_9564(), 2);
							}
						}
					}
				}
				// 1) 桥面：跳过所有断口。用和出生台一样的亮方块，不然走过去是一条看不见的路
				for (int x = 0; x <= RESCUE_DISTANCE; x++) {
					if (inGap(x)) {
						continue;
					}
					for (int dz = -BRIDGE_HALF; dz <= BRIDGE_HALF; dz++) {
						pos.method_10103(x, PLATFORM_Y, dz);
						realm.method_8652(pos, floorAt(x, dz), 2);
					}
				}
				// 2) 错位墙
				for (int[] wall : WALLS) {
					buildWall(realm, wall[0], wall[1]);
				}
				long cost = net.minecraft.class_156.method_658() - started;
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 铺设无我之境唤回桥：{} 格 / {} 区块，耗时 {} ms",
						ExistenceOrNothingness.MOD_ID, RESCUE_DISTANCE,
						RESCUE_DISTANCE / 16 + 1, cost);
			}
			// 3) 铃门：先关门
			closeGate(realm);
			// 4) 六只残影
			spawnRescueEchoes(realm);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 铺设无我之境唤回桥失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/**
	 * 唤回桥是否已经铺好。
	 *
	 * <p>只抽查<b>出生台附近</b>已经加载的那几段：桥是我们自己一次性铺的，
	 * 近端在就说明整条在。绝不为了验证去读远处的区块 ——
	 * 那等于用「查一遍」把 11 个冷区块同步生成出来。
	 *
	 * <p>本进程里铺过一次就记进 {@link #BRIDGE_BUILT}，之后直接跳过。
	 */
	private static boolean bridgeBuilt(class_3218 realm) {
		if (BRIDGE_BUILT.contains(realm.method_27983())) {
			return true;
		}
		if (!bridgeIntact(realm)) {
			return false;
		}
		BRIDGE_BUILT.add(realm.method_27983());
		return true;
	}

	private static boolean bridgeIntact(class_3218 realm) {
		class_2338.class_2339 pos = new class_2338.class_2339();
		boolean checked = false;
		for (int x = 8; x <= 40; x += 16) {
			if (inGap(x) || !realm.method_8393(x >> 4, 0)) {
				continue;
			}
			checked = true;
			pos.method_10103(x, PLATFORM_Y, 0);
			if (!realm.method_8320(pos).method_27852(floorAt(x, 0).method_26204())) {
				return false;
			}
		}
		// 近端一段都没加载（理论上前一步已经有玩家进来了）：当没铺，让它铺
		return checked;
	}

	/** 旧名字保留，兼容已有调用。 */
	public static void buildBridge(class_3218 realm) {
		buildRescuePath(realm);
	}

	private static boolean inGap(int x) {
		for (int[] gap : GAPS) {
			if (x >= gap[0] && x <= gap[1]) {
				return true;
			}
		}
		return false;
	}

	/** 一面横跨 7 格、高 4 格的屏障墙，留 2×2 的缝。 */
	private static void buildWall(class_3218 realm, int x, int gapZ) {
		for (int dz = -3; dz <= 3; dz++) {
			boolean hole = dz == gapZ || dz == gapZ + 1;
			for (int y = SPAWN_Y_I; y <= SPAWN_Y_I + 3; y++) {
				if (hole && y <= SPAWN_Y_I + 1) {
					continue;
				}
				class_2338 pos = new class_2338(x, y, dz);
				realm.method_8652(pos, net.minecraft.class_2246.field_10499.method_9564(), 2);
			}
		}
	}

	/** 开铃门：把中间 3 格宽、4 格高的屏障清掉。 */
	public static void openGate(class_3218 realm) {
		try {
			for (int dz = -1; dz <= 1; dz++) {
				for (int y = SPAWN_Y_I; y <= SPAWN_Y_I + 3; y++) {
					class_2338 pos = new class_2338(GATE_X, y, dz);
					if (realm.method_8320(pos).method_27852(net.minecraft.class_2246.field_10499)) {
						realm.method_8652(pos, net.minecraft.class_2246.field_10124.method_9564(), 2);
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 打开无我之境铃门失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 关铃门：把中间补回屏障，门框一直保留。 */
	public static void closeGate(class_3218 realm) {
		try {
			for (int dz = -3; dz <= 3; dz++) {
				for (int y = SPAWN_Y_I; y <= SPAWN_Y_I + 3; y++) {
					class_2338 pos = new class_2338(GATE_X, y, dz);
					realm.method_8652(pos, net.minecraft.class_2246.field_10499.method_9564(), 2);
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 关闭无我之境铃门失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 这个坐标是不是在铃门中间（判断要不要开门）。 */
	public static boolean nearGate(double x, double z) {
		return Math.abs(x - GATE_X) <= 4.0 && Math.abs(z) <= 3.0;
	}

	/** 这一段是不是迷雾段。 */
	public static boolean inMist(double x) {
		for (int[] seg : MIST) {
			if (x >= seg[0] && x <= seg[1]) {
				return true;
			}
		}
		return false;
	}

	/** 掉下去以后回到身后最近的检查点。 */
	public static double nearestCheckpoint(double x) {
		double best = SPAWN_X;
		for (int c : CHECKPOINTS) {
			if (c <= x + 0.5) {
				best = c + 0.5;
			}
		}
		return best;
	}

	/** 清掉旧残影，再按 {@link #ECHO_X} 生成六只。 */
	public static void spawnRescueEchoes(class_3218 realm) {
		try {
			net.minecraft.class_238 box = new net.minecraft.class_238(
					-8, 0, -8, RESCUE_DISTANCE + 8, 200, 8);
			for (he.entity.WuwoEchoEntity old : realm.method_8390(
					he.entity.WuwoEchoEntity.class, box, e -> true)) {
				old.method_31472();
			}
			for (int i = 0; i < ECHO_X.length; i++) {
				he.entity.WuwoEchoEntity echo = he.registry.ModEntities.WUWO_ECHO.method_5883(realm);
				if (echo == null) {
					continue;
				}
				double z = (i % 3 == 0) ? -2.0 : (i % 3 == 1) ? 0.0 : 2.0;
				echo.method_5808(ECHO_X[i], SPAWN_Y, z + 0.5, 0f, 0f);
				echo.method_5665(class_2561.method_43471(
						"entity." + ExistenceOrNothingness.MOD_ID + ".wuwo_echo"));
				echo.method_5880(true);
				echo.method_6033(echo.method_6063());
				// 本体构造里只给 80% 灵异强度，这里补满（真正的「血条」是灵异强度）
				echo.setSpiritualStrength(echo.getMaxSpiritualStrength());
				realm.method_8649(echo);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 生成无我之境残影失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/**
	 * 每秒兜底：在无我之境里掉下去 / 掉血 / 饿，都直接拉回安全状态。
	 *
	 * <p>实测被别的模组的跨维度同步挪到旧坐标（y=-60）时会一路掉进虚空，
	 * 然后本体的鬼域幻觉复活会在自定义维度里崩服，所以这一层必须硬兜。
	 */
	public static void ensureSafe(class_3222 player) {
		if (player == null || !(player.method_37908() instanceof class_3218 realm)
				|| !REALM.equals(realm.method_27983())) {
			return;
		}
		if (player.method_23318() < PLATFORM_Y - 2.0) {
			// 掉下去了：回到身后最近的检查点，别一次掉坑就退回起点
			double x = nearestCheckpoint(player.method_23317());
			player.method_14251(realm, x, SPAWN_Y, SPAWN_Z,
					player.method_36454(), player.method_36455());
			player.method_18800(0, 0, 0);
			player.field_6037 = true;
		}
		if (player.method_6032() < player.method_6063()) {
			player.method_6033(player.method_6063());
		}
		player.method_7344().method_7580(20);
		player.method_7344().method_7581(5.0f);
		player.method_5646();
	}

	/** 这个玩家是不是正丢在无我之境里。 */
	public static boolean isLost(class_3222 player) {
		return player != null && LOST.containsKey(player.method_5667());
	}

	/**
	 * 这次传送要不要拦：流放中的玩家只能往无我之境里送，不能出去。
	 *
	 * @param target 目标维度；{@code null} 表示同维度位移（放行）
	 */
	public static boolean blocksEscape(class_3222 player, class_3218 target) {
		if (player == null || !(player instanceof SelfCarrier carrier)
				|| !carrier.eon$isWuwoLost()) {
			return false;
		}
		// 神格免疫：域关不住神，传送一律放行（捞人逻辑见 GodImmunity#releaseFromRealm）
		if (he.god.GodImmunity.active(player)) {
			return false;
		}
		if (target == null || REALM.equals(target.method_27983())) {
			return false;
		}
		return ESCAPE_ALLOWED.remove(player.method_5667()) == false;
	}

	/** 放行一次「离开无我之境」（救援 / restore）。 */
	public static void allowEscape(class_3222 player) {
		if (player != null) {
			ESCAPE_ALLOWED.add(player.method_5667());
		}
	}

	/**
	 * 每秒（其实每 tick）兜底：流放中的人只要不在无我之境里，立刻拽回来。
	 *
	 * <p>传送拦截 + 这一层双保险：就算别的模组绕过了 {@code teleport}，
	 * 人也最多在外面出现一 tick。
	 */
	public static void contain(class_3222 player) {
		if (player == null || !(player instanceof SelfCarrier carrier)
				|| !carrier.eon$isWuwoLost()) {
			return;
		}
		class_3218 realm = player.method_5682() == null ? null : player.method_5682().method_3847(REALM);
		if (realm == null) {
			return;
		}
		if (player.method_37908() != realm) {
			// 平台只在「第一次流放」时铺（ensureInRealm），这里绝不重铺：
			// 这条路径每 tick 都会跑，重铺一次是 1900 格写入 + 16 个区块被拉起。
			player.method_14251(realm, SPAWN_X, SPAWN_Y, SPAWN_Z,
					player.method_36454(), player.method_36455());
			player.method_7353(class_2561.method_43471(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.escape_blocked"), true);
			ExistenceOrNothingness.LOGGER.info("[{}] {} 试图离开无我之境，已被拽回",
					ExistenceOrNothingness.MOD_ID, player.method_5477().getString());
			return;
		}
		// 锁死生存：别的途径切走了也拉回来
		WuwoCollapse.forceSurvival(player);
		ensureSafe(player);
	}

	/**
	 * 进服恢复：把玩家 NBT 里的流放记录读回内存（重启后死档点不会丢）。
	 */
	public static void restoreLost(class_3222 player) {
		if (!(player instanceof SelfCarrier carrier) || !carrier.eon$isWuwoLost()) {
			return;
		}
		if (LOST.containsKey(player.method_5667())) {
			return;
		}
		class_5321<class_1937> dim;
		try {
			class_2960 id = class_2960.method_12829(carrier.eon$getWuwoLostDimension());
			dim = id == null ? class_5321.method_29179(class_7924.field_41223, class_1937.field_25179.method_29177())
					: class_5321.method_29179(class_7924.field_41223, id);
		} catch (Throwable t) {
			dim = class_5321.method_29179(class_7924.field_41223, class_1937.field_25179.method_29177());
		}
		LOST.put(player.method_5667(), new Lost(player.method_5477().getString(), dim,
				carrier.eon$getWuwoLostX(), carrier.eon$getWuwoLostY(), carrier.eon$getWuwoLostZ()));
		// 重启 / 掉线回来：死档点上必须还有虚影。
		// 救援会话是内存态，服务器在 5 分钟窗口里重启时虚影会丢；
		// 这里在本人上线时按死档点补一只（已有同目标虚影就不动）。
		ensureEcho(player, dim,
				carrier.eon$getWuwoLostX(), carrier.eon$getWuwoLostY(), carrier.eon$getWuwoLostZ());
		ensureInRealm(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的流放记录已恢复（死档点 {} {} {}）",
				ExistenceOrNothingness.MOD_ID, player.method_5477().getString(),
				carrier.eon$getWuwoLostX(), carrier.eon$getWuwoLostY(), carrier.eon$getWuwoLostZ());
	}

	/** 在死档点放一个虚影（持铃的人才看得见、才能用照片唤回）。 */
	private static void spawnEcho(class_3222 player, class_2338 spot) {
		if (!(player.method_37908() instanceof class_3218 world)) {
			return;
		}
		spawnEchoFor(world, player.method_5667(), player.method_5477().getString(), player, spot);
	}

	/**
	 * 在指定维度的死档点放一个虚影。
	 *
	 * <p>给「救援失败，把虚影放回去」用：那时本人已经在无我之境里，
	 * 不能再用 {@code player.getWorld()} 当生成维度；{@code lookalike}
	 * 只用来复制外观装备，可以传 {@code null}（本人离线也能放回去）。
	 *
	 * <p>同一个死档点已经有一只同目标的虚影时直接返回它，不重复生成。
	 *
	 * @return 新放下的 / 已经存在的那只虚影；维度不存在或生成失败返回 {@code null}
	 */
	public static he.entity.EchoEntity spawnEchoFor(class_3218 world, UUID targetUuid, String targetName,
													class_3222 lookalike, class_2338 spot) {
		if (world == null || targetUuid == null || spot == null) {
			return null;
		}
		// 幂等：重复调用不叠第二只
		for (he.entity.EchoEntity existing : world.method_8390(he.entity.EchoEntity.class,
				new net.minecraft.class_238(spot).method_1014(8.0),
				e -> targetUuid.equals(e.getTargetUuid()))) {
			if (!existing.method_31481()) {
				return existing;
			}
		}
		try {
			he.entity.EchoEntity echo = he.registry.ModEntities.ECHO.method_5883(world);
			if (echo == null) {
				return null;
			}
			String shown = targetName == null ? "" : targetName;
			echo.setTargetPlayer(targetUuid, shown);
			if (lookalike != null) {
				echo.copyEquipmentFrom(lookalike);
			}
			echo.method_5665(class_2561.method_43469(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.echo_name", shown));
			echo.method_5880(true);
			echo.method_5808(spot.method_10263() + 0.5, spot.method_10264(), spot.method_10260() + 0.5, 0f, 0f);
			echo.method_6033(echo.method_6063());
			world.method_8649(echo);
			return echo;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 生成无我虚影失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	/**
	 * 死档点上没有虚影就补一只（重登 / 服务器重启后的自愈）。
	 *
	 * <p>先强制把死档点所在区块读起来：实体可能还在区块存档里没进内存，
	 * 不读区块直接扫会看不到，然后生成出第二只。
	 */
	private static void ensureEcho(class_3222 player, class_5321<class_1937> dim,
								   int x, int y, int z) {
		if (player == null || player.method_5682() == null || dim == null || REALM.equals(dim)) {
			return;
		}
		class_3218 world = player.method_5682().method_3847(dim);
		if (world == null) {
			return;
		}
		class_2338 spot = new class_2338(x, y, z);
		// 死档点可能在任意维度、任意远的冷位置：这里用非阻塞取块，
		// 区块没加载就先不补虚影（下次那名玩家走到附近时区块自然会加载，
		// 补虚影是「掉线后重登」的兜底，不是必须立刻存在）。
		// 旧的写法是两参 getChunk（create=true），玩家一上线就会同步生成那一片区块。
		if (world.method_14178().method_12126(spot.method_10263() >> 4, spot.method_10260() >> 4, false) == null) {
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 死档点区块未加载，暂不补虚影：{} {} {}",
					ExistenceOrNothingness.MOD_ID, x, y, z);
			return;
		}
		spawnEchoFor(world, player.method_5667(), player.method_5477().getString(), player, spot);
	}

	/** 丢失记录（死档点）。 */
	public static Lost lostOf(UUID uuid) {
		return LOST.get(uuid);
	}

	public static Map<UUID, Lost> allLost() {
		return LOST;
	}

	/** 把玩家从无我之境带回死档点。 */
	public static boolean bringBack(class_3222 player) {
		Lost lost = LOST.remove(player.method_5667());
		if (lost == null) {
			return false;
		}
		// 先清标记再传送：否则会被自己的「禁止离开」拦下来
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoDead(false);
			carrier.eon$clearWuwoLost();
		}
		class_3218 world = player.method_5682() == null ? null
				: player.method_5682().method_3847(lost.dimension);
		if (world == null) {
			world = player.method_5682() == null ? null : player.method_5682().method_30002();
		}
		if (world != null) {
			player.method_14251(world, lost.x + 0.5, lost.y + 1.0, lost.z + 0.5, 0f, 0f);
		}
		WuwoSelf.set(player, WuwoSelf.MAX);
		player.method_7353(class_2561.method_43471(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.realm_back"), false);
		return true;
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			LOST.remove(uuid);
		}
	}

	public static void clear() {
		LOST.clear();
	}

	/** 一条丢失记录。 */
	public static final class Lost {
		public final String name;
		public final class_5321<class_1937> dimension;
		public final int x;
		public final int y;
		public final int z;

		Lost(String name, class_5321<class_1937> dimension, int x, int y, int z) {
			this.name = name;
			this.dimension = dimension;
			this.x = x;
			this.y = y;
			this.z = z;
		}
	}
}
