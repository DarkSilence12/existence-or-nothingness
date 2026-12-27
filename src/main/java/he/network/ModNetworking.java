package he.network;

import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.skill.AddonSkillRouter;
import he.skill.WuwenHearing;
import he.skill.WuxingSkillController;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 自定义网络包。
 *
 * <p>神秘复苏没有给附属模组提供「附加技能状态同步」的 API，
 * 所以这里用 Fabric 自带网络，只传最小数据（1 个字节 / 一组 int），
 * 客户端只发按键意图，真正的判定全部在服务端做。
 *
 * <h2>键位对照（全部是本体已经注册好的键，本模组不新建任何键位）</h2>
 * <pre>
 *   K  打开/关闭鬼域     本体 toggleGhostDomain + 本模组的 GhostDomainExtension
 *   J  触发袭击           -> ACTION_ATTACK（无形鬼的 J 走 C2S_WUXING_VANISH）
 *   V  鬼域：技能一       -> ACTION_TOGGLE_BLIND（无视）/ ACTION_TOGGLE_DEAFEN（无闻）
 *   G  鬼域：技能二       -> ACTION_PERCEPTION
 *   N  鬼域：技能三       -> ACTION_TENTH
 * </pre>
 *
 * <p>额外的 {@code c2s_hearing / s2c_hearing} 只服务无闻鬼：
 * 前者上报主音量是否为 0，后者下发「感受」的剩余时长。
 *
 * @author 长河
 * @license MIT
 */
public final class ModNetworking {

	/** C2S：客户端按键意图。参数 1 字节 action。 */
	public static final Identifier C2S_SKILL = new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_skill");

	/**
	 * S2C：感受的「可见目标」实体 ID 列表 + 剩余时长（tick）。
	 *
	 * <p>时长用剩余值而不是固定值：服务端每秒补发一次，客户端按剩余时长计时，
	 * 10 秒到点自动结束；时长 -1 表示<b>立即结束</b>（收起鬼域时用）。
	 */
	public static final Identifier S2C_VISION = new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_vision");

	/**
	 * C2S：玩家的主音量是否为 0（1 字节 boolean）。
	 *
	 * <p>主音量是客户端私有选项，服务端读不到；无闻鬼的「打不到无声者」
	 * 必须有这个信号才能在多人和单人里都成立。
	 */
	public static final Identifier C2S_HEARING = new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_hearing");

	/**
	 * S2C：无闻鬼「感受」的剩余时长（tick）；-1 表示立即结束。
	 */
	public static final Identifier S2C_HEARING = new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_hearing");

	// ---------------- action 常量 ----------------
	public static final byte ACTION_TOGGLE_BLIND = 1;
	public static final byte ACTION_PERCEPTION = 2;
	public static final byte ACTION_TENTH = 3;
	public static final byte ACTION_ATTACK = 4;
	/** 无闻鬼七级：断听（切换型叠加）。 */
	public static final byte ACTION_TOGGLE_DEAFEN = 5;
	/** 无念鬼四级：断念（单点封印）。 */
	public static final byte ACTION_WUNIAN_BREAK = 6;
	/** 无念鬼七级：沉寂（范围封印）。 */
	public static final byte ACTION_WUNIAN_SILENCE = 7;
	/** 无形鬼四级：放逐（关进虚无）。 */
	public static final byte ACTION_WUXING_BANISH = 8;
	/** 无形鬼七级：抹除（按差值叠层）。 */
	public static final byte ACTION_WUXING_ERASE = 9;
	/** 无我鬼袭击：抹除意识。 */
	public static final byte ACTION_WUWO_ERASE = 13;
	/** 无我鬼四级：失我（6 秒代打）。 */
	public static final byte ACTION_WUWO_BORROW = 14;
	/** 无我鬼七级：丢失自我。 */
	public static final byte ACTION_WUWO_SELFLESS = 15;
	/** 鬼相 V：用当前相那只鬼的 V。 */
	public static final byte ACTION_GUIXIANG_V = 20;
	/** 鬼相 G：用当前相那只鬼的 G。 */
	public static final byte ACTION_GUIXIANG_G = 21;
	/** 鬼相 N：用当前相那只鬼的 N。 */
	public static final byte ACTION_GUIXIANG_N = 22;
	/** 鬼相自动桥：先登记目标鬼，随后本体技能包到达时按目标鬼查主鬼。 */
	public static final byte ACTION_GUIXIANG_ARM = 23;
	/** 鬼母 N：记忆重启。 */
	public static final byte ACTION_GUIMU_N = 24;
	/** 鬼母 V：记忆抹除。 */
	public static final byte ACTION_GUIMU_V = 25;
	/** 鬼母 G：回忆杀。 */
	public static final byte ACTION_GUIMU_G = 26;
	/** 鬼母潜行袭击：打开记忆基地 UI，不进入技能锁 / 引导判定。 */
	public static final byte ACTION_GUIMU_MEMORY = 27;

