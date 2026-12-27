package he.skill.memory;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母记忆线（N · 记忆重启）的死亡拦截、待复活状态与选线入口。
 *
 * <h2>死亡拦截状态机</h2>
 * <ol>
 *   <li>第一次致命伤且 {@link #hasRevivableLine} 成立：取消死亡，血量拉到 1，
 *       清火 / 清摔落，{@link MemoryLineState#markPending} 置待复活，下发选线列表；</li>
 *   <li>待复活期间再次致命伤（玩家没选线又被打）：维持取消、血拉回 1，不重复发包；</li>
 *   <li>放弃复活：先清 pending，再用 {@link #FORCE_DEATH} 运行期集合放行
 *       {@code player.kill()} 触发的那一次 {@code ALLOW_DEATH}，走原版死亡与掉落；</li>
 *   <li>选线复活：由 {@link MemoryLineRestore#restore} 处理，复活前先清 pending。</li>
 * </ol>
 *
 * <p>极限模式不区分游戏模式，同样拦截；没有鬼母 / 非存在异类 / 没有线时照常死亡。
 * 重登后若 pending 仍在，延迟 {@link #JOIN_RESEND_DELAY_TICKS} tick 补发一次列表包。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineEvents {

	/** 死亡被取消后先把血量拉到 1，避免停在 0 血的死亡态。 */
	private static final float REVIVE_HEALTH = 1.0F;
	/** 重登后等多久再补发选线列表：等客户端世界加载与进服同步稳定（与异类转世补全同口径）。 */
	private static final int JOIN_RESEND_DELAY_TICKS = 20;

	/**
	 * 放弃复活的 kill 放行集合。
	 *
	 * <p>{@code player.kill()} 会同步走 {@code LivingEntity#damage} 并触发
	 * {@code ALLOW_DEATH}；只清 pending 并不能让本类的拦截条件失效（线还在），
	 * 所以用这个仅本类可见的运行期集合显式放行这一次击杀，finally 里立即移除。
	 */
	private static final Set<UUID> FORCE_DEATH = new HashSet<>();
	/** 重登后待补发选线列表的玩家：uuid -> 剩余 tick。 */
	private static final Map<UUID, Integer> JOIN_RESEND = new HashMap<>();

	private MemoryLineEvents() {
	}

	/** 注册死亡拦截、重登补发与延迟 tick；由入口类调用一次。 */
	public static void init() {
		ServerLivingEntityEvents.ALLOW_DEATH.register(MemoryLineEvents::onAllowDeath);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			ServerPlayerEntity player = handler.player;
			if (player == null) {
				return;
			}
			try {
				if (MemoryLineState.isPending(player.getUuid())) {
					JOIN_RESEND.put(player.getUuid(), JOIN_RESEND_DELAY_TICKS);
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线重登补发登记异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(MemoryLineEvents::tickJoinResend);
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆线死亡拦截已挂载", ExistenceOrNothingness.MOD_ID);
	}

	/**
	 * 这个玩家现在能不能走记忆线复活：鬼母 + 存在异类 + 至少一条线，缺一不可。
	 *
	 * <p>不区分游戏模式（极限模式同样成立）；任何判定异常都按「不能复活」处理，
	 * 避免拦截器自身出错把玩家卡死。
	 */
	public static boolean hasRevivableLine(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		try {
			return MemoryAccess.allowed(player) && MemoryLineState.hasAny(player.getUuid());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 判定记忆线复活资格异常",
					ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	/**
	 * 这次死亡是否会被记忆线接住（给本体死亡处理的入口守卫用）。
	 *
	 * <p>本体的 {@code PlayerDeathHandler} 在 {@code ALLOW_DEATH} 里先发死亡界面、
	 * 生成玩家鬼魂、记「欠一次五鬼重嵌」，谁先注册谁先跑；如果它跑在
	 * {@link #onAllowDeath} 前面，玩家会被记忆线救回来却留下死亡的副作用。
	 * 所以 {@code PlayerDeathHandlerMixin} 在入口先问这一句：要接住就整段取消。
	 *
	 * <p>「放弃复活」那一次 {@code kill()} 例外：那时人已经主动要求真死，
	 * 副作用应当照常发生，所以 {@link #FORCE_DEATH} 里的一律返回 {@code false}。
	 */
	public static boolean intercepting(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		try {
			if (FORCE_DEATH.contains(player.getUuid())) {
				return false;
			}
			return MemoryLineState.isPending(player.getUuid()) || hasRevivableLine(player);
		} catch (Throwable t) {
			// 守卫自身异常时按「不接管」处理，绝不能把真死拦成假死
			ExistenceOrNothingness.LOGGER.warn("[{}] 判定记忆线是否接管死亡异常",
					ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	/**
	 * 放弃复活：先清待复活标记，再走原版 {@code kill()}，正常掉物品 / 进死亡界面。
	 *
	 * <p>顺序严格按契约：{@code markPending(false)} → {@code player.kill()}。
	 * 清标记后 kill 仍会触发本类的 {@code ALLOW_DEATH}，靠 {@link #FORCE_DEATH} 放行，
	 * 保证不会被自己二次取消。
	 */
	public static void abandon(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		UUID id = player.getUuid();
		try {
			MemoryLineState.markPending(id, false);
			FORCE_DEATH.add(id);
			try {
				player.kill();
			} finally {
				FORCE_DEATH.remove(id);
			}
		} catch (Throwable t) {
			FORCE_DEATH.remove(id);
			ExistenceOrNothingness.LOGGER.warn("[{}] 放弃记忆线复活异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/**
	 * 下发选线列表包并打开客户端界面。
	 *
	 * <p>列表顺序就是 {@link MemoryLineState#linesOf(UUID)} 的顺序（建立时间从新到旧），
	 * 与 {@code MemoryLineListS2CPacket.send} 发出的顺序完全一致；客户端回传的
	 * {@code index} 直接按下标取，不另外排序、也不按宿主去重后重新编号
	 * （同宿主多条线各占一个下标，选哪条都消耗该宿主全部线）。
	 *
	 * <p>客户端未安装本模组时通道不存在，{@link ServerPlayNetworking#canSend} 为 false，
	 * 此时不发包，避免向无通道客户端发送自定义负载；pending 保留，重登后会再试。
	 */
	public static void beginSelection(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		try {
			List<MemoryLineState.Line> lines = MemoryLineState.linesOf(player.getUuid());
			if (lines.isEmpty()) {
				// 待复活期间线被宿主死亡 / 其它流程清空：清掉悬空 pending，并推一份空列表
				// 让客户端已经打开的选线界面自动清屏，避免停在过期列表上点出「序号失效」
				MemoryLineState.markPending(player.getUuid(), false);
				ExistenceOrNothingness.LOGGER.warn("[{}] {} 待复活但已无可用记忆线，清除悬空 pending",
						ExistenceOrNothingness.MOD_ID, player.getName().getString());
				pushLineList(player, List.of(), false);
				return;
			}
			if (!ServerPlayNetworking.canSend(player, ModNetworking.S2C_MEMORY_LINE_LIST)) {
				ExistenceOrNothingness.LOGGER.warn("[{}] {} 客户端无记忆线通道，跳过列表下发（pending 保留）",
						ExistenceOrNothingness.MOD_ID, player.getName().getString());
				return;
			}
			// 第三参 pending 取实时状态：本方法只在待复活选线态被调用，这里恒为 true，
			// 用状态值而非字面量，避免日后新增调用路径时把客户端界面状态发错
			MemoryLineListS2CPacket.send(player, lines, MemoryLineState.isPending(player.getUuid()));
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 下发记忆线列表异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/**
	 * 某个主人的记忆线发生变化（宿主死亡 / 消失导致断线）时，若他正停在选线界面，
	 * 按最新线表重发一份列表：客户端收到后<b>原位刷新</b>已打开的界面，不需要玩家点击
	 * 或「判定失败」后再手动刷新；线全部断光时清掉悬空 pending 并推空列表，客户端自动关屏。
	 *
	 * <p>玩家不在线、不在 pending 选线态、或客户端无通道时静默跳过（不产生任何副作用）。
	 */
	public static void notifyLinesChanged(UUID ownerId) {
		if (ownerId == null) {
			return;
		}
		try {
			MinecraftServer server = MemoryLineManager.currentServer();
			if (server == null) {
				return;
			}
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(ownerId);
			if (player == null || player.isRemoved()) {
				return;
			}
			if (!MemoryLineState.isPending(ownerId)) {
				return;
			}
			if (!ServerPlayNetworking.canSend(player, ModNetworking.S2C_MEMORY_LINE_LIST)) {
				return;
			}
			List<MemoryLineState.Line> lines = MemoryLineState.linesOf(ownerId);
			boolean stillPending = !lines.isEmpty();
			if (!stillPending) {
				MemoryLineState.markPending(ownerId, false);
			}
			MemoryLineListS2CPacket.send(player, lines, stillPending);
			ExistenceOrNothingness.LOGGER.info("[{}] {} 的记忆线已变化，已向选线界面推送刷新（剩 {} 条）",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), lines.size());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线变更刷新界面异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 有通道才发包；客户端未装本模组时静默跳过。 */
	private static void pushLineList(ServerPlayerEntity player, List<MemoryLineState.Line> lines,
									 boolean pending) {
		if (player == null) {
			return;
		}
		if (!ServerPlayNetworking.canSend(player, ModNetworking.S2C_MEMORY_LINE_LIST)) {
			return;
		}
		MemoryLineListS2CPacket.send(player, lines, pending);
	}

	// ------------------------------------------------------------------
	// 事件与延迟补发
	// ------------------------------------------------------------------

	/**
	 * 死亡拦截：返回 {@code false} 取消本次死亡。
	 *
	 * <p>注意：本方法只决定本监听器的返回值；同事件上的其它监听器（本体死亡处理、
	 * 铃、鬼域附属等）按注册顺序各自执行，集成时由入口类统一协调注册顺序。
	 */
	private static boolean onAllowDeath(LivingEntity entity, DamageSource source, float amount) {
		if (!(entity instanceof ServerPlayerEntity player)) {
			return true;
		}
		UUID id = player.getUuid();
		try {
			// 放弃复活的 kill()：放行，走原版死亡与掉落
			if (FORCE_DEATH.contains(id)) {
				return true;
			}
			// 已在选线界面（pending）：维持取消、血拉回 1，不重复发包 / 不重开界面
			if (MemoryLineState.isPending(id)) {
				keepAlive(player);
				return false;
			}
			if (!hasRevivableLine(player)) {
				return true;
			}
			keepAlive(player);
			MemoryLineState.markPending(id, true);
			beginSelection(player);
			return false;
		} catch (Throwable t) {
			// 拦截器自身异常时放行正常死亡，绝不能把玩家卡死在 0 血
			ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线死亡拦截异常，放行本次死亡",
					ExistenceOrNothingness.MOD_ID, t);
			return true;
		}
	}

	/** 取消死亡后把玩家维持在可操作的 1 血，并清掉火与摔落。 */
	private static void keepAlive(ServerPlayerEntity player) {
		player.setHealth(REVIVE_HEALTH);
		player.extinguish();
		player.fallDistance = 0.0F;
	}

	/** 重登延迟补发：到点后玩家仍在线、仍 pending 才发；线没了就清悬空 pending。 */
	private static void tickJoinResend(MinecraftServer server) {
		if (server == null || JOIN_RESEND.isEmpty()) {
			return;
		}
		var iterator = JOIN_RESEND.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Integer> entry = iterator.next();
			int left = entry.getValue() - 1;
			if (left > 0) {
				entry.setValue(left);
				continue;
			}
			iterator.remove();
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(entry.getKey());
			if (player == null || player.isRemoved()) {
				continue;
			}
			try {
				if (!MemoryLineState.isPending(player.getUuid())) {
					continue;
				}
				if (hasRevivableLine(player)) {
					beginSelection(player);
				} else {
					MemoryLineState.markPending(player.getUuid(), false);
					ExistenceOrNothingness.LOGGER.info("[{}] {} 重登后待复活名单已无线，清除 pending",
							ExistenceOrNothingness.MOD_ID, player.getName().getString());
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 重登补发记忆线列表异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
	}
}
