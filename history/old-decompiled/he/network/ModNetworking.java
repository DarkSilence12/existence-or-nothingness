package he.network;

import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.skill.AddonSkillRouter;
import he.skill.WuwenHearing;
import he.skill.WuxingSkillController;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.class_2338;
import net.minecraft.class_2540;
import net.minecraft.class_2960;
import net.minecraft.class_3222;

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
	public static final class_2960 C2S_SKILL = new class_2960(ExistenceOrNothingness.MOD_ID, "c2s_skill");

	/**
	 * S2C：感受的「可见目标」实体 ID 列表 + 剩余时长（tick）。
	 *
	 * <p>时长用剩余值而不是固定值：服务端每秒补发一次，客户端按剩余时长计时，
	 * 10 秒到点自动结束；时长 -1 表示<b>立即结束</b>（收起鬼域时用）。
	 */
	public static final class_2960 S2C_VISION = new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_vision");

	/**
	 * C2S：玩家的主音量是否为 0（1 字节 boolean）。
	 *
	 * <p>主音量是客户端私有选项，服务端读不到；无闻鬼的「打不到无声者」
	 * 必须有这个信号才能在多人和单人里都成立。
	 */
	public static final class_2960 C2S_HEARING = new class_2960(ExistenceOrNothingness.MOD_ID, "c2s_hearing");

	/**
	 * S2C：无闻鬼「感受」的剩余时长（tick）；-1 表示立即结束。
	 */
	public static final class_2960 S2C_HEARING = new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_hearing");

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

	/** S2C：无我鬼的操控权压制（percent + 是否放行「使用」键）。 */
	public static final class_2960 S2C_WUWO_CTRL =
			new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_wuwo_ctrl");

	/** S2C：无我鬼 12 秒爆发开关（1 字节）。 */
	public static final class_2960 S2C_WUWO_BURST =
			new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_wuwo_burst");

	/** S2C：失我结束后的 3 秒操控不稳（tick 数）。 */
	public static final class_2960 S2C_WUWO_UNSTABLE =
			new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_wuwo_unstable");

	/**
	 * C2S：无形鬼的 J（抹去身形）。
	 *
	 * <p>比其他鬼的按键多两个字节：出手瞬间的移动键前后 / 左右
	 * （值 = 输入 × 100，服务端按玩家朝向换算成世界方向）。
	 * J 不造成伤害、可以空放，这两个字节只决定位移方向。
	 */
	public static final class_2960 C2S_WUXING_VANISH =
			new class_2960(ExistenceOrNothingness.MOD_ID, "c2s_wuxing_vanish");

	/**
	 * S2C：某个玩家的「身形消失度」（0~100）。
	 *
	 * <p>客户端只拿来做身体透明渲染；服务端每秒只在变化时下发一次。
	 */
	public static final class_2960 S2C_WUXING_FORM =
			new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_wuxing_form");

	/**
	 * S2C：无念鬼「操作失灵」的当前百分比（0~45）。
	 *
	 * <p>服务端按「等级 + 复苏进度」算出概率，每秒只在变化时下发一次；
	 * 客户端据此吞按键。0 表示恢复正常（没驾驭无念鬼 / 驾驭但完全没复苏）。
	 */
	public static final class_2960 S2C_CONTROL = new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_control");

	/** C2S：铃的客户端按键（1 字节 action）。 */
	public static final class_2960 C2S_BELL = new class_2960(ExistenceOrNothingness.MOD_ID, "c2s_bell");
	/** 铃：切换念头（默认 B）。 */
	public static final byte BELL_ACTION_CYCLE = 10;
	/** 铃：记录巅峰（独立键位，默认 P；旧版 Shift+铃键仍然兼容）。 */
	public static final byte BELL_ACTION_RECORD = 11;
	/** 铃：摇第五声（异类专属念头，右键铃触发）。 */
	public static final byte BELL_ACTION_FIFTH = 12;
	/** 轮盘直选念头：后面跟一个 BellMode 的序号。 */
	public static final byte BELL_ACTION_SET_MODE = 13;

	/** C2S：异类四相切换（没有参数，切到下一相）。 */
	public static final class_2960 C2S_ANOMALY_PHASE =
			new class_2960(ExistenceOrNothingness.MOD_ID, "c2s_anomaly_phase");

	/**
	 * S2C：这个玩家是不是异类（1 字节 boolean）。
	 *
	 * <p>异类视觉已经不用状态效果了，改成玩家 NBT 标签 {@code eon_anomaly}；
	 * 客户端读不到服务端 NBT，所以由服务端每秒同步一次（变化时立刻补发）。
	 */
	public static final class_2960 S2C_ANOMALY = new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_anomaly");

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
	public static final class_2960 S2C_ECHO_TRACK =
			new class_2960(ExistenceOrNothingness.MOD_ID, "s2c_echo_track");

	private ModNetworking() {
	}

	/** 服务端注册接收器。在通用入口调用。 */
	public static void registerServer() {
		ServerPlayNetworking.registerGlobalReceiver(C2S_SKILL, (server, player, handler, buf, sender) -> {
			// 网络线程不能直接改世界状态，切回主线程
			byte action = buf.readByte();
			ExistenceOrNothingness.LOGGER.info("[EON] 服务端收到技能包 action={} 来自 {}",
					action, player.method_5477().getString());
			server.execute(() -> AddonSkillRouter.onClientAction(player, action));
		});

		ServerPlayNetworking.registerGlobalReceiver(C2S_HEARING,
				(server, player, handler, buf, sender) -> {
					boolean muted = buf.readBoolean();
					server.execute(() -> WuwenHearing.setSoundOff(player, muted));
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_WUXING_VANISH,
				(server, player, handler, buf, sender) -> {
					float forward = buf.readByte() / 100.0f;
					float sideways = buf.readByte() / 100.0f;
					server.execute(() -> {
						// 防伪造：当前生效的鬼必须是无形鬼（主鬼或手里的碎片）
						if (he.skill.WuxingRoute.isWuxingCurrent(player)) {
							WuxingSkillController.vanish(player, forward, sideways);
						}
					});
				});

		ServerPlayNetworking.registerGlobalReceiver(C2S_ANOMALY_PHASE,
				(server, player, handler, buf, sender) ->
						server.execute(() -> he.ritual.AnomalyPhase.switchNext(player)));

		ServerPlayNetworking.registerGlobalReceiver(C2S_BELL,
				(server, player, handler, buf, sender) -> {
					byte action = buf.readByte();
					int mode = buf.isReadable() ? buf.readUnsignedByte() : -1;
					server.execute(() -> {
						if (action == BELL_ACTION_FIFTH) {
							he.bell.FifthBell.trigger(player, player.method_6047());
						} else if (action == BELL_ACTION_SET_MODE) {
							// 轮盘直选：序号就是 BellMode 的 ordinal
							BellActions.setMode(player, mode);
						} else if (action == BELL_ACTION_CYCLE) {
							// 旧习惯兜底：老版本用「潜行 + 铃键」记录巅峰，
							// 客户端没读到潜行键时按这个分支处理，现在保留兼容。
							if (player.method_5715()) {
								BellActions.recordPeak(player);
							} else {
								BellActions.cycleMode(player);
							}
						} else if (action == BELL_ACTION_RECORD) {
							BellActions.recordPeak(player);
						}
					});
				});
	}

	// ---------------- 服务端发包 ----------------

	/**
	 * 下发感受视野。
	 *
	 * @param ids           实体 id 数组
	 * @param durationTicks 剩余时长（tick），客户端按它倒计时
	 */
	public static void sendVision(class_3222 player, int[] ids, int durationTicks) {
		class_2540 buf = PacketByteBufs.create();
		buf.method_10804(durationTicks);
		buf.method_10804(ids.length);
		for (int id : ids) {
			buf.method_10804(id);
		}
		ServerPlayNetworking.send(player, S2C_VISION, buf);
	}

	/** 立即结束感受（收起鬼域 / 玩家退出时）。 */
	public static void stopVision(class_3222 player) {
		class_2540 buf = PacketByteBufs.create();
		buf.method_10804(-1);
		buf.method_10804(0);
		ServerPlayNetworking.send(player, S2C_VISION, buf);
	}

	/**
	 * 下发无闻鬼「感受」的剩余时长。
	 *
	 * @param durationTicks 剩余 tick；服务端每秒补发一次
	 */
	public static void sendHearing(class_3222 player, int durationTicks) {
		class_2540 buf = PacketByteBufs.create();
		buf.method_10804(durationTicks);
		ServerPlayNetworking.send(player, S2C_HEARING, buf);
	}

	/** 立即结束感受。 */
	public static void stopHearing(class_3222 player) {
		class_2540 buf = PacketByteBufs.create();
		buf.method_10804(-1);
		ServerPlayNetworking.send(player, S2C_HEARING, buf);
	}

	/**
	 * 下发无念鬼的操作失灵百分比。
	 *
	 * @param percent 0~45；0 表示恢复正常
	 */
	public static void sendControl(class_3222 player, int percent) {
		class_2540 buf = PacketByteBufs.create();
		buf.method_10804(Math.max(0, percent));
		ServerPlayNetworking.send(player, S2C_CONTROL, buf);
	}

	/**
	 * 下发「这个玩家是不是异类」。
	 *
	 * <p>变化时立刻发，平时每秒补一次，客户端断线后也不会残留旧状态。
	 */
	public static void sendAnomaly(class_3222 player, boolean anomaly) {
		if (player == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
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
	public static void sendEchoTrack(class_3222 player, String dimensionId,
									 class_2338 spot, int echoEntityId, String name) {
		if (player == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
		buf.writeBoolean(true);
		buf.method_10814(dimensionId == null ? "" : dimensionId);
		buf.method_10807(spot == null ? class_2338.field_10980 : spot);
		buf.method_10804(echoEntityId);
		buf.method_10814(name == null ? "" : name);
		ServerPlayNetworking.send(player, S2C_ECHO_TRACK, buf);
	}

	/** 收起虚影追踪（照片换走 / 目标被救回来了）。 */
	public static void clearEchoTrack(class_3222 player) {
		if (player == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
		buf.writeBoolean(false);
		ServerPlayNetworking.send(player, S2C_ECHO_TRACK, buf);
	}

	/**
	 * 下发无我鬼的操控权压制。
	 *
	 * @param percent  0~100；100 = 完全不能操作
	 * @param allowUse 是否放行「使用」键（丢失自我时唯一能做的动作是摇铃）
	 */
	public static void sendWuwoControl(class_3222 player, int percent, boolean allowUse) {
		if (player == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
		buf.method_10804(Math.max(0, Math.min(100, percent)));
		buf.writeBoolean(allowUse);
		ServerPlayNetworking.send(player, S2C_WUWO_CTRL, buf);
	}

	/** 下发 12 秒爆发的开关。 */
	public static void sendWuwoBurst(class_3222 player, boolean bursting) {
		if (player == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
		buf.writeBoolean(bursting);
		ServerPlayNetworking.send(player, S2C_WUWO_BURST, buf);
	}

	/** 下发失我结束后的 3 秒操控不稳。 */
	public static void sendWuwoUnstable(class_3222 player, int ticks) {
		if (player == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
		buf.method_10804(Math.max(0, ticks));
		ServerPlayNetworking.send(player, S2C_WUWO_UNSTABLE, buf);
	}

	/**
	 * 下发某个玩家的身形消失度。
	 *
	 * @param viewer  收包的人
	 * @param target  被同步的玩家
	 * @param percent 0~100
	 */
	public static void sendForm(class_3222 viewer, java.util.UUID target, int percent) {		if (viewer == null || target == null) {
			return;
		}
		class_2540 buf = PacketByteBufs.create();
		buf.method_10797(target);
		buf.writeByte(Math.max(0, Math.min(100, percent)));
		ServerPlayNetworking.send(viewer, S2C_WUXING_FORM, buf);
	}

	public static void init() {
		registerServer();
		ExistenceOrNothingness.LOGGER.info("[{}] 网络通道注册完成", ExistenceOrNothingness.MOD_ID);
	}
}
