package he.god;

import com.xie.smfs.api.GhostSpawnAPI;
import he.ExistenceOrNothingness;
import he.registry.ModEntities;
import he.skill.WuwoRealm;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.world.World;

import java.util.List;
import java.util.UUID;

/**
 * 虚无神 · 路线总控：计时、提示、终局。
 *
 * <p>寿命 240,000 tick，从成神那一刻起算，下线暂停。
 * 到点后 90 秒终局演出，然后自我存在抹除、神位永久空置、灵异时代终结。
 *
 * @author 长河
 * @license MIT
 */
public final class GodRoute {

	/** 提示点：剩余 tick。 */
	private static final long[] WARNINGS = {216_000L, 168_000L, 120_000L, 72_000L,
			48_000L, 24_000L, 2_400L, 600L};
	private static final String[] WARNING_KEYS = {
			"msg.existence_or_nothingness.god.warn1",
			"msg.existence_or_nothingness.god.warn3",
			"msg.existence_or_nothingness.god.warn5",
			"msg.existence_or_nothingness.god.warn7",
			"msg.existence_or_nothingness.god.warn8",
			"msg.existence_or_nothingness.god.warn9",
			"msg.existence_or_nothingness.god.warn_last",
			"msg.existence_or_nothingness.god.warn_30"
	};

	private static int warned;
	private static boolean warnReady;
	private static boolean ending;
	private static int endingTicks;

	private GodRoute() {
	}

