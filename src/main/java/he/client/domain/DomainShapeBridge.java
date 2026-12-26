package he.client.domain;

import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.Identifier;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 把「八芒神冕」（{@link GodDomainShape}）接进 guiyu 的自定义域形状体系。
 *
 * <h2>接入的两条路</h2>
 * <ol>
 *   <li><b>广播给所有人</b>：给 guiyu 发 {@code guiyu:shape_upload}（{@code has=true, height=0,
 *       len=2048, mask[2048]}）。guiyu 服务端按发送者 UUID 存进 {@code DomainShapeState}
 *       并广播 {@code guiyu:shape_broadcast} —— 其他玩家那边
 *       {@code ClientDomainShapes.shape(owner)} 就能拿到同一张图。</li>
 *   <li><b>域主自己</b>：guiyu 的 {@code DomainMeshRenderer} 对域主读
 *       {@code DomainShapeStore.previewShape() ?? stored()}，而 {@code stored()} 在
 *       {@code memoryLoaded} 为真时直接返回 {@code memoryShape}。所以只把
 *       {@code memoryShape = 我们的形状; memoryLoaded = true} 写进内存缓存。</li>
 * </ol>
 *
 * <h2>刻意不动的东西</h2>
 * <ul>
 *   <li><b>不碰磁盘配置</b>：{@code GhostDomainConfig.setDomainShapeMask} 一次都不调 ——
 *       玩家自己在 guiyu 里捏的形状原封不动；神域一关 / 退位 / 退世界，
 *       {@link #restoreMemory()} 把 {@code memoryLoaded=false; memoryShape=null;
 *       cachedRaw=null; cachedStored=null}，下一步 {@code stored()} 会自己从配置重新读。</li>
 *   <li><b>不伪造开域计时</b>：能不能真让 guiyu 画，由 {@code DomainRender} 按实际
 *       {@code meshOpeningTime} 判定；这里只负责「形状就位」。</li>
 *   <li><b>不做硬依赖</b>：guiyu 的类全部走反射 / 客户端网络通道，缺类缺方法一律静默降级，
 *       自绘兜底照常工作。</li>
 * </ul>
 *
 * <h2>节流</h2>
 * 上传只在「进世界后第一次」「刚成为神 / 神域刚开」「形状被 guiyu 自己改写」时各发一次，
 * 不是每 tick 发。撤回（{@code has=false}）只在「之前发过」的前提下发一次。
 *
 * @author 长河
 * @license MIT
 */
public final class DomainShapeBridge {

	/** guiyu 的形状上传通道（见 guiyu {@code DomainShapeState.UPLOAD}）。 */
	private static final Identifier SHAPE_UPLOAD = new Identifier("guiyu", "shape_upload");
	/** 上传高度：0 = 非扁平（guiyu 对 height==1 的扁平形状直接跳过）。 */
	private static final int HEIGHT_NORMAL = 0;

	/** guiyu 的形状缓存类与字段（全部内部实现，只能反射）。 */
	private static final String STORE_CLASS = "com.bai.guiyu.patch.client.render.DomainShapeStore";
	private static final String SHAPE_CLASS = "com.bai.guiyu.patch.client.render.DomainShape";

	private static boolean triedResolve;
	private static boolean resolved;
	private static Field fMemoryShape;
	private static Field fMemoryLoaded;
	private static Field fCachedRaw;
	private static Field fCachedStored;
	private static Method fromBytes;

	/** 我们的形状对象（guiyu 的 DomainShape 实例，反射造出来的；只用这一个实例当身份）。 */
	private static Object ourShape;
	/** 本连接里已经注入并且上传过（guiyu 服务端那边有我们这条记录）。 */
	private static boolean active;
	/** 本地形状缓存当前是不是被我们覆盖着（还原只需要做一次）。 */
	private static boolean localOverride;
	/** 上一次上传 / 撤回的墙钟（只给日志看）。 */
	private static long lastPushAt;
	private static int pushCount;

	/** 上一次看到的在线玩家 UUID 集合（用来发现「有人进服」→ 重发上传，让 guiyu 重新广播）。 */
	private static Set<UUID> lastPlayers;
	/** 上一次「玩家列表变化 → 重发」的墙钟，避免连续变化时刷包。 */
	private static long lastResyncAt;
	/** 定时兜底重广播间隔（毫秒）：广播万一在进服瞬间被丢掉，最迟一分钟内自愈。 */
	private static final long HEARTBEAT_MS = 60_000L;

