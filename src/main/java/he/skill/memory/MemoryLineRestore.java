package he.skill.memory;

import com.xie.smfs.api.TameableItemAPI;
import he.ExistenceOrNothingness;
import he.anomaly.ExistenceAnomaly;
import he.registry.ModItems;
import he.skill.GuimuRevival;
import he.skill.GuimuSkillController;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.List;
import java.util.UUID;

/**
 * 鬼母记忆线（N · 记忆重启）的选线复活结算。
 *
 * <p>选线界面回传的 {@code index} 就是 {@link MemoryLineState#linesOf(UUID)} 的下标
 * （0 起，建立时间从新到旧），与 {@code MemoryLineListS2CPacket} 发出的顺序完全一致：
 * 不另外排序、不按宿主去重后重新编号；同宿主多条线各占一个下标，选哪条都消耗该宿主全部线。
 *
 * <h2>结算顺序</h2>
 * <ol>
 *   <li>前置校验（pending / 下标 / 维度 / 安全落点，全部只读，失败不改状态）；</li>
 *   <li>先 {@code markPending(false)} 再恢复，避免恢复过程中的死亡被二次拦截；</li>
 *   <li>传送（记录点被占时向上最多找 8 格安全点）→ 生命 / 饥饿 / 饱和度 / 经验 / 状态效果；</li>
 *   <li>清火 / 清摔落 / 清动量；</li>
 *   <li>身份兜底（鬼母槽 + 存在异类标记），必须在 {@link GuimuRevival#addRevive} +100 复苏之前，
 *       否则鬼母槽缺失时复苏写不进去；</li>
 *   <li>{@link MemoryLineState#consumeHost} 消耗该宿主所有线 → {@link GuimuRevival#addRevive} +100；</li>
 *   <li>幂等再清一次 pending，服务端关屏包关掉客户端选线界面。</li>
 * </ol>
 *
 * <p><b>背包不动、不掉落、不替换</b>：本类不碰 {@code player.getInventory()}。
 *
 * @author 长河
 * @license MIT
 */
public final class MemoryLineRestore {

	/** 复活后至少保留 1 血，避免记录值异常为 0。 */
	private static final float MIN_HEALTH = 1.0F;
	/** 原版饥饿值上限。 */
	private static final int MAX_FOOD_LEVEL = 20;
	/** 原版饱和度上限。 */
	private static final float MAX_SATURATION = 20.0F;
	/** 本体鬼槽数量上限（与 {@link GuimuSkillController#ghostSlot} 的扫描范围一致）。 */
	private static final int GHOST_SLOT_COUNT = 10;
	/** 记录坐标被方块占据时，向上寻找安全落点的最大格数（契约 §三 B）。 */
	private static final int SAFE_SEARCH_UP = 8;

	private MemoryLineRestore() {
	}

