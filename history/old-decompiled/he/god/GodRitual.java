package he.god;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.block.GoldCoffinBlock;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.item.GoldenContainerItem;
import com.xie.smfs.item.PhotoItem;
import com.xie.smfs.manager.MainGhostManager;
import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellBody;
import he.bell.BellEnergy;
import he.bell.BellMode;
import he.item.SoulBellItem;
import he.bell.SoulBellState;
import he.entity.LegendEntity;
import he.registry.ModEntities;
import he.registry.ModItems;
import he.ritual.AnomalyEffects;
import he.ritual.RitualStore;
import he.skill.WuwoCollapse;
import he.skill.WuwoRealm;
import he.skill.WuwoSelf;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.class_124;
import net.minecraft.class_1268;
import net.minecraft.class_1269;
import net.minecraft.class_1542;
import net.minecraft.class_1792;
import net.minecraft.class_1799;
import net.minecraft.class_1802;
import net.minecraft.class_2246;
import net.minecraft.class_2248;
import net.minecraft.class_2338;
import net.minecraft.class_2487;
import net.minecraft.class_2561;
import net.minecraft.class_2680;
import net.minecraft.class_2960;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3417;
import net.minecraft.class_3419;
import net.minecraft.class_4050;
import net.minecraft.class_5250;
import net.minecraft.class_7923;
import net.minecraft.server.MinecraftServer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 虚无神破境 · 三碑归零。
 *
 * <h2>流程</h2>
 * <pre>
 *   一、在三界各认一座满级信标（右键，顺序即后续三幕顺序）
 *   二、第一座碑摇铃 -> 理论神格落下 -> 驾驭 -> 再摇铃观测 -> 神胎出现
 *   三、三幕：把神胎打到死机 -> 右键它喂一只鬼 -> 10 秒内拆碑
 *       （金字塔 164 块一起消失；照片/遗忘鬼/旧巅峰依次交出去）
 *   四、无我之境：喂最后两只（无形、无我）-> 铃叠加 -> 打死机 -> 收进第六槽
 *   五、金棺：落名 -> 10 秒固化 -> 成神
 * </pre>
 *
 * <p>失败锁 7 天；失败返还自我值、复原五鬼（10 级/复苏 0）；被替换不走这条路。
 *
 * @author 长河
 * @license MIT
 */
public final class GodRitual {

	/**
	 * 神胎 / 理论神格的名字：不是「？？？」这种死的，是一整块读不出来的字。
	 *
	 * <p>希腊、西里尔、重音拉丁、制表符几套字轮着来，按时间取一段，所以名字会一直变。
	 * 同一个时间片内多次调用结果一致，客户端每帧刷新都不会抖。
	 */
	private static final String[] GARBLE_SETS = {
			"αβγδθηζεικλμποξνρφΑΕσχΒΖτψΓΗυωΔΘΦΡΝΙΚΣΞΛΟΤΨΧΩΥΠΜ",
			"миедзлабвёйнокжгьычшщэюъцтсхфрпуЛЗДГЖКМИЕБВЁЙНБАяЬЫЪЦУФР",
			"ÈÉÊÇÂÆÀäÞÚÕÜÑÒØÖÏÓÝæîëçãíïðèáâìöýüûõøíîòïóöô",
			"ЯЮЪЫЧЩЬЭЩ┓├┏↙┯↘ô┓┱",
			"ΘΞΛΠΣΦΨΩαβγδεζηθικλμνξοπρστυφχψωБГДЖЗИЙЛПУФЦЧШЩЭЮЯ",
	};

	/** 乱码多久换一次（毫秒）。 */
	private static final long GARBLE_MS = 400L;

	/** 头顶名字多久重刷一次（tick）。 */
	private static final int GARBLE_TICKS = 20;
	private static int garbleTicks;

	private static final int ACTS = 3;
	private static final int DEADLOCK_TICKS = 200;
	private static final int SEAL_TICKS = 200;
	/** 灵异力量（spiritDamage）最多吃 3 层，其余面板字段按层数一直叠。 */
	private static final int ATTACK_LAYER_CAP = 3;
	private static final int LAYER_ENERGY = 3;
	private static final int LAYER_SELF = 10;
	private static final int LAYER_REVIVAL = 50;
	/** 自我太薄还硬叠层时的反噬：一次 3000 灵异伤害。 */
	private static final float SELF_BACKLASH = 3000.0F;
	private static final long FAIL_LOCK_MS = 7L * 24 * 3600 * 1000;
	private static final long DECLARE_WINDOW_MS = 60_000L;
	private static final double COFFIN_RANGE = 4.0;

	private static final String[] ACT_GHOSTS = {
			ExistenceOrNothingness.WUSHI_GHOST,
			ExistenceOrNothingness.WUWEN_GHOST,
			ExistenceOrNothingness.WUNIAN_GHOST
	};
	private static final String[] LAST_GHOSTS = {
			ExistenceOrNothingness.WUXING_GHOST,
			ExistenceOrNothingness.WUWO_GHOST
	};

	private static LegendEntity legend;
	private static UUID legendId;
	private static int deadlockTicks;
	private static int sealTicks;
	private static int warnTicks;
	private static String pendingGhost;
	private static boolean awaitingDeclaration;
	private static long declarationUntil;
	private static int ticks;
	private static class_2338 coffinPos;
	private static MinecraftServer SERVER;
	private static double layerBaseDamage;
	private static double layerBaseMaxSpirit;
	private static double layerBaseResistance;
	private static double layerBaseSanity;
	private static double layerBaseRatio = 1.0;
	private static boolean layerBaseCaptured;
	private static boolean layerEverAdded;
	private static final Map<UUID, Outside> OUTSIDE = new HashMap<>();

	private GodRitual() {
	}

	// ------------------------------------------------------------------
	// 初始化
	// ------------------------------------------------------------------