	/**
	 * S2C：鬼相状态。
	 *
	 * <p>参数：active / type / level / 解除剩余 tick / 无面 / 红域层数 /
	 * 战斗或流程提示 / 鬼相复苏值 / 是否主鬼。
	 */
	public static final Identifier S2C_GUIXIANG =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_guixiang");

	/**
	 * S2C：鬼母面板状态。
	 *
	 * <p>参数：是否主鬼 / 是否已觉醒（存在异类 + 鬼母）。
	 * 只影响驾驭面板的类型替换，不影响真实鬼类型和技能判定。
	 */
	public static final Identifier S2C_GUIMU_AWAKENED =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_guimu_awakened");

	/** S2C：无我鬼的操控权压制（percent + 是否放行「使用」键）。 */
	public static final Identifier S2C_WUWO_CTRL =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_wuwo_ctrl");

	/** S2C：无我鬼 12 秒爆发开关（1 字节）。 */
	public static final Identifier S2C_WUWO_BURST =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_wuwo_burst");

	/** S2C：失我结束后的 3 秒操控不稳（tick 数）。 */
	public static final Identifier S2C_WUWO_UNSTABLE =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_wuwo_unstable");

	/**
	 * C2S：无形鬼的 J（抹去身形）。
	 *
	 * <p>比其他鬼的按键多两个字节：出手瞬间的移动键前后 / 左右
	 * （值 = 输入 × 100，服务端按玩家朝向换算成世界方向）。
	 * J 不造成伤害、可以空放，这两个字节只决定位移方向。
	 */
	public static final Identifier C2S_WUXING_VANISH =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_wuxing_vanish");

	/**
	 * S2C：某个玩家的「身形消失度」（0~100）。
	 *
	 * <p>客户端只拿来做身体透明渲染；服务端每秒只在变化时下发一次。
	 */
	public static final Identifier S2C_WUXING_FORM =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_wuxing_form");

	/**
	 * S2C：无念鬼「操作失灵」的当前百分比（0~45）。
	 *
	 * <p>服务端按「等级 + 复苏进度」算出概率，每秒只在变化时下发一次；
	 * 客户端据此吞按键。0 表示恢复正常（没驾驭无念鬼 / 驾驭但完全没复苏）。
	 */
	public static final Identifier S2C_CONTROL = new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_control");

	/** C2S：铃的客户端按键（1 字节 action）。 */
	public static final Identifier C2S_BELL = new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_bell");
	/** 铃：切换念头（潜行 + 手持铃 + 鬼域技能一）。 */
	public static final byte BELL_ACTION_CYCLE = 10;
	/** 铃：记录巅峰（潜行 + 手持铃 + 鬼域技能二）。 */
	public static final byte BELL_ACTION_RECORD = 11;
	/** 铃：念头向后切（潜行 + 手持铃 + 鬼域技能三）。 */
	public static final byte BELL_ACTION_CYCLE_BACK = 16;

	/**
	 * S2C：这个玩家是不是异类（1 字节 boolean）。
	 *
	 * <p>异类视觉已经不用状态效果了，改成玩家 NBT 标签 {@code eon_anomaly}；
	 * 客户端读不到服务端 NBT，所以由服务端每秒同步一次（变化时立刻补发）。
	 */
	public static final Identifier S2C_ANOMALY = new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_anomaly");

	/**
	 * S2C：手里拿着「写着某个失踪者名字的灵异照片」时，下发那个虚影（死档点投影）的位置。
	 *
	 * <p>参数：boolean 是否追踪；String 维度 id；BlockPos 死档点；int 虚影实体 id
	 * （-1 = 当前没加载，客户端只画 HUD 不描边）；String 失踪者名字。
	 *
	 * <p>死档点坐标存在服务端 {@code WuwoRealm.Lost} 里，所以<b>区块没加载、
	 * 人还没走到</b>的时候也能指路；等区块加载、拿到实体 id 之后，
	 * 客户端再给那个虚影描一圈紫色轮廓。
	 */
	public static final Identifier S2C_ECHO_TRACK =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_echo_track");

