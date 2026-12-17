package he.bell;

import com.google.gson.JsonObject;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.damage.ModDamageSources;
import com.xie.smfs.entity.other.FissuredSpearEntity;
import com.xie.smfs.item.PhotoItem;
import com.xie.smfs.item.SpiritWeapon;
import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.registry.ModEntities;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 「？？？」的意识残响。
 *
 * <p>副手持一张<b>改名成某玩家名字的灵异照片</b>（本体 {@code smfs:photo}）右键摇铃：
 * 消耗照片 + 2 点铃魂，在面前生成那个玩家的「意识残响」（{@code smfs:player_ghost}）。
 * <b>本尊必须在线</b>：离线时召不出来（残响要把伤害结算回本尊，离线没法结算）。
 *
 * <p>残响默认是<b>静止影子</b>：关 AI、不移动、不主动攻击，持续 3 分钟。
 * 本尊会收到一条可点击消息：
 * <ul>
 *   <li>{@code [进入残响]}：记录本尊当前位置，把本尊传送到残响处，移除残响实体，
 *       3 分钟后送回；期间死亡会被拦下，以 1 点生命送回、不掉落；</li>
 *   <li>{@code [拒绝]}：什么也不做，残响继续当静止影子。</li>
 * </ul>
 *
 * <p>静止残响被<b>锈迹斑斑的柴刀 / 发裂的长枪（红） / 发裂的长枪（紫） / 许愿长枪</b>
 * 命中时，除了残响自己受伤，本尊也吃一次同额伤害（本尊在线才生效）。
 *
 * <p>残响占用 {@link BellSummon} 的召唤位；召唤上限满时最早放出的鬼或残响会被驱散。
 *
 * @author 长河
 * @license MIT
 */
public final class BellEcho {

	/** 召残响消耗的铃魂。 */
	public static final int ENERGY_COST = 2;

	/** 残响持续 3 分钟。 */
	public static final long DURATION_MS = 180_000L;

	/** 能隔着残响打到本尊的四种武器。 */
	private static final Set<String> WEAPONS = Set.of(
			"rusty_firewood_knife",
			"fissured_spear_red",
			"fissured_spear_purple",
			"wish_spear");

	private static final String MSG = "msg.existence_or_nothingness.bell.echo";

	/**
	 * 同一次攻击里本体可能对残响触发多次 ALLOW_DAMAGE（它自己还会再套一次灵异伤害），
	 * 同一 tick 只允许传导一次，避免伤害反复叠加。
	 */
	private static final java.util.Map<UUID, Integer> LAST_FORWARD = new java.util.HashMap<>();

	/** 传导过程中的重入保护：传导伤害时触发的嵌套事件不再二次传导。 */
	private static final ThreadLocal<Boolean> FORWARDING = ThreadLocal.withInitial(() -> false);

	private BellEcho() {
	}