	public static void init() {
		GodStore.init();
		GodPowers.init();
		he.god.BlockErasure.init();
		he.god.domain.DomainState.init();
		he.god.domain.DomainServer.init();
		he.god.domain.DomainSuppression.init();
		he.god.domain.DomainCapture.init();
		GodRitual.init();
		GodNet.init();
		ServerTickEvents.END_SERVER_TICK.register(GodRoute::tick);
		net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.AFTER_RESPAWN.register(
				(oldPlayer, newPlayer, alive) -> {
					if (!GodStore.isGod(newPlayer.getUuid())) {
						return;
					}
					GodBeacon.respawn(newPlayer);
					GodImmunity.ensure(newPlayer);
					GodRoute.announce(newPlayer.getServer(), GodStore.declaration());
					GodNet.toastAll(newPlayer.getServer(), GodStore.declaration());
				});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			ServerPlayerEntity player = handler.player;
			if (GodStore.isErasedPlayer(player.getUuid())) {
				handler.disconnect(Text.translatable("msg.existence_or_nothingness.god.ban"));
				return;
			}
			GodNet.sync(player);
			he.god.domain.DomainNet.sendTo(player);
			if (GodStore.isGod(player.getUuid())) {
				GodPowers.upkeep(player);
				// 老存档修复：以前破境只发了一条成就命令，十槽没开、负面状态也没清
				GodImmunity.ensure(player);
				player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.welcome")
						.formatted(Formatting.GOLD), false);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				GodStore.save());
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 虚无神路线已加载：理论神格 / 破境 / 神域（自有渲染）/ 抹除 / 240000 tick",
				ExistenceOrNothingness.MOD_ID);
	}

	public static RegistryKey<World> realmKey() {
		return WuwoRealm.REALM;
	}

	public static ServerPlayerEntity godPlayer(MinecraftServer server) {
		if (server == null || GodStore.god() == null) {
			return null;
		}
		return server.getPlayerManager().getPlayer(GodStore.god());
	}

	public static boolean isGod(ServerPlayerEntity player) {
		return player != null && GodStore.isGod(player.getUuid());
	}

	public static void announce(MinecraftServer server, String text) {
		if (server == null) {
			return;
		}
		Text message = Text.literal(text).formatted(Formatting.GOLD);
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			player.sendMessage(message, false);
		}
	}

	private static void tick(MinecraftServer server) {
		// 神域每 tick 都要走：它要负责展开 / 收敛的渐变，和神在不在线无关
		he.god.domain.DomainServer.tick(server);
		// 到点：90 秒终局
		if (ending) {
			tickEnding(server);
			return;
		}
		if (GodStore.stage() != GodStore.STAGE_GOD) {
			return;
		}
		ServerPlayerEntity god = godPlayer(server);
		if (god == null) {
			// 下线暂停：神不在，寿命不走
			return;
		}
		GodStore.tickRemaining();
		GodStore.saveIfDue(server.getTicks());
		checkWarnings(server);
		if (server.getTicks() % 20 == 0) {
			GodPowers.upkeep(god);
			// 每秒过一遍：清负面、补十槽、把被五鬼副作用流放的神捞回来
			GodImmunity.ensure(god);
			GodNet.sync(god);
		}
		if (server.getTicks() % 100 == 0) {
			GodNet.syncAll(server);
		}
		GodPowers.tick(server);
		if (GodStore.remaining() <= 0) {
			startEnding(server);
		}
	}

	private static void checkWarnings(MinecraftServer server) {
		if (!warnReady) {
			// 读档后已经过去的提示点直接记成已播，避免一次性刷屏
			for (int i = 0; i < WARNINGS.length; i++) {
				if (GodStore.remaining() <= WARNINGS[i]) {
					warned |= 1 << i;
				}
			}
			warnReady = true;
			return;
		}
		for (int i = 0; i < WARNINGS.length; i++) {
			if ((warned & (1 << i)) != 0) {
				continue;
			}
			if (GodStore.remaining() <= WARNINGS[i]) {
				warned |= 1 << i;
				broadcast(server, WARNING_KEYS[i]);
			}
		}
	}

	private static void broadcast(MinecraftServer server, String key) {
		Text text = Text.translatable(key).formatted(Formatting.GOLD);
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			player.sendMessage(text, true);
			GodNet.toast(player, Text.translatable(key).getString());
		}
	}

	// ------------------------------------------------------------------
	// 终局
	// ------------------------------------------------------------------

	private static void startEnding(MinecraftServer server) {
		ending = true;
		endingTicks = 0;
		GodStore.setRemaining(0);
		announce(server, "十天到了。");
		GodNet.syncAll(server);
	}

	private static void tickEnding(MinecraftServer server) {
		endingTicks++;
		ServerPlayerEntity god = godPlayer(server);
		if (god != null) {
			god.addStatusEffect(new StatusEffectInstance(StatusEffects.BLINDNESS, 40, 0,
					false, false, false));
			god.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 40, 6,
					false, false, false));
			if (endingTicks % 20 == 0 && endingTicks < 1600) {
				int seconds = (1800 - endingTicks) / 20;
				god.sendMessage(Text.literal(seconds + " 秒").formatted(Formatting.DARK_GRAY), true);
			}
		}
		if (endingTicks == 1700) {
			announce(server, GodStore.declaration());
			GodNet.syncAll(server);
		}
		if (endingTicks >= 1800) {
			finishEnding(server);
		}
	}

	private static void finishEnding(MinecraftServer server) {
		ending = false;
		UUID godId = GodStore.god();
		ServerPlayerEntity god = godPlayer(server);
		if (god != null) {
			GodPowers.erasePlayer(god, null);
		}
		if (godId != null) {
			GodStore.erasePlayer(godId);
		}
		GodStore.endEra();
		endingTicks = 0;
		// 神域一起崩：关掉总开关、收掉全维度，客户端下一帧就收干净
		he.god.domain.DomainState.setEnabled(false);
		he.god.domain.DomainState.setFullDimension(false);
		he.god.domain.DomainNet.broadcast(server);
		// 灵异时代终结：本模组的鬼全部停止刷新
		lock(server);
		try {
			server.getCommandManager().executeWithPrefix(server.getCommandSource(),
					"advancement grant @a only smfs:end_ghost_era");
		} catch (Throwable ignored) {
			// 本体没有这条成就时静默跳过
		}
		announce(server, "灵异时代被成功终结。");
		for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
			GodNet.sync(player);
			player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.era_end")
					.formatted(Formatting.DARK_PURPLE), false);
		}
	}

	private static void lock(MinecraftServer server) {
		ServerWorld overworld = server.getOverworld();
		for (var type : List.of(ModEntities.WUSHI_GHOST, ModEntities.WUWEN_GHOST,
				ModEntities.WUNIAN_GHOST, ModEntities.WUXING_GHOST, ModEntities.WUWO_GHOST)) {
			try {
				GhostSpawnAPI.lockGhostType(overworld, type);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 终结灵异时代时封锁鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
	}

	/** 破境成功：写神、重置计时。 */
	public static void becomeGod(ServerPlayerEntity player) {
		GodStore.setGod(player.getUuid());
		GodStore.setRemaining(GodStore.TOTAL_TICKS);
		// 新神接位：神域回到默认状态（关掉上一任留下的全维度）
		he.god.domain.DomainState.setFullDimension(false);
		he.god.domain.DomainState.setEnabled(true);
		he.god.domain.DomainState.resetRamp();
		warned = 0;
		warnReady = false;
		GodNet.syncAll(player.getServer());
		GodNet.toastAll(player.getServer(), "虚无之中，多了一个传说");
	}

	public static boolean isEnding() {
		return ending;
	}

	public static int endingTicks() {
		return endingTicks;
	}

	public static JSONSnapshot snapshot() {
		return new JSONSnapshot();
	}

	/** 给客户端的一帧数据。 */
	public static final class JSONSnapshot {
		public int stage = GodStore.stage();
		public long remaining = GodStore.remaining();
		public String declaration = GodStore.declaration();
		public boolean fullDomain = he.god.domain.DomainState.fullDimension();
		public int radius = he.god.domain.DomainState.radius();
		public int toggles = GodStore.toggleMask();
		public int beacons = GodStore.bound().size();
		public int erased = GodStore.erasedList().size();
	}
}