	/** C2S：从面板进入某人的某一段记忆（UUID + 段索引）。 */
	public static final Identifier C2S_MEMORY_ENTER =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_memory_enter");

	/** S2C：记忆面板的「玩家 → 时间段」索引。 */
	public static final Identifier S2C_MEMORY_OVERVIEW =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_memory_overview");

	/** S2C：打开鬼母记忆基地 UI（是否在基地内 + 地块序号）。 */
	public static final Identifier S2C_GUIMU_MEMORY_UI =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_guimu_memory_ui");

	/** C2S：记忆基地 UI 的动作（0=进自己的，1=离开，2=别人的记忆）。 */
	public static final Identifier C2S_GUIMU_MEMORY_ACTION =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_guimu_memory_action");

	/**
	 * C2S：聊天可点按钮 / 客户端本地命令触发的「别人的记忆」授权动作
	 * （{@code byte action} + {@code String target}，action 见 GuimuMemoryAccess.ACTION_*）。
	 */
	public static final Identifier C2S_GUIMU_MEMORY_ACCESS =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_guimu_memory_access");

	/** S2C：记忆线列表（死亡时自动打开的选线界面）。 */
	public static final Identifier S2C_MEMORY_LINE_LIST =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_memory_line_list");

	// ---------------- 鬼相 · 化相面板（1.20.55，仅存在异类） ----------------

	/** C2S：请求打开鬼相·化相面板（无负载）。 */
	public static final Identifier C2S_GUIXIANG_OPEN =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_guixiang_open");

	/** C2S：点选名册中的某一只厉鬼（String type，最长 64）。 */
	public static final Identifier C2S_GUIXIANG_SELECT =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_guixiang_select");

	/** C2S：面板解除化相（无负载；仅存在异类，立即 end）。 */
	public static final Identifier C2S_GUIXIANG_END =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_guixiang_end");

	/** C2S：面板「对准/手持目标化相」入口（无负载；走原 tryBegin 门槛）。 */
	public static final Identifier C2S_GUIXIANG_TARGET =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_guixiang_target");

	/** S2C：鬼相·化相面板快照（当前化相状态 + 鬼相等级 + 持久化名册）。 */
	public static final Identifier S2C_GUIXIANG_ROSTER =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_guixiang_roster");

	/** C2S：记忆线界面的动作（{@code byte action} + 可选 {@code VarInt 线序号}）。 */
	public static final Identifier C2S_MEMORY_LINE_ACTION =
			new Identifier(ExistenceOrNothingness.MOD_ID, "c2s_memory_line_action");

	/** S2C：某条记忆线记录时刻的背包快照（{@code VarInt 线序号 + String 背包 SNBT}）。 */
	public static final Identifier S2C_MEMORY_LINE_INVENTORY =
			new Identifier(ExistenceOrNothingness.MOD_ID, "s2c_memory_line_inventory");

	/** 巅峰记录包的每玩家冷却（tick）：10 tick = 0.5 秒，远低于正常手动记录节奏。 */
	private static final int BELL_RECORD_COOLDOWN_TICKS = 10;
	/** 每玩家上次放行巅峰记录的服务端 tick；只在服务端主线程读写，无需并发保护。 */
	private static final Map<UUID, Long> LAST_BELL_RECORD_TICK = new HashMap<>();
	/** 每玩家上次输出限流告警的 tick，避免刷包时告警日志洪泛。 */
	private static final Map<UUID, Long> LAST_BELL_RECORD_WARN_TICK = new HashMap<>();

	private ModNetworking() {
	}