	private DomainShapeBridge() {
	}

	/** 注册每 tick 的同步（客户端初始化时调一次）。 */
	public static void register() {
		ClientTickEvents.END_CLIENT_TICK.register(DomainShapeBridge::tick);
		boolean on = shapeUploadEnabled();
		ExistenceOrNothingness.LOGGER.info(on
						? "[{}] 神域域形状桥已启用（-Deon.domain.guiyuShape=true）：八芒神冕会注入 guiyu 域主缓存并上传 guiyu:shape_upload"
						: "[{}] 神域域形状桥默认停用：不写 guiyu 形状缓存、不发 guiyu:shape_upload、不撤回；"
								+ "画面由本模组自绘着色器管线负责（需要旧行为时加 -Deon.domain.guiyuShape=true）",
				ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 1.20.61 起：是否启用「把八芒神冕接入 guiyu 域形状体系」。
	 *
	 * <p>默认 <b>停用</b> —— 神域画面（含八芒神冕星形）已完全由本模组自绘管线负责，
	 * guiyu 那边不再需要知道我们的形状；把形状写进 guiyu 的缓存 / 上传反而会诱使
	 * guiyu 的 {@code DomainMeshRenderer} 再画一层网格（双画）。保留整套代码与开关是为了
	 * 以后想恢复「guiyu 也认识八芒神冕」时一行属性即可打开。
	 */
	public static boolean shapeUploadEnabled() {
		try {
			// ① 调试覆盖优先：-Deon.domain.guiyuShape=true|false（显式传了非空值才算）
			String prop = System.getProperty("eon.domain.guiyuShape", "");
			if (prop != null && !prop.trim().isEmpty()) {
				return Boolean.parseBoolean(prop.trim());
			}
			// ② 玩家配置：domain_render_mode=guiyu 时画面交给 guiyu，必须把八芒神冕形状喂给它
			return he.client.EonClientConfig.isGuiyuDomainRenderMode();
		} catch (Throwable t) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	private static void tick(MinecraftClient client) {
		try {
			tick0(client);
		} catch (Throwable ignored) {
			// 形状接入是「锦上添花」：任何异常都不该影响自绘 / 游戏本身
		}
	}

	private static void tick0(MinecraftClient client) {
		// 1.20.61：默认停用 —— 不注入、不上传、不撤回。
		// 只做一件防御：万一本地缓存 / 连接状态里还残留我们上一刻注入的形状（例如运行期切过开关），
		// 立刻撤回并还原，保证「默认停用」时 guiyu 侧零残留。
		if (!shapeUploadEnabled()) {
			if (active) {
				sendUpload(false);
				active = false;
			}
			lastPlayers = null;
			if (localOverride) {
				restoreMemory();
			}
			return;
		}
		ClientPlayerEntity player = client.player;
		ClientWorld world = client.world;
		if (player == null || world == null) {
			// 已经不在世界里：只清本地状态，不发包（连接都没了）
			active = false;
			lastPlayers = null;
			if (localOverride) {
				restoreMemory();
			}
			return;
		}
		boolean want = wantShape(player, world);
		if (want) {
			if (!resolve()) {
				// guiyu 不在 / 类对不上：什么都不做，自绘兜底
				return;
			}
			boolean clobbered = active && !isOverriddenByUs();
			if (!ensureInjected()) {
				return;
			}
			if (!active || clobbered) {
				if (sendUpload(true)) {
					boolean first = !active;
					active = true;
					if (first || clobbered) {
						ExistenceOrNothingness.LOGGER.info(
								"[{}] 神域域形状已接入鬼域附属：{}（{} 字节，height={}，版本 {}）{}",
								ExistenceOrNothingness.MOD_ID, GodDomainShape.NAME,
								GodDomainShape.BYTE_LENGTH, HEIGHT_NORMAL, GodDomainShape.version(),
								first ? "；已注入域主本地形状缓存并发送 guiyu:shape_upload"
										: "；形状缓存被改写，已重新注入并重发 guiyu:shape_upload");
					}
				}
			}
			resyncIfNeeded(client);
			return;
		}
		// 不该有形状了（神域关 / 退位 / 离开那个维度）：撤回上传 + 还原内存
		if (active) {
			boolean told = sendUpload(false);
			active = false;
			lastPlayers = null;
			restoreMemory();
			if (told) {
				boolean full = DomainClientState.fullDimension();
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 神域域形状已从鬼域附属撤回：{}{}（已发送 has=false 清除服务端记录，"
								+ "并还原本地形状缓存；guiyu 磁盘配置里的个人形状未被改动）",
						ExistenceOrNothingness.MOD_ID, GodDomainShape.NAME,
						full ? "，全维度（失去边界）期间不画域壁，形状随全维度结束自动重新接入" : "");
			}
		} else if (localOverride) {
			restoreMemory();
		}
	}

	/**
	 * 玩家列表变化 / 定时兜底时重发一次形状上传，让 guiyu 服务端把 {@code guiyu:shape_broadcast}
	 * 再广播一轮。
	 *
	 * <p>为什么需要：guiyu 在 {@code ServerPlayConnectionEvents.JOIN} 里给新玩家补发已有形状，
	 * 但那一刻新玩家的客户端还没把「能收 guiyu:shape_broadcast」的通道清单送到服务端，
	 * {@code ServerPlayNetworking.send} 发不出去、{@code broadcastShape} 又把异常吞了 ——
	 * 结果新进服的玩家永远拿不到形状。这里在神自己的客户端发现「有人进服」后重发一次上传
	 * （guiyu 服务端存下并广播给所有人），新玩家就能收到；再配一个 60 秒静默心跳兜底。
	 */
	private static void resyncIfNeeded(MinecraftClient client) {
		if (!active || client.getNetworkHandler() == null) {
			return;
		}
		Set<UUID> now = new HashSet<>();
		StringBuilder added = new StringBuilder();
		for (PlayerListEntry e : client.getNetworkHandler().getPlayerList()) {
			UUID id = e.getProfile().getId();
			if (id == null) {
				continue;
			}
			now.add(id);
			if (lastPlayers != null && !lastPlayers.contains(id)) {
				if (added.length() > 0) {
					added.append('、');
				}
				String n = e.getProfile().getName();
				added.append(n == null ? id.toString() : n);
			}
		}
		if (lastPlayers == null) {
			lastPlayers = now;
			return;
		}
		boolean changed = !now.equals(lastPlayers);
		lastPlayers = now;
		long nowMs = System.currentTimeMillis();
		if (changed && added.length() > 0 && nowMs - lastResyncAt >= 1000L) {
			if (sendUpload(true)) {
				lastResyncAt = System.currentTimeMillis();
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 有玩家进服（{}），已重发 guiyu:shape_upload（第 {} 次），让鬼域附属重新广播「{}」的形状",
						ExistenceOrNothingness.MOD_ID, added, pushCount, GodDomainShape.NAME);
			}
			return;
		}
		if (nowMs - lastPushAt >= HEARTBEAT_MS && sendUpload(true)) {
			lastResyncAt = System.currentTimeMillis();
		}
	}

	/**
	 * 这座客户端现在该不该让 guiyu 看到「八芒神冕」。
	 *
	 * <p>条件：本机玩家就是那位神（服务端下发的 {@code selfGod} + {@code godId} 对得上）
	 * 且神域总开关开着，且随身域真的在这座维度里展开（收到了随身域中心、强度不低）。
	 */
	private static boolean wantShape(ClientPlayerEntity player, ClientWorld world) {
		if (!he.client.GodClientState.isGod()) {
			return false;
		}
		if (!player.getUuid().toString().equals(he.client.GodClientState.godId)) {
			return false;
		}
		if (!he.client.GodClientState.domainOn) {
			return false;
		}
		if (DomainClientState.fullDimension()) {
			// 全维度（失去边界）：域壁本身就不该存在 —— 形状一撤，guiyu 那边（域主 + 收到广播的客人）
			// 都会因为「没有形状」停画域壁，画面只剩本模组的吞没雾 + 压黑（1.20.56 的原逻辑）。
			return false;
		}
		if (DomainClientState.strength() <= 0.01f) {
			return false;
		}
		return DomainClientState.followingIn(DomainClientState.dimensionId(world));
	}

	// ------------------------------------------------------------------
	// 内存覆盖（反射 DomainShapeStore）
	// ------------------------------------------------------------------

	/** 我们的形状是不是正覆盖着 guiyu 的域主形状缓存。 */
	private static boolean isOverriddenByUs() {
		if (!resolved || ourShape == null) {
			return false;
		}
		try {
			return fMemoryLoaded.getBoolean(null) && fMemoryShape.get(null) == ourShape;
		} catch (Throwable t) {
			return false;
		}
	}

	/** 只写内存：{@code memoryShape = 我们的形状; memoryLoaded = true}。 */
	private static boolean ensureInjected() {
		if (!resolved) {
			return false;
		}
		try {
			if (ourShape == null) {
				ourShape = fromBytes.invoke(null, (Object) GodDomainShape.mask());
				if (ourShape == null) {
					return false;
				}
			}
			if (!isOverriddenByUs()) {
				fMemoryShape.set(null, ourShape);
				fMemoryLoaded.setBoolean(null, true);
			}
			localOverride = true;
			return true;
		} catch (Throwable t) {
			return false;
		}
	}

	/** 还原：{@code memoryLoaded=false; memoryShape=null; cachedRaw=null; cachedStored=null}。 */
	private static void restoreMemory() {
		if (!resolved) {
			return;
		}
		try {
			fMemoryLoaded.setBoolean(null, false);
			fMemoryShape.set(null, null);
			fCachedRaw.set(null, null);
			fCachedStored.set(null, null);
			localOverride = false;
		} catch (Throwable ignored) {
			// 还原失败也只是缓存里留着我们的形状；下次 stored() 会按 memoryLoaded 重新读配置
		}
	}

	// ------------------------------------------------------------------
	// 上传（guiyu:shape_upload）
	// ------------------------------------------------------------------

	/**
	 * 发一帧 {@code guiyu:shape_upload}。
	 *
	 * <p>包体与 guiyu 自己的 {@code DomainShapeStore.pushToServer()} 逐字节同构：
	 * {@code writeBoolean(has); writeInt(height); writeVarInt(len); writeBytes(mask)}。
	 * 撤销时发 {@code (false, 0, 0)}，guiyu 服务端据此清掉本 UUID 那条记录。
	 */
	private static boolean sendUpload(boolean has) {
		try {
			PacketByteBuf buf = PacketByteBufs.create();
			if (has) {
				byte[] mask = GodDomainShape.mask();
				buf.writeBoolean(true);
				buf.writeInt(HEIGHT_NORMAL);
				buf.writeVarInt(mask.length);
				buf.writeBytes(mask);
			} else {
				buf.writeBoolean(false);
				buf.writeInt(0);
				buf.writeVarInt(0);
			}
			ClientPlayNetworking.send(SHAPE_UPLOAD, buf);
			lastPushAt = System.currentTimeMillis();
			pushCount++;
			return true;
		} catch (Throwable t) {
			// 没连上 / 通道不可用：不标 active，下个 tick 会再试
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 反射解析
	// ------------------------------------------------------------------

	private static synchronized boolean resolve() {
		if (triedResolve) {
			return resolved;
		}
		triedResolve = true;
		try {
			Class<?> store = Class.forName(STORE_CLASS);
			Class<?> shape = Class.forName(SHAPE_CLASS);
			fMemoryShape = store.getDeclaredField("memoryShape");
			fMemoryShape.setAccessible(true);
			fMemoryLoaded = store.getDeclaredField("memoryLoaded");
			fMemoryLoaded.setAccessible(true);
			fCachedRaw = store.getDeclaredField("cachedRaw");
			fCachedRaw.setAccessible(true);
			fCachedStored = store.getDeclaredField("cachedStored");
			fCachedStored.setAccessible(true);
			fromBytes = shape.getMethod("fromBytes", byte[].class);
			resolved = true;
		} catch (Throwable t) {
			resolved = false;
		}
		return resolved;
	}

	// ------------------------------------------------------------------
	// 复位 / 查询（给客户端复位链与诊断用）
	// ------------------------------------------------------------------

	/**
	 * 断线 / 退出世界 / 换存档：清本连接的状态并还原本地内存覆盖。
	 *
	 * <p>不在这里联网发包 —— 断线时连接已经没了；「不再当神」的撤回走 {@link #tick0}。
	 */
	public static void reset() {
		active = false;
		ourShape = null;
		lastPlayers = null;
		restoreMemory();
		localOverride = false;
	}

	/** 当前是不是正把我们的形状覆盖在 guiyu 的域主形状缓存上。 */
	public static boolean isInjectedNow() {
		return isOverriddenByUs();
	}

	/** 本连接是不是已经上传过（服务端那边有我们的记录）。 */
	public static boolean isActive() {
		return active;
	}

	/** 累计发过几次 shape_upload（含撤回），诊断用。 */
	public static int pushCount() {
		return pushCount;
	}

	/** 最近一次上传 / 撤回的墙钟毫秒（诊断用）。 */
	public static long lastPushAt() {
		return lastPushAt;
	}
}