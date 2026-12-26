package he.client.domain;

import he.ExistenceOrNothingness;
import he.god.domain.DomainNet;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端手里的神域：只负责「这一帧要画在哪、多浓」。
 *
 * <p>服务端每 5 tick 给一帧几何，这里做两件事：
 * <ol>
 *   <li><b>插值</b>：圆心向目标缓动，别的玩家看到的球不会一顿一顿地跳；</li>
 *   <li><b>就地跟随</b>：如果本地玩家就是神，随身域直接钉在自己脚下 ——
 *       神域是「我于何处」，不该有半拍延迟。</li>
 * </ol>
 *
 * <p>另外 2 秒收不到包就自己淡出：服务端崩了 / 掉线了，画面不能永远挂着一个球。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainClientState {

	/** 圆心缓动系数（每 tick）—— 1.20.63 起只作兜底：随身域的渲染圆心改用 player.getLerpedPos(tickDelta) 逐帧插值。 */
	private static final double CENTER_LERP = 0.35;
	/** 强度缓动系数（每 tick）。 */
	private static final float STRENGTH_LERP = 0.22f;
	/**
	 * 多久没收到包就开始淡出（单位：<b>未暂停</b>的客户端 tick；40 tick = 2 秒）。
	 *
	 * <p>1.20.63：原来用 {@code System.currentTimeMillis()} 判 2000ms 过期 —— alt-tab / F11 切全屏 / Esc 暂停时
	 * 单人集成服停服不再发 S2D_DOMAIN 包，真实时间照走 &gt; 2s 就被判过期 → 强度掉光、回来时神域「自动关上」。
	 * 改为只按未暂停的客户端 tick 累计：{@code client.isPaused()} 时不累计、不衰减；{@link #accept} 收到包即清零。</p>
	 */
	private static final int STALE_TICKS = 40;

	private static final List<Center> CENTERS = new ArrayList<>();

	/**
	 * {@link #visible} 的复用返回列表（#20 P1-2）。
	 *
	 * <p>仅渲染线程顺序使用：两个调用方（{@code DomainRender.last} 每帧、{@code spawnDust} 每 tick）
	 * 都不保留返回列表，下一次调用先 clear。size&gt;3 时返回的 subList 是本列表的视图，同样不跨调用保留。
	 */
	private static final List<Center> VISIBLE_SCRATCH = new ArrayList<>();

	/** 最近一次维度 id 缓存：避免渲染热路径每帧 {@code getRegistryKey().getValue().toString()} 新建字符串。 */
	private static net.minecraft.registry.RegistryKey<net.minecraft.world.World> cachedDimKey;
	private static String cachedDimId;

	private static float strength;
	private static float targetStrength;
	private static boolean fullDimension;
	/** 上次收包之后经过的「未暂停」客户端 tick 数（1.20.63：替代原来的毫秒墙钟过期判定）。 */
	private static int ticksSincePacket;

	private DomainClientState() {
	}

	// ------------------------------------------------------------------
	// 一座域
	// ------------------------------------------------------------------

	public static final class Center {
		public final String dim;
		public final boolean pinned;
		public int radius;

		/**
		 * 1.20.63：本地神的随身域（未锚定 + 本地玩家是神）——渲染期圆心用 {@code player.getLerpedPos(tickDelta)} 逐帧插值，
		 * 与相机同一条插值，飞行时不跳台阶。每 tick 由 {@link DomainClientState#tick} 刷新；锚定域恒为 false。
		 */
		public boolean followLocal;

		public double tx;
		public double ty;
		public double tz;

		public double rx;
		public double ry;
		public double rz;

		Center(String dim, boolean pinned, int radius, double x, double y, double z) {
			this.dim = dim;
			this.pinned = pinned;
			this.radius = radius;
			this.tx = x;
			this.ty = y;
			this.tz = z;
			this.rx = x;
			this.ry = y;
			this.rz = z;
		}

		/**
		 * 视觉半径：1.20.64 起直接返回完整 R（不再用 {@code strength} 在 0.3s 内把半径从 0.35R 爆涨到 R ——
		 * 开域过程改由 {@link GodDomainVfx} 的三幕时间线控制：地面径向铺开 / 穹顶自天顶垂落 / 收束成型）。
		 */
		public double visualRadius() {
			return radius;
		}

		/** 视觉浓度：几乎一开就看得见，不是慢慢从 0 淡进来。 */
		public static float visibility() {
			return 0.45f + 0.55f * strength;
		}

		public boolean contains(double x, double y, double z) {
			double r = visualRadius();
			double dx = x - rx;
			double dy = y - ry;
			double dz = z - rz;
			return dx * dx + dy * dy + dz * dz <= r * r;
		}

		/** 到某个点的距离平方。 */
		public double squaredDistanceTo(double x, double y, double z) {
			double dx = x - rx;
			double dy = y - ry;
			double dz = z - rz;
			return dx * dx + dy * dy + dz * dz;
		}

		/** 到某个点的距离平方。 */
		public double squaredDistanceTo(Vec3d point) {
			return squaredDistanceTo(point.x, point.y, point.z);
		}
	}

	// ------------------------------------------------------------------
	// 网络
	// ------------------------------------------------------------------

	public static void init() {
		ClientPlayNetworking.registerGlobalReceiver(DomainNet.S2C_DOMAIN,
				(client, handler, buf, sender) -> {
					int strength = buf.readUnsignedByte();
					int flags = buf.readUnsignedByte();
					int count = buf.readUnsignedByte();
					List<Center> incoming = new ArrayList<>(count);
					for (int i = 0; i < count; i++) {
						int radius = buf.readShort();
						float x = buf.readFloat();
						float y = buf.readFloat();
						float z = buf.readFloat();
						boolean pinned = buf.readByte() == 1;
						String dim = buf.readString(DomainNet.MAX_DIM_LEN);
						incoming.add(new Center(dim, pinned, radius, x, y, z));
					}
					boolean full = (flags & DomainNet.FLAG_FULL) != 0;
					client.execute(() -> accept(incoming, strength / 255.0f, full));
				});
	}

	private static void accept(List<Center> incoming, float strength, boolean full) {
		ticksSincePacket = 0;
		targetStrength = strength;
		fullDimension = full;

		List<Center> merged = new ArrayList<>(incoming.size());
		for (Center next : incoming) {
			Center match = find(CENTERS, next);
			if (match == null) {
				merged.add(next);
			} else {
				match.tx = next.tx;
				match.ty = next.ty;
				match.tz = next.tz;
				match.radius = next.radius;
				merged.add(match);
			}
		}
		CENTERS.clear();
		CENTERS.addAll(merged);
	}

	private static Center find(List<Center> list, Center next) {
		for (Center center : list) {
			if (center.pinned != next.pinned || !center.dim.equals(next.dim)) {
				continue;
			}
			if (!next.pinned) {
				return center;
			}
			double dx = center.tx - next.tx;
			double dz = center.tz - next.tz;
			if (dx * dx + dz * dz <= 36.0) {
				return center;
			}
		}
		return null;
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	public static void tick(MinecraftClient client) {
		ClientWorld world = client.world;
		ClientPlayerEntity player = client.player;
		if (world == null || player == null) {
			reset();
			return;
		}

		// 1.20.63：过期判定改按「未暂停的客户端 tick」累计 —— Esc 暂停 / 切屏时集成服停服不发包不再算过期，
		// 回来后神域保持原样；只有真正连续 40 个未暂停 tick 没收到包才开始淡出。
		if (!client.isPaused()) {
			ticksSincePacket++;
			if (ticksSincePacket > STALE_TICKS) {
				targetStrength = 0.0f;
			}
		}
		if (strength < targetStrength) {
			strength = Math.min(targetStrength, strength + STRENGTH_LERP);
		} else if (strength > targetStrength) {
			strength = Math.max(targetStrength, strength - STRENGTH_LERP * 1.4f);
		}

		String dim = dimensionId(world);
		boolean god = isLocalGod(client);
		// CENTER_LERP 的 tick 缓动只当兜底（供 contains()/visible()/fog 等非渲染查询用）；
		// 随身域的渲染圆心由 GodDomainVfx.renderCenter() 用 player.getLerpedPos(tickDelta) 逐帧插值。
		for (Center center : CENTERS) {
			if (!center.dim.equals(dim)) {
				continue;
			}
			center.followLocal = god && !center.pinned;
			center.rx += (center.tx - center.rx) * CENTER_LERP;
			center.ry += (center.ty - center.ry) * CENTER_LERP;
			center.rz += (center.tz - center.rz) * CENTER_LERP;
			if (center.followLocal) {
				center.rx = player.getX();
				center.ry = player.getY();
				center.rz = player.getZ();
			}
		}
	}

	private static boolean isLocalGod(MinecraftClient client) {
		return client.player != null && he.client.GodClientState.isGodName(client.player.getUuid());
	}

	// ------------------------------------------------------------------
	// 查询
	// ------------------------------------------------------------------

	/**
	 * 当前世界要画的域（由近到远，最多 3 座）。
	 *
	 * <p>上限不是省事：一座球壳 ~1.4 万顶点，四座信标同时可见时帧数会明显掉。
	 * 远处的球壳本来就只剩一个小点，直接不画。
	 */
	public static List<Center> visible(ClientWorld world, Vec3d camera) {
		// 复用静态列表（#20 P1-2）：调用方不保留返回值，详见 VISIBLE_SCRATCH 注释。
		List<Center> list = VISIBLE_SCRATCH;
		list.clear();
		if (world == null || strength <= 0.01f) {
			return list;
		}
		String dim = dimensionId(world);
		for (Center center : CENTERS) {
			if (!center.dim.equals(dim)) {
				continue;
			}
			// 1.20.105：全维度随身域（失去边界）不再受「相机在半径 R 球内」限制 —— 同维度任意高度/距离都在域内。
			if (fullDimension && !center.pinned) {
				list.add(center);
				continue;
			}
			double limit = center.visualRadius() * 4.0 + 64.0;
			if (center.squaredDistanceTo(camera) > limit * limit) {
				continue;
			}
			list.add(center);
		}
		list.sort((a, b) -> Double.compare(a.squaredDistanceTo(camera), b.squaredDistanceTo(camera)));
		if (list.size() > 3) {
			// 1.20.105：先裁掉远处的锚定域，确保全维度随身域不会因为排在第 4 位被丢掉
			for (int i = list.size() - 1; i >= 0 && list.size() > 3; i--) {
				if (list.get(i).pinned) {
					list.remove(i);
				}
			}
			if (list.size() > 3) {
				return list.subList(0, 3);
			}
		}
		return list;
	}

	/** 相机是否在任意一座域里。 */
	public static boolean inside(Vec3d camera, ClientWorld world) {
		return containing(world, camera) != null;
	}

	/** 相机所在的那座域（不在任何域里返回 {@code null}）。 */
	public static Center containing(ClientWorld world, Vec3d camera) {
		if (world == null || strength <= 0.01f) {
			return null;
		}
		String dim = dimensionId(world);
		Center fullHere = null;
		for (Center center : CENTERS) {
			if (!center.dim.equals(dim)) {
				continue;
			}
			// 1.20.105：全维度随身域 = 整座维度都在域内（不再只认半径 R 的球）
			if (fullDimension && !center.pinned) {
				if (fullHere == null || center.squaredDistanceTo(camera) < fullHere.squaredDistanceTo(camera)) {
					fullHere = center;
				}
				continue;
			}
			if (center.contains(camera.x, camera.y, camera.z)) {
				return center;
			}
		}
		return fullHere;
	}

	/**
	 * 当前世界维度的字符串 id（与网络包下发的 {@link Center#dim} 同口径，如 {@code minecraft:overworld}）。
	 *
	 * <p>按 {@link net.minecraft.registry.RegistryKey} 缓存：维度在一次存档内不变，
	 * 避免渲染热路径每帧 {@code getValue().toString()} 新建字符串（#20 P1-2 字符串分配）。
	 * 换世界 / 换维度时 key 变化会自动刷新；缓存只是字符串，不影响任何判定。
	 */
	public static String dimensionId(ClientWorld world) {
		if (world == null) {
			return null;
		}
		net.minecraft.registry.RegistryKey<net.minecraft.world.World> key = world.getRegistryKey();
		if (cachedDimKey == null || !key.equals(cachedDimKey)) {
			cachedDimKey = key;
			cachedDimId = key.getValue().toString();
		}
		return cachedDimId;
	}

	public static float strength() {
		return strength;
	}

	/**
	 * 这座维度里有没有「随身域」——有就说明神就在这座维度。
	 *
	 * <p>「全维度 / 失去边界」只作用于神所在的那座维度（服务端
	 * {@code DomainServer#applyPassives} 也是按 {@code world == god.getWorld()} 算的），
	 * 所以客户端要用「随身域在不在本维度」来判，而不是「我是不是神」——
	 * 别人在神所在的维度里同样会吃到全维度的画面。
	 */
	public static boolean followingIn(String dim) {
		if (dim == null) {
			return false;
		}
		for (Center center : CENTERS) {
			if (!center.pinned && center.dim.equals(dim)) {
				return true;
			}
		}
		return false;
	}

	public static boolean fullDimension() {
		return fullDimension;
	}

	/** 客户端已经没有任何域在生效。 */
	public static boolean idle() {
		return strength <= 0.01f && CENTERS.isEmpty();
	}

	public static void reset() {
		CENTERS.clear();
		strength = 0.0f;
		targetStrength = 0.0f;
		fullDimension = false;
		ticksSincePacket = 0;
	}
}
