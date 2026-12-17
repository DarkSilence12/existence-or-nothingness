package he.watch;

import he.ExistenceOrNothingness;
import he.watch.api.MemoryContextApi;
import he.watch.api.WatchStreamBridge;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

/**
 * 记忆投影模块入口（总控所有）。
 *
 * <p>只做三件事：装配两条线的服务端/客户端注册、装默认实现、打一行装配日志。
 * 具体逻辑分别在 {@code he.watch.control}（B 线）与 {@code he.watch.stream}（C 线）。
 *
 * @author 长河
 * @license MIT
 */
public final class WatchModule {

	private static boolean initialized;

	private WatchModule() {
	}

	/** 服务端侧装配；幂等。 */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		// 兜底实现先装好：三条线谁没就绪都不会 NPE
		// A3：A 线已提供真实的 MemoryContextApi 实现（记忆维度 / 记忆副本上下文）
		WatchApi.installMemoryContext(new he.skill.memory.GuimuMemoryContext());
		WatchApi.installStreamBridge(WatchStreamBridge.NOOP);
		WatchControl.registerServer();
		WatchStream.registerServer();
		// /guimu watch stop：主人自己停播（与 /guimu basedim ... 共用同一个命令根，节点幂等合并）
		CommandRegistrationCallback.EVENT.register(
				(dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
		ExistenceOrNothingness.LOGGER.info("[{}] 记忆投影模块已装配（控制线 / 推流线）",
				ExistenceOrNothingness.MOD_ID);
	}

	/** 客户端侧装配；幂等，由客户端入口调用。 */
	public static synchronized void initClient() {
		WatchControl.registerClient();
		WatchStream.registerClient();
	}

	/**
	 * 注册 {@code /guimu watch stop}。
	 *
	 * <p>命令根 {@code /guimu} 与 A 线的 {@code /guimu basedim ...} 共用：先取已有节点，
	 * 取不到才 {@code register}；{@code watch} 子节点已存在就整段跳过，保证多次装配幂等
	 * （本工程 brigadier 1.1.8 的 {@code addChild} 对同名节点是合并而非抛异常，此处仍显式守卫，
	 * 免得两处注册各自添加同名节点造成语义歧义）。命令只对玩家开放（{@link ServerPlayerEntity}），
	 * 控制台没有「自己的流」可停。
	 */
	private static void registerCommands(CommandDispatcher<ServerCommandSource> dispatcher) {
		if (dispatcher == null) {
			return;
		}
		CommandNode<ServerCommandSource> root = dispatcher.getRoot().getChild("guimu");
		if (root == null) {
			root = dispatcher.register(CommandManager.literal("guimu"));
		}
		if (root.getChild("watch") != null) {
			return;
		}
		root.addChild(CommandManager.literal("watch")
				.then(CommandManager.literal("stop")
						.requires(source -> source.getPlayer() != null)
						.executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player == null) {
								// requires 已挡住控制台，这里是防御性兜底
								context.getSource().sendError(Text.translatable("watch.cmd.stop_none"));
								return 0;
							}
							boolean streaming = WatchApi.stream().isStreaming(player.getUuid())
									|| he.watch.control.WatchServerState.hasActiveSession(player.getUuid());
							// 走 B 线状态机统一停止：清 STREAMS/VIEWER_STREAM + 停 C 线桥 + 双向 S2C_STOP。
							// 只调 C 线 stop 会残留 B 线会话，导致停播后同一观看者无法再次申请（单路守卫误拒）。
							he.watch.control.WatchServerState.stopByOwner(player, STOP_REASON_KEY);
							player.sendMessage(Text.translatable(
									streaming ? "watch.cmd.stop_done" : "watch.cmd.stop_none"), true);
							return 1;
						}))
				.build());
	}

	/** 停止原因键：与控制线/推流线共用同一份 lang 键空间。 */
	private static final String STOP_REASON_KEY = "watch.reason.stopped";

	/** B 线（控制）入口；实现放在 {@code he.watch.control.WatchControl}。 */
	private static final class WatchControl {
		private static void registerServer() {
			he.watch.control.WatchControl.registerServer();
		}

		private static void registerClient() {
			he.watch.control.WatchControl.registerClient();
		}
	}

	/** C 线（推流）入口；实现放在 {@code he.watch.stream.WatchStream}。 */
	private static final class WatchStream {
		private static void registerServer() {
			he.watch.stream.WatchStream.registerServer();
		}

		private static void registerClient() {
			he.watch.stream.WatchStream.registerClient();
		}
	}
}