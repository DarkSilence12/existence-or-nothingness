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
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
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
	private static LegendEntity legend;
	private static UUID legendId;
	private static int deadlockTicks;
	private static int sealTicks;
	private static int warnTicks;
	private static String pendingGhost;
	private static boolean awaitingDeclaration;
	private static long declarationUntil;
	private static int ticks;
	/** 仪式存档是否有未落盘改动：tick 每 20 tick 仅在脏时补存一次并清脏。 */
	private static boolean dirty;
	private static BlockPos coffinPos;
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
			if (world.isClient() || hand != Hand.MAIN_HAND
					|| !(player instanceof ServerPlayerEntity serverPlayer)) {
				return ActionResult.PASS;
			}
			BlockPos pos = hitResult.getBlockPos();
			BlockState state = world.getBlockState(pos);
			if (state.getBlock() instanceof net.minecraft.block.BeaconBlock) {
				return onBeacon(serverPlayer, (ServerWorld) world, pos);
			}
			if (isGoldCoffin(state)) {
				return onCoffin(serverPlayer, (ServerWorld) world, pos);
			}
			return ActionResult.PASS;
		});

		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.isClient() || hand != Hand.MAIN_HAND
					|| !(player instanceof ServerPlayerEntity serverPlayer)) {
				return ActionResult.PASS;
			}
			if (!(entity instanceof LegendEntity target)) {
				return ActionResult.PASS;
			}
			return onLegendUse(serverPlayer, target);
		});

		PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
			if (world.isClient() || !(player instanceof ServerPlayerEntity serverPlayer)) {
				return true;
			}
			if (!(state.getBlock() instanceof net.minecraft.block.BeaconBlock)) {
				return true;
			}
			return onBeaconBreak(serverPlayer, (ServerWorld) world, pos);
		});

		ServerTickEvents.END_SERVER_TICK.register(GodRitual::tick);

		ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
			if (!awaitingDeclaration || System.currentTimeMillis() > declarationUntil) {
				return;
			}
			if (!GodRitualStore.isOwner(sender.getUuid())) {
				return;
			}
			awaitingDeclaration = false;
			String text = message.getSignedContent();
			if (text != null && !text.isBlank()) {
				GodStore.setDeclaration(text);
			}
			sender.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.declaration_set")
					.formatted(Formatting.GOLD), false);
		});

		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
				resumeOnJoin(handler.player));

		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			// alive=true 是「跨维度重生」（末地 → 主世界在原版就是 respawnPlayer），
			// 不是真死；alive=false 才是死亡重生。这里只处理真死。
			if (alive) {
				return;
			}
			if (isActive() && GodRitualStore.isOwner(newPlayer.getUuid())) {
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

	public static boolean isRitualOwner(ServerPlayerEntity player) {
		return player != null && GodRitualStore.isOwner(player.getUuid());
	}

	public static int layers() {
		return GodRitualStore.layers();
	}

	public static LegendEntity legend() {
		return legend;
	}

	public static String describe(ServerPlayerEntity player) {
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

	private static ActionResult onBeacon(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
		ItemStack main = player.getMainHandStack();
		if (!(main.getItem() instanceof SoulBellItem)) {
			return ActionResult.PASS;
		}
		if (GodStore.exists() || GodStore.eraEnded()) {
			if (GodStore.isGod(player.getUuid())) {
				GodBeacon.toggleBind(player, world, pos);
				return ActionResult.SUCCESS;
			}
			return ActionResult.PASS;
		}
		if (!AnomalyEffects.isAnomaly(player)) {
			return ActionResult.PASS;
		}
		int level = beaconLevel(world, pos);
		if (level < 4) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_full_beacon")
					.formatted(Formatting.RED), true);
			return ActionResult.SUCCESS;
		}

		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_IDLE) {
			// 第一名认碑者即 owner：owner 已存在且不是自己时，拒绝后来者认碑
			UUID ritualOwner = GodRitualStore.owner();
			if (ritualOwner != null && !ritualOwner.equals(player.getUuid())) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.ritual_busy")
						.formatted(Formatting.RED), true);
				return ActionResult.SUCCESS;
			}
			if (GodRitualStore.beacons().size() >= 3) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.three_ready")
						.formatted(Formatting.GOLD), true);
				return ActionResult.SUCCESS;
			}
			String key = GodBeacon.key(world, pos);
			if (GodRitualStore.beacons().contains(key)) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.beacon_already")
						.formatted(Formatting.GRAY), true);
				return ActionResult.SUCCESS;
			}
			for (String registered : GodRitualStore.beacons()) {
				if (GodBeacon.parseDim(registered)
						.equals(world.getRegistryKey().getValue().toString())) {
					player.sendMessage(Text.translatable(
							"msg.existence_or_nothingness.god.beacon_world_used")
							.formatted(Formatting.RED), true);
					return ActionResult.SUCCESS;
				}
			}
			GodRitualStore.addBeacon(key);
			dirty = true;
			int count = GodRitualStore.beacons().size();
			// 第一座碑认下时锁定 owner（沿用既有 owner 字段与 setOwner，不新增字段）；
			// owner 为 null 也兼容旧档（旧档只在凑齐三碑时才写 owner）
			if (GodRitualStore.owner() == null) {
				GodRitualStore.setOwner(player.getUuid());
				dirty = true;
			}
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.beacon_ack", count)
					.formatted(Formatting.GOLD), false);
			if (count >= 3) {
				GodRitualStore.setPhase(GodRitualStore.PHASE_READY);
				dirty = true;
				GodRitualStore.setOwner(player.getUuid());
				dirty = true;
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.three_done")
						.formatted(Formatting.DARK_PURPLE), false);
			}
			return ActionResult.SUCCESS;
		}

		if (phase == GodRitualStore.PHASE_READY) {
			if (!GodRitualStore.isOwner(player.getUuid())) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.not_owner")
						.formatted(Formatting.RED), true);
				return ActionResult.SUCCESS;
			}
			String first = GodRitualStore.beacons().get(0);
			if (!first.equals(GodBeacon.key(world, pos))) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.start_at_first")
						.formatted(Formatting.RED), true);
				return ActionResult.SUCCESS;
			}
			if (!preconditions(player)) {
				return ActionResult.SUCCESS;
			}
			start(player, world, pos);
			return ActionResult.SUCCESS;
		}

		if (phase == GodRitualStore.PHASE_FALLEN) {
			if (!GodRitualStore.isOwner(player.getUuid())) {
				return ActionResult.PASS;
			}
			if (!GodRitualStore.beacons().isEmpty()
					&& !GodRitualStore.beacons().get(0).equals(GodBeacon.key(world, pos))) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.start_at_first")
						.formatted(Formatting.RED), true);
				return ActionResult.SUCCESS;
			}
			if (!hasGodhead(player)) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.need_godhead")
						.formatted(Formatting.RED), true);
				return ActionResult.SUCCESS;
			}
			observe(player, world, pos);
			return ActionResult.SUCCESS;
		}

		if (phase == GodRitualStore.PHASE_ACT) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.act_reminder")
					.formatted(Formatting.GRAY), true);
			return ActionResult.SUCCESS;
		}
		return ActionResult.PASS;
	}

	/** 前置：五鬼 10 级、铃认主 + 巅峰、照片、遗忘鬼容器、自我 ≥30、棺材钉。 */
	private static boolean preconditions(ServerPlayerEntity player) {
		if (GodStore.stage() != GodStore.STAGE_NONE || GodStore.eraEnded()) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.has_god")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (GodRitualStore.unstable(System.currentTimeMillis())) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.locked")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (!hasFiveGhosts(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_five")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (!fiveAtMax(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_level10")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (!SoulBellState.isOwner(player) || SoulBellState.peakData(player.getUuid()) == null) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_bell")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (!hasNamedPhoto(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_photo")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (!hasForgottenContainer(player)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_container")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (WuwoSelf.get(player) < 30) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_self", WuwoSelf.get(player))
					.formatted(Formatting.RED), true);
			return false;
		}
		if (!hasItem(player, "smfs:coffin_nail")) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.need_nail")
					.formatted(Formatting.RED), true);
			return false;
		}
		for (String key : GodRitualStore.beacons()) {
			ServerWorld world = worldOf(player, GodBeacon.parseDim(key));
			BlockPos pos = GodBeacon.parsePos(key);
			if (world == null || pos == null) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.beacon_gone")
						.formatted(Formatting.RED), true);
				return false;
			}
			// 别为了校验别的碑去同步加载区块（三座碑可以跨维度、玩家只在其中一座旁边）：
			// 没加载的那座先当它在，等破境走到那儿、玩家本人在场时再校验。
			if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
				continue;
			}
			if (beaconLevel(world, pos) < 4) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.beacon_gone")
						.formatted(Formatting.RED), true);
				return false;
			}
		}
		return true;
	}

	private static void start(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
		GodRitualStore.setOwner(player.getUuid());
		dirty = true;
		GodRitualStore.setSelfAtStart(WuwoSelf.get(player));
		dirty = true;
		GodRitualStore.setPhase(GodRitualStore.PHASE_FALLEN);
		dirty = true;
		if (!hasGodhead(player)) {
			ItemStack stack = new ItemStack(ModItems.GODHEAD);
			// 神格掉落即绑定本次仪式 owner：GodheadItem 按同名 NBT 键 eon_owner 校验归属
			stack.getOrCreateNbt().putString("eon_owner", player.getUuid().toString());
			ItemEntity item = new ItemEntity(world, pos.getX() + 0.5, pos.getY() + 1.5,
					pos.getZ() + 0.5, stack);
			item.setNeverDespawn();
			world.spawnEntity(item);
		}
		world.playSound(null, pos, SoundEvents.BLOCK_BEACON_DEACTIVATE,
				SoundCategory.PLAYERS, 1.2f, 0.5f);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.godhead_fell")
				.formatted(Formatting.DARK_PURPLE), false);
	}

	private static void observe(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
		GodRitualStore.setPhase(GodRitualStore.PHASE_ACT);
		dirty = true;
		GodRitualStore.setActIndex(0);
		dirty = true;
		spawnLegend(player, world, pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5, 0);
		world.playSound(null, pos, SoundEvents.ENTITY_WARDEN_SONIC_BOOM,
				SoundCategory.PLAYERS, 1.0f, 0.35f);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.observed")
				.formatted(Formatting.DARK_PURPLE), false);
	}

	// ------------------------------------------------------------------
	// 神胎 / 战斗
	// ------------------------------------------------------------------

	private static LegendEntity spawnLegend(ServerPlayerEntity player, ServerWorld world,
										   double x, double y, double z, int stage) {
		if (legend != null && !legend.isRemoved()) {
			legend.discard();
		}
		LegendEntity entity = ModEntities.LEGEND.create(world);
		if (entity == null) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神胎生成失败（实体类型没注册）",
					ExistenceOrNothingness.MOD_ID);
			return null;
		}
		entity.refreshPositionAndAngles(x, y, z, 0f, 0f);
		// 清掉这一带残留的旧神胎（重启 / 换幕时可能留下）
		try {
			world.getEntitiesByClass(LegendEntity.class,
							new net.minecraft.util.math.Box(x - 48, y - 24, z - 48,
									x + 48, y + 48, z + 48),
							e -> e != entity)
					.forEach(LegendEntity::discard);
		} catch (Throwable ignored) {
			// 区块没加载就算了
		}
		entity.setTargetPlayer(player.getUuid(), player.getName().getString());
		entity.setStage(stage);
		entity.setCustomName(garbleText());
		entity.setCustomNameVisible(true);
		entity.setPersistent();
		world.spawnEntity(entity);
		legend = entity;
		legendId = entity.getUuid();
		deadlockTicks = 0;
		return entity;
	}

	public static void onLegendDeadlocked(LegendEntity entity) {
		if (entity != legend || !isActive()) {
			return;
		}
		deadlockTicks = DEADLOCK_TICKS;
		ServerPlayerEntity owner = ownerPlayer();
		if (owner == null) {
			return;
		}
		if (GodRitualStore.phase() == GodRitualStore.PHASE_FINAL) {
			if (allLastFed()) {
				owner.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.deadlock_slot")
						.formatted(Formatting.GOLD), true);
			} else {
				owner.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.deadlock_feed_last")
						.formatted(Formatting.GOLD), true);
			}
		} else {
			owner.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.deadlock_feed")
					.formatted(Formatting.GOLD), true);
		}
	}

	public static void onLegendAttack(ServerPlayerEntity player, LegendEntity entity) {
		if (!isRitualOwner(player)) {
			return;
		}
		if (GodRitualStore.phase() == GodRitualStore.PHASE_FINAL) {
			onLegendErase(player);
		}
	}

	/** 神胎的「抹除」：在无我之境抹的是记录层，不是血。 */
	public static void onLegendErase(ServerPlayerEntity player) {
		if (!isRitualOwner(player) || GodRitualStore.phase() != GodRitualStore.PHASE_FINAL) {
			return;
		}
		int layers = GodRitualStore.layers();
		if (layers <= 0) {
			if (!layerEverAdded) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.stack_first")
						.formatted(Formatting.RED), true);
				return;
			}
			fail(player, true, "被抹空");
			return;
		}
		layers--;
		GodRitualStore.setLayers(layers);
		dirty = true;
		if (layers <= 0) {
			clearFive(player);
			layerBaseCaptured = false;
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.layers_gone")
					.formatted(Formatting.RED), true);
		} else {
			applyLayerBonus(player);
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.layer_stripped", layers)
					.formatted(Formatting.DARK_GRAY), true);
		}
	}

	// ------------------------------------------------------------------
	// 层 = 巅峰五鬼的倍数（攻击封顶 3 层，其余按层数）
	// ------------------------------------------------------------------

	private static void captureLayerBase(ServerPlayerEntity player) {
		try {
			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				layerBaseCaptured = false;
				return;
			}
			layerBaseDamage = data.getDouble("spiritDamage");
			layerBaseMaxSpirit = data.getDouble("maxSpirit");
			layerBaseResistance = data.getDouble("spiritResistance");
			layerBaseSanity = data.getDouble("sanity");
			layerBaseRatio = layerBaseMaxSpirit <= 0 ? 1.0
					: Math.max(0.0, Math.min(1.0,
					data.getDouble("currentSpirit") / layerBaseMaxSpirit));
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
	private static void applyLayerBonus(ServerPlayerEntity player) {
		if (!layerBaseCaptured) {
			return;
		}
		int layers = GodRitualStore.layers();
		if (layers <= 0) {
			return;
		}
		try {
			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				return;
			}
			int copies = 1 + layers;
			int attack = Math.min(ATTACK_LAYER_CAP, copies);
			double max = layerBaseMaxSpirit * copies;
			data.putDouble("spiritDamage", layerBaseDamage * attack);
			data.putDouble("maxSpirit", max);
			data.putDouble("currentSpirit", max * layerBaseRatio);
			data.putDouble("spiritResistance", layerBaseResistance * copies);
			data.putDouble("sanity", layerBaseSanity * copies);
			PlayerEvents.setSpiritAttributes(player, data);
		} catch (Throwable ignored) {
			// 面板字段对不上就只保留副本层
		}
	}

	private static ActionResult onLegendUse(ServerPlayerEntity player, LegendEntity target) {
		if (!isRitualOwner(player)) {
			return ActionResult.PASS;
		}
		// 重启 / 换幕之后 legend 可能是 null 或者已经被丢弃：点到哪只就认哪只，
		// 否则 target != legend 直接 PASS，右键没有任何反应（看上去就是「喂不了」）。
		if (legend == null || legend.isRemoved() || !legend.isAlive()) {
			legend = target;
			legendId = target.getUuid();
		}
		if (target != legend) {
			return ActionResult.PASS;
		}
		// 铃：主手 / 副手 / 背包都算，和 stack() 用同一个 findBell。
		// 以前只认主手，铃在副手、或者手里举着别的（棺材钉）时右键完全没反应。
		if (BellActions.findBell(player).isEmpty()) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.feed_need_bell")
					.formatted(Formatting.RED), true);
			return ActionResult.SUCCESS;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_ACT) {
			if (!target.isDeadlocked() && deadlockTicks <= 0) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.need_deadlock")
						.formatted(Formatting.RED), true);
				return ActionResult.SUCCESS;
			}
			String candidate = nextActGhost(player);
			if (candidate == null) {
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.all_fed")
						.formatted(Formatting.GRAY), true);
				return ActionResult.SUCCESS;
			}
			pendingGhost = candidate;
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.feed_chosen",
					ghostName(candidate)).formatted(Formatting.GOLD), false);
			return ActionResult.SUCCESS;
		}
		if (phase == GodRitualStore.PHASE_FINAL) {
			if (!GodRitualStore.fed(ExistenceOrNothingness.WUXING_GHOST)) {
				if (feedLast(player, ExistenceOrNothingness.WUXING_GHOST)) {
					return ActionResult.SUCCESS;
				}
				return ActionResult.SUCCESS;
			}
			if (!GodRitualStore.fed(ExistenceOrNothingness.WUWO_GHOST)) {
				feedLast(player, ExistenceOrNothingness.WUWO_GHOST);
				return ActionResult.SUCCESS;
			}
			if (target.isDeadlocked() || deadlockTicks > 0) {
				enterSlot(player);
				return ActionResult.SUCCESS;
			}
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.final_hit")
					.formatted(Formatting.GOLD), true);
			return ActionResult.SUCCESS;
		}
		return ActionResult.PASS;
	}

	/** 喂最后两只（无形、无我）。 */
	private static boolean feedLast(ServerPlayerEntity player, String type) {
		if (!hasTamed(player, type)) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.feed_missing", ghostName(type))
					.formatted(Formatting.RED), true);
			return false;
		}
		clearSlot(player, type);
		GodRitualStore.addFed(type);
		dirty = true;
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.fed", ghostName(type))
				.formatted(Formatting.DARK_PURPLE), false);
		if (allLastFed()) {
			if (legend != null) {
				legend.setStage(4);
				legend.grace();
			}
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.complete")
					.formatted(Formatting.RED), false);
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.stack_hint")
					.formatted(Formatting.GOLD), false);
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

	private static boolean onBeaconBreak(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
		int phase = GodRitualStore.phase();
		if (phase != GodRitualStore.PHASE_ACT) {
			// 非 ACT 阶段沿用原逻辑：放行，不做仪式碑保护
			return true;
		}
		if (!isRitualOwner(player)) {
			// ACT 阶段只有 owner 能拆当前碑；非 owner 一律取消破坏，
			// 避免当前碑被拆后 owner 无法再触发 finishAct 而软锁
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.not_owner")
					.formatted(Formatting.RED), true);
			return false;
		}
		String key = GodBeacon.key(world, pos);
		int index = GodRitualStore.actIndex();
		if (index < 0 || index >= GodRitualStore.beacons().size()
				|| !GodRitualStore.beacons().get(index).equals(key)) {
			// 不是当前这一座碑（未来碑 / 已过的碑 / 仪式外的信标 / 存档索引异常）：
			// 一律取消破坏。放行未来碑会让它在 actIndex 推进到该幕时已不存在，
			// moveToAct 传到空坐标、finishAct 永远无法触发，仪式软锁（与上方防软锁注释一致）。
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.act_current_beacon_only")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (pendingGhost == null) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.feed_first")
					.formatted(Formatting.RED), true);
			return false;
		}
		if (deadlockTicks <= 0 && (legend == null || !legend.isDeadlocked())) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.window_closed")
					.formatted(Formatting.RED), true);
			return false;
		}
		MinecraftServer server = player.getServer();
		if (server != null) {
			server.execute(() -> finishAct(player, world, pos));
		}
		return true;
	}

	private static void finishAct(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
		if (!isRitualOwner(player) || pendingGhost == null) {
			return;
		}
		String fed = pendingGhost;
		pendingGhost = null;
		clearSlot(player, fed);
		GodRitualStore.addFed(fed);
		dirty = true;
		payActCost(player);
		removePyramid(world, pos);

		int next = GodRitualStore.actIndex() + 1;
		GodRitualStore.setActIndex(next);
		dirty = true;
		if (next < ACTS) {
			moveToAct(player, next);
		} else {
			enterFinale(player);
		}
	}

	private static void payActCost(ServerPlayerEntity player) {
		int index = GodRitualStore.actIndex();
		if (index == 0) {
			takeNamedPhoto(player);
		} else if (index == 1) {
			takeForgottenContainer(player);
		} else if (index == 2) {
			SoulBellState.removePeak(player.getUuid());
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.peak_burned")
					.formatted(Formatting.DARK_GRAY), false);
		}
	}

	private static void moveToAct(ServerPlayerEntity player, int index) {
		String key = GodRitualStore.beacons().get(index);
		ServerWorld world = worldOf(player, GodBeacon.parseDim(key));
		BlockPos pos = GodBeacon.parsePos(key);
		if (world == null || pos == null) {
			fail(player, false, "碑不见了");
			return;
		}
		if (!GodBeacon.isBeaconStillThere(world, pos)) {
			// 目标碑已被提前拆掉（旧版本放行未来碑 / 爆炸等）：不能传到空坐标，
			// 否则 finishAct 永远触发不了。走 fail 清 run，回到可重开状态。
			fail(player, false, "碑不见了");
			return;
		}
		player.teleport(world, pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
				player.getYaw(), player.getPitch());
		spawnLegend(player, world, pos.getX() + 0.5, pos.getY() + 1.0,
				pos.getZ() + 3.0, index);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.next_beacon", index + 1)
				.formatted(Formatting.GOLD), false);
	}

	private static void enterFinale(ServerPlayerEntity player) {
		GodRitualStore.setPhase(GodRitualStore.PHASE_FINAL);
		dirty = true;
		// 三幕里叠的层不清零，直接带进无我之境
		int carried = GodRitualStore.layers();
		layerBaseCaptured = false;
		layerEverAdded = carried > 0;
		MinecraftServer server = player.getServer();
		ServerWorld realm = server == null ? null : server.getWorld(WuwoRealm.REALM);
		if (realm == null) {
			fail(player, false, "无我之境不存在");
			return;
		}
		WuwoRealm.buildPlatform(realm);
		player.teleport(realm, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y, WuwoRealm.SPAWN_Z,
				player.getYaw(), player.getPitch());
		spawnLegend(player, realm, WuwoRealm.SPAWN_X + 1.0, WuwoRealm.SPAWN_Y,
				WuwoRealm.SPAWN_Z + 1.0, 3);
		applyCarriedLayers(player);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.finale_begin")
				.formatted(Formatting.DARK_PURPLE), false);
	}

	private static void enterSlot(ServerPlayerEntity player) {
		GodRitualStore.setPhase(GodRitualStore.PHASE_SEAL);
		dirty = true;
		deadlockTicks = 0;
		if (legend != null) {
			legend.discard();
			legend = null;
		}
		// 金棺不再由模组代放：清掉上一趟的记录，等玩家自己放下、右键认领、躺进去
		coffinPos = null;
		GodRitualStore.setCoffinKey("");
		dirty = true;
		awaitingDeclaration = true;
		declarationUntil = System.currentTimeMillis() + DECLARE_WINDOW_MS;
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.slot_in")
				.formatted(Formatting.GOLD), false);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.declaration_prompt")
				.formatted(Formatting.GOLD), false);
	}

	// ------------------------------------------------------------------
	// 金棺 / 成神
	// ------------------------------------------------------------------

	private static boolean isGoldCoffin(BlockState state) {
		return state != null && state.getBlock() != Blocks.AIR
				&& Registries.BLOCK.getId(state.getBlock()).toString()
				.equals("smfs:gold_coffin");
	}

	/** 玩家是不是真的躺进了这一口棺材（本体方块躺下时把姿态设成 SLEEPING、坐标钉在棺材块上）。 */
	private static boolean isLyingInCoffin(ServerPlayerEntity player) {
		return coffinPos != null
				&& player.getPose() == EntityPose.SLEEPING
				&& player.getBlockPos().equals(coffinPos);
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
	private static ActionResult onCoffin(ServerPlayerEntity player, ServerWorld world, BlockPos pos) {
		if (!isRitualOwner(player) || GodRitualStore.phase() != GodRitualStore.PHASE_SEAL) {
			return ActionResult.PASS;
		}
		String key = GodBeacon.key(world, pos);
		if (GodRitualStore.coffinKey().isEmpty()) {
			coffinPos = pos;
			GodRitualStore.setCoffinKey(key);
			dirty = true;
		} else if (!GodRitualStore.coffinKey().equals(key)) {
			// 不是认下的那一口：交给方块自己处理
			return ActionResult.PASS;
		}
		if (sealTicks > 0) {
			return ActionResult.SUCCESS;
		}
		// 盖子关着 / 被占过，本体方块会把人挡在外面，先帮它摆成「开、空」
		BlockState state = world.getBlockState(pos);
		if (isGoldCoffin(state)) {
			world.setBlockState(pos, state
					.with(GoldCoffinBlock.OPEN, true)
					.with(GoldCoffinBlock.OCCUPIED, false), 3);
		}
		if (player.isSneaking()) {
			// 潜行右键在本体方块里是「开关盖子」，不会躺进去
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.coffin_no_sneak")
					.formatted(Formatting.GRAY), true);
			return ActionResult.SUCCESS;
		}
		return ActionResult.PASS;
	}

	private static void finishRitual(ServerPlayerEntity player) {
		forceBecome(player);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.become")
				.formatted(Formatting.GOLD), false);
		player.getWorld().playSound(null, player.getBlockPos(),
				SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 1.0f, 0.8f);
	}

	/**
	 * 一键成神：<b>不检查仪式阶段</b>，直接把「破境成功」之后的全部状态补齐。
	 *
	 * <p>以前 {@code /changhe god become} 会先校验 phase 必须是 SEAL / FINAL，
	 * 否则只弹一句「仪式没走到这一步」，指令等于半个残废；而正常破境路径
	 * （{@link #finishRitual}）除了写神位，还要清五鬼、压自我值、补十槽免疫、
	 * 把人从无我之境送出去。这里把这一整套抽出来，仪式和指令共用同一份逻辑，
	 * 避免两条路各写一半、状态对不上。
	 *
	 * <p>可重复执行，幂等：已经成神再打一次只会重刷同步与提示。
	 */
	public static void forceBecome(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		// 收掉仪式现场的临时状态：计时器、神胎、待确认宣言，避免残影继续跑
		sealTicks = 0;
		deadlockTicks = 0;
		layerBaseCaptured = false;
		layerEverAdded = false;
		awaitingDeclaration = false;
		pendingGhost = null;
		if (legend != null) {
			legend.discard();
			legend = null;
		}
		clearFive(player);
		WuwoSelf.set(player, WuwoSelf.MAX);
		GodRoute.becomeGod(player);
		GodImmunity.ensure(player);
		GodRitualStore.clearRun();
		dirty = true;
		GodRitualStore.setPhase(GodRitualStore.PHASE_DONE);
		dirty = true;
		// 终局常在无我之境里打：成神那一刻把人送出去，
		// 否则新神站在那个维度里、出口只有「别人用铃带你回去」和 /changhe wuwo restore。
		leaveWuwoRealm(player);
		GodNet.syncAll(player.getServer());
	}

	/** 成神时如果人还在无我之境，清掉流放标记、送回主世界出生点。 */
	public static void leaveWuwoRealm(ServerPlayerEntity player) {
		if (player.getWorld() == null
				|| !WuwoRealm.REALM.equals(player.getWorld().getRegistryKey())) {
			return;
		}
		if (player instanceof he.player.SelfCarrier carrier) {
			carrier.eon$clearWuwoLost();
			carrier.eon$setWuwoDead(false);
		}
		ServerWorld overworld = player.getServer() == null ? null
				: player.getServer().getOverworld();
		if (overworld == null) {
			return;
		}
		BlockPos spawn = overworld.getSpawnPos();
		player.teleport(overworld, spawn.getX() + 0.5, spawn.getY() + 1.0,
				spawn.getZ() + 0.5, player.getYaw(), player.getPitch());
	}

	// ------------------------------------------------------------------
	// 失败 / 复原
	// ------------------------------------------------------------------

	private static void fail(ServerPlayerEntity player, boolean replaced, String reason) {
		if (!isActive() || player == null) {
			return;
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 虚无神破境失败：{}（被替换={}）",
				ExistenceOrNothingness.MOD_ID, reason, replaced);
		int selfAtStart = GodRitualStore.selfAtStart();
		GodRitualStore.clearRun();
		dirty = true;
		GodRitualStore.setUnstable(System.currentTimeMillis() + FAIL_LOCK_MS);
		dirty = true;
		GodRitualStore.setReplaced(replaced);
		dirty = true;
		if (legend != null) {
			legend.discard();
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
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.ritual_fail")
					.formatted(Formatting.RED), false);
			if (WuwoRealm.isLost(player)) {
				try {
					WuwoCollapse.restore(player);
				} catch (Throwable ignored) {
					// 还原失败就留在原地
				}
			} else if (player.getWorld().getRegistryKey().equals(WuwoRealm.REALM)
					&& SERVER != null) {
				ServerWorld overworld = SERVER.getOverworld();
				BlockPos spawn = overworld.getSpawnPos();
				player.teleport(overworld, spawn.getX() + 0.5, spawn.getY() + 1.0,
						spawn.getZ() + 0.5, player.getYaw(), player.getPitch());
			}
		} else {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.replaced")
					.formatted(Formatting.DARK_RED), false);
			try {
				WuwoRealm.confine(player, false);
			} catch (Throwable ignored) {
				// 兜底：至少把锁写上
			}
		}
	}

	/** 五鬼复原：10 级、复苏 0。 */
	private static void restoreFive(ServerPlayerEntity player) {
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
				Item item = ghostItem(type);
				if (item == null) {
					continue;
				}
				api.setGhostSlotItem(player, slot, new ItemStack(item));
				api.setGhostSlotLevel(player, slot, 10);
				api.setGhostSlotRevivalDegree(player, slot, 0);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 五鬼复原失败：{}",
						ExistenceOrNothingness.MOD_ID, type, t);
			}
		}
		recalculate(player);
	}

	private static void clearFive(ServerPlayerEntity player) {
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

	private static void clearSlot(ServerPlayerEntity player, String type) {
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

	private static int freeSlot(TameableItemAPI api, ServerPlayerEntity player) {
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

	private static void recalculate(ServerPlayerEntity player) {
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
	public static boolean onBellUse(ServerPlayerEntity player, ItemStack stack) {
		if (!isRitualOwner(player)) {
			return false;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_SEAL) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.seal_no_bell")
					.formatted(Formatting.GRAY), true);
			return true;
		}
		if (phase != GodRitualStore.PHASE_ACT && phase != GodRitualStore.PHASE_FINAL) {
			return false;
		}
		if (player.isSneaking()) {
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

	private static void stack(ServerPlayerEntity player) {
		int layers = GodRitualStore.layers();
		// 层数不设上限：只卡资源（每层 3 铃魂 + 10 自我）。
		// 只有「灵异力量」那一项封顶 3 层（见 applyLayerBonus），其余按层数一直叠。
		if (WuwoSelf.get(player) <= LAYER_SELF) {
			selfBacklash(player);
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.self_low")
					.formatted(Formatting.RED), true);
			return;
		}
		ItemStack bell = BellActions.findBell(player);
		if (bell == null || BellEnergy.get(bell) < LAYER_ENERGY) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.layer_no_energy")
					.formatted(Formatting.RED), true);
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
		dirty = true;
		layerEverAdded = true;
		applyLayerBonus(player);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.layer_added", layers)
				.formatted(Formatting.GOLD), true);
	}

	/**
	 * 自我值不够还硬要叠层：反噬一次 3000 灵异伤害。
	 *
	 * <p>走本体的 {@link PlayerEvents#handleSpiritDamage}，和鬼打人同一条结算：
	 * 先按灵异抗性减伤，再拿灵异值顶，灵异值不够的溢出部分才扣血。
	 */
	private static void selfBacklash(ServerPlayerEntity player) {
		try {
			PlayerEvents.handleSpiritDamage(player, SELF_BACKLASH, SELF_BACKLASH,
					ModDamageSources.ghost(player.getWorld()));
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
	private static void applyCarriedLayers(ServerPlayerEntity player) {
		if (GodRitualStore.layers() <= 0 || layerBaseCaptured) {
			return;
		}
		clearFive(player);
		restoreFive(player);
		captureLayerBase(player);
		applyLayerBonus(player);
	}

	/** 仪式里每一次叠层给五鬼加复苏；加满会被本体秒杀，这是设计内的风险。 */
	private static void addRevival(ServerPlayerEntity player, int amount) {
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
	public static boolean restoreSelf(ServerPlayerEntity player, ItemStack stack) {
		if (WuwoSelf.get(player) >= WuwoSelf.MAX) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.self_full")
					.formatted(Formatting.GRAY), true);
			return true;
		}
		if (BellEnergy.get(stack) < 10) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.self_no_energy")
					.formatted(Formatting.RED), true);
			return true;
		}
		BellEnergy.consume(stack, 10);
		WuwoSelf.set(player, Math.min(WuwoSelf.MAX, WuwoSelf.get(player) + 30));
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.self_back", WuwoSelf.get(player))
				.formatted(Formatting.GOLD), true);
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
	 * 仪式外：铃切在「身体」念头、且已经唤回巅峰，潜行+右键 = 叠一层。
	 *
	 * <p><b>不要求虚无异类</b>：只要铃走到身体念头并开着巅峰，谁都能叠；
	 * 代价仍是每层 3 铃魂 + 10 自我（普通人自我不驾驭无我鬼时会自己回）。
	 *
	 * <p>这里不再另存一份「原状」：身体效果结束时 {@link BellBody} 自己会把巅峰
	 * 还原成原状，我们只要把层记录丢掉，面板就跟着回去了。
	 */
	public static boolean onSneakBell(ServerPlayerEntity player, ItemStack stack) {
		if (player == null) {
			return false;
		}
		// 破境正在跑（三幕 / 无我之境）：直接走仪式那套叠层——
		// 同一份层数、同一套面板倍率、同样的资源消耗，不要再另开一套 OUTSIDE。
		// 以前这里直接 return false，破境卡在某一幕时，仪式外就再也叠不了了。
		if (GodRitualStore.isOwner(player.getUuid())) {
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
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.self_low")
					.formatted(Formatting.RED), true);
			return true;
		}
		if (BellEnergy.get(stack) < LAYER_ENERGY) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.layer_no_energy")
					.formatted(Formatting.RED), true);
			return true;
		}
		Outside record = OUTSIDE.get(player.getUuid());
		if (record == null) {
			// 基准要在资源检查之后再抓：以前先抓后查，失败了会留一条旧基准，
			// 下次真叠的时候拿旧数值算，面板看着就不对。
			record = captureOutside(player);
			if (record == null) {
				return false;
			}
			OUTSIDE.put(player.getUuid(), record);
		}
		BellEnergy.consume(stack, LAYER_ENERGY);
		WuwoSelf.drain(player, LAYER_SELF);
		addRevival(player, LAYER_REVIVAL);
		record.layers++;
		applyOutside(player, record);
		player.sendMessage(Text.translatable(
				"msg.existence_or_nothingness.god.layer_outside", record.layers)
				.formatted(Formatting.GOLD), true);
		return true;
	}

	private static Outside captureOutside(ServerPlayerEntity player) {
		try {
			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				return null;
			}
			Outside record = new Outside();
			record.damage = data.getDouble("spiritDamage");
			record.maxSpirit = data.getDouble("maxSpirit");
			record.resistance = data.getDouble("spiritResistance");
			record.sanity = data.getDouble("sanity");
			record.ratio = record.maxSpirit <= 0 ? 1.0
					: Math.max(0.0, Math.min(1.0,
					data.getDouble("currentSpirit") / record.maxSpirit));
			return record;
		} catch (Throwable t) {
			return null;
		}
	}

	private static void applyOutside(ServerPlayerEntity player, Outside record) {
		try {
			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				return;
			}
			// 攻击只吃 3 层，其他按层数一直叠
			int attack = Math.min(ATTACK_LAYER_CAP, 1 + record.layers);
			double max = record.maxSpirit * (1 + record.layers);
			data.putDouble("spiritDamage", record.damage * attack);
			data.putDouble("maxSpirit", max);
			data.putDouble("currentSpirit", max * record.ratio);
			data.putDouble("spiritResistance", record.resistance * (1 + record.layers));
			data.putDouble("sanity", record.sanity * (1 + record.layers));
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
			ServerPlayerEntity player = server.getPlayerManager().getPlayer(entry.getKey());
			if (player == null || !player.isAlive() || !BellBody.isActive(player)) {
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
			// 脏标记驱动：状态没变就不写盘；save 失败时保留 dirty，下个节流点重试
			if (dirty && GodRitualStore.save()) {
				dirty = false;
			}
			tickOutsideStacks(server);
		}
		if (!isActive()) {
			return;
		}
		ServerPlayerEntity player = ownerPlayer();
		if (player == null) {
			return;
		}
		if (!player.isAlive()) {
			fail(player, false, "死亡");
			return;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_SEAL) {
			// 人真的躺进棺材里才开始固化（谁按的右键不重要，姿态和坐标对得上才算进去）
			if (sealTicks <= 0 && isLyingInCoffin(player)) {
				sealTicks = SEAL_TICKS;
				player.getWorld().playSound(null, coffinPos, SoundEvents.BLOCK_BEACON_ACTIVATE,
						SoundCategory.PLAYERS, 1.0f, 0.5f);
			}
			tickSeal(player);
			return;
		}
		if (phase != GodRitualStore.PHASE_ACT && phase != GodRitualStore.PHASE_FINAL) {
			return;
		}
		if (legend == null || legend.isRemoved() || !legend.isAlive()) {
			respawnLegend(player);
		}
		if (legend != null && !legend.isRemoved()) {
			// 头顶的乱码一直在变：每 20 tick 换一段
			if (++garbleTicks >= GARBLE_TICKS) {
				garbleTicks = 0;
				legend.setCustomName(garbleText());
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
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.self_warn")
						.formatted(Formatting.DARK_RED), true);
				player.getWorld().playSound(null, player.getBlockPos(),
						SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 1.0f, 0.5f);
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

	private static void tickSeal(ServerPlayerEntity player) {
		if (sealTicks <= 0) {
			return;
		}
		if (coffinPos != null && player.getWorld() instanceof ServerWorld world) {
			if (player.getBlockPos().getSquaredDistance(coffinPos) > COFFIN_RANGE * COFFIN_RANGE) {
				fail(player, false, "离开金棺");
				return;
			}
		}
		sealTicks--;
		if (sealTicks == 0) {
			finishRitual(player);
		}
	}

	private static void actionBar(ServerPlayerEntity player) {
		int phase = GodRitualStore.phase();
		if (phase != GodRitualStore.PHASE_ACT && phase != GodRitualStore.PHASE_FINAL) {
			return;
		}
		String text = "碑 " + (GodRitualStore.actIndex() + 1) + "/" + ACTS
				+ " · 层 " + GodRitualStore.layers()
				+ " · 自我 " + WuwoSelf.get(player)
				+ (legend != null && !legend.isRemoved() && legend.isDeadlocked()
						? " · 已死机" : "");
		player.sendMessage(Text.literal(text).formatted(Formatting.DARK_GRAY), true);
	}

	private static void respawnLegend(ServerPlayerEntity player) {
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		if (GodRitualStore.phase() == GodRitualStore.PHASE_FINAL) {
			ServerWorld realm = server.getWorld(WuwoRealm.REALM);
			if (realm != null) {
				int stage = allLastFed() ? 4 : 3;
				spawnLegend(player, realm, WuwoRealm.SPAWN_X + 1.0, WuwoRealm.SPAWN_Y,
						WuwoRealm.SPAWN_Z + 1.0, stage);
			}
			return;
		}
		String key = GodRitualStore.beacons().get(GodRitualStore.actIndex());
		ServerWorld world = worldOf(player, GodBeacon.parseDim(key));
		BlockPos pos = GodBeacon.parsePos(key);
		if (world != null && pos != null) {
			spawnLegend(player, world, pos.getX() + 0.5, pos.getY() + 1.0,
					pos.getZ() + 3.0, GodRitualStore.actIndex());
		}
	}

	private static void resumeOnJoin(ServerPlayerEntity player) {
		if (!isActive() || !GodRitualStore.isOwner(player.getUuid())) {
			return;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_SEAL) {
			fail(player, false, "固化中断");
			return;
		}
		if (phase == GodRitualStore.PHASE_FALLEN) {
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.resume_fallen")
					.formatted(Formatting.GOLD), false);
			return;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		if (phase == GodRitualStore.PHASE_FINAL) {
			ServerWorld realm = server.getWorld(WuwoRealm.REALM);
			if (realm != null) {
				WuwoRealm.buildPlatform(realm);
				player.teleport(realm, WuwoRealm.SPAWN_X, WuwoRealm.SPAWN_Y,
						WuwoRealm.SPAWN_Z, player.getYaw(), player.getPitch());
				spawnLegend(player, realm, WuwoRealm.SPAWN_X + 1.0, WuwoRealm.SPAWN_Y,
						WuwoRealm.SPAWN_Z + 1.0, allLastFed() ? 4 : 3);
				applyCarriedLayers(player);
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.resume_final")
						.formatted(Formatting.DARK_PURPLE), false);
			}
			return;
		}
		if (phase == GodRitualStore.PHASE_ACT) {
			String key = GodRitualStore.beacons().get(GodRitualStore.actIndex());
			ServerWorld world = worldOf(player, GodBeacon.parseDim(key));
			BlockPos pos = GodBeacon.parsePos(key);
			if (world != null && pos != null) {
				player.teleport(world, pos.getX() + 0.5, pos.getY() + 1.0,
						pos.getZ() + 0.5, player.getYaw(), player.getPitch());
				spawnLegend(player, world, pos.getX() + 0.5, pos.getY() + 1.0,
						pos.getZ() + 3.0, GodRitualStore.actIndex());
				player.sendMessage(Text.translatable(
						"msg.existence_or_nothingness.god.resume_act")
						.formatted(Formatting.GOLD), false);
			}
		}
	}

	// ------------------------------------------------------------------
	// 小工具
	// ------------------------------------------------------------------

	private static ServerPlayerEntity ownerPlayer() {
		UUID owner = GodRitualStore.owner();
		if (owner == null || SERVER == null) {
			return null;
		}
		return SERVER.getPlayerManager().getPlayer(owner);
	}

	private static ServerWorld worldOf(ServerPlayerEntity player, String dim) {
		MinecraftServer server = player.getServer();
		if (server == null || dim == null) {
			return null;
		}
		for (ServerWorld world : server.getWorlds()) {
			if (world.getRegistryKey().getValue().toString().equals(dim)) {
				return world;
			}
		}
		return null;
	}

	/**
	 * 认碑：数连续 4 层底座。
	 *
	 * <p>1.20.71 起两种摆法都认：<b>倒置满级信标</b>（1.12.1 旧摆法、本模组「+ 满级信标」造出来的：
	 * 贴着信标 9×9 → 7×7 → 5×5 → 3×3）与原版正放（贴着信标 3×3 → 9×9），取层数高的那个。
	 */
	private static int beaconLevel(ServerWorld world, BlockPos pos) {
		return Math.max(scanPyramid(world, pos, true), scanPyramid(world, pos, false));
	}

	private static int scanPyramid(ServerWorld world, BlockPos pos, boolean inverted) {
		int level = 0;
		for (int layer = 1; layer <= 4; layer++) {
			int half = inverted ? 5 - layer : layer;
			int y = pos.getY() - layer;
			boolean ok = true;
			for (int dx = -half; dx <= half && ok; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					Block block = world.getBlockState(
							new BlockPos(pos.getX() + dx, y, pos.getZ() + dz)).getBlock();
					if (block != Blocks.IRON_BLOCK && block != Blocks.GOLD_BLOCK
							&& block != Blocks.DIAMOND_BLOCK && block != Blocks.EMERALD_BLOCK
							&& block != Blocks.NETHERITE_BLOCK) {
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

	public static boolean hasFiveGhosts(ServerPlayerEntity player) {		return hasTamed(player, ExistenceOrNothingness.WUSHI_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUWEN_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUNIAN_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUXING_GHOST)
				&& hasTamed(player, ExistenceOrNothingness.WUWO_GHOST);
	}

	private static boolean fiveAtMax(ServerPlayerEntity player) {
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

	private static boolean hasTamed(ServerPlayerEntity player, String type) {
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

	private static boolean hasGodhead(ServerPlayerEntity player) {
		return hasTamed(player, ExistenceOrNothingness.GODHEAD_GHOST);
	}

	private static boolean isFive(String type) {
		return type != null && (type.equals(ExistenceOrNothingness.WUSHI_GHOST)
				|| type.equals(ExistenceOrNothingness.WUWEN_GHOST)
				|| type.equals(ExistenceOrNothingness.WUNIAN_GHOST)
				|| type.equals(ExistenceOrNothingness.WUXING_GHOST)
				|| type.equals(ExistenceOrNothingness.WUWO_GHOST));
	}

	private static Item ghostItem(String type) {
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
		Item item = ghostItem(type);
		return item == null ? String.valueOf(type) : new ItemStack(item).getName().getString();
	}

	// ------------------------------------------------------------------
	// 乱码名字
	// ------------------------------------------------------------------

	/** 当前时间片的乱码（同一时刻多次调用结果一致）。 */
	public static String garbleNow() {
		return garble(System.currentTimeMillis() / GARBLE_MS);
	}

	/** 当前时间片的乱码，包成 Text。物品名 / tooltip 每帧重算，看起来就一直在变。 */
	public static MutableText garbleText() {
		return Text.literal(garbleNow());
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

	private static String nextActGhost(ServerPlayerEntity player) {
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

	private static boolean hasNamedPhoto(ServerPlayerEntity player) {
		for (ItemStack stack : player.getInventory().main) {
			if (isNamedPhoto(stack, player)) {
				return true;
			}
		}
		return isNamedPhoto(player.getOffHandStack(), player);
	}

	private static boolean isNamedPhoto(ItemStack stack, ServerPlayerEntity player) {
		if (stack == null || stack.isEmpty() || !PhotoItem.isNamedPhoto(stack)) {
			return false;
		}
		String name = stack.getName().getString().replaceAll("§.", "").trim();
		return name.equals(player.getName().getString());
	}

	private static void takeNamedPhoto(ServerPlayerEntity player) {
		for (ItemStack stack : player.getInventory().main) {
			if (isNamedPhoto(stack, player)) {
				stack.decrement(1);
				return;
			}
		}
		if (isNamedPhoto(player.getOffHandStack(), player)) {
			player.getOffHandStack().decrement(1);
		}
	}

	private static boolean hasForgottenContainer(ServerPlayerEntity player) {
		for (ItemStack stack : player.getInventory().main) {
			if (isForgottenContainer(stack)) {
				return true;
			}
		}
		return isForgottenContainer(player.getOffHandStack());
	}

	private static boolean isForgottenContainer(ItemStack stack) {
		if (stack == null || stack.isEmpty()
				|| !(stack.getItem() instanceof GoldenContainerItem)
				|| !GoldenContainerItem.hasGhost(stack)) {
			return false;
		}
		String type = GoldenContainerItem.getContainedGhostType(stack);
		return type != null && type.contains("lost");
	}

	private static void takeForgottenContainer(ServerPlayerEntity player) {
		for (ItemStack stack : player.getInventory().main) {
			if (isForgottenContainer(stack)) {
				stack.decrement(1);
				return;
			}
		}
		if (isForgottenContainer(player.getOffHandStack())) {
			player.getOffHandStack().decrement(1);
		}
	}

	private static boolean hasItem(ServerPlayerEntity player, String id) {
		Identifier identifier = Identifier.tryParse(id);
		if (identifier == null) {
			return false;
		}
		Item item = Registries.ITEM.get(identifier);
		if (item == Items.AIR) {
			return false;
		}
		for (ItemStack stack : player.getInventory().main) {
			if (stack.getItem() == item) {
				return true;
			}
		}
		return player.getOffHandStack().getItem() == item;
	}

	/** 拆碑：倒置摆法（1.20.71 恢复）与原版正放都整座清掉，按实际认得的摆法来。 */
	private static void removePyramid(ServerWorld world, BlockPos pos) {
		boolean inverted = scanPyramid(world, pos, true) >= 4 && scanPyramid(world, pos, false) < 4;
		for (int layer = 1; layer <= 4; layer++) {
			int half = inverted ? 5 - layer : layer;
			int y = pos.getY() - layer;
			for (int dx = -half; dx <= half; dx++) {
				for (int dz = -half; dz <= half; dz++) {
					BlockPos target = new BlockPos(pos.getX() + dx, y, pos.getZ() + dz);
					if (!world.getBlockState(target).isAir()) {
						world.setBlockState(target, Blocks.AIR.getDefaultState(), 2);
					}
				}
			}
		}
	}

	// ------------------------------------------------------------------
	// 调试
	// ------------------------------------------------------------------

	public static void skip(ServerPlayerEntity player) {
		if (!isRitualOwner(player)) {
			return;
		}
		int phase = GodRitualStore.phase();
		if (phase == GodRitualStore.PHASE_FINAL) {
			GodRitualStore.addFed(ExistenceOrNothingness.WUXING_GHOST);
			dirty = true;
			GodRitualStore.addFed(ExistenceOrNothingness.WUWO_GHOST);
			dirty = true;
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
		finishAct(player, (ServerWorld) player.getWorld(), player.getBlockPos());
	}

	public static void reset(ServerPlayerEntity player) {
		GodRitualStore.clearRun();
		dirty = true;
		GodRitualStore.setUnstable(0L);
		dirty = true;
		if (legend != null) {
			legend.discard();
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
			player.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.reset")
					.formatted(Formatting.GRAY), false);
		}
	}
}