	public static void init() {
		// 传导不挂在 ALLOW_DAMAGE 上：那个事件只要前面有人返回 false 就会短路，
		// 后面的监听器（包括我们）根本不会执行。改由 EchoEntity#damage 直接调用。
		ServerLivingEntityEvents.ALLOW_DEATH.register(BellEcho::onAllowDeath);
		// 残响被打死：立刻释放召唤位（残响不是 GhostEntity，BellSummon 的死亡监听管不到）
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof EchoEntity) {
				SoulBellState.removeSummon(entity.getUuid());
			}
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.player));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onDisconnect(handler.player));
		ServerTickEvents.END_SERVER_TICK.register(BellEcho::tick);
	}

	// ------------------------------------------------------------------
	// 召唤
	// ------------------------------------------------------------------

	/**
	 * 尝试用副手的灵异照片召来残响。
	 *
	 * @return {@code true} 表示这次右键已经被“残响”处理；{@code false} 表示副手不是改名照片
	 */
	public static boolean trySummon(ServerPlayerEntity caster, ItemStack bell) {
		ItemStack offhand = caster.getOffHandStack();
		if (!PhotoItem.isNamedPhoto(offhand)) {
			return false;
		}
		if (BellSnapshot.isPeak(offhand)) {
			caster.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.bell.body.peak_item"), true);
			return true;
		}
		String name = offhand.getName().getString().replaceAll("§.", "").trim();
		if (name.isEmpty()) {
			caster.sendMessage(Text.translatable(MSG + ".no_target"), true);
			return true;
		}
		if (BellEnergy.get(bell) < ENERGY_COST) {
			caster.sendMessage(Text.translatable(MSG + ".no_energy", ENERGY_COST), true);
			return true;
		}
		MinecraftServer server = caster.getServer();
		if (server == null) {
			return true;
		}

		// 残响要把伤害结算回本尊，本尊必须在线：离线时直接召不出来。
		ServerPlayerEntity online = server.getPlayerManager().getPlayer(name);
		if (online == null) {
			caster.sendMessage(Text.translatable(MSG + ".target_offline", name), true);
			return true;
		}
		UUID targetUuid = online.getUuid();
		String targetName = online.getGameProfile().getName();

		ServerWorld world = (ServerWorld) caster.getWorld();
		EchoEntity echo = ModEntities.ECHO.create(world);
		if (echo == null) {
			caster.sendMessage(Text.translatable(MSG + ".no_entity"), true);
			return true;
		}

		double yaw = Math.toRadians(caster.getYaw());
		double x = caster.getX() - Math.sin(yaw) * 2.0;
		double z = caster.getZ() + Math.cos(yaw) * 2.0;

		echo.setTargetPlayer(targetUuid, targetName);
		// 一比一快照：装备、姿势、朝向都按召唤这一刻的本尊复制
		echo.copyEquipmentFrom(online);
		echo.setSneaking(online.isSneaking());
		echo.setPose(online.getPose());
		echo.setYaw(online.getYaw());
		echo.setHeadYaw(online.getHeadYaw());
		echo.bodyYaw = online.bodyYaw;
		echo.setPitch(online.getPitch());
		echo.setNoGravity(true);
		echo.setPersistent();
		echo.setCustomName(Text.literal("§d" + targetName + " §7的意识残响"));
		echo.setCustomNameVisible(true);
		echo.refreshPositionAndAngles(x, caster.getY(), z, caster.getYaw(), 0.0F);
		echo.setHealth(echo.getMaxHealth());
		if (!world.spawnEntity(echo)) {
			echo.discard();
			caster.sendMessage(Text.translatable(MSG + ".no_entity"), true);
			return true;
		}

		// 落地成功后再腾召唤位
		BellSummon.makeRoom(server, caster);

		long now = System.currentTimeMillis();
		JsonObject record = new JsonObject();
		record.addProperty("kind", "echo");
		record.addProperty("uuid", echo.getUuidAsString());
		record.addProperty("type", "echo");
		record.addProperty("born", now);
		record.addProperty("target", targetUuid.toString());
		record.addProperty("targetName", targetName);
		record.addProperty("expire", now + DURATION_MS);
		record.addProperty("entered", false);
		record.addProperty("returnAt", 0L);
		record.addProperty("pendingReturn", false);
		record.addProperty("world", world.getRegistryKey().getValue().toString());
		record.addProperty("x", x);
		record.addProperty("y", caster.getY());
		record.addProperty("z", z);
		record.addProperty("yaw", caster.getYaw());
		SoulBellState.addSummonRecord(caster.getUuid(), record);

		BellEnergy.consume(bell, ENERGY_COST);
		offhand.decrement(1);

		world.playSound(null, x, caster.getY(), z,
				SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.9F, 0.8F);
		world.spawnParticles(ParticleTypes.SOUL,
				x, caster.getY() + 1.0, z, 24, 0.5, 0.8, 0.5, 0.02);
		caster.sendMessage(Text.translatable(MSG + ".summoned", targetName), true);

		sendInvite(online, caster, echo.getUuid());
		return true;
	}

	private static void sendInvite(ServerPlayerEntity target, ServerPlayerEntity caster, UUID echoId) {
		String id = echoId.toString();
		MutableText invite = Text.literal("§5" + caster.getName().getString()
						+ " §7召来了你的意识残响。 ")
				.append(Text.literal("§a[进入残响]").styled(style -> style
						.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
								"/changhe echo enter " + id))))
				.append(Text.literal("  "))
				.append(Text.literal("§c[拒绝]").styled(style -> style
						.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
								"/changhe echo deny " + id))));
		target.sendMessage(invite, false);
	}

	// ------------------------------------------------------------------
	// 进入 / 拒绝
	// ------------------------------------------------------------------

	public static boolean enter(ServerPlayerEntity target, UUID echoId) {
		if (target == null || echoId == null) {
			return false;
		}
		JsonObject record = findRecord(echoId);
		if (record == null) {
			target.sendMessage(Text.translatable(MSG + ".gone"), true);
			return false;
		}
		if (!isTarget(record, target)) {
			target.sendMessage(Text.translatable(MSG + ".not_yours"), true);
			return false;
		}
		if (bool(record, "entered")) {
			target.sendMessage(Text.translatable(MSG + ".already"), true);
			return true;
		}
		long now = System.currentTimeMillis();
		if (now > longOf(record, "expire")) {
			cleanup(target.getServer(), record);
			target.sendMessage(Text.translatable(MSG + ".gone"), true);
			return false;
		}
		Entity entity = BellSummon.find(target.getServer(), echoId);
		if (!(entity instanceof EchoEntity echo) || echo.isRemoved()) {
			SoulBellState.removeSummon(echoId);
			target.sendMessage(Text.translatable(MSG + ".gone"), true);
			return false;
		}

		ServerWorld echoWorld = (ServerWorld) echo.getWorld();
		double ex = echo.getX();
		double ey = echo.getY();
		double ez = echo.getZ();
		float echoYaw = echo.getYaw();

		// 记录本尊的原位置
		ServerWorld originWorld = (ServerWorld) target.getWorld();
		record.addProperty("ow", originWorld.getRegistryKey().getValue().toString());
		record.addProperty("ox", target.getX());
		record.addProperty("oy", target.getY());
		record.addProperty("oz", target.getZ());
		record.addProperty("oyaw", target.getYaw());
		record.addProperty("opitch", target.getPitch());
		record.addProperty("entered", true);
		record.addProperty("returnAt", now + DURATION_MS);
		record.addProperty("pendingReturn", false);

		echo.discard();
		target.teleport(echoWorld, ex, ey, ez, echoYaw, 0.0F);
		SoulBellState.save();

		target.sendMessage(Text.translatable(MSG + ".entered"), false);
		echoWorld.spawnParticles(ParticleTypes.SOUL,
				ex, ey + 1.0, ez, 30, 0.5, 1.0, 0.5, 0.03);
		echoWorld.playSound(null, ex, ey, ez,
				SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.9F, 0.6F);
		return true;
	}

	public static boolean deny(ServerPlayerEntity target, UUID echoId) {
		if (target == null || echoId == null) {
			return false;
		}
		JsonObject record = findRecord(echoId);
		if (record == null) {
			target.sendMessage(Text.translatable(MSG + ".gone"), true);
			return false;
		}
		if (!isTarget(record, target)) {
			target.sendMessage(Text.translatable(MSG + ".not_yours"), true);
			return false;
		}
		target.sendMessage(Text.translatable(MSG + ".denied"), true);
		return true;
	}

	/** 玩家当前是否正「进入」在某个残响里（死亡由残响负责送回）。 */
	public static boolean isInside(ServerPlayerEntity player) {
		JsonObject record = enteredRecord(player);
		return record != null && bool(record, "entered");
	}

	// ------------------------------------------------------------------
	// 每 0.5 秒
	// ------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (server.getTicks() % 10 != 0) {
			return;
		}
		int tick = server.getTicks();
		LAST_FORWARD.entrySet().removeIf(entry -> tick - entry.getValue() > 200);
		long now = System.currentTimeMillis();
		List<JsonObject> records = allEchoRecords();
		for (JsonObject record : records) {
			if (bool(record, "entered")) {
				if (now >= longOf(record, "returnAt")) {
					ServerPlayerEntity target = targetPlayer(server, record);
					if (target != null) {
						returnTarget(server, target, record, MSG + ".expired");
					} else {
						// 本尊不在线：等上线再送回
						record.addProperty("entered", false);
						record.addProperty("pendingReturn", true);
						SoulBellState.save();
					}
				}
			} else if (bool(record, "pendingReturn")) {
				// 等 JOIN 处理
			} else if (now >= longOf(record, "expire")) {
				disperse(server, record);
			} else {
				lockPosition(server, record);
			}
		}
	}

	private static void lockPosition(MinecraftServer server, JsonObject record) {
		Entity entity = BellSummon.find(server, uuidOf(record));
		if (entity instanceof EchoEntity echo && !echo.isRemoved()) {
			echo.setVelocity(Vec3d.ZERO);
			echo.setAiDisabled(true);
			echo.setNoGravity(true);
			echo.refreshPositionAndAngles(
					doubleOf(record, "x"),
					doubleOf(record, "y"),
					doubleOf(record, "z"),
					(float) doubleOf(record, "yaw"),
					echo.getPitch());
		}
	}

	/** 时间到：残响消散；本尊在线就在本尊位置冒粒子。 */
	private static void disperse(MinecraftServer server, JsonObject record) {
		ServerPlayerEntity target = targetPlayer(server, record);
		Entity entity = BellSummon.find(server, uuidOf(record));
		double px;
		double py;
		double pz;
		ServerWorld world;
		if (target != null) {
			world = (ServerWorld) target.getWorld();
			px = target.getX();
			py = target.getY();
			pz = target.getZ();
			target.sendMessage(Text.translatable(MSG + ".expired"), true);
		} else if (entity != null) {
			world = (ServerWorld) entity.getWorld();
			px = entity.getX();
			py = entity.getY();
			pz = entity.getZ();
		} else {
			SoulBellState.removeSummon(uuidOf(record));
			return;
		}
		if (entity != null) {
			entity.discard();
		}
		world.spawnParticles(ParticleTypes.SOUL, px, py + 1.0, pz, 30, 0.4, 0.8, 0.4, 0.02);
		world.playSound(null, px, py, pz,
				SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.7F, 0.7F);
		SoulBellState.removeSummon(uuidOf(record));
	}

	// ------------------------------------------------------------------
	// 回归 / 死亡 / 上下线
	// ------------------------------------------------------------------

	/**
	 * 把本尊送回记录的位置。
	 *
	 * @param messageKey 回归提示
	 */
	private static void returnTarget(MinecraftServer server, ServerPlayerEntity target,
									 JsonObject record, String messageKey) {
		if (server == null) {
			record.addProperty("entered", false);
			record.addProperty("pendingReturn", true);
			SoulBellState.save();
			return;
		}
		ServerWorld world = worldOf(server, str(record, "ow"));
		double x = doubleOf(record, "ox");
		double y = doubleOf(record, "oy");
		double z = doubleOf(record, "oz");
		float yaw = (float) doubleOf(record, "oyaw");
		float pitch = (float) doubleOf(record, "opitch");
		if (world == null) {
			world = server.getOverworld();
			x = world.getSpawnPos().getX() + 0.5;
			y = world.getSpawnPos().getY();
			z = world.getSpawnPos().getZ() + 0.5;
			yaw = 0.0F;
			pitch = 0.0F;
		}
		target.teleport(world, x, y, z, yaw, pitch);
		target.setHealth(Math.max(1.0F, target.getHealth()));
		target.extinguish();
		target.sendMessage(Text.translatable(messageKey), false);
		SoulBellState.removeSummon(uuidOf(record));
	}

	private static boolean onAllowDeath(LivingEntity entity, DamageSource source, float amount) {
		if (!(entity instanceof ServerPlayerEntity player)) {
			return true;
		}
		JsonObject record = enteredRecord(player);
		if (record == null) {
			return true;
		}
		// 先给 1 点生命并送回，再取消这次死亡
		player.setHealth(1.0F);
		returnTarget(player.getServer(), player, record, MSG + ".died");
		return false;
	}

	private static void onJoin(ServerPlayerEntity player) {
		JsonObject record = enteredRecord(player);
		if (record == null) {
			return;
		}
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		// 等一 tick，避免和登录时的初始位置同步打架
		server.execute(() -> {
			if (!player.isRemoved()) {
				returnTarget(server, player, record, MSG + ".returned");
			}
		});
	}

	private static void onDisconnect(ServerPlayerEntity player) {
		JsonObject record = enteredRecord(player);
		if (record == null) {
			return;
		}
		// 不在这里传送：先记成“待回归”，下次上线再送回，避免和下线存档抢位置
		record.addProperty("entered", false);
		record.addProperty("pendingReturn", true);
		SoulBellState.save();
	}

	/** 召唤位满了被挤掉时调用；进入中的本尊会被送回。 */
	public static void evict(MinecraftServer server, JsonObject record) {
		if (record == null) {
			return;
		}
		if (bool(record, "entered")) {
			ServerPlayerEntity target = targetPlayer(server, record);
			if (target != null) {
				returnTarget(server, target, record, MSG + ".evicted");
			} else {
				record.addProperty("entered", false);
				record.addProperty("pendingReturn", true);
				SoulBellState.save();
			}
			return;
		}
		Entity entity = BellSummon.find(server, uuidOf(record));
		if (entity != null) {
			if (entity.getWorld() instanceof ServerWorld world) {
				world.spawnParticles(ParticleTypes.SOUL,
						entity.getX(), entity.getY() + 1.0, entity.getZ(),
						20, 0.4, 0.7, 0.4, 0.02);
				world.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
						SoundEvents.BLOCK_BELL_RESONATE, SoundCategory.PLAYERS, 0.7F, 0.7F);
			}
			entity.discard();
		}
	}

	private static void cleanup(MinecraftServer server, JsonObject record) {
		Entity entity = BellSummon.find(server, uuidOf(record));
		if (entity != null) {
			entity.discard();
		}
		SoulBellState.removeSummon(uuidOf(record));
	}

	// ------------------------------------------------------------------
	// 四种武器传伤害
	// ------------------------------------------------------------------

	/** 诊断日志开关：默认关闭，需要排查“伤害不传导”时再临时打开。 */
	private static final boolean DIAG = false;

	private static void diag(String format, Object... args) {
		if (DIAG) {
			ExistenceOrNothingness.LOGGER.info("[EON][echo] " + format, args);
		}
	}

	/**
	 * 残响挨打时把伤害转给本尊。
	 *
	 * <p>由 {@link EchoEntity#damage} 在 {@code super.damage} 之前调用，<b>不挂</b>
	 * {@code ServerLivingEntityEvents.ALLOW_DAMAGE}：那个事件是「谁可以取消伤害」的链，
	 * 只要前面有别的模组（本体自己、补丁、附属）先返回 {@code false}，后面的监听器就<b>整个被跳过</b>，
	 * 我们的传导永远不会执行——残响照样受伤/死亡，本尊却一点事没有，正是之前的症状。
	 * 挂在实体自己的 {@code damage} 上，任何伤害入口都一定会经过这里。
	 */
	public static void forwardEchoDamage(EchoEntity echo, DamageSource source, float amount) {
		if (echo == null || echo.getWorld().isClient) {
			return;
		}
		JsonObject record = findRecord(echo.getUuid());
		if (record == null) {
			diag("残响 {} 挨打，但找不到召唤记录", echo.getUuidAsString());
			return;
		}
		if (bool(record, "entered")) {
			diag("残响 {} 的记录是“进入中”，不传导", echo.getUuidAsString());
			return;
		}
		// 只锁定“玩家攻击”：按玩家实体（UUID）认，绝不按名字。
		// 怪物、环境伤害、同名的其它实体都不触发传导（残响自身照常受伤）。
		PlayerEntity attacker = attackerOf(source);
		if (attacker == null) {
			diag("来源 {} 找不到玩家攻击者（attacker={} / 直接来源={}），不传导",
					source.getName(), nameOf(source.getAttacker()), nameOf(source.getSource()));
			return;
		}
		if (!isFourWeapon(source, attacker)) {
			diag("武器不在传导名单：main={} off={} 来源={}",
					itemId(attacker.getMainHandStack()),
					itemId(attacker.getOffHandStack()), source.getName());
			return;
		}
		MinecraftServer server = echo.getServer();
		ServerPlayerEntity target = targetPlayer(server, record);
		if (target == null) {
			diag("本尊 {}（{}）不在线，不传导", str(record, "targetName"), str(record, "target"));
			return;
		}
		if (!target.isAlive()) {
			diag("本尊 {} 已经死亡，不传导", target.getName().getString());
			return;
		}
		// 传导过程中的嵌套伤害、同一 tick 的重复结算，都只算一次
		if (FORWARDING.get()) {
			diag("重入保护：这次是传导过程中产生的嵌套伤害，跳过");
			return;
		}
		int tick = server == null ? 0 : server.getTicks();
		Integer last = LAST_FORWARD.get(echo.getUuid());
		if (last != null && last == tick) {
			diag("同一 tick 已经传导过一次，跳过");
			return;
		}
		LAST_FORWARD.put(echo.getUuid(), tick);

		// 结算方式：整下伤害当成一次对玩家的灵异攻击，交给本体的 handleSpiritDamage 走它自己的规则：
		//   - 先按本尊的灵异抗性减伤；
		//   - 有灵异值 → 先扣灵异值，溢出的部分才扣血；
		//   - 没有灵异值 → 用 baseAmount 直接扣血。
		// baseAmount 必须传「灵异伤害」本身，不能传物理数值：本体自己的鬼攻击玩家就是这么调的
		// （handleSpiritDamage(player, 鬼的灵异伤害, 鬼的灵异伤害, source)），
		// 之前传物理数值，没驾驭厉鬼、灵异值为 0 的玩家就只吃那几点物理，灵异伤害等于没结算。
		DamageSource safe = ModDamageSources.ghost(target.getWorld());
		FORWARDING.set(true);
		try {
			ItemStack weapon = weaponOf(source, attacker);
			float spiritBase = spiritDamageOf(weapon, attacker);
			if (spiritBase <= 0.0F) {
				// 没有灵异加成的武器：至少按这一下的物理数值当灵异伤害
				spiritBase = amount;
			}
			float healthBefore = target.getHealth();
			float spiritBefore = spiritOf(target);
			float settled = 0.0F;
			if (target.isAlive()) {
				settled = PlayerEvents.handleSpiritDamage(target, spiritBase, spiritBase, safe);
			}
			float spiritAfter = spiritOf(target);
			float healthAfter = target.getHealth();

			diag("传导·灵异攻击：攻击者={} 武器={} 物理值={} 面板灵异={} 结算灵异={} 本尊灵异值 {} -> {} 血量 {} -> {}",
					attacker.getName().getString(), itemId(weapon), round(amount), round(spiritBase),
					round(settled), round(spiritBefore), round(spiritAfter),
					round(healthBefore), round(healthAfter));

			target.sendMessage(Text.translatable(MSG + ".hit"), true);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[EON][echo] 传导伤害时抛出异常", t);
		} finally {
			FORWARDING.set(false);
		}
	}

	/** 本尊当前的灵异值（本体面板 currentSpirit）。 */
	private static float spiritOf(PlayerEntity player) {
		return number(PlayerEvents.getSpiritAttributes(player), "currentSpirit", 0.0F);
	}

	/** 攻击者：只认玩家本身或玩家投出的长枪；其它实体一律返回 null。 */
	private static PlayerEntity attackerOf(DamageSource source) {
		if (source.getAttacker() instanceof PlayerEntity player) {
			return player;
		}
		// 有些模组只把玩家塞进 source/直接来源，不设 attacker
		if (source.getSource() instanceof PlayerEntity player) {
			return player;
		}
		if (source.getSource() instanceof FissuredSpearEntity spear
				&& spear.getOwner() instanceof PlayerEntity player) {
			return player;
		}
		if (source.getAttacker() instanceof FissuredSpearEntity spear
				&& spear.getOwner() instanceof PlayerEntity player) {
			return player;
		}
		return null;
	}

	private static String itemId(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "空手";
		}
		return Registries.ITEM.getId(stack.getItem()).toString();
	}

	private static String nameOf(Object value) {
		return value == null ? "null" : value.getClass().getSimpleName();
	}

	private static float round(float value) {
		return Math.round(value * 10.0F) / 10.0F;
	}

	/** 找出这次伤害对应的四把武器之一；投掷物必须是这个玩家自己扔的。 */
	private static ItemStack weaponOf(DamageSource source, PlayerEntity attacker) {
		if (source.getSource() instanceof FissuredSpearEntity spear
				&& spear.getOwner() == attacker
				&& isFourWeapon(spear.getOriginalStack())) {
			return spear.getOriginalStack();
		}
		if (attacker != null) {
			if (isFourWeapon(attacker.getMainHandStack())) {
				return attacker.getMainHandStack();
			}
			if (isFourWeapon(attacker.getOffHandStack())) {
				return attacker.getOffHandStack();
			}
		}
		return ItemStack.EMPTY;
	}

	/**
	 * 复刻本体的灵异伤害公式：玩家面板灵异伤害 × 临时倍率 + 临时加值，
	 * 再叠加武器自带的灵异伤害加成/倍率。实际扣血/扣灵异由
	 * {@link PlayerEvents#handleSpiritDamage} 按本尊的灵异抗性结算。
	 */
	private static float spiritDamageOf(ItemStack stack, PlayerEntity attacker) {
		if (stack == null || stack.isEmpty() || attacker == null
				|| !(stack.getItem() instanceof SpiritWeapon weapon)) {
			return 0.0F;
		}
		NbtCompound attrs = PlayerEvents.getSpiritAttributes(attacker);
		float panel = number(attrs, "spiritDamage", 0.0F);
		float temp = number(attrs, "tempSpiritDamage", 0.0F);
		float multiplier = number(attrs, "tempSpiritDamageMultiplier", 1.0F);
		float total = panel * multiplier + temp;
		float bonus = weapon.getSpiritDamageBonus();
		if (total <= 0.0F) {
			return bonus;
		}
		return bonus + total * weapon.getSpiritDamageMultiplier();
	}

	private static float number(NbtCompound nbt, String key, float def) {
		if (nbt == null || !nbt.contains(key)) {
			return def;
		}
		byte type = nbt.getType(key);
		if (type == NbtElement.INT_TYPE) {
			return nbt.getInt(key);
		}
		if (type == NbtElement.LONG_TYPE) {
			return nbt.getLong(key);
		}
		if (type == NbtElement.DOUBLE_TYPE) {
			return (float) nbt.getDouble(key);
		}
		return nbt.getFloat(key);
	}

	private static boolean isFourWeapon(DamageSource source, PlayerEntity attacker) {
		if (source.getSource() instanceof FissuredSpearEntity spear) {
			// 必须是这个玩家自己投出的长枪，别人的/怪物扔的不算
			return spear.getOwner() == attacker && isFourWeapon(spear.getOriginalStack());
		}
		return attacker != null
				&& (isFourWeapon(attacker.getMainHandStack()) || isFourWeapon(attacker.getOffHandStack()));
	}

	private static boolean isFourWeapon(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return false;
		}
		Identifier id = Registries.ITEM.getId(stack.getItem());
		return "smfs".equals(id.getNamespace()) && WEAPONS.contains(id.getPath());
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	private static List<JsonObject> allEchoRecords() {
		List<JsonObject> result = new ArrayList<>();
		for (List<JsonObject> list : SoulBellState.summonsView().values()) {
			for (JsonObject record : list) {
				if ("echo".equals(kindOf(record))) {
					result.add(record);
				}
			}
		}
		return result;
	}

	private static JsonObject findRecord(UUID echoId) {
		if (echoId == null) {
			return null;
		}
		for (JsonObject record : allEchoRecords()) {
			if (echoId.toString().equals(str(record, "uuid"))) {
				return record;
			}
		}
		return null;
	}

	private static JsonObject enteredRecord(ServerPlayerEntity player) {
		if (player == null) {
			return null;
		}
		String id = player.getUuid().toString();
		for (JsonObject record : allEchoRecords()) {
			if (id.equals(str(record, "target"))
					&& (bool(record, "entered") || bool(record, "pendingReturn"))) {
				return record;
			}
		}
		return null;
	}

	private static boolean isTarget(JsonObject record, ServerPlayerEntity player) {
		return player != null && player.getUuid().toString().equals(str(record, "target"));
	}

	private static ServerPlayerEntity targetPlayer(MinecraftServer server, JsonObject record) {
		if (server == null) {
			return null;
		}
		try {
			return server.getPlayerManager().getPlayer(UUID.fromString(str(record, "target")));
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static ServerWorld worldOf(MinecraftServer server, String id) {
		if (server == null || id == null) {
			return null;
		}
		for (ServerWorld world : server.getWorlds()) {
			if (world.getRegistryKey().getValue().toString().equals(id)) {
				return world;
			}
		}
		return null;
	}

	private static String kindOf(JsonObject record) {
		return record != null && record.has("kind") ? record.get("kind").getAsString() : "";
	}

	private static UUID uuidOf(JsonObject record) {
		try {
			return record != null && record.has("uuid")
					? UUID.fromString(record.get("uuid").getAsString())
					: null;
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static String str(JsonObject record, String key) {
		try {
			return record != null && record.has(key) ? record.get(key).getAsString() : "";
		} catch (Throwable ignored) {
			return "";
		}
	}

	private static boolean bool(JsonObject record, String key) {
		try {
			return record != null && record.has(key) && record.get(key).getAsBoolean();
		} catch (Throwable ignored) {
			return false;
		}
	}

	private static long longOf(JsonObject record, String key) {
		try {
			return record != null && record.has(key) ? record.get(key).getAsLong() : 0L;
		} catch (Throwable ignored) {
			return 0L;
		}
	}

	private static double doubleOf(JsonObject record, String key) {
		try {
			return record != null && record.has(key) ? record.get(key).getAsDouble() : 0.0D;
		} catch (Throwable ignored) {
			return 0.0D;
		}
	}
}