	public static void init() {
		GodRitualStore.init();
		ServerLifecycleEvents.SERVER_STARTED.register(server -> SERVER = server);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> SERVER = null);

		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (world.method_8608() || hand != class_1268.field_5808
					|| !(player instanceof class_3222 serverPlayer)) {
				return class_1269.field_5811;
			}
			class_2338 pos = hitResult.method_17777();
			class_2680 state = world.method_8320(pos);
			if (state.method_26204() instanceof net.minecraft.class_2238) {
				return onBeacon(serverPlayer, (class_3218) world, pos);
			}
			if (isGoldCoffin(state)) {
				return onCoffin(serverPlayer, (class_3218) world, pos);
			}
			return class_1269.field_5811;
		});

		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.method_8608() || hand != class_1268.field_5808
					|| !(player instanceof class_3222 serverPlayer)) {
				return class_1269.field_5811;
			}
			if (!(entity instanceof LegendEntity target)) {
				return class_1269.field_5811;
			}
			return onLegendUse(serverPlayer, target);
		});

		PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
			if (world.method_8608() || !(player instanceof class_3222 serverPlayer)) {
				return true;
			}
			if (!(state.method_26204() instanceof net.minecraft.class_2238)) {
				return true;
			}
			return onBeaconBreak(serverPlayer, (class_3218) world, pos);
		});

		ServerTickEvents.END_SERVER_TICK.register(GodRitual::tick);

		ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
			if (!awaitingDeclaration || System.currentTimeMillis() > declarationUntil) {
				return;
			}
			if (!GodRitualStore.isOwner(sender.method_5667())) {
				return;
			}
			awaitingDeclaration = false;
			String text = message.method_44862();
			if (text != null && !text.isBlank()) {
				GodStore.setDeclaration(text);
			}
			sender.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.declaration_set")
					.method_27692(class_124.field_1065), false);
		});

		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
				resumeOnJoin(handler.field_14140));

		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			// alive=true 是「跨维度重生」（末地 → 主世界在原版就是 respawnPlayer），
			// 不是真死：以前没判会把人从末地回来直接判成破境失败。
			if (!alive) {
				return;
			}
			if (isActive() && GodRitualStore.isOwner(newPlayer.method_5667())) {
				fail(newPlayer, false, "死亡");
			}
		});

		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				GodRitualStore.save());

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 虚无神破境已加载：三碑 / 神胎 / 铃叠加 / 金棺",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 状态查询
	// ------------------------------------------------------------------

	public static boolean isActive() {
		int phase = GodRitualStore.phase();
		return phase == GodRitualStore.PHASE_FALLEN
				|| phase == GodRitualStore.PHASE_ACT
				|| phase == GodRitualStore.PHASE_FINAL
				|| phase == GodRitualStore.PHASE_SEAL;
	}

	public static boolean inFinale() {
		return GodRitualStore.phase() == GodRitualStore.PHASE_FINAL;
	}

	public static boolean isRitualOwner(class_3222 player) {
		return player != null && GodRitualStore.isOwner(player.method_5667());
	}

	public static int layers() {
		return GodRitualStore.layers();
	}

	public static LegendEntity legend() {
		return legend;
	}

	public static String describe(class_3222 player) {
		int phase = GodRitualStore.phase();
		StringBuilder builder = new StringBuilder();
		builder.append("phase=").append(phase)
				.append(" owner=").append(GodRitualStore.owner())
				.append(" beacons=").append(GodRitualStore.beacons().size())
				.append(" act=").append(GodRitualStore.actIndex())
				.append(" fed=").append(String.join(",", GodRitualStore.fed()))
				.append(" layers=").append(GodRitualStore.layers())
				.append(" self=").append(WuwoSelf.get(player))
				.append(" unstable=").append(Math.max(0,
						GodRitualStore.unstableUntil() - System.currentTimeMillis()) / 1000).append("s");
		if (legend != null) {
			builder.append(" legend=").append(legend.getSpiritualStrength())
					.append("/").append(legend.stage())
					.append(legend.isDeadlocked() ? " 死机" : "");
		}
		return builder.toString();
	}

	// ------------------------------------------------------------------
	// 认碑 / 开始
	// ------------------------------------------------------------------

	private static class_1269 onBeacon(class_3222 player, class_3218 world, class_2338 pos) {
		class_1799 main = player.method_6047();
		if (!(main.method_7909() instanceof SoulBellItem)) {
			return class_1269.field_5811;
		}
		if (GodStore.exists() || GodStore.eraEnded()) {
			if (GodStore.isGod(player.method_5667())) {
				GodBeacon.toggleBind(player, world, pos);
				return class_1269.field_5812;
			}
			return class_1269.field_5811;
		}
		if (!AnomalyEffects.isAnomaly(player)) {
			return class_1269.field_5811;
		}
		int level = beaconLevel(world, pos);
		if (level < 4) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.need_full_beacon")
					.method_27692(class_124.field_1061), true);
			return class_1269.field_5812;
		}

		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_IDLE) {
			if (GodRitualStore.isOwner(player.method_5667())) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.ritual_busy")
						.method_27692(class_124.field_1061), true);
				return class_1269.field_5812;
			}
			if (GodRitualStore.beacons().size() >= 3) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.three_ready")
						.method_27692(class_124.field_1065), true);
				return class_1269.field_5812;
			}
			String key = GodBeacon.key(world, pos);
			if (GodRitualStore.beacons().contains(key)) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.beacon_already")
						.method_27692(class_124.field_1080), true);
				return class_1269.field_5812;
			}
			for (String registered : GodRitualStore.beacons()) {
				if (GodBeacon.parseDim(registered)
						.equals(world.method_27983().method_29177().toString())) {
					player.method_7353(class_2561.method_43471(
							"msg.existence_or_nothingness.god.beacon_world_used")
							.method_27692(class_124.field_1061), true);
					return class_1269.field_5812;
				}
			}
			GodRitualStore.addBeacon(key);
			int count = GodRitualStore.beacons().size();
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.god.beacon_ack", count)
					.method_27692(class_124.field_1065), false);
			if (count >= 3) {
				GodRitualStore.setPhase(GodRitualStore.PHASE_READY);
				GodRitualStore.setOwner(player.method_5667());
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.three_done")
						.method_27692(class_124.field_1064), false);
			}
			return class_1269.field_5812;
		}

		if (phase == GodRitualStore.PHASE_READY) {
			if (!GodRitualStore.isOwner(player.method_5667())) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.not_owner")
						.method_27692(class_124.field_1061), true);
				return class_1269.field_5812;
			}
			String first = GodRitualStore.beacons().get(0);
			if (!first.equals(GodBeacon.key(world, pos))) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.start_at_first")
						.method_27692(class_124.field_1061), true);
				return class_1269.field_5812;
			}
			if (!preconditions(player)) {
				return class_1269.field_5812;
			}
			start(player, world, pos);
			return class_1269.field_5812;
		}

		if (phase == GodRitualStore.PHASE_FALLEN) {
			if (!GodRitualStore.isOwner(player.method_5667())) {
				return class_1269.field_5811;
			}
			if (!GodRitualStore.beacons().isEmpty()
					&& !GodRitualStore.beacons().get(0).equals(GodBeacon.key(world, pos))) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.start_at_first")
						.method_27692(class_124.field_1061), true);
				return class_1269.field_5812;
			}
			if (!hasGodhead(player)) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.need_godhead")
						.method_27692(class_124.field_1061), true);
				return class_1269.field_5812;
			}
			observe(player, world, pos);
			return class_1269.field_5812;
		}

		if (phase == GodRitualStore.PHASE_ACT) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.act_reminder")
					.method_27692(class_124.field_1080), true);
			return class_1269.field_5812;
		}
		return class_1269.field_5811;
	}

	/** 前置：五鬼 10 级、铃认主 + 巅峰、照片、遗忘鬼容器、自我 ≥30、棺材钉。 */
	private static boolean preconditions(class_3222 player) {
		if (GodStore.stage() != GodStore.STAGE_NONE || GodStore.eraEnded()) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.has_god")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (GodRitualStore.unstable(System.currentTimeMillis())) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.locked")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (!hasFiveGhosts(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.need_five")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (!fiveAtMax(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.need_level10")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (!SoulBellState.isOwner(player) || SoulBellState.peakData(player.method_5667()) == null) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.need_bell")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (!hasNamedPhoto(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.need_photo")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (!hasForgottenContainer(player)) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.need_container")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (WuwoSelf.get(player) < 30) {
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.god.need_self", WuwoSelf.get(player))
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (!hasItem(player, "smfs:coffin_nail")) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.need_nail")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		for (String key : GodRitualStore.beacons()) {
			class_3218 world = worldOf(player, GodBeacon.parseDim(key));
			class_2338 pos = GodBeacon.parsePos(key);
			if (world == null || pos == null) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.beacon_gone")
						.method_27692(class_124.field_1061), true);
				return false;
			}
			// 别为了校验别的碑去同步加载区块（三座碑可以跨维度、玩家只在其中一座旁边）：
			// 没加载的那座先当它在，等破境走到那儿、玩家本人在场时再校验。
			if (!world.method_8393(pos.method_10263() >> 4, pos.method_10260() >> 4)) {
				continue;
			}
			if (beaconLevel(world, pos) < 4) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.beacon_gone")
						.method_27692(class_124.field_1061), true);
				return false;
			}
		}
		return true;
	}

	private static void start(class_3222 player, class_3218 world, class_2338 pos) {
		GodRitualStore.setOwner(player.method_5667());
		GodRitualStore.setSelfAtStart(WuwoSelf.get(player));
		GodRitualStore.setPhase(GodRitualStore.PHASE_FALLEN);
		if (!hasGodhead(player)) {
			class_1799 stack = new class_1799(ModItems.GODHEAD);
			class_1542 item = new class_1542(world, pos.method_10263() + 0.5, pos.method_10264() + 1.5,
					pos.method_10260() + 0.5, stack);
			item.method_35190();
			world.method_8649(item);
		}
		world.method_8396(null, pos, class_3417.field_19344,
				class_3419.field_15248, 1.2f, 0.5f);
		player.method_7353(class_2561.method_43471(
				"msg.existence_or_nothingness.god.godhead_fell")
				.method_27692(class_124.field_1064), false);
	}

	private static void observe(class_3222 player, class_3218 world, class_2338 pos) {
		GodRitualStore.setPhase(GodRitualStore.PHASE_ACT);
		GodRitualStore.setActIndex(0);
		spawnLegend(player, world, pos.method_10263() + 0.5, pos.method_10264() + 1.0, pos.method_10260() + 0.5, 0);
		world.method_8396(null, pos, class_3417.field_38830,
				class_3419.field_15248, 1.0f, 0.35f);
		player.method_7353(class_2561.method_43471(
				"msg.existence_or_nothingness.god.observed")
				.method_27692(class_124.field_1064), false);
	}

	// ------------------------------------------------------------------
	// 神胎 / 战斗
	// ------------------------------------------------------------------

	private static LegendEntity spawnLegend(class_3222 player, class_3218 world,
										   double x, double y, double z, int stage) {
		if (legend != null && !legend.method_31481()) {
			legend.method_31472();
		}
		LegendEntity entity = ModEntities.LEGEND.method_5883(world);
		if (entity == null) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神胎生成失败（实体类型没注册）",
					ExistenceOrNothingness.MOD_ID);
			return null;
		}
		entity.method_5808(x, y, z, 0f, 0f);
		// 清掉这一带残留的旧神胎（重启 / 换幕时可能留下）
		try {
			world.method_8390(LegendEntity.class,
							new net.minecraft.class_238(x - 48, y - 24, z - 48,
									x + 48, y + 48, z + 48),
							e -> e != entity)
					.forEach(LegendEntity::method_31472);
		} catch (Throwable ignored) {
			// 区块没加载就算了
		}
		entity.setTargetPlayer(player.method_5667(), player.method_5477().getString());
		entity.setStage(stage);
		entity.method_5665(garbleText());
		entity.method_5880(true);
		entity.method_5971();
		world.method_8649(entity);
		legend = entity;
		legendId = entity.method_5667();
		deadlockTicks = 0;
		return entity;
	}

	public static void onLegendDeadlocked(LegendEntity entity) {
		if (entity != legend || !isActive()) {
			return;
		}
		deadlockTicks = DEADLOCK_TICKS;
		class_3222 owner = ownerPlayer();
		if (owner == null) {
			return;
		}
		if (GodRitualStore.phase() == GodRitualStore.PHASE_FINAL) {
			if (allLastFed()) {
				owner.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.deadlock_slot")
						.method_27692(class_124.field_1065), true);
			} else {
				owner.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.deadlock_feed_last")
						.method_27692(class_124.field_1065), true);
			}
		} else {
			owner.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.deadlock_feed")
					.method_27692(class_124.field_1065), true);
		}
	}

	public static void onLegendAttack(class_3222 player, LegendEntity entity) {
		if (!isRitualOwner(player)) {
			return;
		}
		if (GodRitualStore.phase() == GodRitualStore.PHASE_FINAL) {
			onLegendErase(player);
		}
	}

	/** 神胎的「抹除」：在无我之境抹的是记录层，不是血。 */
	public static void onLegendErase(class_3222 player) {
		if (!isRitualOwner(player) || GodRitualStore.phase() != GodRitualStore.PHASE_FINAL) {
			return;
		}
		int layers = GodRitualStore.layers();
		if (layers <= 0) {
			if (!layerEverAdded) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.stack_first")
						.method_27692(class_124.field_1061), true);
				return;
			}
			fail(player, true, "被抹空");
			return;
		}
		layers--;
		GodRitualStore.setLayers(layers);
		if (layers <= 0) {
			clearFive(player);
			layerBaseCaptured = false;
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.layers_gone")
					.method_27692(class_124.field_1061), true);
		} else {
			applyLayerBonus(player);
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.god.layer_stripped", layers)
					.method_27692(class_124.field_1063), true);
		}
	}

	// ------------------------------------------------------------------
	// 层 = 巅峰五鬼的倍数（攻击封顶 3 层，其余按层数）
	// ------------------------------------------------------------------

	private static void captureLayerBase(class_3222 player) {
		try {
			class_2487 data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				layerBaseCaptured = false;
				return;
			}
			layerBaseDamage = data.method_10574("spiritDamage");
			layerBaseMaxSpirit = data.method_10574("maxSpirit");
			layerBaseResistance = data.method_10574("spiritResistance");
			layerBaseSanity = data.method_10574("sanity");
			layerBaseRatio = layerBaseMaxSpirit <= 0 ? 1.0
					: Math.max(0.0, Math.min(1.0,
					data.method_10574("currentSpirit") / layerBaseMaxSpirit));
			layerBaseCaptured = true;
		} catch (Throwable t) {
			layerBaseCaptured = false;
		}
	}

	/**
	 * 把层数乘到面板上。
	 *
	 * <p>「1 层 = 多一份巅峰五鬼的副本」，所以倍率是 {@code 1 + 层数}：
	 * 叠一层就该看到面板翻倍，而不是乘 1（以前写成 {@code * layers}，第一层等于什么都没做）。
	 *
	 * <p>三幕和终幕都走这里：三幕叠层以前只给五鬼加复苏，面板一动不动，看着就像在叠滚木。
	 */
	private static void applyLayerBonus(class_3222 player) {
		if (!layerBaseCaptured) {
			return;
		}
		int layers = GodRitualStore.layers();
		if (layers <= 0) {
			return;
		}
		try {
			class_2487 data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				return;
			}
			int copies = 1 + layers;
			int attack = Math.min(ATTACK_LAYER_CAP, copies);
			double max = layerBaseMaxSpirit * copies;
			data.method_10549("spiritDamage", layerBaseDamage * attack);
			data.method_10549("maxSpirit", max);
			data.method_10549("currentSpirit", max * layerBaseRatio);
			data.method_10549("spiritResistance", layerBaseResistance * copies);
			data.method_10549("sanity", layerBaseSanity * copies);
			PlayerEvents.setSpiritAttributes(player, data);
		} catch (Throwable ignored) {
			// 面板字段对不上就只保留副本层
		}
	}

	private static class_1269 onLegendUse(class_3222 player, LegendEntity target) {
		if (!isRitualOwner(player)) {
			return class_1269.field_5811;
		}
		// 重启 / 换幕之后 legend 可能是 null 或者已经被丢弃：点到哪只就认哪只，
		// 否则 target != legend 直接 PASS，右键没有任何反应（看上去就是「喂不了」）。
		if (legend == null || legend.method_31481() || !legend.method_5805()) {
			legend = target;
			legendId = target.method_5667();
		}
		if (target != legend) {
			return class_1269.field_5811;
		}
		// 铃：主手 / 副手 / 背包都算，和 stack() 用同一个 findBell。
		// 以前只认主手，铃在副手、或者手里举着别的（棺材钉）时右键完全没反应。
		if (BellActions.findBell(player).method_7960()) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.feed_need_bell")
					.method_27692(class_124.field_1061), true);
			return class_1269.field_5812;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_ACT) {
			if (!target.isDeadlocked() && deadlockTicks <= 0) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.need_deadlock")
						.method_27692(class_124.field_1061), true);
				return class_1269.field_5812;
			}
			String candidate = nextActGhost(player);
			if (candidate == null) {
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.all_fed")
						.method_27692(class_124.field_1080), true);
				return class_1269.field_5812;
			}
			pendingGhost = candidate;
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.god.feed_chosen",
					ghostName(candidate)).method_27692(class_124.field_1065), false);
			return class_1269.field_5812;
		}
		if (phase == GodRitualStore.PHASE_FINAL) {
			if (!GodRitualStore.fed(ExistenceOrNothingness.WUXING_GHOST)) {
				if (feedLast(player, ExistenceOrNothingness.WUXING_GHOST)) {
					return class_1269.field_5812;
				}
				return class_1269.field_5812;
			}
			if (!GodRitualStore.fed(ExistenceOrNothingness.WUWO_GHOST)) {
				feedLast(player, ExistenceOrNothingness.WUWO_GHOST);
				return class_1269.field_5812;
			}
			if (target.isDeadlocked() || deadlockTicks > 0) {
				enterSlot(player);
				return class_1269.field_5812;
			}
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.final_hit")
					.method_27692(class_124.field_1065), true);
			return class_1269.field_5812;
		}
		return class_1269.field_5811;
	}

	/** 喂最后两只（无形、无我）。 */
	private static boolean feedLast(class_3222 player, String type) {
		if (!hasTamed(player, type)) {
			player.method_7353(class_2561.method_43469(
					"msg.existence_or_nothingness.god.feed_missing", ghostName(type))
					.method_27692(class_124.field_1061), true);
			return false;
		}
		clearSlot(player, type);
		GodRitualStore.addFed(type);
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.god.fed", ghostName(type))
				.method_27692(class_124.field_1064), false);
		if (allLastFed()) {
			if (legend != null) {
				legend.setStage(4);
				legend.grace();
			}
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.complete")
					.method_27692(class_124.field_1061), false);
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.stack_hint")
					.method_27692(class_124.field_1065), false);
		}
		return true;
	}

	private static boolean allLastFed() {
		return GodRitualStore.fed(ExistenceOrNothingness.WUXING_GHOST)
				&& GodRitualStore.fed(ExistenceOrNothingness.WUWO_GHOST);
	}

	// ------------------------------------------------------------------
	// 拆碑 / 进入无我之境
	// ------------------------------------------------------------------

	private static boolean onBeaconBreak(class_3222 player, class_3218 world, class_2338 pos) {
		if (!isRitualOwner(player) || GodRitualStore.phase() != GodRitualStore.PHASE_ACT) {
			return true;
		}
		String key = GodBeacon.key(world, pos);
		int index = GodRitualStore.actIndex();
		if (index < 0 || index >= GodRitualStore.beacons().size()
				|| !GodRitualStore.beacons().get(index).equals(key)) {
			return true;
		}
		if (pendingGhost == null) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.feed_first")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		if (deadlockTicks <= 0 && (legend == null || !legend.isDeadlocked())) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.window_closed")
					.method_27692(class_124.field_1061), true);
			return false;
		}
		MinecraftServer server = player.method_5682();
		if (server != null) {
			server.execute(() -> finishAct(player, world, pos));
		}
		return true;
	}

	private static void finishAct(class_3222 player, class_3218 world, class_2338 pos) {
		if (!isRitualOwner(player) || pendingGhost == null) {
			return;
		}
		String fed = pendingGhost;
		pendingGhost = null;
		clearSlot(player, fed);
		GodRitualStore.addFed(fed);
		payActCost(player);
		removePyramid(world, pos);

		int next = GodRitualStore.actIndex() + 1;
		GodRitualStore.setActIndex(next);
		if (next < ACTS) {
			moveToAct(player, next);
		} else {
			enterFinale(player);
		}
	}

	private static void payActCost(class_3222 player) {
		int index = GodRitualStore.actIndex();
		if (index == 0) {
			takeNamedPhoto(player);
		} else if (index == 1) {
			takeForgottenContainer(player);
		} else if (index == 2) {
			SoulBellState.removePeak(player.method_5667());
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.peak_burned")
					.method_27692(class_124.field_1063), false);
		}
	}

	private static void moveToAct(class_3222 player, int index) {
		String key = GodRitualStore.beacons().get(index);
		class_3218 world = worldOf(player, GodBeacon.parseDim(key));
		class_2338 pos = GodBeacon.parsePos(key);
		if (world == null || pos == null) {
			fail(player, false, "碑不见了");
			return;
		}
		player.method_14251(world, pos.method_10263() + 0.5, pos.method_10264() + 1.0, pos.method_10260() + 0.5,
				player.method_36454(), player.method_36455());
		spawnLegend(player, world, pos.method_10263() + 0.5, pos.method_10264() + 1.0,
				pos.method_10260() + 3.0, index);
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.god.next_beacon", index + 1)
				.method_27692(class_124.field_1065), false);
	}

	private static void enterFinale(class_3222 player) {
		GodRitualStore.setPhase(GodRitualStore.PHASE_FINAL);
		// 三幕里叠的层不清零，直接带进无我之境
		int carried = GodRitualStore.layers();
		layerBaseCaptured = false;
		layerEverAdded = carried > 0;
		MinecraftServer server = player.method_5682();
		class_3218 realm = server == null ? null : server.method_3847(WuwoRealm.REALM);
		if (realm == null) {
			fail(player, false, "无我之境不存在");
			return;
		}
		WuwoRealm.buildPlatform(realm);
		player.method_14251(realm, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				player.method_36454(), player.method_36455());
		spawnLegend(player, realm, WuwoRealm.SPAWN_X + 1.0, WuwoRealm.SPAWN_Y,
				WuwoRealm.SPAWN_Z + 1.0, 3);
		applyCarriedLayers(player);
		player.method_7353(class_2561.method_43471(
				"msg.existence_or_nothingness.god.finale_begin")
				.method_27692(class_124.field_1064), false);
	}

	private static void enterSlot(class_3222 player) {
		GodRitualStore.setPhase(GodRitualStore.PHASE_SEAL);
		deadlockTicks = 0;
		if (legend != null) {
			legend.method_31472();
			legend = null;
		}
		// 金棺不再由模组代放：清掉上一趟的记录，等玩家自己放下、右键认领、躺进去
		coffinPos = null;
		GodRitualStore.setCoffinKey("");
		awaitingDeclaration = true;
		declarationUntil = System.currentTimeMillis() + DECLARE_WINDOW_MS;
		player.method_7353(class_2561.method_43471(
				"msg.existence_or_nothingness.god.slot_in")
				.method_27692(class_124.field_1065), false);
		player.method_7353(class_2561.method_43471(
				"msg.existence_or_nothingness.god.declaration_prompt")
				.method_27692(class_124.field_1065), false);
	}

	// ------------------------------------------------------------------
	// 金棺 / 成神
	// ------------------------------------------------------------------

	private static boolean isGoldCoffin(class_2680 state) {
		return state != null && state.method_26204() != class_2246.field_10124
				&& class_7923.field_41175.method_10221(state.method_26204()).toString()
				.equals("smfs:gold_coffin");
	}

	/** 玩家是不是真的躺进了这一口棺材（本体方块躺下时把姿态设成 SLEEPING、坐标钉在棺材块上）。 */
	private static boolean isLyingInCoffin(class_3222 player) {
		return coffinPos != null
				&& player.method_18376() == class_4050.field_18078
				&& player.method_24515().equals(coffinPos);
	}

	/**
	 * 右键金棺。
	 *
	 * <p>金棺由玩家自己放：第一次右键就把这一口认下来（记坐标 + 存档），
	 * 之后再把盖子摆成「开、空」，把这一下右键交回给本体方块自己的
	 * {@code GoldCoffinBlock.onUse} 去 {@code layPlayerInCoffin}——
	 * 躺下的姿态、朝向、位置同步都是本体做的，我们不要自己造一遍。
	 *
	 * <p>固化不在这一下起：要等人真的躺进去（{@link #isLyingInCoffin}），见 {@code tick()}。
	 */
	private static class_1269 onCoffin(class_3222 player, class_3218 world, class_2338 pos) {
		if (!isRitualOwner(player) || GodRitualStore.phase() != GodRitualStore.PHASE_SEAL) {
			return class_1269.field_5811;
		}
		String key = GodBeacon.key(world, pos);
		if (GodRitualStore.coffinKey().isEmpty()) {
			coffinPos = pos;
			GodRitualStore.setCoffinKey(key);
		} else if (!GodRitualStore.coffinKey().equals(key)) {
			// 不是认下的那一口：交给方块自己处理
			return class_1269.field_5811;
		}
		if (sealTicks > 0) {
			return class_1269.field_5812;
		}
		// 盖子关着 / 被占过，本体方块会把人挡在外面，先帮它摆成「开、空」
		class_2680 state = world.method_8320(pos);
		if (isGoldCoffin(state)) {
			world.method_8652(pos, state
					.method_11657(GoldCoffinBlock.OPEN, true)
					.method_11657(GoldCoffinBlock.OCCUPIED, false), 3);
		}
		if (player.method_5715()) {
			// 潜行右键在本体方块里是「开关盖子」，不会躺进去
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.coffin_no_sneak")
					.method_27692(class_124.field_1080), true);
			return class_1269.field_5812;
		}
		return class_1269.field_5811;
	}

	private static void finishRitual(class_3222 player) {
		sealTicks = 0;
		layerBaseCaptured = false;
		layerEverAdded = false;
		awaitingDeclaration = false;
		legend = null;
		clearFive(player);
		WuwoSelf.set(player, WuwoSelf.MAX);
		GodRoute.becomeGod(player);
		GodImmunity.ensure(player);
		GodRitualStore.clearRun();
		GodRitualStore.setPhase(GodRitualStore.PHASE_DONE);
		player.method_7353(class_2561.method_43471(
				"msg.existence_or_nothingness.god.become")
				.method_27692(class_124.field_1065), false);
		player.method_37908().method_8396(null, player.method_24515(),
				class_3417.field_15195, class_3419.field_15248, 1.0f, 0.8f);
		// 终局是在无我之境里打的：成神那一刻把人送出去，
		// 否则新神站在那个维度里、出口只有「别人用铃带你回去」和 /changhe wuwo restore。
		leaveWuwoRealm(player);
		GodNet.syncAll(player.method_5682());
	}

	/** 成神时如果人还在无我之境，清掉流放标记、送回主世界出生点。 */
	public static void leaveWuwoRealm(class_3222 player) {
		if (player.method_37908() == null
				|| !WuwoRealm.REALM.equals(player.method_37908().method_27983())) {
			return;
		}
		if (player instanceof he.player.SelfCarrier carrier) {
			carrier.eon$clearWuwoLost();
			carrier.eon$setWuwoDead(false);
		}
		class_3218 overworld = player.method_5682() == null ? null
				: player.method_5682().method_30002();
		if (overworld == null) {
			return;
		}
		class_2338 spawn = overworld.method_43126();
		player.method_14251(overworld, spawn.method_10263() + 0.5, spawn.method_10264() + 1.0,
				spawn.method_10260() + 0.5, player.method_36454(), player.method_36455());
	}

	// ------------------------------------------------------------------
	// 失败 / 复原
	// ------------------------------------------------------------------

	private static void fail(class_3222 player, boolean replaced, String reason) {
		if (!isActive() || player == null) {
			return;
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 虚无神破境失败：{}（被替换={}）",
				ExistenceOrNothingness.MOD_ID, reason, replaced);
		int selfAtStart = GodRitualStore.selfAtStart();
		GodRitualStore.clearRun();
		GodRitualStore.setUnstable(System.currentTimeMillis() + FAIL_LOCK_MS);
		GodRitualStore.setReplaced(replaced);
		if (legend != null) {
			legend.method_31472();
			legend = null;
		}
		deadlockTicks = 0;
		sealTicks = 0;
		layerBaseCaptured = false;
		layerEverAdded = false;
		pendingGhost = null;
		awaitingDeclaration = false;
		clearFive(player);
		restoreFive(player);
		if (!replaced) {
			WuwoSelf.set(player, Math.max(1, selfAtStart));
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.ritual_fail")
					.method_27692(class_124.field_1061), false);
			if (WuwoRealm.isLost(player)) {
				try {
					WuwoCollapse.restore(player);
				} catch (Throwable ignored) {
					// 还原失败就留在原地
				}
			} else if (player.method_37908().method_27983().equals(WuwoRealm.REALM)
					&& SERVER != null) {
				class_3218 overworld = SERVER.method_30002();
				class_2338 spawn = overworld.method_43126();
				player.method_14251(overworld, spawn.method_10263() + 0.5, spawn.method_10264() + 1.0,
						spawn.method_10260() + 0.5, player.method_36454(), player.method_36455());
			}
		} else {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.replaced")
					.method_27692(class_124.field_1079), false);
			try {
				WuwoRealm.confine(player, false);
			} catch (Throwable ignored) {
				// 兜底：至少把锁写上
			}
		}
	}

	/** 五鬼复原：10 级、复苏 0。 */
	private static void restoreFive(class_3222 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		String[] types = {
				ExistenceOrNothingness.WUSHI_GHOST,
				ExistenceOrNothingness.WUWEN_GHOST,
				ExistenceOrNothingness.WUNIAN_GHOST,
				ExistenceOrNothingness.WUXING_GHOST,
				ExistenceOrNothingness.WUWO_GHOST
		};
		for (String type : types) {
			try {
				if (api.hasTamedGhost(player, type)) {
					continue;
				}
				int slot = freeSlot(api, player);
				if (slot < 0) {
					continue;
				}
				class_1792 item = ghostItem(type);
				if (item == null) {
					continue;
				}
				api.setGhostSlotItem(player, slot, new class_1799(item));
				api.setGhostSlotLevel(player, slot, 10);
				api.setGhostSlotRevivalDegree(player, slot, 0);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 五鬼复原失败：{}",
						ExistenceOrNothingness.MOD_ID, type, t);
			}
		}
		recalculate(player);
	}

	private static void clearFive(class_3222 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		for (int slot = 0; slot < 10; slot++) {
			try {
				String type = api.getGhostTypeInSlot(player, slot);
				if (type == null) {
					continue;
				}
				if (type.equals(ExistenceOrNothingness.WUSHI_GHOST)
						|| type.equals(ExistenceOrNothingness.WUWEN_GHOST)
						|| type.equals(ExistenceOrNothingness.WUNIAN_GHOST)
						|| type.equals(ExistenceOrNothingness.WUXING_GHOST)
						|| type.equals(ExistenceOrNothingness.WUWO_GHOST)) {
					api.clearGhostSlot(player, slot);
				}
			} catch (Throwable ignored) {
				// 未解锁槽位读不出来
			}
		}
		recalculate(player);
	}

	private static void clearSlot(class_3222 player, String type) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		for (int slot = 0; slot < 10; slot++) {
			try {
				if (type.equals(api.getGhostTypeInSlot(player, slot))) {
					api.clearGhostSlot(player, slot);
					recalculate(player);
					return;
				}
			} catch (Throwable ignored) {
				// 同上
			}
		}
	}

	private static int freeSlot(TameableItemAPI api, class_3222 player) {
		for (int slot = 0; slot < 10; slot++) {
			try {
				if (!api.isGhostSlotOccupied(player, slot)) {
					return slot;
				}
			} catch (Throwable ignored) {
				// 未解锁
			}
		}
		return -1;
	}

	private static void recalculate(class_3222 player) {
		try {
			PlayerEvents.recalculateAllSpiritAttributesFromSlots(player);
		} catch (Throwable ignored) {
			// 本体版本差异
		}
	}

	// ------------------------------------------------------------------
	// 铃：叠加 / 自我
	// ------------------------------------------------------------------

	/** 铃的右键在仪式里优先走这里（身体念头 = 叠层）。 */
	public static boolean onBellUse(class_3222 player, class_1799 stack) {
		if (!isRitualOwner(player)) {
			return false;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_SEAL) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.seal_no_bell")
					.method_27692(class_124.field_1080), true);
			return true;
		}
		if (phase != GodRitualStore.PHASE_ACT && phase != GodRitualStore.PHASE_FINAL) {
			return false;
		}
		if (player.method_5715()) {
			return false;
		}
		if (BellMode.get(stack) != BellMode.BODY) {
			return false;
		}
		// 三幕里也能叠层：三幕的 stack() 只加复苏，不会像「唤回巅峰」那样
		// 把已经喂进碑的鬼恢复回槽位，所以没必要拦。
		stack(player);
		return true;
	}

	private static void stack(class_3222 player) {
		int layers = GodRitualStore.layers();
		// 层数不设上限：只卡资源（每层 3 铃魂 + 10 自我）。
		// 只有「灵异力量」那一项封顶 3 层（见 applyLayerBonus），其余按层数一直叠。
		if (WuwoSelf.get(player) <= LAYER_SELF) {
			selfBacklash(player);
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.self_low")
					.method_27692(class_124.field_1061), true);
			return;
		}
		class_1799 bell = BellActions.findBell(player);
		if (bell == null || BellEnergy.get(bell) < LAYER_ENERGY) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.layer_no_energy")
					.method_27692(class_124.field_1061), true);
			return;
		}
		BellEnergy.consume(bell, LAYER_ENERGY);
		WuwoSelf.drain(player, LAYER_SELF);
		if (GodRitualStore.phase() == GodRitualStore.PHASE_FINAL) {
			// 层 = 巅峰五鬼的副本；写回槽位让技能与面板都可用
			clearFive(player);
			restoreFive(player);
			captureLayerBase(player);
		} else {
			// 三幕不能复原五鬼（会把喂进碑的鬼带回来），所以只加复苏；
			// 但面板同样要吃倍率，第一次叠层时抓一次基准。
			addRevival(player, LAYER_REVIVAL);
			if (!layerBaseCaptured) {
				// 重进服务器后 panel 里可能还留着上次乘过的数值，
				// 先按鬼槽重算一遍再抓基准，否则拿乘过的当基准再乘一次就越叠越离谱。
				recalculate(player);
				captureLayerBase(player);
			}
		}
		layers++;
		GodRitualStore.setLayers(layers);
		layerEverAdded = true;
		applyLayerBonus(player);
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.god.layer_added", layers)
				.method_27692(class_124.field_1065), true);
	}

	/**
	 * 自我值不够还硬要叠层：反噬一次 3000 灵异伤害。
	 *
	 * <p>走本体的 {@link PlayerEvents#handleSpiritDamage}，和鬼打人同一条结算：
	 * 先按灵异抗性减伤，再拿灵异值顶，灵异值不够的溢出部分才扣血。
	 */
	private static void selfBacklash(class_3222 player) {
		try {
			PlayerEvents.handleSpiritDamage(player, SELF_BACKLASH, SELF_BACKLASH,
					ModDamageSources.ghost(player.method_37908()));
		} catch (Throwable ignored) {
			// 本体版本差异：反噬失败也不能把叠层流程卡住
		}
	}

	/**
	 * 把已经叠好的层带进无我之境（进终幕 / 终幕里重进服务器都走这里）。
	 *
	 * <p>存档里只存层数，{@code layerBase*} 是运行时字段，重启就没了。
	 * 不补这一步的话：层数看着有，但 {@link #applyLayerBonus} 没有基准会一直空转，
	 * 而且到 3 层封顶后连叠都叠不动，等于白叠。
	 *
	 * <p>和 {@link #stack} 的 FINAL 分支同一个口径：五鬼先恢复成巅峰副本 → 抓基准 → 倍率立刻生效。
	 * {@code layerBaseCaptured} 已经是 true 就不重来，避免反复抓基准把倍率乘上去。
	 */
	private static void applyCarriedLayers(class_3222 player) {
		if (GodRitualStore.layers() <= 0 || layerBaseCaptured) {
			return;
		}
		clearFive(player);
		restoreFive(player);
		captureLayerBase(player);
		applyLayerBonus(player);
	}

	/** 仪式里每一次叠层给五鬼加复苏；加满会被本体秒杀，这是设计内的风险。 */
	private static void addRevival(class_3222 player, int amount) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return;
		}
		for (int slot = 0; slot < 10; slot++) {
			try {
				String type = api.getGhostTypeInSlot(player, slot);
				if (type == null || !isFive(type)) {
					continue;
				}
				int current = api.getGhostSlotRevivalDegree(player, slot);
				api.setGhostSlotRevivalDegree(player, slot, current + amount);
			} catch (Throwable ignored) {
				// 同上
			}
		}
	}

	/** 自我念头：10 铃魂换 30 自我值。由 BellActions 调用。 */
	public static boolean restoreSelf(class_3222 player, class_1799 stack) {
		if (WuwoSelf.get(player) >= WuwoSelf.MAX) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.self_full")
					.method_27692(class_124.field_1080), true);
			return true;
		}
		if (BellEnergy.get(stack) < 10) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.self_no_energy")
					.method_27692(class_124.field_1061), true);
			return true;
		}
		BellEnergy.consume(stack, 10);
		WuwoSelf.set(player, Math.min(WuwoSelf.MAX, WuwoSelf.get(player) + 30));
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.god.self_back", WuwoSelf.get(player))
				.method_27692(class_124.field_1065), true);
		return true;
	}

	// ------------------------------------------------------------------
	// 仪式外的叠加：唤回巅峰之后，潜行+右键（身体念头）
	// ------------------------------------------------------------------

	private static final class Outside {
		double damage;
		double maxSpirit;
		double resistance;
		double sanity;
		double ratio = 1.0;
		int layers;
	}

	/**
	 * 仪式外：虚无异类在「身体」念头下已经唤回巅峰，潜行+右键 = 叠一层。
	 *
	 * <p>这里不再另存一份「原状」：身体效果结束时 {@link BellBody} 自己会把巅峰
	 * 还原成原状，我们只要把层记录丢掉，面板就跟着回去了。
	 */
	public static boolean onSneakBell(class_3222 player, class_1799 stack) {
		if (player == null || !AnomalyEffects.isAnomaly(player)) {
			return false;
		}
		// 破境正在跑（三幕 / 无我之境）：直接走仪式那套叠层——
		// 同一份层数、同一套面板倍率、同样的资源消耗，不要再另开一套 OUTSIDE。
		// 以前这里直接 return false，破境卡在某一幕时，仪式外就再也叠不了了。
		if (GodRitualStore.isOwner(player.method_5667())) {
			int phase = GodRitualStore.phase();
			if (phase == GodRitualStore.PHASE_ACT || phase == GodRitualStore.PHASE_FINAL) {
				stack(player);
				return true;
			}
		}
		if (BellMode.get(stack) != BellMode.BODY || !BellBody.isActive(player)) {
			return false;
		}
		if (WuwoSelf.get(player) <= LAYER_SELF) {
			selfBacklash(player);
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.self_low")
					.method_27692(class_124.field_1061), true);
			return true;
		}
		if (BellEnergy.get(stack) < LAYER_ENERGY) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.layer_no_energy")
					.method_27692(class_124.field_1061), true);
			return true;
		}
		Outside record = OUTSIDE.get(player.method_5667());
		if (record == null) {
			// 基准要在资源检查之后再抓：以前先抓后查，失败了会留一条旧基准，
			// 下次真叠的时候拿旧数值算，面板看着就不对。
			record = captureOutside(player);
			if (record == null) {
				return false;
			}
			OUTSIDE.put(player.method_5667(), record);
		}
		BellEnergy.consume(stack, LAYER_ENERGY);
		WuwoSelf.drain(player, LAYER_SELF);
		addRevival(player, LAYER_REVIVAL);
		record.layers++;
		applyOutside(player, record);
		player.method_7353(class_2561.method_43469(
				"msg.existence_or_nothingness.god.layer_outside", record.layers)
				.method_27692(class_124.field_1065), true);
		return true;
	}

	private static Outside captureOutside(class_3222 player) {
		try {
			class_2487 data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				return null;
			}
			Outside record = new Outside();
			record.damage = data.method_10574("spiritDamage");
			record.maxSpirit = data.method_10574("maxSpirit");
			record.resistance = data.method_10574("spiritResistance");
			record.sanity = data.method_10574("sanity");
			record.ratio = record.maxSpirit <= 0 ? 1.0
					: Math.max(0.0, Math.min(1.0,
					data.method_10574("currentSpirit") / record.maxSpirit));
			return record;
		} catch (Throwable t) {
			return null;
		}
	}

	private static void applyOutside(class_3222 player, Outside record) {
		try {
			class_2487 data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				return;
			}
			// 攻击只吃 3 层，其他按层数一直叠
			int attack = Math.min(ATTACK_LAYER_CAP, 1 + record.layers);
			double max = record.maxSpirit * (1 + record.layers);
			data.method_10549("spiritDamage", record.damage * attack);
			data.method_10549("maxSpirit", max);
			data.method_10549("currentSpirit", max * record.ratio);
			data.method_10549("spiritResistance", record.resistance * (1 + record.layers));
			data.method_10549("sanity", record.sanity * (1 + record.layers));
			PlayerEvents.setSpiritAttributes(player, data);
		} catch (Throwable ignored) {
			// 面板字段对不上就只保留层数
		}
	}

	private static void tickOutsideStacks(MinecraftServer server) {
		if (OUTSIDE.isEmpty()) {
			return;
		}
		var iterator = OUTSIDE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Outside> entry = iterator.next();
			class_3222 player = server.method_3760().method_14602(entry.getKey());
			if (player == null || !player.method_5805() || !BellBody.isActive(player)) {
				// 不写面板：身体效果结束会自己还原原状
				iterator.remove();
				continue;
			}
			applyOutside(player, entry.getValue());
		}
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (++ticks % 20 == 0) {
			GodRitualStore.save();
			tickOutsideStacks(server);
		}
		if (!isActive()) {
			return;
		}
		class_3222 player = ownerPlayer();
		if (player == null) {
			return;
		}
		if (!player.method_5805()) {
			fail(player, false, "死亡");
			return;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_SEAL) {
			// 人真的躺进棺材里才开始固化（谁按的右键不重要，姿态和坐标对得上才算进去）
			if (sealTicks <= 0 && isLyingInCoffin(player)) {
				sealTicks = SEAL_TICKS;
				player.method_37908().method_8396(null, coffinPos, class_3417.field_14703,
						class_3419.field_15248, 1.0f, 0.5f);
			}
			tickSeal(player);
			return;
		}
		if (phase != GodRitualStore.PHASE_ACT && phase != GodRitualStore.PHASE_FINAL) {
			return;
		}
		if (legend == null || legend.method_31481() || !legend.method_5805()) {
			respawnLegend(player);
		}
		if (legend != null && !legend.method_31481()) {
			// 头顶的乱码一直在变：每 20 tick 换一段
			if (++garbleTicks >= GARBLE_TICKS) {
				garbleTicks = 0;
				legend.method_5665(garbleText());
			}
		} else {
			garbleTicks = 0;
		}
		// 死机不会自己醒：神胎不会重启，喂鬼 / 拆碑什么时候来都行。
		// 这里只走计数（onLegendUse / onBeaconBreak 的宽限），绝不再动 legend 的死机状态。
		if (deadlockTicks > 0) {
			deadlockTicks--;
		}
		if (WuwoSelf.get(player) <= 0) {
			fail(player, true, "自我值归零");
			return;
		}
		if (WuwoSelf.get(player) <= 10) {
			if (warnTicks <= 0) {
				warnTicks = 60;
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.self_warn")
						.method_27692(class_124.field_1079), true);
				player.method_37908().method_8396(null, player.method_24515(),
						class_3417.field_19167, class_3419.field_15248, 1.0f, 0.5f);
			}
			if (warnTicks > 0) {
				warnTicks--;
			}
		} else {
			warnTicks = 0;
		}
		if (ticks % 10 == 0) {
			actionBar(player);
		}
	}

	private static void tickSeal(class_3222 player) {
		if (sealTicks <= 0) {
			return;
		}
		if (coffinPos != null && player.method_37908() instanceof class_3218 world) {
			if (player.method_24515().method_10262(coffinPos) > COFFIN_RANGE * COFFIN_RANGE) {
				fail(player, false, "离开金棺");
				return;
			}
		}
		sealTicks--;
		if (sealTicks == 0) {
			finishRitual(player);
		}
	}

	private static void actionBar(class_3222 player) {
		int phase = GodRitualStore.phase();
		if (phase != GodRitualStore.PHASE_ACT && phase != GodRitualStore.PHASE_FINAL) {
			return;
		}
		String text = "碑 " + (GodRitualStore.actIndex() + 1) + "/" + ACTS
				+ " · 层 " + GodRitualStore.layers()
				+ " · 自我 " + WuwoSelf.get(player)
				+ (legend != null && !legend.method_31481() && legend.isDeadlocked()
						? " · 已死机" : "");
		player.method_7353(class_2561.method_43470(text).method_27692(class_124.field_1063), true);
	}

	private static void respawnLegend(class_3222 player) {
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return;
		}
		if (GodRitualStore.phase() == GodRitualStore.PHASE_FINAL) {
			class_3218 realm = server.method_3847(WuwoRealm.REALM);
			if (realm != null) {
				int stage = allLastFed() ? 4 : 3;
				spawnLegend(player, realm, WuwoRealm.SPAWN_X + 1.0, WuwoRealm.SPAWN_Y,
						WuwoRealm.SPAWN_Z + 1.0, stage);
			}
			return;
		}
		String key = GodRitualStore.beacons().get(GodRitualStore.actIndex());
		class_3218 world = worldOf(player, GodBeacon.parseDim(key));
		class_2338 pos = GodBeacon.parsePos(key);
		if (world != null && pos != null) {
			spawnLegend(player, world, pos.method_10263() + 0.5, pos.method_10264() + 1.0,
					pos.method_10260() + 3.0, GodRitualStore.actIndex());
		}
	}

	private static void resumeOnJoin(class_3222 player) {
		if (!isActive() || !GodRitualStore.isOwner(player.method_5667())) {
			return;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_SEAL) {
			fail(player, false, "固化中断");
			return;
		}
		if (phase == GodRitualStore.PHASE_FALLEN) {
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.resume_fallen")
					.method_27692(class_124.field_1065), false);
			return;
		}
		MinecraftServer server = player.method_5682();
		if (server == null) {
			return;
		}
		if (phase == GodRitualStore.PHASE_FINAL) {
			class_3218 realm = server.method_3847(WuwoRealm.REALM);
			if (realm != null) {
				WuwoRealm.buildPlatform(realm);
				player.method_14251(realm, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y,
						WuwoRealm.SPAWN_Z, player.method_36454(), player.method_36455());
				spawnLegend(player, realm, WuwoRealm.SPAWN_X + 1.0, WuwoRealm.SPAWN_Y,
						WuwoRealm.SPAWN_Z + 1.0, allLastFed() ? 4 : 3);
				applyCarriedLayers(player);
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.resume_final")
						.method_27692(class_124.field_1064), false);
			}
			return;
		}
		if (phase == GodRitualStore.PHASE_ACT) {
			String key = GodRitualStore.beacons().get(GodRitualStore.actIndex());
			class_3218 world = worldOf(player, GodBeacon.parseDim(key));
			class_2338 pos = GodBeacon.parsePos(key);
			if (world != null && pos != null) {
				player.method_14251(world, pos.method_10263() + 0.5, pos.method_10264() + 1.0,
						pos.method_10260() + 0.5, player.method_36454(), player.method_36455());
				spawnLegend(player, world, pos.method_10263() + 0.5, pos.method_10264() + 1.0,
						pos.method_10260() + 3.0, GodRitualStore.actIndex());
				player.method_7353(class_2561.method_43471(
						"msg.existence_or_nothingness.god.resume_act")
						.method_27692(class_124.field_1065), false);
			}
		}
	}

	// ------------------------------------------------------------------
	// 小工具
	// ------------------------------------------------------------------

	private static class_3222 ownerPlayer() {
		UUID owner = GodRitualStore.owner();
		if (owner == null || SERVER == null) {
			return null;
		}
		return SERVER.method_3760().method_14602(owner);
	}

	private static class_3218 worldOf(class_3222 player, String dim) {
		MinecraftServer server = player.method_5682();
		if (server == null || dim == null) {
			return null;
		}
		for (class_3218 world : server.method_3738()) {
			if (world.method_27983().method_29177().toString().equals(dim)) {
				return world;
			}
		}
		return null;
	}

	private static int beaconLevel(class_3218 world, class_2338 pos) {
		int level = 0;
		for (int layer = 1; layer <= 4; layer++) {
			// 原版：贴着信标的是 3x3，越往下越大，最底下 9x9
			int half = layer;
			int y = pos.method_10264() - layer;
			boolean ok = true;
			for (int dx = -half; dx <= half && ok; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					class_2248 block = world.method_8320(
							new class_2338(pos.method_10263() + dx, y, pos.method_10260() + dz)).method_26204();
					if (block != class_2246.field_10085 && block != class_2246.field_10205
							&& block != class_2246.field_10201 && block != class_2246.field_10234
							&& block != class_2246.field_22108) {
						ok = false;
						break;
					}
				}
			}
			if (ok) {
				level = layer;
			} else {
				break;
			}
		}
		return level;
	}

	public static boolean hasFiveGhosts(class_3222 player) {		return hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUNIAN_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUXING_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUWO_GHOST);
	}

	private static boolean fiveAtMax(class_3222 player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		for (int slot = 0; slot < 10; slot++) {
			try {
				String type = api.getGhostTypeInSlot(player, slot);
				if (type != null && isFive(type) && api.getGhostSlotLevel(player, slot) < 10) {
					return false;
				}
			} catch (Throwable ignored) {
				// 未解锁
			}
		}
		return true;
	}

	private static boolean hasTamed(class_3222 player, String type) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, type);
		} catch (Throwable t) {
			return false;
		}
	}

	private static boolean hasGodhead(class_3222 player) {
		return hasTamed(player, ExistenceOrNothingness.GODHEAD_GHOST);
	}

	private static boolean isFive(String type) {
		return type != null && (type.equals(ExistenceOrNothingness.WUSHI_GHOST)
				|| type.equals(ExistenceOrNothingness.WUWEN_GHOST)
				|| type.equals(ExistenceOrNothingness.WUNIAN_GHOST)
				|| type.equals(ExistenceOrNothingness.WUXING_GHOST)
				|| type.equals(ExistenceOrNothingness.WUWO_GHOST));
	}

	private static class_1792 ghostItem(String type) {
		if (ExistenceOrNothingness.WUSHI_GHOST.equals(type)) {
			return ModItems.WUSHI_GHOST;
		}
		if (ExistenceOrNothingness.WUWEN_GHOST.equals(type)) {
			return ModItems.WUWEN_GHOST;
		}
		if (ExistenceOrNothingness.WUNIAN_GHOST.equals(type)) {
			return ModItems.WUNIAN_GHOST;
		}
		if (ExistenceOrNothingness.WUXING_GHOST.equals(type)) {
			return ModItems.WUXING_GHOST;
		}
		if (ExistenceOrNothingness.WUWO_GHOST.equals(type)) {
			return ModItems.WUWO_GHOST;
		}
		return null;
	}

	private static String ghostName(String type) {
		class_1792 item = ghostItem(type);
		return item == null ? String.valueOf(type) : new class_1799(item).method_7964().getString();
	}

	// ------------------------------------------------------------------
	// 乱码名字
	// ------------------------------------------------------------------

	/** 当前时间片的乱码（同一时刻多次调用结果一致）。 */
	public static String garbleNow() {
		return garble(System.currentTimeMillis() / GARBLE_MS);
	}

	/** 当前时间片的乱码，包成 Text。物品名 / tooltip 每帧重算，看起来就一直在变。 */
	public static class_5250 garbleText() {
		return class_2561.method_43470(garbleNow());
	}

	/**
	 * 按步数取一段乱码：先挑一套字，再从里面撒点，长度也跟着变。
	 *
	 * <p>用 splitmix 的混合函数打散，相邻时间片不会撞车（不然会像固定字符串一样反复）。
	 *
	 * @param step 时间片序号（{@code 毫秒 / GARBLE_MS}）
	 */
	private static String garble(long step) {
		long h = mix(step * 0x9E3779B97F4A7C15L);
		String set = GARBLE_SETS[(int) Math.floorMod(h >>> 40, GARBLE_SETS.length)];
		int len = 5 + (int) Math.floorMod(h >>> 20, 9);
		StringBuilder sb = new StringBuilder(len);
		for (int i = 0; i < len; i++) {
			h = h * 0xBF58476D1CE4E5B9L + 0x9E3779B97F4A7C15L;
			sb.append(set.charAt((int) Math.floorMod(h >>> 33, set.length())));
		}
		return sb.toString();
	}

	private static long mix(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	private static String nextActGhost(class_3222 player) {
		// 玩家用 X 切相来选这一座碑要喂哪只：当前相是视/听/念且还没喂，就喂它
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api != null) {
			try {
				int slot = MainGhostManager.getMainGhostSlot(player);
				if (slot >= 0) {
					String current = api.getGhostTypeInSlot(player, slot);
					if (current != null && isActGhost(current)
							&& !GodRitualStore.fed(current) && hasTamed(player, current)) {
						return current;
					}
				}
			} catch (Throwable ignored) {
				// 没有主鬼
			}
		}
		for (String type : ACT_GHOSTS) {
			if (!GodRitualStore.fed(type) && hasTamed(player, type)) {
				return type;
			}
		}
		return null;
	}

	private static boolean isActGhost(String type) {
		for (String candidate : ACT_GHOSTS) {
			if (candidate.equals(type)) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasNamedPhoto(class_3222 player) {
		for (class_1799 stack : player.method_31548().field_7547) {
			if (isNamedPhoto(stack, player)) {
				return true;
			}
		}
		return isNamedPhoto(player.method_6079(), player);
	}

	private static boolean isNamedPhoto(class_1799 stack, class_3222 player) {
		if (stack == null || stack.method_7960() || !PhotoItem.isNamedPhoto(stack)) {
			return false;
		}
		String name = stack.method_7964().getString().replaceAll("§.", "").trim();
		return name.equals(player.method_5477().getString());
	}

	private static void takeNamedPhoto(class_3222 player) {
		for (class_1799 stack : player.method_31548().field_7547) {
			if (isNamedPhoto(stack, player)) {
				stack.method_7934(1);
				return;
			}
		}
		if (isNamedPhoto(player.method_6079(), player)) {
			player.method_6079().method_7934(1);
		}
	}

	private static boolean hasForgottenContainer(class_3222 player) {
		for (class_1799 stack : player.method_31548().field_7547) {
			if (isForgottenContainer(stack)) {
				return true;
			}
		}
		return isForgottenContainer(player.method_6079());
	}

	private static boolean isForgottenContainer(class_1799 stack) {
		if (stack == null || stack.method_7960()
				|| !(stack.method_7909() instanceof GoldenContainerItem)
				|| !GoldenContainerItem.hasGhost(stack)) {
			return false;
		}
		String type = GoldenContainerItem.getContainedGhostType(stack);
		return type != null && type.contains("lost");
	}

	private static void takeForgottenContainer(class_3222 player) {
		for (class_1799 stack : player.method_31548().field_7547) {
			if (isForgottenContainer(stack)) {
				stack.method_7934(1);
				return;
			}
		}
		if (isForgottenContainer(player.method_6079())) {
			player.method_6079().method_7934(1);
		}
	}

	private static boolean hasItem(class_3222 player, String id) {
		class_2960 identifier = class_2960.method_12829(id);
		if (identifier == null) {
			return false;
		}
		class_1792 item = class_7923.field_41178.method_10223(identifier);
		if (item == class_1802.field_8162) {
			return false;
		}
		for (class_1799 stack : player.method_31548().field_7547) {
			if (stack.method_7909() == item) {
				return true;
			}
		}
		return player.method_6079().method_7909() == item;
	}

	private static void removePyramid(class_3218 world, class_2338 pos) {
		for (int layer = 1; layer <= 4; layer++) {
			// 和原版一致：3x3 / 5x5 / 7x7 / 9x9，最底下最大
			int half = layer;
			int y = pos.method_10264() - layer;
			for (int dx = -half; dx <= half; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					class_2338 target = new class_2338(pos.method_10263() + dx, y, pos.method_10260() + dz);
					if (!world.method_8320(target).method_26215()) {
						world.method_8652(target, class_2246.field_10124.method_9564(), 2);
					}
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// 调试
	// ------------------------------------------------------------------

	public static void skip(class_3222 player) {
		if (!isRitualOwner(player)) {
			return;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_FINAL) {
			GodRitualStore.addFed(ExistenceOrNothingness.WUXING_GHOST);
			GodRitualStore.addFed(ExistenceOrNothingness.WUWO_GHOST);
			if (legend != null) {
				legend.setStage(4);
			}
			return;
		}
		if (phase != GodRitualStore.PHASE_ACT) {
			return;
		}
		String fed = nextActGhost(player);
		if (fed == null) {
			return;
		}
		pendingGhost = fed;
		finishAct(player, (class_3218) player.method_37908(), player.method_24515());
	}

	public static void reset(class_3222 player) {
		GodRitualStore.clearRun();
		GodRitualStore.setUnstable(0L);
		if (legend != null) {
			legend.method_31472();
			legend = null;
		}
		deadlockTicks = 0;
		sealTicks = 0;
		layerBaseCaptured = false;
		layerEverAdded = false;
		pendingGhost = null;
		awaitingDeclaration = false;
		if (player != null) {
			restoreFive(player);
			player.method_7353(class_2561.method_43471(
					"msg.existence_or_nothingness.god.reset")
					.method_27692(class_124.field_1080), false);
		}
	}
}