	/**
	 * 巅峰记录的每玩家限流：距上次放行不足 {@link #BELL_RECORD_COOLDOWN_TICKS} tick 时拒绝。
	 *
	 * <p>仅在服务端主线程（{@code server.execute}）调用，Map 无需并发保护。
	 * 被拒包直接丢弃；告警按玩家每秒最多一条，避免刷包把日志刷爆。
	 *
	 * @return true 表示本次放行；false 表示冷却中，调用方应丢弃该包
	 */
	private static boolean tryAcquireBellRecord(ServerPlayerEntity player, long nowTick) {
		UUID id = player.getUuid();
		Long last = LAST_BELL_RECORD_TICK.get(id);
		if (last != null && nowTick - last < BELL_RECORD_COOLDOWN_TICKS) {
			Long lastWarn = LAST_BELL_RECORD_WARN_TICK.get(id);
			if (lastWarn == null || nowTick - lastWarn >= 20L) {
				LAST_BELL_RECORD_WARN_TICK.put(id, nowTick);
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 丢弃 {} 冷却内的巅峰记录包（{}tick 内重复，action=BELL_ACTION_RECORD）",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(),
						BELL_RECORD_COOLDOWN_TICKS);
			}
			return false;
		}
		LAST_BELL_RECORD_TICK.put(id, nowTick);
		return true;
	}

	/** 服务端注册接收器。在通用入口调用。 */
	public static void registerServer() {
		// 巅峰记录限流状态的生命周期清理：断线移除、停服清空，避免跨世界 / 重连残留串状态
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			if (handler.player != null) {
				UUID id = handler.player.getUuid();
				LAST_BELL_RECORD_TICK.remove(id);
				LAST_BELL_RECORD_WARN_TICK.remove(id);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			LAST_BELL_RECORD_TICK.clear();
			LAST_BELL_RECORD_WARN_TICK.clear();
		});

		ServerPlayNetworking.registerGlobalReceiver(C2S_SKILL, (server, player, handler, buf, sender) -> {
			// 长度守卫：本包固定 1 字节 action，截断包直接丢弃，避免 readByte 越界
			if (!buf.isReadable()) {
				return;
			}
			// 网络线程不能直接改世界状态，切回主线程
			byte action = buf.readByte();
			// 逐包诊断日志降为 DEBUG：控制器内已有施法结果 INFO 审计，这里逐键 info 会刷屏
			ExistenceOrNothingness.LOGGER.debug("[EON] 服务端收到技能包 action={} 来自 {}",
					action, player.getName().getString());
			server.execute(() -> AddonSkillRouter.onClientAction(player, action));
		});

		ServerPlayNetworking.registerGlobalReceiver(C2S_HEARING,
				(server, player, handler, buf, sender) -> {
					// 长度守卫：本包固定 1 字节 boolean，截断包直接丢弃，避免 readBoolean 越界
					if (!buf.isReadable()) {
						return;
					}
					boolean muted = buf.readBoolean();
					server.execute(() -> WuwenHearing.setSoundOff(player, muted));
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_WUXING_VANISH,
				(server, player, handler, buf, sender) -> {
					// 长度守卫：本包固定 2 字节（前后 / 左右），截断包直接丢弃，避免 readByte 越界
					if (!buf.isReadable(2)) {
						return;
					}
					float forward = buf.readByte() / 100.0f;
					float sideways = buf.readByte() / 100.0f;
					server.execute(() -> {
						boolean wuxingCurrent = he.skill.WuxingRoute.isWuxingCurrent(player);
						boolean copiedWuxing = he.skill.GuiXiangState.copiedLevel(
								player, ExistenceOrNothingness.WUXING_GHOST) > 0;
						// 防伪造：当前生效的鬼必须是无形鬼（主鬼、手里的碎片，或鬼相化成了无形鬼）
						if (!wuxingCurrent && !copiedWuxing) {
							return;
						}
						// 收编进 AddonSkillRouter 统一闸门：异类硬直 / 放逐 / 意识空白 / 封印，
						// 与 C2S_SKILL 走的 onClientAction 共用 isActionBlocked。封印豁免集合与上面
						// 防伪造放行集合严格一致：主鬼/手里碎片的无形鬼（wuxingCurrent），或鬼相化成无形鬼（copiedWuxing）。
						if (AddonSkillRouter.isActionBlocked(player,
								wuxingCurrent || copiedWuxing)) {
							return;
						}
						WuxingSkillController.vanish(player, forward, sideways);
					});
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_BELL,
				(server, player, handler, buf, sender) -> {
					// 长度守卫：本包首字节固定 1 字节 action，截断包直接丢弃，避免 readByte 越界
					if (!buf.isReadable()) {
						return;
					}
					byte action = buf.readByte();
					server.execute(() -> {
						if (action == BELL_ACTION_CYCLE) {
							// 潜行 + 手持铃 + 鬼域技能一：念头向前切。
							// 旧版「潜行 + 铃键 = 记录巅峰」已改由技能二负责，这里不再混判。
							BellActions.cycleMode(player);
						} else if (action == BELL_ACTION_CYCLE_BACK) {
							// 潜行 + 手持铃 + 鬼域技能三：念头向后切。
							BellActions.cycleModeBack(player);
						} else if (action == BELL_ACTION_RECORD) {
							// 每玩家 10tick 冷却：冷却内的刷包直接丢弃，避免 recordPeak 全量 NBT + JSON 同步写盘
							if (tryAcquireBellRecord(player, server.getTicks())) {
								BellActions.recordPeak(player);
							}
						}
					});
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_MEMORY_ENTER,
				(server, player, handler, buf, sender) -> {
					// 长度守卫：UUID 固定 16 字节，其后至少 1 字节 VarInt；截断包直接丢弃
					if (!buf.isReadable(16)) {
						return;
					}
					java.util.UUID target = buf.readUuid();
					if (!buf.isReadable()) {
						return;
					}
					int index = buf.readVarInt();
					server.execute(() -> he.skill.memory.MemoryUi.enter(player, target, index));
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_GUIMU_MEMORY_ACTION,
				(server, player, handler, buf, sender) -> {
					if (!buf.isReadable()) {
						return;
					}
					byte action = buf.readByte();
					server.execute(() -> he.skill.memory.GuimuMemoryUi.handleAction(player, action));
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_MEMORY_LINE_ACTION,
				(server, player, handler, buf, sender) -> {
					// 长度守卫：首字节固定 1 字节 action，其后 VarInt 可选
					if (!buf.isReadable()) {
						return;
					}
					byte action = buf.readByte();
					int index = buf.isReadable() ? buf.readVarInt() : -1;
					server.execute(() -> he.skill.memory.MemoryLineUi.handleAction(player, action, index));
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_GUIMU_MEMORY_ACCESS,
				(server, player, handler, buf, sender) -> {
					// 长度守卫：1 字节 action + 可选短字符串 target（玩家名）
					if (!buf.isReadable()) {
						return;
					}
					int action;
					String target;
					try {
						action = buf.readByte();
						target = buf.isReadable() ? buf.readString(64) : "";
					} catch (Throwable throwable) {
						return;
					}
					final String targetName = target;
					server.execute(() -> he.skill.memory.GuimuMemoryAccess.handleClientAction(player, action, targetName));
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_GUIXIANG_OPEN,
				(server, player, handler, buf, sender) ->
						server.execute(() -> he.skill.GuiXiangPanelUi.open(player)));

		ServerPlayNetworking.registerGlobalReceiver(C2S_GUIXIANG_SELECT,
				(server, player, handler, buf, sender) -> {
					// 长度守卫 + 字符串上限：截断 / 畸形包直接丢弃
					if (!buf.isReadable()) {
						return;
					}
					String type;
					try {
						type = buf.readString(64);
					} catch (Throwable throwable) {
						return;
					}
					final String selected = type;
					server.execute(() -> he.skill.GuiXiangPanelUi.handleSelect(player, selected));
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_GUIXIANG_END,
				(server, player, handler, buf, sender) ->
						server.execute(() -> he.skill.GuiXiangPanelUi.handleEnd(player)));

		ServerPlayNetworking.registerGlobalReceiver(C2S_GUIXIANG_TARGET,
				(server, player, handler, buf, sender) ->
						server.execute(() -> he.skill.GuiXiangPanelUi.handleTarget(player)));
	}

	// ---------------- 服务端发包 ----------------

	/**
	 * 下发感受视野。
	 *
	 * @param ids           实体 id 数组
	 * @param durationTicks 剩余时长（tick），客户端按它倒计时
	 */
	public static void sendVision(ServerPlayerEntity player, int[] ids, int durationTicks) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(durationTicks);
		buf.writeVarInt(ids.length);
		for (int id : ids) {
			buf.writeVarInt(id);
		}
		ServerPlayNetworking.send(player, S2C_VISION, buf);
	}

	/** 立即结束感受（收起鬼域 / 玩家退出时）。 */
	public static void stopVision(ServerPlayerEntity player) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(-1);
		buf.writeVarInt(0);
		ServerPlayNetworking.send(player, S2C_VISION, buf);
	}

	/**
	 * 下发无闻鬼「感受」的剩余时长。
	 *
	 * @param durationTicks 剩余 tick；服务端每秒补发一次
	 */
	public static void sendHearing(ServerPlayerEntity player, int durationTicks) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(durationTicks);
		ServerPlayNetworking.send(player, S2C_HEARING, buf);
	}

	/** 立即结束感受。 */
	public static void stopHearing(ServerPlayerEntity player) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(-1);
		ServerPlayNetworking.send(player, S2C_HEARING, buf);
	}

	/**
	 * 下发无念鬼的操作失灵百分比。
	 *
	 * @param percent 0~45；0 表示恢复正常
	 */
	public static void sendControl(ServerPlayerEntity player, int percent) {
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(Math.max(0, percent));
		ServerPlayNetworking.send(player, S2C_CONTROL, buf);
	}

	/**
	 * 下发「这个玩家是不是异类」。
	 *
	 * <p>变化时立刻发，平时每秒补一次，客户端断线后也不会残留旧状态。
	 */
	public static void sendAnomaly(ServerPlayerEntity player, boolean anomaly) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeBoolean(anomaly);
		ServerPlayNetworking.send(player, S2C_ANOMALY, buf);
	}

	/**
	 * 下发虚影追踪目标。
	 *
	 * @param dimensionId 死档点所在维度（{@code minecraft:overworld} 这种字符串）
	 * @param spot        死档点（虚影站的位置）
	 * @param echoEntityId 虚影实体 id；{@code -1} 表示区块还没加载、只给坐标
	 * @param name        失踪者名字（照片上的名字）
	 */
	public static void sendEchoTrack(ServerPlayerEntity player, String dimensionId,
									 BlockPos spot, int echoEntityId, String name) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeBoolean(true);
		buf.writeString(dimensionId == null ? "" : dimensionId);
		buf.writeBlockPos(spot == null ? BlockPos.ORIGIN : spot);
		buf.writeVarInt(echoEntityId);
		buf.writeString(name == null ? "" : name);
		ServerPlayNetworking.send(player, S2C_ECHO_TRACK, buf);
	}

	/** 收起虚影追踪（照片换走 / 目标被救回来了）。 */
	public static void clearEchoTrack(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeBoolean(false);
		ServerPlayNetworking.send(player, S2C_ECHO_TRACK, buf);
	}

	/**
	 * 下发无我鬼的操控权压制。
	 *
	 * @param percent  0~100；100 = 完全不能操作
	 * @param allowUse 是否放行「使用」键（丢失自我时唯一能做的动作是摇铃）
	 */
	public static void sendWuwoControl(ServerPlayerEntity player, int percent, boolean allowUse) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(Math.max(0, Math.min(100, percent)));
		buf.writeBoolean(allowUse);
		ServerPlayNetworking.send(player, S2C_WUWO_CTRL, buf);
	}

	/** 下发 12 秒爆发的开关。 */
	public static void sendWuwoBurst(ServerPlayerEntity player, boolean bursting) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeBoolean(bursting);
		ServerPlayNetworking.send(player, S2C_WUWO_BURST, buf);
	}

	/** 下发失我结束后的 3 秒操控不稳。 */
	public static void sendWuwoUnstable(ServerPlayerEntity player, int ticks) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeVarInt(Math.max(0, ticks));
		ServerPlayNetworking.send(player, S2C_WUWO_UNSTABLE, buf);
	}

	/**
	 * 下发某个玩家的身形消失度。
	 *
	 * @param viewer  收包的人
	 * @param target  被同步的玩家
	 * @param percent 0~100
	 */
	public static void sendForm(ServerPlayerEntity viewer, java.util.UUID target, int percent) {		if (viewer == null || target == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeUuid(target);
		buf.writeByte(Math.max(0, Math.min(100, percent)));
		ServerPlayNetworking.send(viewer, S2C_WUXING_FORM, buf);
	}

	/**
	 * 下发鬼相状态。
	 */
	public static void sendGuiXiang(ServerPlayerEntity player, boolean active, String type,
									int level, int remaining, boolean unmasked, int redLevel,
									String hint, int revival, boolean main, boolean existenceAnomaly) {
		if (player == null) {
			return;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeBoolean(active);
		buf.writeString(type == null ? "" : type);
		buf.writeVarInt(Math.max(0, level));
		buf.writeVarInt(Math.max(0, remaining));
		buf.writeBoolean(unmasked);
		buf.writeVarInt(Math.max(0, redLevel));
		buf.writeString(hint == null ? "" : hint);
		buf.writeVarInt(Math.max(0, revival));
		buf.writeBoolean(main);
		buf.writeBoolean(existenceAnomaly);
		ServerPlayNetworking.send(player, S2C_GUIXIANG, buf);
	}

	public static void init() {
		registerServer();
		ExistenceOrNothingness.LOGGER.info("[{}] 网络通道注册完成", ExistenceOrNothingness.MOD_ID);
	}
}
