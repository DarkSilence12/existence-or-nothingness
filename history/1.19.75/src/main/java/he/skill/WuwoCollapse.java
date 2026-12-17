package he.skill;

import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellEnergy;
import he.network.ModNetworking;
import he.player.SelfCarrier;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.util.math.Box;
import net.minecraft.world.GameMode;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无我鬼 · 「丢失自我」—— 自我值归零后的 60 秒。
 *
 * <h2>流程</h2>
 * <ol>
 *   <li>自我值归零 → 进入 60 秒倒计时，身体由鬼接管（自动攻击、不能操作）；</li>
 *   <li>这 60 秒里<b>正常受伤、会死</b>；被打死 = 永久死档；</li>
 *   <li>60 秒内摇铃（消耗 <b>10 点铃魂</b>）→ 自我值回满 100，解除；</li>
 *   <li>60 秒到点 → <b>永久死档</b>：角色被锁成旁观，重登保持。</li>
 * </ol>
 *
 * <h2>为什么是旁观锁定</h2>
 * 不做「删存档」：把玩家切成旁观、记录 {@code eon_wuwo_dead}，
 * 重进服务器仍然是旁观。管理员用 {@code /changhe wuwo restore} 解除。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoCollapse {

	/** 60 秒。 */
	public static final int WINDOW_TICKS = 1200;

	/** 摇铃召回消耗的铃魂（整管）。 */
	public static final int RESCUE_ENERGY = 10;

	/** 每秒倒计时；key = 玩家 uuid。 */
	private static final Map<UUID, Integer> REMAINING = new HashMap<>();

	/** 在丢失自我期间死掉、等重生后统一死档的玩家。 */
	private static final java.util.Set<UUID> DEATH_PENDING = new java.util.HashSet<>();

	/** 允许切一次模式的玩家（管理员 restore 用）。 */
	private static final java.util.Set<UUID> MODE_ALLOWED = new java.util.HashSet<>();

	private WuwoCollapse() {
	}

	// ------------------------------------------------------------------
	// 注册
	// ------------------------------------------------------------------

	public static void init() {
		// 摇铃自救（手持任意物品右键都算：服务端自己去背包里找铃）
		UseItemCallback.EVENT.register((player, world, hand) -> {
			if (world.isClient() || !(player instanceof ServerPlayerEntity serverPlayer)) {
				return TypedActionResult.pass(ItemStack.EMPTY);
			}
			if (!isCollapsed(serverPlayer)) {
				return TypedActionResult.pass(ItemStack.EMPTY);
			}
			return tryRescue(serverPlayer, null);
		});
		// 别人拿铃对你右键
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.isClient() || !(player instanceof ServerPlayerEntity rescuer)) {
				return net.minecraft.util.ActionResult.PASS;
			}
			if (!(entity instanceof ServerPlayerEntity victim) || !isCollapsed(victim)) {
				return net.minecraft.util.ActionResult.PASS;
			}
			ItemStack bell = rescuer.getStackInHand(hand);
			if (!(bell.getItem() instanceof he.item.SoulBellItem)) {
				return net.minecraft.util.ActionResult.PASS;
			}
			TypedActionResult<ItemStack> result = tryRescue(victim, rescuer);
			return result.getResult().isAccepted()
					? net.minecraft.util.ActionResult.SUCCESS
					: net.minecraft.util.ActionResult.FAIL;
		});
		// 死亡重生：崩溃状态里死了也算死档
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			// alive=true 是「跨维度重生」（末地 → 主世界在原版就是 respawnPlayer），
			// 不是真死；alive=false 才是死亡重生，只有真死才落永久死档。
			if (alive) {
				return;
			}
			if (isCollapsed(newPlayer) || DEATH_PENDING.remove(newPlayer.getUuid())) {
				finish(newPlayer);
			}
		});
		// onJoin 统一由 WuwoSkillController 的 JOIN 调一次，避免重复流放 / 重复提示
	}

	/** 进服：已经被锁死的角色塞回无我之境（不再切旁观）。 */
	public static void onJoin(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		// 重启后先把流放记录读回来
		WuwoRealm.restoreLost(player);
		if (player instanceof SelfCarrier carrier && carrier.eon$isWuwoDead()) {
			if (!WuwoRealm.isLost(player)) {
				WuwoRealm.confine(player, true);
			}
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.dead_join"), false);
		}
		// F3b：窗口内存态 REMAINING 随掉线清空，若自我值已为 0、未在窗口、未死档、也未被流放，
		// 重登重新进入 60 秒窗口（走已有 begin，不新增 NBT 字段），堵住「掉线免窗口」。
		// 已在无我之境（异类流放 / 死档流放）的玩家不重复开窗口。
		if (player instanceof SelfCarrier carrier
				&& !isCollapsed(player)
				&& !carrier.eon$isWuwoDead()
				&& !WuwoRealm.isLost(player)
				&& WuwoSelf.get(player) <= 0) {
			begin(player);
		}
	}

	// ------------------------------------------------------------------
	// 进入 / 退出
	// ------------------------------------------------------------------

	/** 自我值归零：进入 60 秒窗口。 */
	public static void begin(ServerPlayerEntity player) {
		if (player == null || isCollapsed(player)) {
			return;
		}
		// 神格免疫 · 五无归一：神不进丢失自我窗口
		if (he.god.GodImmunity.active(player)) {
			WuwoSelf.set(player, WuwoSelf.MAX);
			return;
		}
		REMAINING.put(player.getUuid(), WINDOW_TICKS);
		// 身体交给鬼：只放行「使用」键（唯一的自救动作是摇铃）
		ModNetworking.sendWuwoControl(player, 100, true);
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.collapse_start"), false);
		if (player.getWorld() instanceof ServerWorld world) {
			world.playSound(null, player.getX(), player.getY(), player.getZ(),
					SoundEvents.ENTITY_WARDEN_SONIC_BOOM, SoundCategory.PLAYERS, 0.6f, 0.5f);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 进入丢失自我（60 秒）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	public static boolean isCollapsed(PlayerEntity player) {
		return player != null && REMAINING.containsKey(player.getUuid());
	}

	/** 剩余秒数（向上取整）。 */
	public static int remainingSeconds(PlayerEntity player) {
		if (player == null) {
			return 0;
		}
		Integer ticks = REMAINING.get(player.getUuid());
		return ticks == null ? 0 : (ticks + 19) / 20;
	}

	/** 结束（救回 / 死档都走这里）。 */
	private static void end(ServerPlayerEntity player) {
		REMAINING.remove(player.getUuid());
		player.stopUsingItem();
		player.removeStatusEffect(StatusEffects.SLOWNESS);
		ModNetworking.sendWuwoControl(player, 0, false);
	}

	// ------------------------------------------------------------------
	// 每 tick
	// ------------------------------------------------------------------

	public static void tick(ServerWorld world) {
		if (REMAINING.isEmpty()) {
			return;
		}
		var iterator = REMAINING.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Integer> entry = iterator.next();
			ServerPlayerEntity player = world.getServer() == null ? null
					: world.getServer().getPlayerManager().getPlayer(entry.getKey());
			if (player == null || player.getWorld() != world) {
				continue;
			}
			int left = entry.getValue() - 1;
			if (!player.isAlive()) {
				// 在丢失自我里死掉：记下来，重生 / 被外部救活后统一处理
				iterator.remove();
				if (DEATH_PENDING.add(player.getUuid())) {
					ModNetworking.sendWuwoControl(player, 0, false);
				}
				continue;
			}
			if (left <= 0) {
				iterator.remove();
				finish(player);
				continue;
			}
			entry.setValue(left);
			// 身体由鬼接管：自动攻击附近目标（0.5 秒一击）
			if (left % 10 == 0) {
				autoAttack(player);
			}
			// 抹除意识仍然 1 秒一次，别跟着攻击频率一起翻倍
			if (left % 20 == 0) {
				autoErase(player);
				// 60 秒代打同样借玩家其他鬼的技能
				WuwoBorrowedSkills.tick(player,
						WuwoCombat.nearestTarget(player, WuwoCombat.searchRange(player, 12.0)),
						left);
			}
			if (left % 100 == 0) {
				player.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.collapse_tick",
					 (left + 19) / 20), true);
			}
		}
	}

	/** 鬼替你出手：12 格内最近的目标，面板 ×1.0；太远就瞬移过去。 */
	private static void autoAttack(ServerPlayerEntity player) {
		net.minecraft.entity.LivingEntity target =
				WuwoCombat.nearestTarget(player, WuwoCombat.searchRange(player, 12.0));
		if (target == null) {
			return;
		}
		if (player.squaredDistanceTo(target) > 9.0) {
			WuwoCombat.teleportNextTo(player, target);
		}
		WuwoCombat.strike(player, target, 1.0f);
	}

	/** 身体被鬼接管时也会放「抹除意识」（1 秒一次）。 */
	private static void autoErase(ServerPlayerEntity player) {
		net.minecraft.entity.LivingEntity target =
				WuwoCombat.nearestTarget(player, WuwoCombat.searchRange(player, 12.0));
		if (target != null) {
			WuwoBlank.erase(player, target);
		}
	}

	// ------------------------------------------------------------------
	// 铃救
	// ------------------------------------------------------------------

	/**
	 * 摇铃唤回。
	 *
	 * @param victim  丢失自我的玩家
	 * @param rescuer 摇铃的人；{@code null} 表示自己救自己
	 */
	private static TypedActionResult<ItemStack> tryRescue(ServerPlayerEntity victim,
														  ServerPlayerEntity rescuer) {
		ServerPlayerEntity ringer = rescuer == null ? victim : rescuer;
		ItemStack bell = BellActions.findBell(ringer);
		if (bell.isEmpty()) {
			victim.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_no_bell"), true);
			return TypedActionResult.fail(ItemStack.EMPTY);
		}
		if (!BellEnergy.consume(bell, RESCUE_ENERGY)) {
			victim.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_no_energy",
					RESCUE_ENERGY), true);
			return TypedActionResult.fail(ItemStack.EMPTY);
		}
		end(victim);
		WuwoSelf.set(victim, WuwoSelf.MAX);
		victim.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_done"), false);
		if (rescuer != null && rescuer != victim) {
			rescuer.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_other",
					victim.getName().getString()), false);
			victim.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.rescue_by",
					rescuer.getName().getString()), false);
		}
		playRing(victim);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 被 {} 用铃唤回（铃魂 -{}）",
				ExistenceOrNothingness.MOD_ID, victim.getName().getString(),
				ringer.getName().getString(), RESCUE_ENERGY);
		return TypedActionResult.success(bell);
	}

	private static void playRing(ServerPlayerEntity player) {
		if (!(player.getWorld() instanceof ServerWorld world)) {
			return;
		}
		world.playSound(null, player.getX(), player.getY(), player.getZ(),
				SoundEvents.BLOCK_BELL_USE, SoundCategory.PLAYERS, 1.2f, 0.6f);
		world.spawnParticles(net.minecraft.particle.ParticleTypes.SOUL,
				player.getX(), player.getY() + 1.0, player.getZ(),
				32, 0.4, 0.6, 0.4, 0.02);
	}

	// ------------------------------------------------------------------
	// 永久死档
	// ------------------------------------------------------------------

	/** 到点：把角色塞进无我之境并锁死（不再切旁观）。 */
	private static void finish(ServerPlayerEntity player) {
		REMAINING.remove(player.getUuid());
		DEATH_PENDING.remove(player.getUuid());
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoDead(true);
		}
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.dead"), false);
		ModNetworking.sendWuwoControl(player, 0, false);
		WuwoRealm.confine(player, true);
		if (player.getWorld() instanceof ServerWorld world) {
			world.getServer().getPlayerManager().broadcast(
					Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.dead_broadcast",
							player.getName().getString()), false);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 永久死档（丢失自我）：已流放进无我之境",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	/**
	 * 每秒对账：丢失自我期间死掉、但被别人（比如铃的身体召回）救活的玩家。
	 *
	 * <p>原来这里会留下「自我值 0 + 操控压制 100」的残局，玩家看起来就是定住不动。
	 * 现在被外部救活 = 从边缘拉回来：自我值回到 30，操控立刻恢复。
	 */
	public static void reconcile(ServerPlayerEntity player) {
		if (player == null || !player.isAlive()) {
			return;
		}
		if (!DEATH_PENDING.remove(player.getUuid())) {
			return;
		}
		WuwoSelf.set(player, 30);
		ModNetworking.sendWuwoControl(player, 0, false);
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.external_rescue"), false);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 在丢失自我中被外部救回，自我值重置为 30",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	/** 是否允许这一次模式切换（管理员 restore 用）。 */
	public static boolean modeChangeAllowed(PlayerEntity player) {
		return player != null && MODE_ALLOWED.contains(player.getUuid());
	}

	/**
	 * 强制切成生存（流放进无我之境时用一次）。
	 *
	 * <p>被锁死的角色必须停在生存：创造能敲屏障、能飞，是我们唯一不想让他待的模式。
	 * 这里自己放行一次，之后所有模式切换继续被 {@code WuwoGamemodeLockMixin} 拦掉。
	 */
	public static void forceSurvival(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		if (player.interactionManager.getGameMode() == GameMode.SURVIVAL) {
			return;
		}
		MODE_ALLOWED.add(player.getUuid());
		try {
			player.changeGameMode(GameMode.SURVIVAL);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 强制生存失败",
					ExistenceOrNothingness.MOD_ID, t);
		} finally {
			MODE_ALLOWED.remove(player.getUuid());
		}
	}

	/** 管理员恢复：清死档、放回现实、解锁模式。 */
	public static boolean restore(ServerPlayerEntity player) {
		REMAINING.remove(player.getUuid());
		DEATH_PENDING.remove(player.getUuid());
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoDead(false);
			carrier.eon$setWuwoSelf(WuwoSelf.MAX);
		}
		// 先解掉「不准切模式」的锁，再切成生存
		MODE_ALLOWED.add(player.getUuid());
		try {
			player.changeGameMode(GameMode.SURVIVAL);
		} finally {
			MODE_ALLOWED.remove(player.getUuid());
		}
		// 从无我之境送回死档点（没有记录就送回主世界出生点）
		if (!WuwoRealm.bringBack(player)) {
			if (player instanceof SelfCarrier carrier) {
				carrier.eon$clearWuwoLost();
				carrier.eon$setWuwoDead(false);
			}
			ServerWorld overworld = player.getServer() == null ? null : player.getServer().getOverworld();
			if (overworld != null) {
				var spawn = overworld.getSpawnPos();
				player.teleport(overworld, spawn.getX() + 0.5, spawn.getY() + 1.0,
						spawn.getZ() + 0.5, player.getYaw(), player.getPitch());
			}
		}
		ModNetworking.sendWuwoControl(player, 0, false);
		player.sendMessage(Text.translatable(
				"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.restored"), false);
		return true;
	}

	/**
	 * 死亡画面掉线兜底（F3a）：{@link #DEATH_PENDING} 只在内存，掉线即丢、重启 clear 清空，
	 * 而永久死档标记 {@code eon_wuwo_dead} 要等重生走 {@link #finish} 才写——停在死亡画面
	 * 直接退游戏再重启会整体免掉死档。Fabric 的 DISCONNECT 事件在原版玩家存盘之前触发，
	 * 这里先把持久死档标记与真实死亡点写进 NBT；重登由 {@link #onJoin} 与
	 * {@link WuwoRealm#restoreLost} 完成流放。不在掉线连接上做传送 / 发包 / 广播（死亡实体
	 * 正在移除）。
	 */
	public static void persistPendingDeath(ServerPlayerEntity player) {
		if (player == null || !DEATH_PENDING.remove(player.getUuid())) {
			return;
		}
		REMAINING.remove(player.getUuid());
		if (player instanceof SelfCarrier carrier) {
			carrier.eon$setWuwoDead(true);
			// 记录真实死亡点：重登 restoreLost 据此补虚影并流放，避免死档点退化成重生点
			if (!carrier.eon$isWuwoLost() && player.getWorld() instanceof ServerWorld world) {
				carrier.eon$setWuwoLostSpot(world.getRegistryKey().getValue().toString(),
						player.getBlockPos().getX(), player.getBlockPos().getY(), player.getBlockPos().getZ());
			}
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {} 死亡待处理时掉线，已落永久死档标记",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			REMAINING.remove(uuid);
		}
	}

	public static void clear() {
		REMAINING.clear();
		DEATH_PENDING.clear();
		MODE_ALLOWED.clear();
	}

	/** 玩家是否被锁死。 */
	public static boolean isDead(PlayerEntity player) {
		return player instanceof SelfCarrier carrier && carrier.eon$isWuwoDead();
	}
}