	/**
	 * 选第 {@code index} 条记忆线复活。
	 *
	 * @param player 待复活玩家
	 * @param index  {@link MemoryLineState#linesOf(UUID)} 的下标（与列表包顺序一致）
	 * @return {@code true} 表示复活结算已完成；{@code false} 表示前置校验失败或结算异常
	 */
	public static boolean restore(ServerPlayerEntity player, int index) {
		if (player == null) {
			return false;
		}
		UUID id = player.getUuid();
		boolean consumed = false;
		try {
			// 1. 前置校验（只读，不改状态）：必须处于待复活选线态
			if (!MemoryLineState.isPending(id)) {
				ExistenceOrNothingness.LOGGER.warn("[{}] {} 收到记忆线复活但不在待复活状态，忽略 index={}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), index);
				return false;
			}
			List<MemoryLineState.Line> lines = MemoryLineState.linesOf(id);
			if (index < 0 || index >= lines.size()) {
				// 列表已在别处变过（宿主死亡 / 消失断了线）：不再弹「序号失效」让玩家白点一下，
				// 直接按最新线表重推一份列表，客户端界面原位刷新后重新选
				ExistenceOrNothingness.LOGGER.warn("[{}] {} 记忆线下标越界 index={} size={}，改推最新列表",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), index, lines.size());
				MemoryLineEvents.notifyLinesChanged(id);
				return false;
			}
			MemoryLineState.Line line = lines.get(index);
			MinecraftServer server = player.getServer();
			ServerWorld world = resolveWorld(server, line.dimension());
			if (world == null) {
				notify(player, "§c记忆线所在维度尚未加载，无法复活");
				ExistenceOrNothingness.LOGGER.warn("[{}] {} 记忆线维度无法解析：{}",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(), line.dimension());
				return false;
			}
			Vec3d safe = findSafePosition(world, player, line);
			if (safe == null) {
				notify(player, "§c记忆线坐标被方块占据且上方无安全落点，请选择其它记忆线");
				ExistenceOrNothingness.LOGGER.warn("[{}] {} 记忆线坐标 {}/{}/{}/{} 向上 {} 格无安全落点",
						ExistenceOrNothingness.MOD_ID, player.getName().getString(),
						line.dimension(), line.x(), line.y(), line.z(), SAFE_SEARCH_UP);
				return false;
			}

			// 2. 先清 pending 再恢复：恢复过程中若再受伤，不能被本系统二次拦截
			MemoryLineState.markPending(id, false);

			// 3. 传送 + 生命 / 饥饿 / 饱和度 / 经验 / 状态效果
			player.teleport(world, safe.x, safe.y, safe.z, player.getYaw(), player.getPitch());
			restoreVitals(player, line);
			restoreEffects(player, line);

			// 4. 清火 / 清摔落 / 清动量（放在传送之后，避免传送残留速度）
			clearMovement(player);

			// 5. 身份兜底：鬼母槽缺失先补，否则下一步 +100 复苏写不进去；异类标记缺失补上
			ensureGuimu(player);
			ensureAnomaly(player);

			// 6. 消耗该宿主的所有线（同宿主多条共用一份记忆，选一条即全部消失）
			int removed = MemoryLineState.consumeHost(id, line.host());
			consumed = true;

			// 7. +100 复苏：记忆线复活专用 addRevive（区别于 N 强行植入的 addRestart +40）；鬼母槽在时才写得进
			GuimuRevival.addRevive(player);

			// 8. 收尾：幂等再清一次 pending，关界面
			MemoryLineState.markPending(id, false);
			closeScreen(player);
			notify(player, "§d记忆重启完成：已回到记忆中的时刻");
			ExistenceOrNothingness.LOGGER.info("[{}] {} 记忆线复活完成：宿主 {}，消耗 {} 条线，落点 {} {} {} {}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(),
					line.hostName(), removed, line.dimension(), safe.x, safe.y, safe.z);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] {} 记忆线复活异常 index={}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), index, t);
			// 线还没消耗就出异常：把 pending 回滚，玩家可在仍开着的界面重试；
			// 已消耗则不回滚，避免把已删除的线状态搞乱。
			if (!consumed) {
				try {
					MemoryLineState.markPending(id, true);
				} catch (Throwable ignored) {
					// 回滚失败只留日志，不再抛
				}
			}
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 维度与安全点
	// ------------------------------------------------------------------

	/**
	 * 按维度 id 解析已加载的服务端世界。
	 *
	 * <p>契约约定线只在持久维度记录，所以正常不会出现临时世界坐标；这里只从服务端
	 * 已加载世界里取。鬼母记忆基地是懒创建的持久维度，取不到时调
	 * {@link GuimuMemoryBase#get} 取 / 建一次。
	 */
	private static ServerWorld resolveWorld(MinecraftServer server, String dimension) {
		if (server == null || dimension == null) {
			return null;
		}
		Identifier id = Identifier.tryParse(dimension);
		if (id == null) {
			return null;
		}
		RegistryKey<World> key = RegistryKey.of(RegistryKeys.WORLD, id);
		ServerWorld world = server.getWorld(key);
		if (world != null) {
			return world;
		}
		if (GuimuMemoryBase.KEY.equals(key)) {
			return GuimuMemoryBase.get(server);
		}
		return null;
	}

	/**
	 * 从记录的脚点起逐格向上找第一个能放下玩家碰撞箱的位置，最多 {@link #SAFE_SEARCH_UP} 格。
	 *
	 * @return 安全落点；全部被占时返回 {@code null}
	 */
	private static Vec3d findSafePosition(ServerWorld world, ServerPlayerEntity player,
										  MemoryLineState.Line line) {
		double x = line.x();
		double y = line.y();
		double z = line.z();
		float width = player.getWidth();
		float height = player.getHeight();
		for (int up = 0; up <= SAFE_SEARCH_UP; up++) {
			double feetY = y + up;
			Box box = new Box(x - width / 2.0D, feetY, z - width / 2.0D,
					x + width / 2.0D, feetY + height, z + width / 2.0D);
			// 两参重载：查方块 + 其它实体碰撞并带世界边界，排除玩家自身（落点本就是给玩家站的）
			if (world.isSpaceEmpty(player, box)) {
				return new Vec3d(x, feetY, z);
			}
		}
		return null;
	}

	// ------------------------------------------------------------------
	// 状态恢复
	// ------------------------------------------------------------------

	/** 恢复生命 / 饥饿 / 饱和度 / 经验等级与总经验。 */
	private static void restoreVitals(ServerPlayerEntity player, MemoryLineState.Line line) {
		// 生命夹在 [1, 当前最大生命]：记录值为 0 或超过现在最大生命时都不会出问题
		float health = MathHelper.clamp(line.health(), MIN_HEALTH, player.getMaxHealth());
		player.setHealth(health);

		// 饥饿：夹到原版上限
		int food = MathHelper.clamp(line.food(), 0, MAX_FOOD_LEVEL);
		player.getHungerManager().setFoodLevel(food);
		// Line 不记录饱和度（契约数据结构无该字段），按恢复后的饥饿值等量补满，
		// 避免复活后立刻开始掉饥饿
		player.getHungerManager().setSaturationLevel(
				MathHelper.clamp((float) food, 0.0F, MAX_SATURATION));

		// 经验：等级与总经验直接写回；进度条由总经验按原版升级公式反推，避免 HUD 进度不一致
		int level = Math.max(0, line.xpLevel());
		int total = Math.max(0, line.xp());
		player.experienceLevel = level;
		player.totalExperience = total;
		player.experienceProgress = experienceProgress(player, level, total);
	}

	/**
	 * 由总经验反推当前等级内进度（0~1）。
	 *
	 * <p>Line 只存等级与总经验、不存进度条；这里复用原版
	 * {@link net.minecraft.entity.player.PlayerEntity#getNextLevelExperience()}
	 * 的升级需求公式逐级累加，不照抄 1.20.1 经验曲线常量，避免版本漂移。
	 */
	private static float experienceProgress(ServerPlayerEntity player, int level, int total) {
		try {
			int base = 0;
			for (int l = 0; l < level; l++) {
				player.experienceLevel = l;
				base += player.getNextLevelExperience();
			}
			player.experienceLevel = level;
			int need = player.getNextLevelExperience();
			if (need <= 0) {
				return 0.0F;
			}
			int within = Math.max(0, total - base);
			return MathHelper.clamp(within / (float) need, 0.0F, 1.0F);
		} catch (Throwable t) {
			// 反推失败不影响等级 / 总经验恢复，进度条留 0
			ExistenceOrNothingness.LOGGER.warn("[{}] 反推经验进度失败",
					ExistenceOrNothingness.MOD_ID, t);
			return 0.0F;
		}
	}

	/**
	 * 按 {@link MemoryLineState.Line#effects()} 的 id 查注册表并叠加恢复。
	 *
	 * <p>查不到的效果跳过并记日志；采用叠加而不是先清空：同效果由原版
	 * {@code addStatusEffect} 按更强 / 更长规则刷新，同时避免
	 * {@code clearStatusEffects} 触发诅咒类效果的 onRemoved 致命副作用。
	 */
	private static void restoreEffects(ServerPlayerEntity player, MemoryLineState.Line line) {
		if (line.effects() == null) {
			return;
		}
		for (MemoryLineState.Effect effect : line.effects()) {
			try {
				Identifier id = Identifier.tryParse(effect.id());
				if (id == null) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线状态效果 id 非法，跳过：{}",
							ExistenceOrNothingness.MOD_ID, effect.id());
					continue;
				}
				StatusEffect type = Registries.STATUS_EFFECT.get(id);
				if (type == null) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线状态效果不存在，跳过：{}",
							ExistenceOrNothingness.MOD_ID, id);
					continue;
				}
				int duration = Math.max(0, effect.duration());
				int amplifier = Math.max(0, effect.amplifier());
				player.addStatusEffect(new StatusEffectInstance(type, duration, amplifier));
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 恢复记忆线状态效果失败：{}",
						ExistenceOrNothingness.MOD_ID, effect.id(), t);
			}
		}
	}

	/** 清火 / 清摔落 / 清动量，并把零速度同步给客户端。 */
	private static void clearMovement(ServerPlayerEntity player) {
		try {
			player.extinguish();
			player.fallDistance = 0.0F;
			player.setVelocity(Vec3d.ZERO);
			player.velocityModified = true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 清火 / 清摔落 / 清动量异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	// ------------------------------------------------------------------
	// 身份兜底
	// ------------------------------------------------------------------

	/**
	 * 鬼母槽缺失时，用 {@link TameableItemAPI} 现成方法把鬼母驾驭物补回空槽。
	 *
	 * <p>只走 API（{@code isGhostSlotOccupied} / {@code setGhostSlotItem} /
	 * {@code getGhostTypeInSlot}），不硬写 NBT；本体对未解锁槽位的写入会静默失败，
	 * 所以写入后必须回读校验类型。找不到可写槽或 API 不可用时，日志明确记
	 * 「兜底失败」并提示玩家，但不回滚已经完成的复活本体（复活仍返回 true）。
	 *
	 * @return {@code true} 表示鬼母在槽（原本就在或补回成功）；{@code false} 表示兜底失败
	 */
	private static boolean ensureGuimu(ServerPlayerEntity player) {
		if (GuimuSkillController.ghostSlot(player) >= 0) {
			return true;
		}
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 兜底失败：TameableItemAPI 未注册，无法补回 {} 的鬼母",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
			notify(player, "§c鬼母身份补回失败：本体接口未就绪，请联系管理员");
			return false;
		}
		ItemStack guimu = new ItemStack(ModItems.GUIMU_GHOST);
		for (int slot = 0; slot < GHOST_SLOT_COUNT; slot++) {
			try {
				if (api.isGhostSlotOccupied(player, slot)) {
					continue;
				}
				api.setGhostSlotItem(player, slot, guimu);
				if (api.isGhostSlotOccupied(player, slot)
						&& ExistenceOrNothingness.GUIMU_GHOST.equals(api.getGhostTypeInSlot(player, slot))) {
					ExistenceOrNothingness.LOGGER.info("[{}] 身份兜底：已把鬼母补回 {} 的 {} 号鬼槽",
							ExistenceOrNothingness.MOD_ID, player.getName().getString(), slot);
					return true;
				}
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 尝试写入 {} 号鬼槽补回鬼母失败",
						ExistenceOrNothingness.MOD_ID, slot, t);
			}
		}
		ExistenceOrNothingness.LOGGER.warn("[{}] 兜底失败：没有可写入的空鬼槽，{} 的鬼母未能补回",
				ExistenceOrNothingness.MOD_ID, player.getName().getString());
		notify(player, "§c鬼母身份补回失败：没有可用鬼槽，请联系管理员");
		return false;
	}

	/** 存在异类标记缺失时，调 {@link ExistenceAnomaly#markPlaceholder} 补上并回读确认。 */
	private static void ensureAnomaly(ServerPlayerEntity player) {
		if (MemoryAccess.isExistenceAnomaly(player)) {
			return;
		}
		try {
			ExistenceAnomaly.markPlaceholder(player);
			if (MemoryAccess.isExistenceAnomaly(player)) {
				ExistenceOrNothingness.LOGGER.info("[{}] 身份兜底：已补回 {} 的存在异类标记",
						ExistenceOrNothingness.MOD_ID, player.getName().getString());
			} else {
				ExistenceOrNothingness.LOGGER.warn("[{}] 兜底失败：markPlaceholder 后 {} 仍不是存在异类",
						ExistenceOrNothingness.MOD_ID, player.getName().getString());
				notify(player, "§c存在异类身份补回失败，请联系管理员");
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 兜底失败：补回存在异类标记异常",
					ExistenceOrNothingness.MOD_ID, t);
			notify(player, "§c存在异类身份补回失败，请联系管理员");
		}
	}

	// ------------------------------------------------------------------
	// 收尾
	// ------------------------------------------------------------------

	/**
	 * 关闭客户端选线界面。
	 *
	 * <p>服务端 {@code closeHandledScreen()} 会发 {@code CloseScreenS2CPacket}，
	 * 1.20.1 客户端收到后无条件 {@code setScreen(null)}，普通 Screen（记忆线选线界面）
	 * 也能关掉，不依赖容器界面。
	 */
	private static void closeScreen(ServerPlayerEntity player) {
		try {
			player.closeHandledScreen();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 关闭记忆线界面异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 动作栏中文提示（不泄露类名 / 内部实现）。 */
	private static void notify(ServerPlayerEntity player, String message) {
		try {
			player.sendMessage(Text.literal(message), true);
		} catch (Throwable ignored) {
			// 提示失败不影响复活主流程
		}
	}
}
