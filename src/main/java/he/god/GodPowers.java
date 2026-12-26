package he.god;

import com.xie.smfs.api.GhostSpawnAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.manager.AdvancementManager;
import com.xie.smfs.damage.ModDamageSources;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;

/**
 * 虚无神的「手」：∞ 攻击、抹除、丢失自我。
 *
 * <p>∞ 不写进属性，只在结算处判定：打谁谁死、挨打不扣血。
 * 抹除走「个体消失 + 类型进封锁清单」，生成口再拦一道。
 *
 * @author 长河
 * @license MIT
 */
public final class GodPowers {

	/** 丢失自我：接触即抹除的窗口（tick）。 */
	private static final int LOST_SELF_TICKS = 100;
	private static long lostSelfUntil;

	/** 神域没开时的代打兜底索敌半径（格）。 */
	private static final double AUTO_FIGHT_RANGE = 6.0;
	/**
	 * 无我抹除的灵异伤害：等效 ∞。
	 *
	 * <p>本体的 {@code calculateSpiritDamage} 里是 {@code damage * damage / (damage + 抗性)}，
	 * 直接填 {@link Float#MAX_VALUE} 会平方溢出成 Infinity/NaN，把灵异值写成 NaN。
	 * 1e18 对任何血量 / 灵异值都是必死，实战等价于 ∞。
	 */
	private static final float INFINITE_SPIRIT_DAMAGE = 1.0e18f;
	private static int autoTicks;

	private GodPowers() {
	}

