package he.skill.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import he.ExistenceOrNothingness;
import he.skill.GuimuRevival;
import he.util.JsonFiles;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.registry.RegistryKey;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 鬼母记忆线「别人的记忆」授权表与进出流程（接口契约「三 · D」）。
 *
 * <p>授权模型：{@code (owner, visitor)} 二元组持久化在存档根目录
 * {@code eon_guimu_memory_access.json}。主人同意一次后，该访客长期可进，无需重复授权。
 * A3 起：已授权访客直接进入主人的<b>真实基地维度</b>
 * {@code existence_or_nothingness:guimu_base_<owner32>}，与主人同世界、拥有与主人相同的
 * 破坏 / 放置 / 交互 / 开箱完全权限；离开时送回进入前的维度与坐标。未授权者一律拒绝、
 * 不传送、不建维度。{@link MemoryProjection} 的 READ_ONLY 镜像副本机制保留给预览 / 自检，
 * 其只读拦截仍由 {@link MemoryProjection} 事件链负责；真实基地维度的后备保护见
 * {@link #registerBaseProtection()}。撤销授权时若访客正在主人基地内，立即送回（A3-07）。
 *
 * <h2>交互入口（面向玩家，不依赖 /changhe）</h2>
 * <ol>
 *   <li>鬼母记忆 UI 的「别人的记忆」按钮（{@code ACTION_OTHER}）→
 *       {@link #handleOtherAction}：列出在线玩家，未授权发请求、已授权直接给进入按钮；</li>
 *   <li>聊天栏可点按钮：点击只执行<b>客户端本地命令</b> {@code /memaccess <action> [player]}
 *       （由 {@code GuimuMemoryAccessClient} 注册，不新增服务端命令根），客户端立即发
 *       C2S 自定义负载 {@code ModNetworking.C2S_GUIMU_MEMORY_ACCESS}（action + 玩家名），
 *       由服务端 {@link #handleClientAction} 校验后执行离开 / 进入 / 请求 / 同意 / 拒绝；</li>
 *   <li>作者调试仍可用 {@code /changhe memory others|request|allow|deny|visit|leave}
 *       （{@code /changhe} 整棵树保留给 DebugAccess UUID 白名单作者，普通玩家按钮不再走它）。</li>
 * </ol>
 *
 * <p>点击按钮与客户端本地命令路径完全不依赖 {@code /changhe}；服务端 C2S 接收器由
 * {@code ModNetworking} 注册，本类暴露 action 常量与处理入口。
 *
 * @author 长河
 * @license MIT
 */
public final class GuimuMemoryAccess {

	/** 授权表文件名（存档根目录）。 */
	private static final String FILE_NAME = "eon_guimu_memory_access.json";

	// ---------------- 玩家交互：客户端本地命令根 + C2S action 编码 ----------------
	/** 聊天按钮点击执行的客户端本地命令根（仅客户端注册，拦截后发 C2S 负载，不依赖 /changhe）。 */
	public static final String CLIENT_CMD_ROOT = "memaccess";
	public static final int ACTION_LEAVE = 0;
	public static final int ACTION_VISIT = 1;
	public static final int ACTION_REQUEST = 2;
	public static final int ACTION_ALLOW = 3;
	public static final int ACTION_DENY = 4;

	/** owner → 被授权访客集合。 */
	private static final Map<UUID, Set<UUID>> ALLOWED = new HashMap<>();
	/** owner → 当前仍待处理的访问申请访客集合（只允许对真实待处理申请点同意/拒绝）。 */
	private static final Map<UUID, Set<UUID>> PENDING_BY_OWNER = new HashMap<>();
	/** 访客 → 进入只读副本前的返回点（维度 + 坐标 + 视角）。 */
	private static final Map<UUID, ReturnPoint> RETURNS = new HashMap<>();

	private static Path file;
	private static boolean loaded;
	private static boolean initialized;
	private static MinecraftServer server;

	private GuimuMemoryAccess() {
	}

	// 类加载即兜底自注册：即使主控没在入口显式调 init()，首次 UI/命令触发时也能生效。
	static {
		try {
			init();
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆访问层自注册失败",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	// ------------------------------------------------------------------
	// 生命周期 / 初始化
	// ------------------------------------------------------------------

	/**
	 * 注册存档读写与命令回调。幂等，可由主控在模组入口接线；类加载时也会兜底自注册一次。
	 */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		initialized = true;
		ServerLifecycleEvents.SERVER_STARTING.register(GuimuMemoryAccess::load);
		ServerLifecycleEvents.SERVER_STOPPING.register(GuimuMemoryAccess::onStopping);
		CommandRegistrationCallback.EVENT.register(
				(dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
		MemoryProjection.init();
		// A3-06：真实基地维度「非主人且未授权 → 四项全拦」的后备保护（只用 Fabric 事件，不新增 Mixin）
		registerBaseProtection();
	}

	/**
	 * A3-06 后备保护：真实基地维度 {@code guimu_base_<owner>} 内，非主人且未授权访客的
	 * 破坏 / 放置 / 交互（按钮、门、工作台）/ 开箱（含取物）全部服务端拒绝且无副作用。
	 *
	 * <p>主人与已授权访客由 {@link #canEdit(ServerPlayerEntity, World)} 放行，本监听器不拦；
	 * 普通维度（主世界 / 旧 guimu_memory）与镜像副本不在此处理——副本只读拦截仍由
	 * {@link MemoryProjection} 既有事件链负责。事件链为 Fabric 组合监听器，任一监听器返回
	 * 取消 / FAIL 即生效，与既有 MemoryProjection 监听器共存不冲突。
	 */
	private static void registerBaseProtection() {
		// 破坏：BEFORE 返回 false 取消（在方块真正被移除前）
		PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
			if (player instanceof ServerPlayerEntity serverPlayer
					&& world instanceof ServerWorld serverWorld
					&& GuimuBaseDimensions.isBase(serverWorld)
					&& !canEdit(serverPlayer, serverWorld)) {
				return false;
			}
			return true;
		});

		// 放置 / 交互（按钮、门、工作台）/ 开箱：右键方块统一入口，返回 FAIL 取消后续 vanilla 行为
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (player instanceof ServerPlayerEntity serverPlayer
					&& world instanceof ServerWorld serverWorld
					&& GuimuBaseDimensions.isBase(serverWorld)
					&& !canEdit(serverPlayer, serverWorld)) {
				return ActionResult.FAIL;
			}
			return ActionResult.PASS;
		});

		// 攻击方块（破坏起手）：与 BEFORE 双保险
		AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
			if (player instanceof ServerPlayerEntity serverPlayer
					&& world instanceof ServerWorld serverWorld
					&& GuimuBaseDimensions.isBase(serverWorld)
					&& !canEdit(serverPlayer, serverWorld)) {
				return ActionResult.FAIL;
			}
			return ActionResult.PASS;
		});

		// 物品使用（右键空气 / 物品类操作）：未授权访客在基地内同样拒绝，纵深防御
		UseItemCallback.EVENT.register((player, world, hand) -> {
			if (player instanceof ServerPlayerEntity serverPlayer
					&& world instanceof ServerWorld serverWorld
					&& GuimuBaseDimensions.isBase(serverWorld)
					&& !canEdit(serverPlayer, serverWorld)) {
				return TypedActionResult.fail(ItemStack.EMPTY);
			}
			return TypedActionResult.pass(ItemStack.EMPTY);
		});
	}

	/**
	 * 懒加载：首次 UI 操作时确保授权表已读、保护事件已注册、命令已合并进当前 dispatcher。
	 */
	private static void ensureReady(MinecraftServer current) {
		if (current == null) {
			return;
		}
		server = current;
		if (!loaded) {
			load(current);
		}
		MemoryProjection.init();
		try {
			registerCommands(current.getCommandManager().getDispatcher());
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 合并鬼母记忆访问命令失败",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	private static void onStopping(MinecraftServer stoppingServer) {
		save();
		ALLOWED.clear();
		PENDING_BY_OWNER.clear();
		RETURNS.clear();
		file = null;
		loaded = false;
		server = null;
	}

	// ------------------------------------------------------------------
	// 契约公开 API：授权表
	// ------------------------------------------------------------------

	/** 访客是否已被 owner 授权访问其记忆。 */
	public static boolean isAllowed(UUID owner, UUID visitor) {
		if (owner == null || visitor == null) {
			return false;
		}
		Set<UUID> visitors = ALLOWED.get(owner);
		return visitors != null && visitors.contains(visitor);
	}

	/**
	 * owner 是否有来自 visitor 的待处理访问申请（供潜行+J 统一面板按权限显示同意/拒绝/已请求）。
	 * 只读视图，不改变状态。
	 */
	public static boolean hasPendingAccess(UUID owner, UUID visitor) {
		if (owner == null || visitor == null) {
			return false;
		}
		Set<UUID> pending = PENDING_BY_OWNER.get(owner);
		return pending != null && pending.contains(visitor);
	}

	/** 写入/撤销一条 (owner, visitor) 授权并立即落盘。 */
	public static void setAllowed(UUID owner, UUID visitor, boolean allowed) {
		if (owner == null || visitor == null) {
			return;
		}
		if (server != null && !loaded) {
			load(server);
		}
		Set<UUID> visitors = ALLOWED.computeIfAbsent(owner, ignored -> new HashSet<>());
		if (allowed) {
			visitors.add(visitor);
		} else {
			visitors.remove(visitor);
		}
		if (visitors.isEmpty()) {
			ALLOWED.remove(owner);
		}
		save();
		// A3-07：撤销即时生效——访客若此刻正在 owner 的真实基地（或其镜像副本）内，立即送回
		if (!allowed) {
			kickVisitorIfInBase(server, owner, visitor);
		}
	}

	/**
	 * A3-04/05/06 统一权限纯判定：玩家在指定世界里能否改动方块（破坏 / 放置 / 交互 / 开箱）。
	 *
	 * <ul>
	 *   <li>真实基地维度 {@code guimu_base_<owner>}：主人本人或已授权访客 → true；其余 → false；</li>
	 *   <li>记忆镜像副本：沿用 {@link MemoryProjection#blocksProtected} 的统一策略
	 *       （READ_ONLY 全员只读；COMBAT 仅 owner 可改）；</li>
	 *   <li>普通维度（主世界 / 旧 guimu_memory 等）：不拦，返回 true。</li>
	 * </ul>
	 *
	 * <p>纯函数、不碰世界状态，供事件监听器与自检断言共用；任何异常按最严（false）处理。
	 */
	public static boolean canEdit(ServerPlayerEntity player, World world) {
		if (player == null || world == null) {
			return false;
		}
		try {
			if (GuimuBaseDimensions.isBase(world)) {
				UUID owner = GuimuBaseDimensions.ownerOf(world);
				if (owner == null) {
					return false;
				}
				if (owner.equals(player.getUuid())) {
					return true;
				}
				return isAllowed(owner, player.getUuid());
			}
			if (MemoryProjection.isProjection(world)) {
				return !MemoryProjection.blocksProtected(world, player);
			}
			return true;
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] canEdit 判定异常，按拒绝处理",
					ExistenceOrNothingness.MOD_ID, throwable);
			return false;
		}
	}

	/**
	 * 玩家是否正处在「别人的」记忆场景里：别人的真实基地维度，或任意记忆镜像副本。
	 * 用于 {@code handleOtherAction} 的「已在别人记忆里」拦截与 UI 离开按钮路由。
	 */
	public static boolean isInOtherMemory(ServerPlayerEntity player) {
		if (player == null) {
			return false;
		}
		World world = player.getWorld();
		if (MemoryProjection.isProjection(world)) {
			return true;
		}
		if (GuimuBaseDimensions.isBase(world)) {
			UUID owner = GuimuBaseDimensions.ownerOf(world);
			return owner != null && !owner.equals(player.getUuid());
		}
		return false;
	}

	/**
	 * A3：访客重连（{@code GuimuMemoryBase.onJoin}）时若落在别人的真实基地维度：
	 * 未授权则立即送回（覆盖「撤销后离线、存档坐标仍在基地内」的重连兜底）；已授权则放行，
	 * 站点边界拉回由 {@code GuimuMemoryBase.tickBasePlayer} 统一处理。
	 */
	public static void handleVisitorJoin(MinecraftServer current, ServerPlayerEntity player, UUID owner) {
		if (current == null || player == null || owner == null || owner.equals(player.getUuid())) {
			return;
		}
		if (!isAllowed(owner, player.getUuid())) {
			kickVisitorIfInBase(current, owner, player.getUuid());
			player.sendMessage(Text.literal("§c你没有 " + ownerDisplayName(current, owner)
					+ " 记忆基地的访问权限，已被送回。"), true);
		}
	}

	/**
	 * A3-07：把指定访客从 owner 的真实基地维度（或其镜像副本）立即送回返回点；
	 * 无返回点（重连 / 异常传送进入）则送主世界出生点。先关闭可能开着的箱子等容器界面，
	 * 避免传送后界面残留或崩。访客离线时不做任何事（重连由 {@link #handleVisitorJoin} 兜底）。
	 */
	private static void kickVisitorIfInBase(MinecraftServer current, UUID owner, UUID visitorId) {
		if (current == null || owner == null || visitorId == null || owner.equals(visitorId)) {
			return;
		}
		ServerPlayerEntity visitor = current.getPlayerManager().getPlayer(visitorId);
		if (visitor == null) {
			return;
		}
		World world = visitor.getWorld();
		boolean inRealBase = GuimuBaseDimensions.isBase(world)
				&& owner.equals(GuimuBaseDimensions.ownerOf(world));
		boolean inProjection = MemoryProjection.isProjection(world)
				&& owner.equals(MemoryProjection.ownerOf(world));
		if (!inRealBase && !inProjection) {
			return;
		}
		closeScreenQuietly(visitor);
		if (inProjection) {
			// 副本场景复用 exitOther：送回 + 最后一人离开时销毁副本
			exitOther(visitor);
			return;
		}
		ReturnPoint point = RETURNS.remove(visitorId);
		try {
			if (point != null) {
				ServerWorld back = current.getWorld(point.dimension());
				if (back != null) {
					visitor.teleport(back, point.x(), point.y(), point.z(), point.yaw(), point.pitch());
				} else {
					teleportToOverworldSpawn(current, visitor);
				}
			} else {
				teleportToOverworldSpawn(current, visitor);
			}
			// 1.20.52：撤销授权强制送出真实基地也属于「离开记忆基地」，结算一次。
			GuimuRevival.addBaseExit(visitor);
			visitor.sendMessage(Text.literal("§c你对 " + ownerDisplayName(current, owner)
					+ " 记忆基地的访问权限已被撤销，已送回。"), true);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 撤销授权后送回访客失败 visitor={} owner={}",
					ExistenceOrNothingness.MOD_ID, visitorId, owner, throwable);
		}
	}

	/** 关闭玩家当前打开的容器 / 箱子界面（若有），任何异常都吞掉，绝不影响传送主流程。 */
	private static void closeScreenQuietly(ServerPlayerEntity player) {
		try {
			if (player.currentScreenHandler != null
					&& player.currentScreenHandler != player.playerScreenHandler) {
				player.closeHandledScreen();
			}
		} catch (Throwable ignored) {
			// 界面关闭失败不阻断传送
		}
	}

	// ------------------------------------------------------------------
	// 契约公开 API：进出副本
	// ------------------------------------------------------------------

	/**
	 * A3-02/A3-03：访客进入 owner 的<b>真实基地维度</b> {@code guimu_base_<owner>}。
	 *
	 * <p>已授权访客：按需创建 / 加载 owner 的真实基地维度并铺好平台建筑，传到与主人一致的
	 * 安全落点，记录返回点，与主人同世界可见，拥有完全权限（破坏 / 放置 / 交互 / 开箱）。
	 * 未授权访客：直接拒绝并提示「对方还没有同意你访问其记忆」，<b>不传送、不建维度</b>。
	 *
	 * @return 成功进入（或已在该基地内的幂等成功）返回 {@code true}；拒绝 / 失败返回 {@code false}
	 */
	public static boolean enterOther(ServerPlayerEntity visitor, UUID owner) {
		if (visitor == null || owner == null) {
			return false;
		}
		// 1.20.54：这里的访客是被主人同意/邀请后的被动进入，不做存在异类门禁；
		// 主动发起侧在 GuimuMemoryUi.open / requestAccess / ACTION_REQUEST 处统一校验。
		MinecraftServer current = visitor.getServer();
		if (current == null) {
			return false;
		}
		ensureReady(current);

		if (owner.equals(visitor.getUuid())) {
			visitor.sendMessage(Text.literal("§c不能访问自己的记忆。"), true);
			return false;
		}
		// A3-03：未授权保持拒绝，不传送、不建维度
		if (!isAllowed(owner, visitor.getUuid())) {
			visitor.sendMessage(Text.literal("§c对方还没有同意你访问其记忆。"), true);
			return false;
		}
		if (MemoryProjection.isProjection(visitor.getWorld())) {
			visitor.sendMessage(Text.literal("§7你已经在记忆副本里了，请先离开副本。"), true);
			return false;
		}
		// 幂等：已在 owner 的真实基地维度内，不重复传送 / 不覆盖返回点
		if (GuimuBaseDimensions.isBase(visitor.getWorld())
				&& owner.equals(GuimuBaseDimensions.ownerOf(visitor.getWorld()))) {
			visitor.sendMessage(Text.literal("§7你已经在 " + ownerDisplayName(current, owner)
					+ " 的记忆基地里了。"), true);
			return true;
		}

		// 按需创建 / 加载 owner 的真实基地维度（未建则建，维度创建本身不铺建筑）
		ServerWorld base = GuimuBaseDimensions.get(current, owner);
		if (base == null) {
			visitor.sendMessage(Text.literal("§c记忆基地暂时无法打开，请稍后再试。"), true);
			return false;
		}
		// 幂等铺好平台 + 主建筑（与主人 enter 走同一套 ensure，保证落点可用）
		try {
			GuimuBaseLayout.ensure(base, owner);
		} catch (Throwable ensureError) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 访客进入前确保 owner 基地建筑失败 owner={}",
					ExistenceOrNothingness.MOD_ID, owner, ensureError);
		}
		int standY = GuimuBaseLayout.arrivalY(base);
		if (standY < 0) {
			visitor.sendMessage(Text.literal("§7记忆基地正在准备，请稍后再试。"), true);
			return false;
		}

		// 记录进入前的返回点（维度 + 坐标 + 视角），退出 / 撤销时原样送回
		RETURNS.put(visitor.getUuid(), new ReturnPoint(
				visitor.getWorld().getRegistryKey(),
				visitor.getX(), visitor.getY(), visitor.getZ(),
				visitor.getYaw(), visitor.getPitch()));

		// 与主人 enter 完全相同的落点（中心 0.5, arrivalY, 0.5）；传送失败回滚返回点
		try {
			visitor.teleport(base,
					GuimuBaseLayout.ARRIVAL_X, standY, GuimuBaseLayout.ARRIVAL_Z,
					visitor.getYaw(), visitor.getPitch());
		} catch (Throwable teleportError) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 访客进入真实基地传送失败，回滚",
					ExistenceOrNothingness.MOD_ID, teleportError);
			RETURNS.remove(visitor.getUuid());
			visitor.sendMessage(Text.literal("§c进入记忆基地失败。"), true);
			return false;
		}
		// 1.20.52：成功进入他人基地结算一次；已在基地内的幂等分支上面已提前返回，不叠加。
		GuimuRevival.addBaseEnter(visitor);

		String ownerName = ownerDisplayName(current, owner);
		visitor.sendMessage(Text.literal("§5你正在访问 §d" + ownerName
				+ " §5的记忆基地（已授权，可自由改动）。"), true);
		visitor.sendMessage(Text.literal("§7你拥有与主人相同的破坏 / 放置 / 交互 / 开箱权限；"), false);
		if (MemoryAccess.isExistenceAnomaly(visitor)) {
			visitor.sendMessage(Text.literal("§7按潜行+J 打开记忆面板即可离开，回到进入前的位置。"), false);
		} else {
			// 非存在异类被同意后被动进入时不能开潜行+J面板，给聊天可点 [离开]（走 /memaccess leave）。
			MutableText leaveLine = Text.literal("§7点击 ");
			leaveLine.append(accessChatButton("离开", "leave", Formatting.GREEN));
			leaveLine.append(Text.literal(" §7即可离开记忆基地，回到进入前的位置。"));
			visitor.sendMessage(leaveLine, false);
		}
		return true;
	}

	/**
	 * 访客离开「别人的记忆」，送回进入前的位置。A3 起同时支持两种场景：
	 * <ol>
	 *   <li>真实基地维度 {@code guimu_base_<owner>}：送回返回点，<b>不销毁</b>持久维度；</li>
	 *   <li>READ_ONLY / COMBAT 镜像副本：送回返回点，若这是最后一个访客则销毁副本。</li>
	 * </ol>
	 *
	 * <p>不在任何「别人的记忆」场景里时直接返回（不做任何事），因此可被命令 / UI 无条件调用。
	 */
	public static void exitOther(ServerPlayerEntity visitor) {
		if (visitor == null) {
			return;
		}
		World world = visitor.getWorld();
		boolean inProjection = MemoryProjection.isProjection(world);
		boolean inOtherBase = GuimuBaseDimensions.isBase(world)
				&& !visitor.getUuid().equals(GuimuBaseDimensions.ownerOf(world));
		if (!inProjection && !inOtherBase) {
			return;
		}
		MinecraftServer current = visitor.getServer();
		ServerWorld copy = inProjection && world instanceof ServerWorld serverWorld ? serverWorld : null;

		// 先关容器界面，避免开着箱子传送后界面残留
		closeScreenQuietly(visitor);

		ReturnPoint point = RETURNS.remove(visitor.getUuid());
		if (current != null && point != null) {
			ServerWorld back = current.getWorld(point.dimension());
			if (back != null) {
				visitor.teleport(back, point.x(), point.y(), point.z(), point.yaw(), point.pitch());
			} else {
				teleportToOverworldSpawn(current, visitor);
			}
		} else if (current != null) {
			teleportToOverworldSpawn(current, visitor);
		}
		// 1.20.52：仅真实基地离开结算一次；只读/战斗镜像副本不算记忆基地。
		if (inOtherBase && current != null) {
			GuimuRevival.addBaseExit(visitor);
		}

		// 仅镜像副本在最后一人离开时销毁，避免残留存档；真实基地维度是主人的持久维度，绝不销毁
		if (inProjection && current != null && copy != null && copy.getPlayers().isEmpty()) {
			MemoryProjection.destroy(current, copy);
		}
	}

	// ------------------------------------------------------------------
	// UI 分支：ACTION_OTHER
	// ------------------------------------------------------------------

	/**
	 * 鬼母记忆 UI「别人的记忆」按钮的唯一处理入口（GuimuMemoryUi 的 ACTION_OTHER 分支调用）。
	 *
	 * <p>列出当前在线的其他玩家：已授权给「进入」按钮，未授权给「请求访问」按钮。
	 */
	public static void handleOtherAction(ServerPlayerEntity visitor) {
		if (visitor == null) {
			return;
		}
		if (!MemoryAccess.requireExistenceAnomaly(visitor)) {
			return;
		}
		MinecraftServer current = visitor.getServer();
		if (current == null) {
			return;
		}
		ensureReady(current);

		if (!MemoryAccess.hasGuimu(visitor)) {
			visitor.sendMessage(Text.literal("§c你还没有鬼母，无法访问别人的记忆。"), true);
			return;
		}
		// A3：真实基地维度访客与镜像副本访客都算「已在别人记忆里」，不能再选别的记忆
		if (isInOtherMemory(visitor)) {
			visitor.sendMessage(Text.literal("§7你正在别人的记忆里，请先离开再选择其他记忆。"), true);
			return;
		}

		List<ServerPlayerEntity> others = new ArrayList<>();
		for (ServerPlayerEntity player : current.getPlayerManager().getPlayerList()) {
			if (!player.getUuid().equals(visitor.getUuid())) {
				others.add(player);
			}
		}
		if (others.isEmpty()) {
			visitor.sendMessage(Text.literal("§7当前没有其他在线玩家。"), true);
			return;
		}

		visitor.sendMessage(Text.literal("§d可在潜行+J 打开的「记忆基地」面板中选择他人基地：已授权直接进入，未授权发送请求。"), false);
		for (ServerPlayerEntity owner : others) {
			String name = owner.getName().getString();
			boolean allowed = isAllowed(owner.getUuid(), visitor.getUuid());
			visitor.sendMessage(Text.literal("§7· §f" + name
					+ (allowed ? " §a（已授权）" : " §e（未授权）")), false);
		}
		visitor.sendMessage(Text.literal("§7对方的同意/拒绝也在该面板内处理。"), true);
	}

	// ------------------------------------------------------------------
	// 玩家 C2S 动作（聊天可点按钮 / 客户端本地命令 /memaccess 发来）
	// ------------------------------------------------------------------

	/**
	 * 处理玩家通过 C2S 自定义负载发来的动作；全部在服务端主线程执行并重新校验，
	 * 不经过 {@code /changhe} 命令树，因此不受 DebugAccess UUID 白名单影响。
	 */
	public static void handleClientAction(ServerPlayerEntity player, int action, String targetName) {
		if (player == null) {
			return;
		}
		MinecraftServer current = player.getServer();
		if (current == null) {
			return;
		}
		ensureReady(current);
		String target = targetName == null ? "" : targetName.trim();
		switch (action) {
			// 离开/被动进入/同意/拒绝属于收尾或接收方动作，不设存在异类门禁；
			// 主动请求 / 主动列出他人记忆才在对应入口做存在异类校验。
			case ACTION_LEAVE -> exitOther(player);
			case ACTION_VISIT -> {
				if (target.isEmpty()) {
					return;
				}
				if (!MemoryAccess.hasGuimu(player)) {
					player.sendMessage(Text.literal("§c你还没有鬼母，无法访问别人的记忆。"), true);
					return;
				}
				visit(player, target);
			}
			case ACTION_REQUEST -> {
				if (target.isEmpty()) {
					return;
				}
				if (!MemoryAccess.requireExistenceAnomaly(player)) {
					return;
				}
				if (!MemoryAccess.hasGuimu(player)) {
					player.sendMessage(Text.literal("§c你还没有鬼母，无法访问别人的记忆。"), true);
					return;
				}
				requestAccess(player, target);
			}
			case ACTION_ALLOW -> {
				if (!target.isEmpty()) {
					approveByButton(player, target);
				}
			}
			case ACTION_DENY -> {
				if (!target.isEmpty()) {
					denyByButton(player, target);
				}
			}
			default -> {
				// 未知 action 静默丢弃
			}
		}
		// 统一面板保持打开：动作完成后回发最新快照（在线列表 / 授权 / 待处理申请）
		// 仅存在异类才刷面板；非异类（例如作为主人点击聊天 [同意]/[拒绝]）不触发面板打开。
		if (MemoryAccess.isExistenceAnomaly(player)) {
			refreshUnifiedUi(player);
		}
	}

	/** 主人点击聊天「同意」：只接受确实有待处理申请的访客，避免伪造 C2S 给自己授权。 */
	private static void approveByButton(ServerPlayerEntity owner, String visitorName) {
		MinecraftServer current = owner.getServer();
		if (current == null) {
			return;
		}
		ServerPlayerEntity visitor = findOnline(current, visitorName);
		if (visitor == null) {
			owner.sendMessage(Text.literal("§c玩家 " + visitorName + " 不在线，无法授权；请等对方在线时再同意。"), true);
			return;
		}
		if (!removePending(owner.getUuid(), visitor.getUuid())) {
			owner.sendMessage(Text.literal("§7没有来自 " + visitorName + " 的待处理访问请求。"), true);
			return;
		}
		approve(owner, visitor);
	}

	/** 主人点击聊天「拒绝」：同样要求确有该访客的待处理申请。 */
	private static void denyByButton(ServerPlayerEntity owner, String visitorName) {
		MinecraftServer current = owner.getServer();
		if (current == null) {
			return;
		}
		ServerPlayerEntity visitor = findOnline(current, visitorName);
		if (visitor == null) {
			owner.sendMessage(Text.literal("§c玩家 " + visitorName + " 不在线。"), true);
			return;
		}
		if (!removePending(owner.getUuid(), visitor.getUuid())) {
			owner.sendMessage(Text.literal("§7没有来自 " + visitorName + " 的待处理访问请求。"), true);
			return;
		}
		deny(owner, visitor);
	}

	private static boolean removePending(UUID owner, UUID visitor) {
		Set<UUID> pending = PENDING_BY_OWNER.get(owner);
		if (pending == null || !pending.remove(visitor)) {
			return false;
		}
		if (pending.isEmpty()) {
			PENDING_BY_OWNER.remove(owner);
		}
		return true;
	}

	// ------------------------------------------------------------------
	// 命令动作（供 /changhe 作者调试与 C2S 共用）
	// ------------------------------------------------------------------

	private static void requestAccess(ServerPlayerEntity visitor, String ownerName) {
		if (!MemoryAccess.requireExistenceAnomaly(visitor)) {
			return;
		}
		MinecraftServer current = visitor.getServer();
		if (current == null) {
			return;
		}
		ensureReady(current);
		ServerPlayerEntity owner = findOnline(current, ownerName);
		if (owner == null) {
			visitor.sendMessage(Text.literal("§c玩家 " + ownerName + " 不在线。"), true);
			return;
		}
		if (owner.getUuid().equals(visitor.getUuid())) {
			visitor.sendMessage(Text.literal("§c不能访问自己的记忆。"), true);
			return;
		}
		if (isAllowed(owner.getUuid(), visitor.getUuid())) {
			enterOther(visitor, owner.getUuid());
			return;
		}

		PENDING_BY_OWNER.computeIfAbsent(owner.getUuid(), ignored -> new HashSet<>())
				.add(visitor.getUuid());
		String visitorName = visitor.getName().getString();
		// 1.20.54：被申请方（主人）可能不是存在异类，给可直接点击的聊天 [同意]/[拒绝] 入口。
		MutableText requestLine = Text.literal("§e" + visitorName + " §7请求访问你的记忆；");
		requestLine.append(accessChatButton("同意", "allow " + visitorName, Formatting.GREEN));
		requestLine.append(Text.literal(" "));
		requestLine.append(accessChatButton("拒绝", "deny " + visitorName, Formatting.RED));
		requestLine.append(Text.literal(" §7（也可潜行+J 打开记忆面板处理）"));
		owner.sendMessage(requestLine, false);
		visitor.sendMessage(Text.literal("§7已向 §f" + owner.getName().getString()
				+ " §7发送访问请求，等待对方同意。"), true);
	}

	/** 聊天栏可点按钮：走客户端本地命令 /memaccess <sub> <player>，不新增服务端命令根。 */
	private static MutableText accessChatButton(String label, String args, Formatting color) {
		return Text.literal("[" + label + "]").formatted(color).styled(style -> style.withClickEvent(
				new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/" + CLIENT_CMD_ROOT + " " + args)));
	}

	private static void approve(ServerPlayerEntity owner, String visitorName) {
		MinecraftServer current = owner.getServer();
		if (current == null) {
			return;
		}
		ensureReady(current);
		ServerPlayerEntity visitor = findOnline(current, visitorName);
		if (visitor == null) {
			owner.sendMessage(Text.literal("§c玩家 " + visitorName + " 不在线，无法授权；请等对方在线时再同意。"), true);
			return;
		}
		removePending(owner.getUuid(), visitor.getUuid());
		approve(owner, visitor);
	}

	/** 授权核心（调用方已完成在线 / 身份校验）：写授权表并双向通知。 */
	private static void approve(ServerPlayerEntity owner, ServerPlayerEntity visitor) {
		String visitorName = visitor.getName().getString();
		setAllowed(owner.getUuid(), visitor.getUuid(), true);
		owner.sendMessage(Text.literal("§a已允许 §f" + visitorName + " §a访问你的记忆，以后可直接进入。"), true);

		// 1.20.54：被同意/邀请后的被动入口也给可点 [进入]，非存在异类同样可走原流程进入。
		MutableText enterLine = Text.literal("§a" + owner.getName().getString() + " 已同意你访问其记忆；");
		enterLine.append(accessChatButton("进入", "visit " + owner.getName().getString(), Formatting.GREEN));
		enterLine.append(Text.literal(" §7（存在异类也可潜行+J 打开记忆面板进入）"));
		visitor.sendMessage(enterLine, false);
	}

	private static void deny(ServerPlayerEntity owner, String visitorName) {
		MinecraftServer current = owner.getServer();
		if (current == null) {
			return;
		}
		ensureReady(current);
		ServerPlayerEntity visitor = findOnline(current, visitorName);
		if (visitor == null) {
			owner.sendMessage(Text.literal("§c玩家 " + visitorName + " 不在线。"), true);
			return;
		}
		removePending(owner.getUuid(), visitor.getUuid());
		deny(owner, visitor);
	}

	/** 拒绝核心（调用方已完成在线 / 身份校验）。 */
	private static void deny(ServerPlayerEntity owner, ServerPlayerEntity visitor) {
		String visitorName = visitor.getName().getString();
		setAllowed(owner.getUuid(), visitor.getUuid(), false);
		owner.sendMessage(Text.literal("§7已拒绝 §f" + visitorName + " §7的访问请求。"), true);
		visitor.sendMessage(Text.literal("§c" + owner.getName().getString() + " 拒绝了你访问其记忆。"), true);
	}

	private static void visit(ServerPlayerEntity visitor, String ownerName) {
		MinecraftServer current = visitor.getServer();
		if (current == null) {
			return;
		}
		ensureReady(current);
		ServerPlayerEntity owner = findOnline(current, ownerName);
		if (owner == null) {
			visitor.sendMessage(Text.literal("§c玩家 " + ownerName + " 不在线。"), true);
			return;
		}
		if (!isAllowed(owner.getUuid(), visitor.getUuid())) {
			requestAccess(visitor, ownerName);
			return;
		}
		enterOther(visitor, owner.getUuid());
	}

	// ------------------------------------------------------------------
	// 运行时命令合并（不改 AddonCommand）
	// ------------------------------------------------------------------

	/**
	 * 把 others/request/allow/deny/visit/leave 幂等合并进现有 {@code /changhe memory} 节点。
	 * 同时作为 {@link CommandRegistrationCallback} 的回调与懒加载时的实时合并入口。
	 */
	private static void registerCommands(CommandDispatcher<ServerCommandSource> dispatcher) {
		if (dispatcher == null) {
			return;
		}
		CommandNode<ServerCommandSource> root = dispatcher.getRoot();

		// 只挂到 AddonCommand 已注册的 /changhe memory 节点上，绝不自建空父节点：
		// CommandRegistrationCallback 的监听顺序不保证，若本回调先于 AddonCommand 执行，
		// 自建 changhe/memory 空节点可能与随后的 register 产生合并/覆盖歧义。
		// 此时直接跳过；首次 UI 操作的 ensureReady 会在开服后的活 dispatcher 上幂等补合并。
		CommandNode<ServerCommandSource> changhe = root.getChild("changhe");
		if (changhe == null) {
			return;
		}
		CommandNode<ServerCommandSource> memory = changhe.getChild("memory");
		if (memory == null) {
			return;
		}

		addIfAbsent(memory, CommandManager.literal("others").executes(context -> {
			ServerPlayerEntity player = context.getSource().getPlayer();
			if (player != null) {
				handleOtherAction(player);
			}
			return 1;
		}));

		addIfAbsent(memory, CommandManager.literal("request")
				.then(CommandManager.argument("player", StringArgumentType.word())
						.executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player != null) {
								requestAccess(player, StringArgumentType.getString(context, "player"));
							}
							return 1;
						})));

		addIfAbsent(memory, CommandManager.literal("allow")
				.then(CommandManager.argument("player", StringArgumentType.word())
						.executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player != null) {
								approve(player, StringArgumentType.getString(context, "player"));
							}
							return 1;
						})));

		addIfAbsent(memory, CommandManager.literal("deny")
				.then(CommandManager.argument("player", StringArgumentType.word())
						.executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player != null) {
								deny(player, StringArgumentType.getString(context, "player"));
							}
							return 1;
						})));

		addIfAbsent(memory, CommandManager.literal("visit")
				.then(CommandManager.argument("player", StringArgumentType.word())
						.executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player != null) {
								visit(player, StringArgumentType.getString(context, "player"));
							}
							return 1;
						})));

		addIfAbsent(memory, CommandManager.literal("leave").executes(context -> {
			ServerPlayerEntity player = context.getSource().getPlayer();
			if (player != null) {
				exitOther(player);
			}
			return 1;
		}));
	}

	/** 同名子节点已存在则不重复添加（幂等合并）。 */
	private static void addIfAbsent(CommandNode<ServerCommandSource> parent,
			LiteralArgumentBuilder<ServerCommandSource> builder) {
		CommandNode<ServerCommandSource> node = builder.build();
		if (parent.getChild(node.getName()) == null) {
			parent.addChild(node);
		}
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	private static void load(MinecraftServer current) {
		server = current;
		file = current.getSavePath(WorldSavePath.ROOT).resolve(FILE_NAME);
		ALLOWED.clear();
		try {
			JsonObject root = JsonFiles.readOrNull(file);
			if (root != null && root.has("entries") && root.get("entries").isJsonArray()) {
				for (JsonElement element : root.getAsJsonArray("entries")) {
					if (!element.isJsonObject()) {
						continue;
					}
					JsonObject entry = element.getAsJsonObject();
					try {
						UUID owner = UUID.fromString(entry.get("owner").getAsString());
						UUID visitor = UUID.fromString(entry.get("visitor").getAsString());
						ALLOWED.computeIfAbsent(owner, ignored -> new HashSet<>()).add(visitor);
					} catch (RuntimeException ignored) {
						// 单条坏数据跳过，不影响其余授权
					}
				}
			}
			loaded = true;
		} catch (Throwable throwable) {
			// 坏档不覆盖：loaded 保持 false，后续 save 直接跳过
			loaded = false;
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆授权表载入失败，本次不覆盖",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	private static void save() {
		if (file == null || !loaded) {
			return;
		}
		try {
			JsonObject root = new JsonObject();
			JsonArray array = new JsonArray();
			for (Map.Entry<UUID, Set<UUID>> entry : ALLOWED.entrySet()) {
				for (UUID visitor : entry.getValue()) {
					JsonObject item = new JsonObject();
					item.addProperty("owner", entry.getKey().toString());
					item.addProperty("visitor", visitor.toString());
					array.add(item);
				}
			}
			root.add("entries", array);
			JsonFiles.writeAtomic(file, root);
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼母记忆授权表保存失败",
					ExistenceOrNothingness.MOD_ID, throwable);
		}
	}

	// ------------------------------------------------------------------
	// 小工具
	// ------------------------------------------------------------------

	private static ServerPlayerEntity findOnline(MinecraftServer current, String name) {
		if (current == null || name == null) {
			return null;
		}
		for (ServerPlayerEntity player : current.getPlayerManager().getPlayerList()) {
			if (player.getName().getString().equalsIgnoreCase(name)) {
				return player;
			}
		}
		return null;
	}

	/**
	 * owner 显示名：在线玩家名 → 服务端 UserCache 里的 Profile 名 → 合理回退「对方」。
	 * 公开给 {@link GuimuMemoryContext} 复用；任何异常都回退，绝不抛出。
	 */
	public static String ownerDisplayName(MinecraftServer current, UUID owner) {
		if (owner == null) {
			return "对方";
		}
		if (current != null) {
			ServerPlayerEntity online = current.getPlayerManager().getPlayer(owner);
			if (online != null) {
				String name = online.getName().getString();
				if (name != null && !name.isBlank()) {
					return name;
				}
			}
			try {
				Optional<GameProfile> profile = current.getUserCache().getByUuid(owner);
				if (profile != null && profile.isPresent()) {
					String name = profile.get().getName();
					if (name != null && !name.isBlank()) {
						return name;
					}
				}
			} catch (Throwable ignored) {
				// UserCache 不可用时走回退
			}
		}
		return "对方";
	}

	private static void teleportToOverworldSpawn(MinecraftServer current, ServerPlayerEntity player) {
		ServerWorld overworld = current.getOverworld();
		if (overworld == null) {
			return;
		}
		BlockPos spawn = overworld.getSpawnPos();
		player.teleport(overworld, spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D,
				player.getYaw(), player.getPitch());
	}

	/** 动作处理结束后把最新统一面板快照回发给发起者（界面保持打开时原地刷新）。 */
	private static void refreshUnifiedUi(ServerPlayerEntity player) {
		try {
			GuimuMemoryUi.open(player);
		} catch (Throwable ignored) {
			// 快照刷新失败不影响动作本身
		}
	}

	/** 进入副本前的返回点。 */
	private record ReturnPoint(RegistryKey<World> dimension, double x, double y, double z,
							   float yaw, float pitch) {
	}
}