	public static void init() {
		// 神性触碰：打中即抹除 —— 不看伤害，只看有没有命中。
		// 生物进类型黑名单（生成口一起拦），玩家进 UUID 名单（永 ban）。
		AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.isClient() || !isGod(player)) {
				return ActionResult.PASS;
			}
			hit(entity, player);
			return ActionResult.SUCCESS;
		});
		// 丢失自我期间，右键也能抹
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (world.isClient() || !isGod(player) || !isLostSelf()) {
				return ActionResult.PASS;
			}
			hit(entity, player);
			return ActionResult.SUCCESS;
		});
		// 方块：只有「无位」开着时才能抹
		AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
			if (world.isClient() || !isGod(player) || !GodStore.toggleOn(3)) {
				return ActionResult.PASS;
			}
			eraseBlock((ServerWorld) world, pos, player);
			return ActionResult.SUCCESS;
		});
		// 被抹掉的方块类型不能再放
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (world.isClient()) {
				return ActionResult.PASS;
			}
			ItemStack stack = player.getStackInHand(hand);
			if (!(stack.getItem() instanceof BlockItem blockItem)) {
				return ActionResult.PASS;
			}
			String id = Registries.BLOCK.getId(blockItem.getBlock()).toString();
			if (GodStore.erasedBlocks().contains(id)) {
				player.sendMessage(Text.literal("这个方块已经不存在了。")
						.formatted(Formatting.GRAY), true);
				return ActionResult.FAIL;
			}
			return ActionResult.PASS;
		});
		// ∞ 生命：神的受伤直接取消
		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
			if (entity instanceof ServerPlayerEntity player && isGod(player)) {
				return false;
			}
			return true;
		});
	}

	public static boolean isGod(PlayerEntity player) {
		return player instanceof ServerPlayerEntity serverPlayer
				&& GodStore.isGod(serverPlayer.getUuid());
	}

	/** 丢失自我窗口。 */
	public static void startLostSelf(ServerPlayerEntity player) {
		lostSelfUntil = System.currentTimeMillis() + LOST_SELF_TICKS * 50L;
		player.getWorld().playSound(null, player.getBlockPos(), SoundEvents.ENTITY_WARDEN_SONIC_BOOM,
				SoundCategory.PLAYERS, 1.2f, 0.5f);
		player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.lost_self")
				.formatted(Formatting.DARK_PURPLE), true);
	}

	public static boolean isLostSelf() {
		return lostSelfUntil > 0 && System.currentTimeMillis() < lostSelfUntil;
	}

	public static void tick(net.minecraft.server.MinecraftServer server) {
		if (lostSelfUntil > 0 && System.currentTimeMillis() >= lostSelfUntil) {
			lostSelfUntil = 0;
		}
		// 神格飞行：每 tick 补一次（换维度 / 重生 / 切模式都可能被本体清掉）
		ServerPlayerEntity god = GodRoute.godPlayer(server);
		if (god != null) {
			GodFlight.tick(god);
		}
		tickAutoFight(server);
	}

	// ------------------------------------------------------------------
	// 代打（X 开关）
	// ------------------------------------------------------------------

	/**
	 * 代打开关：只在神谕面板的「无我」卡上点，不再绑独立键。
	 *
	 * <p>代打开关就是五无里的最后一条「无我」—— 面板上的那张卡
	 * 是唯一入口，不存在第二套状态。
	 */
	public static void toggleAutoFight(ServerPlayerEntity player) {
		boolean on = GodStore.toggle(4);
		if (player != null) {
			player.sendMessage(Text.literal(on
							? "代打模式：开（在神谕面板里关）"
							: "代打模式：关")
					.formatted(on ? Formatting.GOLD : Formatting.GRAY), true);
			player.getWorld().playSound(null, player.getBlockPos(),
					on ? SoundEvents.BLOCK_BEACON_ACTIVATE : SoundEvents.BLOCK_BEACON_DEACTIVATE,
					SoundCategory.PLAYERS, 0.7f, on ? 1.4f : 0.8f);
			GodNet.syncAll(player.getServer());
		}
	}

	/**
	 * 代打：每 0.5 秒自己找最近的活物打一下。
	 *
	 * <p>走的是和玩家攻击同一条 {@link #hit} —— 打中即抹除，不额外算伤害。
	 * 索敌半径跟神域半径走：神域越大，代打够得越远。
	 * 玩家也会被代打：只吃 ∞ 点灵异伤害，不抹除、不永 ban；
	 * 其它活物走抹除。自己驾驭的鬼不打。
	 */
	private static void tickAutoFight(net.minecraft.server.MinecraftServer server) {
		if (!GodStore.toggleOn(4) || server == null) {
			return;
		}
		if (++autoTicks % Math.max(1, GodStore.autoFightInterval()) != 0) {
			return;
		}
		ServerPlayerEntity god = GodRoute.godPlayer(server);
		if (god == null || !god.isAlive()) {
			return;
		}
		net.minecraft.util.math.Box box = god.getBoundingBox().expand(attackRange());
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (LivingEntity candidate : god.getWorld().getEntitiesByClass(LivingEntity.class, box,
				e -> e != god && e.isAlive()
						&& !he.entity.EchoEntity.isMemoryReplay(e)
						&& !he.compat.YangJianGuard.isProtected(e)
						&& (!(e instanceof GhostEntity) || !isGodsTamedGhost(god, e)))) {
			double distance = candidate.squaredDistanceTo(god);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = candidate;
			}
		}
		if (best == null) {
			return;
		}
		if (best instanceof ServerPlayerEntity target) {
			// 代打对玩家：∞ 点灵异伤害，不抹除、不永 ban
			applyInfiniteSpiritDamage(target, god);
			if (god.getWorld() instanceof ServerWorld world) {
				he.skill.AttackFX.play(world, target);
			}
		} else {
			hit(best, god);
		}
	}

	/** 代打索敌半径 = 神域半径（神域没开时退回 6 格）。 */
	private static double attackRange() {
		int radius = he.god.domain.DomainState.radius();
		return Math.max(AUTO_FIGHT_RANGE, radius);
	}

	/** 自己驾驭的鬼不打（不然代打第一下就把自己的鬼抹了）。 */
	private static boolean isGodsTamedGhost(ServerPlayerEntity god, LivingEntity entity) {
		if (!(entity instanceof GhostEntity)) {
			return false;
		}
		try {
			var api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(god,
					Registries.ENTITY_TYPE.getId(entity.getType()).getPath());
		} catch (Throwable t) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 抹除
	// ------------------------------------------------------------------

	/**
	 * 打中即抹除：不看伤害，只看有没有命中。
	 *
	 * <p>1.20.71：<b>不再用「有主」拦截抹除</b>（用户口径：「我说我要抹就是要抹」）——
	 * 有主之鬼（包括别的玩家驾驭的鬼）照样先吃 ∞ 灵异伤害再走 {@link #erase}；
	 * 抹除时把驾驭这只鬼的玩家的驾驭槽 / 主鬼槽一起清掉（{@link #releaseTamingOfErasedType}），
	 * 类型进封锁名单，不留「鬼被抹了但驾驭还在」的脏数据。
	 */
	public static void hit(Entity entity, PlayerEntity source) {
		if (entity == null || entity == source) {
			return;
		}
		// 记忆回放体不能被神格「打中即抹除」：否则 erase 会把 EchoEntity 类型整体封进封锁清单
		if (he.entity.EchoEntity.isMemoryReplay(entity)) {
			return;
		}
		// 先结算 ∞ 点灵异伤害，再走抹除：玩家 / 厉鬼 / 普通生物都吃这一下。
		// 以前非玩家直接 erase，只看到尸体消失、看不到灵异伤害，等于「无我打不出灵异伤害」。
		if (entity instanceof LivingEntity living && !he.compat.YangJianGuard.isProtected(living)) {
			applyInfiniteSpiritDamage(living, source);
			if (living.getWorld() instanceof ServerWorld world) {
				he.skill.AttackFX.play(world, living);
			}
		}
		if (entity instanceof ServerPlayerEntity target) {
			erasePlayer(target, source);
			return;
		}
		erase(entity, source);
	}

	/**
	 * 无我抹除的灵异伤害结算：∞ 点。
	 *
	 * <p>玩家走本体 {@code handleSpiritDamage}；厉鬼走 {@code handleSkillSpiritDamage}
	 * 扣灵异强度；普通生物走 {@code damage}。三条路都先打完再抹除，
	 * 保证「无我」不是只让实体消失、而是真的先吃了一发 ∞ 灵异伤害。
	 */
	private static float applyInfiniteSpiritDamage(LivingEntity target, PlayerEntity source) {
		if (target == null || !target.isAlive()) {
			return 0f;
		}
		DamageSource damageSource = ModDamageSources.ghost(target.getWorld());
		try {
			if (target instanceof ServerPlayerEntity player) {
				float dealt = PlayerEvents.handleSpiritDamage(player,
						INFINITE_SPIRIT_DAMAGE, INFINITE_SPIRIT_DAMAGE, damageSource);
				// 鬼衣 / 临时免疫可能把 handleSpiritDamage 挡成 0；补一刀确保 ∞ 生效。
				if (player.isAlive()) {
					player.damage(damageSource, INFINITE_SPIRIT_DAMAGE);
				}
				return dealt;
			}
			if (target instanceof GhostEntity ghost) {
				int before = ghost.getSpiritualStrength();
				if (source instanceof ServerPlayerEntity serverSource) {
					ghost.handleSkillSpiritDamage(serverSource, INFINITE_SPIRIT_DAMAGE);
				}
				return Math.max(0, before - ghost.getSpiritualStrength());
			}
			float before = target.getHealth();
			target.damage(damageSource, INFINITE_SPIRIT_DAMAGE);
			return Math.max(0f, before - target.getHealth());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无我抹除的灵异伤害结算失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
			return 0f;
		}
	}

	/** 本体驾驭槽数量（smfs 0..9）。 */
	private static final int GHOST_SLOT_COUNT = 10;

	/**
	 * 1.20.71：神明抹掉「有主之鬼」时，顺手清掉驾驭这只鬼的玩家的驾驭关联。
	 *
	 * <p>本体的驾驭以<b>类型</b>为粒度登记（{@code TameableItemAPI.hasTamedGhost / getGhostTypeInSlot}），
	 * 被抹鬼的类型一旦被任何在线玩家驾驭：
	 * <ol>
	 *   <li>把这些玩家鬼槽（0..9）里所有该类型的槽 {@code clearGhostSlot} 清空；</li>
	 *   <li>若清掉的槽正是主鬼槽（{@code MainGhostManager.getMainGhostSlot}），
	 *       {@code MainGhostManager.switchToNextMainGhost} 把主鬼切到下一个还有鬼的槽（没有就留在原槽=空）；</li>
	 *   <li>{@code PlayerEvents.recalculateAllSpiritAttributesFromSlots} 按剩余鬼槽重算灵异属性；</li>
	 *   <li>给鬼主人一条提示（{@code god.ghost_erased_owner}），并打完整日志。</li>
	 * </ol>
	 * 本模组各技能链（鬼母 / 无闻 / 无视 / 五行 / 无我 / 鬼相 …）都是每 tick 用 {@code hasTamedGhost} 实时判断，
	 * 类型被清掉后自然失效，不会出现空指针 / 卡死。离线玩家的存档槽位不在这里改（上线后按本体逻辑处理）。
	 *
	 * @return 被清掉驾驭槽的在线玩家数
	 */
	private static int releaseTamingOfErasedType(ServerWorld world, EntityType<?> type, PlayerEntity source) {
		if (world == null || world.getServer() == null || type == null) {
			return 0;
		}
		final var api = ExistenceOrNothingness.tameable();
		if (api == null) {
			return 0;
		}
		final String path = Registries.ENTITY_TYPE.getId(type).getPath();
		final String typeId = Registries.ENTITY_TYPE.getId(type).toString();
		int owners = 0;
		for (ServerPlayerEntity owner : world.getServer().getPlayerManager().getPlayerList()) {
			try {
				if (!api.hasTamedGhost(owner, path)) {
					continue;
				}
				int mainSlot = -1;
				try {
					mainSlot = com.xie.smfs.manager.MainGhostManager.getMainGhostSlot(owner);
				} catch (Throwable ignored) {
					// 本体版本差异：拿不到主鬼槽就不动主鬼
				}
				int cleared = 0;
				boolean clearedMain = false;
				for (int slot = 0; slot < GHOST_SLOT_COUNT; slot++) {
					String t;
					try {
						t = api.getGhostTypeInSlot(owner, slot);
					} catch (Throwable th) {
						continue;
					}
					if (t == null || !t.equals(path)) {
						continue;
					}
					try {
						api.clearGhostSlot(owner, slot);
						cleared++;
						if (slot == mainSlot) {
							clearedMain = true;
						}
					} catch (Throwable th) {
						ExistenceOrNothingness.LOGGER.warn(
								"[{}] 抹除：清玩家 {} 的鬼槽 {}（type={}）失败：{}",
								ExistenceOrNothingness.MOD_ID, owner.getName().getString(), slot, typeId, th.toString());
					}
				}
				if (cleared <= 0) {
					// 驾驭登记在，但槽里读不到同类型物品（本体版本差异 / 数据异常）—— 仍按已清论处提示 + 告警
					ExistenceOrNothingness.LOGGER.warn(
							"[{}] 抹除：玩家 {} 登记驾驭 type={} 但 10 个槽里都没读到该类型，无法清槽",
							ExistenceOrNothingness.MOD_ID, owner.getName().getString(), typeId);
					continue;
				}
				if (clearedMain) {
					try {
						com.xie.smfs.manager.MainGhostManager.switchToNextMainGhost(owner);
					} catch (Throwable t) {
						// 主鬼槽切了个空槽也不影响：hasMainGhost 会返回 false
					}
				}
				try {
					PlayerEvents.recalculateAllSpiritAttributesFromSlots(owner);
				} catch (Throwable ignored) {
					// 本体版本差异
				}
				owners++;
				owner.sendMessage(Text.translatable("msg.existence_or_nothingness.god.ghost_erased_owner",
						Text.literal(typeId)).formatted(Formatting.DARK_PURPLE), false);
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 神明抹除有主之鬼 type={} owner={} 已清驾驭槽 {} 个（主鬼槽被清={}）",
						ExistenceOrNothingness.MOD_ID, typeId, owner.getName().getString(), cleared, clearedMain);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 抹除：清理玩家 {} 的驾驭关联失败 type={}：{}",
						ExistenceOrNothingness.MOD_ID, owner.getName().getString(), typeId, t.toString());
			}
		}
		return owners;
	}

	/** 抹掉一个实体：玩家永ban，其它类型进封锁清单。 */
	public static void erase(Entity entity, PlayerEntity source) {
		if (!(entity.getWorld() instanceof ServerWorld world)) {
			return;
		}
		// 汇聚兜底：任何调用方都不得抹除记忆回放体（避免类型封锁 + setHealth(0) + discard）
		if (he.entity.EchoEntity.isMemoryReplay(entity)) {
			return;
		}
		// 杨戬豁免：不能被神格抹除写进类型封锁、setHealth(0) 或 discard。
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return;
		}
		if (entity instanceof ServerPlayerEntity target) {
			erasePlayer(target, source);
			return;
		}
		String type = Registries.ENTITY_TYPE.getId(entity.getType()).toString();
		GodStore.eraseType(type);
		// 厉鬼还要接进主包的封锁：封锁界面里看得到，封满了照样能解「终结灵异时代」
		lockInBase(world, entity.getType(), source);
		// 1.20.71：有主之鬼照样抹 —— 抹除时把主人的驾驭槽 / 主鬼槽一起清掉，
		// 不留「鬼被抹了但驾驭还在」的脏数据（清不到 / 没主人时返回 0）
		int releasedOwners = releaseTamingOfErasedType(world, entity.getType(), source);
		if (releasedOwners > 0) {
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 神明抹除有主之鬼 type={} owners={} 已封锁（GodStore + lockGhostType）并已清驾驭",
					ExistenceOrNothingness.MOD_ID, type, releasedOwners);
			if (source instanceof ServerPlayerEntity god) {
				god.sendMessage(Text.translatable("msg.existence_or_nothingness.god.erase_tamed_done",
						Text.literal(type), releasedOwners).formatted(Formatting.DARK_PURPLE), false);
			}
		}
		dissolve(world, entity);
		if (entity instanceof LivingEntity living) {
			living.setHealth(0);
		}
		entity.discard();
		world.playSound(null, entity.getBlockPos(), SoundEvents.BLOCK_BEACON_DEACTIVATE,
				SoundCategory.PLAYERS, 1.0f, 0.6f);
		pushList(source);
	}

	/**
	 * 把被抹掉的厉鬼接进主包的封锁体系。
	 *
	 * <p>{@code GhostSpawnAPI.lockGhostType} 让它出现在主包的封锁名单里；
	 * {@code AdvancementManager.onGhostTypeLocked} 是主包判断「所有鬼都封完了没有」的入口 ——
	 * 只有走这一句，玩家才能在封完以后正常解锁「终结灵异时代」。
	 */
	private static void lockInBase(ServerWorld world, EntityType<?> type, PlayerEntity source) {
		try {
			if (!AdvancementManager.isGhostEntityType(type)) {
				return;
			}
			GhostSpawnAPI.lockGhostType(world, type);
			if (source instanceof ServerPlayerEntity god) {
				AdvancementManager.onGhostTypeLocked(god, type);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 抹除厉鬼时接主包封锁失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 名单变了就把新名单推给神（面板正开着的话会立刻刷新）。 */
	private static void pushList(PlayerEntity source) {
		if (source instanceof ServerPlayerEntity god) {
			GodNet.sendErased(god);
		}
	}

	/** 抹掉一个玩家：记进名单，当场踢下线，之后永ban。 */
	public static void erasePlayer(ServerPlayerEntity target, PlayerEntity source) {
		GodStore.erasePlayer(target.getUuid());
		GodStore.save();
		ServerWorld world = (ServerWorld) target.getWorld();
		dissolve(world, target);
		world.playSound(null, target.getBlockPos(), SoundEvents.ENTITY_ENDERMAN_TELEPORT,
				SoundCategory.PLAYERS, 1.2f, 0.4f);
		target.networkHandler.disconnect(Text.translatable(
				"msg.existence_or_nothingness.god.erased"));
		if (source != null) {
			source.sendMessage(Text.translatable(
					"msg.existence_or_nothingness.god.erase_done", target.getName().getString())
					.formatted(Formatting.DARK_PURPLE), false);
		}
		pushList(source);
	}

	/** 抹掉一个方块：这一格 + 类型黑名单 + 附近区块里的同类方块（排队清理）。 */
	public static void eraseBlock(ServerWorld world, BlockPos pos, PlayerEntity source) {
		Block block = world.getBlockState(pos).getBlock();
		if (world.getBlockState(pos).isAir()) {
			return;
		}
		String id = Registries.BLOCK.getId(block).toString();
		GodStore.eraseBlock(id);
		// 之后每个区块加载时登记、tick 末尾限流清理（老存档里已抹的类型不追溯，见 BlockErasure）
		GodStore.markSwept(id);
		int removed = BlockErasure.sweepLoaded(world, pos, block);
		world.spawnParticles(ParticleTypes.SMOKE, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
				12, 0.4, 0.4, 0.4, 0.02);
		if (source != null) {
			source.sendMessage(Text.literal("已抹除方块 " + id + "（本区块清掉 " + removed
							+ " 格，周边区块排队清理中）")
					.formatted(Formatting.GRAY), true);
		}
		pushList(source);
	}

	private static void dissolve(ServerWorld world, Entity entity) {
		world.spawnParticles(ParticleTypes.SQUID_INK,
				entity.getX(), entity.getBodyY(0.5), entity.getZ(), 40, 0.5, 0.8, 0.5, 0.05);
		world.spawnParticles(ParticleTypes.END_ROD,
				entity.getX(), entity.getBodyY(0.5), entity.getZ(), 16, 0.3, 0.6, 0.3, 0.02);
	}

	/** 神自己的日常维护：不饿、不烧、不憋、不摔、不吃负面、能飞。 */
	public static void upkeep(ServerPlayerEntity player) {
		player.getHungerManager().setFoodLevel(20);
		player.getHungerManager().setSaturationLevel(20.0f);
		player.setAir(300);
		player.extinguish();
		// 神格飞行（上线 / 每秒补一次）
		GodFlight.tick(player);
		// 五无归一：失明 / 失聪 / 断念 / 中毒 / 凋零 …… 一律不留
		// （混合了 mixin 的硬拦截，这里只是兜底）
		GodImmunity.purify(player);
		// 无人见：世界看不见你
		if (GodStore.toggleOn(0)) {
			player.addStatusEffect(new StatusEffectInstance(StatusEffects.INVISIBILITY, 40, 0,
					false, false, false));
		}
	}
}

