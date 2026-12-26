package he.skill;

import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.effect.SpiritAttributes;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.MainGhostManager;
import com.xie.smfs.util.GhostUtils;
import he.ExistenceOrNothingness;
import he.api.GuiXiangApi;
import he.network.ModNetworking;
import he.player.GuiXiangCarrier;
import he.skill.memory.MemoryAccess;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 鬼相 · 化相状态机。
 *
 * <h2>这是什么</h2>
 * 鬼相是一只「空脸」：本体白板，化相之后 1:1 变成另一只厉鬼。
 * 它不复制场景里的活鬼，而是查那只鬼对应的<b>驾驭物</b>，
 * 用驾驭物的面板 / 技能 / 鬼域当模板。没有驾驭物，就没有这张相。
 *
 * <h2>一次化相的生命周期</h2>
 * <pre>
 *   J（主手有未驾驭驾驭物 / 目标已满足流程）
 *     -> 60% 面板写进玩家总面板
 *     -> 复制技能 / 鬼域 / 被动 / 副作用
 *     -> 60 秒内不能解除；每秒 +2 复苏
 *     -> 60 秒后 J 瞬发解除；解除清 60%、清复制、清副作用
 * </pre>
 *
 * <p>重登 / 死亡 / 克隆都会清空化相；玩家 NBT 里会留一份
 * {@code eon_guixiang} 记录，上线时按它把 60% 减回去，防止重登白嫖。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangState {

	/** 化相后最短持续时间：60 秒。 */
	public static final int MIN_ACTIVE_TICKS = 20 * 60;

	/** 化相期间每秒涨的复苏值。 */
	public static final int REVIVAL_PER_SECOND = 2;

	/** 复制目标面板的比例。 */
	public static final double COPY_RATIO = 0.6;

	/** 复活后的 3 秒化相封锁（tick）。 */
	public static final int RESPAWN_LOCK_TICKS = 20 * 3;

	private static final Map<UUID, Active> ACTIVE = new HashMap<>();
	private static final Map<UUID, Long> RESPAWN_LOCK_UNTIL = new HashMap<>();

	private GuiXiangState() {
	}

	// ------------------------------------------------------------------
	// 查询
	// ------------------------------------------------------------------

	public static boolean isActive(PlayerEntity player) {
		return player != null && ACTIVE.containsKey(player.getUuid());
	}

	public static Active active(PlayerEntity player) {
		return player == null ? null : ACTIVE.get(player.getUuid());
	}

	public static String activeType(PlayerEntity player) {
		Active active = active(player);
		return active == null ? null : active.type;
	}

	public static int activeLevel(PlayerEntity player) {
		Active active = active(player);
		return active == null ? 0 : active.level;
	}

	public static boolean isUnmasked(PlayerEntity player) {
		Active active = active(player);
		return active != null && active.unmasked;
	}

	/**
	 * 化相期间，目标鬼类型对应的临时等级；不在化相 / 类型不匹配返回 0。
	 *
	 * <p>五个技能控制器的 {@code ghostLevel} 会先问这里：只要化相是这只鬼，
	 * 技能、被动、副作用都按化相等级跑，玩家自己有没有驾驭这只鬼不影响。
	 */
	public static int copiedLevel(PlayerEntity player, String ghostType) {
		Active active = active(player);
		if (active == null || ghostType == null || !ghostType.equals(active.type)) {
			return 0;
		}
		return active.level;
	}

	public static boolean isMainGuiXiang(PlayerEntity player) {
		return ExistenceOrNothingness.GUIXIANG_GHOST.equals(rawMainGhostType(player));
	}

	/**
	 * 真实主鬼类型：绕过所有「临时虚拟主鬼」窗口，只读玩家 NBT。
	 *
	 * <p>鬼相给附属技能包做服务端主鬼虚拟时，{@code PlayerEvents.getGhostTypeInSlot}
	 * 会短时间返回目标鬼。化相状态机自己不能吃这个虚拟值，否则会把「主鬼还是鬼相」
	 * 判成 false，提前收域 / 停复苏。
	 */
	public static String rawMainGhostType(PlayerEntity player) {
		if (player == null) {
			return null;
		}
		try {
			int slot = MainGhostManager.getMainGhostSlot(player);
			return slot < 0 ? null : rawGhostTypeInSlot(player, slot);
		} catch (Throwable t) {
			return null;
		}
	}

	/** 直接读槽位 NBT 的鬼类型，不经过任何虚拟层。 */
	public static String rawGhostTypeInSlot(PlayerEntity player, int slot) {
		if (player == null || slot < 0) {
			return null;
		}
		try {
			NbtCompound slots = PlayerEvents.getGhostSlots(player);
			NbtCompound slotData = slots.getCompound("Slot" + slot);
			if (!slotData.getBoolean("occupied") || !slotData.contains("item")) {
				return null;
			}
			ItemStack stack = ItemStack.fromNbt(slotData.getCompound("item"));
			if (stack.getItem() instanceof BaseGhostEyeItem eye) {
				return eye.getGhostType();
			}
		} catch (Throwable ignored) {
			// NBT 不完整 / 槽位未初始化
		}
		return null;
	}

	/**
	 * 鬼汤：化相时剥下来的永远是鬼相本尊，不是借来的那张脸。
	 *
	 * <p>原版鬼汤会随机挑一个已占鬼槽；化相期间主鬼槽被虚拟成目标鬼，
	 * 照原样剥会剥出错鬼、还多给一份目标驾驭物。这里直接把鬼相槽收掉、
	 * 把鬼相驾驭物（带等级与复苏）还给玩家，化相一并散去。
	 *
	 * @return true 表示已经处理完，鬼汤不用再走原版随机剥鬼
	 */
	public static boolean stripGuiXiangBySoup(ServerPlayerEntity player) {
		if (player == null || !isActive(player)) {
			return false;
		}
		int slot = guiXiangSlot(player);
		if (slot < 0) {
			return false;
		}
		int level = Math.max(1, rawGhostLevelInSlot(player, slot));
		int revival = 0;
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api != null) {
			try {
				revival = api.getGhostSlotRevivalDegree(player, slot);
			} catch (Throwable ignored) {
				revival = 0;
			}
		}
		end(player, true);		try {
			PlayerEvents.clearGhostSlot(player, slot);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼汤清鬼相槽失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
		try {
			com.xie.smfs.manager.GhostDomainManager.disableGhostDomain(player);
		} catch (Throwable ignored) {
			// 没开域
		}
		ItemStack stack = new ItemStack(he.registry.ModItems.GUIXIANG_GHOST);
		NbtCompound nbt = stack.getOrCreateNbt();
		nbt.putInt("StoredLevel", level);
		nbt.putInt("StoredRevivalDegree", revival);
		if (!player.getInventory().insertStack(stack)) {
			player.dropItem(stack, false);
		}
		player.sendMessage(Text.literal("§7鬼汤剥下了鬼相 §8（Lv." + level + "）"), true);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 用鬼汤剥下鬼相（Lv.{}，复苏 {}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), level, revival);
		return true;
	}

	/** 直接读槽位 NBT 的鬼等级，不经过任何虚拟层。 */
	public static int rawGhostLevelInSlot(PlayerEntity player, int slot) {
		if (player == null || slot < 0) {
			return 1;
		}
		try {
			NbtCompound slots = PlayerEvents.getGhostSlots(player);
			NbtCompound slotData = slots.getCompound("Slot" + slot);
			return slotData.contains("level") ? slotData.getInt("level") : 1;
		} catch (Throwable ignored) {
			return 1;
		}
	}

	/**
	 * 鬼相本体等级：主鬼槽 / 碎片里那只鬼相的等级。
	 */
	public static int guiXiangLevel(PlayerEntity player) {
		GhostAPI api = ExistenceOrNothingness.ghost();
		if (api == null || player == null) {
			return 0;
		}
		try {
			return api.getGhostTypeLevel(player, ExistenceOrNothingness.GUIXIANG_GHOST);
		} catch (Throwable t) {
			return 0;
		}
	}

	public static int guiXiangSlot(PlayerEntity player) {
		if (player == null) {
			return -1;
		}
		for (int slot = 0; slot < 10; slot++) {
			if (ExistenceOrNothingness.GUIXIANG_GHOST.equals(rawGhostTypeInSlot(player, slot))) {
				return slot;
			}
		}
		return -1;
	}

	/** 当前鬼相槽的复苏值。 */
	public static int revival(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		int slot = guiXiangSlot(player);
		if (api == null || slot < 0) {
			return 0;
		}
		try {
			return api.getGhostSlotRevivalDegree(player, slot);
		} catch (Throwable t) {
			return 0;
		}
	}

	/** 化相还剩多少 tick 才能解除；没化相返回 0。 */
	public static int remainingTicks(PlayerEntity player) {
		Active active = active(player);
		if (active == null || player == null) {
			return 0;
		}
		long elapsed = now(player) - active.startTick;
		return (int) Math.max(0, MIN_ACTIVE_TICKS - elapsed);
	}

	/** 服务端全局 tick；跨维度也不会让 60 秒倒计时跳变。 */
	private static long now(PlayerEntity player) {
		return player.getServer() == null ? player.getWorld().getTime() : player.getServer().getTicks();
	}

	// ------------------------------------------------------------------
	// 开始 / 结束
	// ------------------------------------------------------------------

	/**
	 * 开始化相。
	 *
	 * @param type 目标鬼类型（必须能找到对应的驾驭物）
	 * @return 是否成功
	 */
	public static boolean begin(ServerPlayerEntity player, String type) {
		return beginInternal(player, type, false);
	}

	/**
	 * 存在异类从「鬼相·化相」面板名册点选化相。
	 *
	 * <p>服务端权威校验：必须存在异类、必须主鬼为鬼相、类型必须在名册内；
	 * 之后仍走 {@link #beginInternal} 的既有合法性校验，并跳过复活 3 秒锁。
	 */
	public static boolean beginFromRoster(ServerPlayerEntity player, String type) {
		if (player == null || type == null || type.isEmpty()) {
			return false;
		}
		if (!MemoryAccess.isExistenceAnomaly(player)) {
			ExistenceOrNothingness.LOGGER.info("[{}] 拒绝鬼相名册选择（non_anomaly）：{}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
			player.sendMessage(msg("anomaly_required"), false);
			return false;
		}
		if (!roster(player).contains(type)) {
			ExistenceOrNothingness.LOGGER.info("[{}] 拒绝鬼相名册选择（not_in_roster）：{} -> {}",
					ExistenceOrNothingness.MOD_ID, player.getName().getString(), type);
			player.sendMessage(msg("not_in_roster"), false);
			return false;
		}
		return beginInternal(player, type, true);
	}

	private static boolean beginInternal(ServerPlayerEntity player, String type, boolean fromRoster) {
		if (player == null || type == null || type.isEmpty()) {
			return false;
		}
		if (isActive(player)) {
			rejectRoster(player, fromRoster, "already_active");
			player.sendMessage(msg("already_active"), false);
			return false;
		}
		if (!isMainGuiXiang(player)) {
			rejectRoster(player, fromRoster, "not_main");
			player.sendMessage(msg("not_main"), false);
			return false;
		}
		if (ExistenceOrNothingness.GUIXIANG_GHOST.equals(type)
				|| ExistenceOrNothingness.GODHEAD_GHOST.equals(type)) {
			rejectRoster(player, fromRoster, "cannot_self");
			player.sendMessage(msg("cannot_self"), false);
			return false;
		}
		if (isForbiddenMimic(type)) {
			rejectRoster(player, fromRoster, "forbidden");
			player.sendMessage(msg("cannot_mimic_blood"), false);
			return false;
		}
		BaseGhostEyeItem item = itemFor(type);
		if (item == null) {
			rejectRoster(player, fromRoster, "no_item");
			player.sendMessage(msg("no_item"), false);
			return false;
		}
		if (hasTamed(player, type)) {
			rejectRoster(player, fromRoster, "already_tamed");
			player.sendMessage(msg("already_tamed"), false);
			return false;
		}
		int level = guiXiangLevel(player);
		if (level <= 0) {
			rejectRoster(player, fromRoster, "no_ghost");
			player.sendMessage(msg("no_ghost"), false);
			return false;
		}
		// 存在异类取消化相 CD：复活 3 秒锁一并跳过；非异类保持原逻辑。
		if (!MemoryAccess.isExistenceAnomaly(player) && isRespawnLocked(player)) {
			rejectRoster(player, fromRoster, "respawn_locked");
			player.sendMessage(msg("respawn"), false);
			return false;
		}

		Active active = new Active();
		active.type = type;
		active.level = level;
		active.startTick = now(player);

		double scale = levelScale(level);
		active.deltaMaxSpirit = item.getMaxSpiritBonus() * scale * COPY_RATIO;
		active.deltaDamage = item.getSpiritDamageBonus() * scale * COPY_RATIO;
		active.deltaResistance = item.getSpiritResistanceBonus() * scale * COPY_RATIO;
		active.deltaSanity = item.getSanityBonus() * scale * COPY_RATIO;
		active.deltaRevival = item.getRevivalFactor() * scale * COPY_RATIO;

		// 先记旧值，解除时原样还回去
		active.prevTempMaxSpirit = PlayerEvents.getSpiritAttribute(
				player, SpiritAttributes.TEMP_MAX_SPIRIT);
		active.prevTempDamage = PlayerEvents.getSpiritAttribute(
				player, SpiritAttributes.TEMP_SPIRIT_DAMAGE);
		active.prevTempResistance = PlayerEvents.getSpiritAttribute(
				player, SpiritAttributes.TEMP_SPIRIT_RESISTANCE);

		applyPanel(player, active);
		GuiXiangDomain.closeRed(player);
		GuiXiangDomain.closeCopied(player);
		ACTIVE.put(player.getUuid(), active);
		// 1.20.93：化相开始 → 立刻换掉开域前域力预置（无视 / 无闻 → 复制黑域层；其它相 → 撤销预置）
		DomainPreArm.tick(player);
		// 成功化相即入名册（去重保序）；非异类历史化相也会记录，成为异类后直接可见。
		recordRoster(player, type);
		GuiXiangServerWindow.armPersistent(player);
		writeCarrier(player, active);
		GuiXiangCombat.reset(player);
		GuiXiangProcess.reset(player);
		GuiXiangApi.onBegin(player, type);

		player.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".guixiang.begin",
						displayName(type), level)
				.formatted(Formatting.DARK_RED), false);
		player.sendMessage(msg("j_hint"), true);
		if (level < 10) {
			// F5：无视鬼与无闻鬼的 V/G 门槛都是 7/8（WushiSkillController LV_BLIND=7/LV_PERCEPTION=8）
			boolean highLevelGhost = ExistenceOrNothingness.WUWEN_GHOST.equals(type)
					|| ExistenceOrNothingness.WUSHI_GHOST.equals(type);
			int needV = highLevelGhost ? 7 : 4;
			int needG = highLevelGhost ? 8 : 7;
			if (level < needV || level < needG) {
				player.sendMessage(Text.literal("相的技能等级 = 鬼相等级 Lv." + level
						+ (level < needV ? "；V 需 Lv" + needV : "")
						+ (level < needG ? "；G 需 Lv" + needG : "")), true);
			}
		}
		sync(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 化相为 {}（Lv.{}，60% 面板 +{} 强度）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), type, level,
				Math.round(active.deltaMaxSpirit));
		return true;
	}

	/**
	 * 结束化相：清 60%、清复制能力 / 鬼域 / 副作用。
	 *
	 * @param silent 死亡 / 重登时静默，不刷屏
	 */
	public static void end(ServerPlayerEntity player, boolean silent) {
		if (player == null) {
			return;
		}
		Active active = ACTIVE.get(player.getUuid());
		if (active == null) {
			active = activeFromCarrier(player);
		}
		if (active == null) {
			// 没在化相，但白板红域可能还开着（下线 / 调试命令）
			GuiXiangDomain.closeRed(player);
			GuiXiangServerWindow.clear(player);
			DomainPreArm.tick(player);
			return;
		}
		GuiXiangApi.closeDomain(player, active.type);
		GuiXiangApi.onEnd(player, active.type);
		GuiXiangServerWindow.clear(player);
		ACTIVE.remove(player.getUuid());
		restorePanel(player, active);
		GuiXiangDomain.closeRed(player);
		GuiXiangDomain.closeCopied(player);
		clearCarrier(player);
		GuiXiangCombat.reset(player);
		GuiXiangProcess.reset(player);
		// 1.20.93：化相结束 → 立刻回到白板红域的域力预置（或按当时状态撤销）
		DomainPreArm.tick(player);
		if (!silent) {
			player.sendMessage(msg("end"), false);
		}
		sync(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的鬼相散去（{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), active.type);
	}

	// ------------------------------------------------------------------
	// 60% 面板
	// ------------------------------------------------------------------

	private static void applyPanel(ServerPlayerEntity player, Active active) {
		PlayerEvents.setSpiritAttribute(player, SpiritAttributes.TEMP_MAX_SPIRIT,
				(float) (active.prevTempMaxSpirit + active.deltaMaxSpirit));
		PlayerEvents.setSpiritAttribute(player, SpiritAttributes.TEMP_SPIRIT_DAMAGE,
				(float) (active.prevTempDamage + active.deltaDamage));
		PlayerEvents.setSpiritAttribute(player, SpiritAttributes.TEMP_SPIRIT_RESISTANCE,
				(float) (active.prevTempResistance + active.deltaResistance));

		// 理智只加上限，不直接把当前理智灌满；复苏因子直接加基值。
		NbtCompound data = PlayerEvents.getSpiritAttributes(player);
		double maxSanity = data.contains("maxSanity") ? data.getDouble("maxSanity") : 100.0;
		double revivalFactor = data.contains("revivalFactor") ? data.getDouble("revivalFactor") : 0.0;
		data.putDouble("maxSanity", maxSanity + active.deltaSanity);
		data.putDouble("revivalFactor", revivalFactor + active.deltaRevival);
		PlayerEvents.setSpiritAttributes(player, data);
	}

	private static void restorePanel(ServerPlayerEntity player, Active active) {
		if (player == null || active == null) {
			return;
		}
		try {
			PlayerEvents.setSpiritAttribute(player, SpiritAttributes.TEMP_MAX_SPIRIT,
					(float) active.prevTempMaxSpirit);
			PlayerEvents.setSpiritAttribute(player, SpiritAttributes.TEMP_SPIRIT_DAMAGE,
					(float) active.prevTempDamage);
			PlayerEvents.setSpiritAttribute(player, SpiritAttributes.TEMP_SPIRIT_RESISTANCE,
					(float) active.prevTempResistance);

			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			double maxSanity = data.contains("maxSanity") ? data.getDouble("maxSanity") : 100.0;
			double revivalFactor = data.contains("revivalFactor") ? data.getDouble("revivalFactor") : 0.0;
			data.putDouble("maxSanity", Math.max(100.0, maxSanity - active.deltaSanity));
			data.putDouble("revivalFactor", Math.max(0.0, revivalFactor - active.deltaRevival));
			PlayerEvents.setSpiritAttributes(player, data);

			// 上限掉回来之后把当前值夹进去，避免血条 / 面板显示超过上限
			PlayerEvents.setCurrentSpirit(player, PlayerEvents.getCurrentSpirit(player));
			PlayerEvents.setCurrentSanity(player,
					PlayerEvents.getSpiritAttribute(player, SpiritAttributes.SANITY));
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 恢复鬼相面板失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	// ------------------------------------------------------------------
	// 每秒 tick
	// ------------------------------------------------------------------

	public static void tick(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		GuiXiangDomain.forgetClosed(player);
		GuiXiangDomain.closeIfNotMain(player);
		GuiXiangDomain.maintain(player);
		Active active = active(player);
		if (active == null) {
			sync(player);
			return;
		}
		// 鬼相本尊被剥掉（鬼汤）时，这张相也保不住；只是切主鬼不算
		if (guiXiangSlot(player) < 0) {
			end(player, true);
			return;
		}
		if (!active.unmasked) {
			addRevival(player, REVIVAL_PER_SECOND);
			checkUnmasked(player, active);
		}
		GuiXiangApi.tick(player, active.type);
		sync(player);
	}

	/** 给鬼相槽加复苏值，夹在需求值以内。 */
	public static void addRevival(PlayerEntity player, int amount) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		int slot = guiXiangSlot(player);
		if (api == null || slot < 0 || amount <= 0) {
			return;
		}
		try {
			int current = api.getGhostSlotRevivalDegree(player, slot);
			int required = api.getGhostSlotRequiredRevivalDegree(player, slot);
			int next = required > 0 ? Math.min(required, current + amount) : current + amount;
			if (next != current) {
				api.setGhostSlotRevivalDegree(player, slot, next);
			}
		} catch (Throwable ignored) {
			// 槽位不可读
		}
	}

	/**
	 * 无面：挂机太久时按复苏等级掷一次骰子。
	 *
	 * <p>v1 只做状态：无面后 60% 面板保留、+2 复苏停、复苏冻结；
	 * 不接管玩家身体（接管 AI 风险太高，等鬼母 / 存在异类一起做）。
	 */
	private static void checkUnmasked(ServerPlayerEntity player, Active active) {
		if (player.isSleeping()) {
			active.idleTicks = 0;
			return;
		}
		boolean moving = player.getVelocity().lengthSquared() > 0.0025
				|| player.handSwinging
				|| player.isSneaking();
		if (moving) {
			active.idleTicks = 0;
			return;
		}
		active.idleTicks += 20;
		if (active.idleTicks < 20 * 60) {
			return;
		}
		active.idleTicks = 0;
		double chance = 0.05 + 0.05 * active.level;
		if (player.getRandom().nextDouble() < chance) {
			active.unmasked = true;
			player.sendMessage(msg("unmasked"), false);
			ExistenceOrNothingness.LOGGER.info("[{}] {} 的鬼相进入无面",
					ExistenceOrNothingness.MOD_ID, player.getName().getString());
		}
	}

	/** 调试用：强制进入 / 退出无面。 */
	public static boolean setUnmasked(ServerPlayerEntity player, boolean unmasked) {
		Active active = active(player);
		if (active == null) {
			return false;
		}
		active.unmasked = unmasked;
		sync(player);
		return true;
	}

	// ------------------------------------------------------------------
	// 红域层数（guiyu 鬼眼表）
	// ------------------------------------------------------------------

	/**
	 * 鬼相红域层数 —— 沿用 guiyu 的鬼眼层数表，但整体往下错一层。
	 *
	 * <p>满足鬼眼表 2 层的条件 → 鬼相 1 层；3 层 → 2 层；……；
	 * 9 层 → 8 层。鬼相最高只能 8 层，不能开 9 层。
	 *
	 * <p>鬼眼表第 9 档原本要鬼血 / 鬼血湖 + 6 个已占鬼槽；鬼相不需要鬼血，
	 * 只要最大灵异强度到 9000 且有 6 个已占鬼槽，就按第 9 档折算成 8 层。
	 */
	public static int redDomainLevel(PlayerEntity player) {
		double maxSpirit = PlayerEvents.getMaxSpirit(player)
				+ PlayerEvents.getSpiritAttribute(player, SpiritAttributes.TEMP_MAX_SPIRIT);
		int eyeTableLevel = 1;
		if (maxSpirit >= 400) {
			eyeTableLevel = 2;
		}
		if (maxSpirit >= 500) {
			eyeTableLevel = 3;
		}
		if (maxSpirit >= 1200) {
			eyeTableLevel = 4;
		}
		if (maxSpirit >= 2600) {
			eyeTableLevel = 5;
		}
		if (maxSpirit >= 3500) {
			eyeTableLevel = 6;
		}
		if (maxSpirit >= 5500) {
			eyeTableLevel = 7;
		}
		if (maxSpirit >= 7000) {
			eyeTableLevel = 8;
		}
		// 鬼眼表第 9 档：鬼相不用鬼血，只保留 6 个已占鬼槽。
		if (maxSpirit >= 9000 && tamedCount(player) >= 6) {
			eyeTableLevel = 9;
		}
		return Math.max(1, Math.min(8, eyeTableLevel - 1));
	}

	/** 本体 / 附属鬼的等级倍率：1 级 0.5，每级 +0.05，10 级 1.0。 */
	public static double levelScale(int level) {
		int safe = Math.max(1, Math.min(10, level));
		return safe < 10 ? 0.5 + (safe - 1) * 0.05 : 1.0;
	}

	// ------------------------------------------------------------------
	// 重登 / 死亡 / 复活
	// ------------------------------------------------------------------

	public static void onJoin(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		Active stale = activeFromCarrier(player);
		if (stale != null) {
			restorePanel(player, stale);
			clearCarrier(player);
			player.sendMessage(msg("offline_end"), false);
		}
		ACTIVE.remove(player.getUuid());
		sync(player);
	}

	public static void onDisconnect(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		end(player, true);
		ACTIVE.remove(player.getUuid());
		GuiXiangCombat.reset(player);
		GuiXiangProcess.reset(player);
		GuimuDomain.clearPending(player.getUuid());
		DomainPreArm.forget(player.getUuid());
	}

	/**
	 * 服务端停止时清空静态状态。
	 *
	 * <p>正常退服会走 {@link #onDisconnect}；但服务端崩溃 / 直接杀进程后
	 * 静态 Map 会留在同一个 JVM 里，换存档再进时同一 UUID 会被当成还在化相。
	 * 这里兜底清一次，避免上一局的主鬼虚拟窗口和面板锁带进新世界。
	 */
	public static void resetServerState() {
		ACTIVE.clear();
		RESPAWN_LOCK_UNTIL.clear();
		GuiXiangServerWindow.clearAll();
		GuiXiangCombat.clearAll();
		// F9：域归属集合也要清，避免同 JVM 换存档后残留 UUID 误关新局的 guiyu 域
		GuiXiangDomain.clearAll();
		GuimuDomain.clearAllPending();
		DomainPreArm.clearAll();
	}

	public static void onDeath(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		end(player, true);
		RESPAWN_LOCK_UNTIL.put(player.getUuid(),
				now(player) + RESPAWN_LOCK_TICKS);
	}

	public static void onRespawn(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		Active stale = activeFromCarrier(player);
		if (stale != null) {
			restorePanel(player, stale);
			clearCarrier(player);
		}
		ACTIVE.remove(player.getUuid());
		sync(player);
	}

	/** 复活 / 克隆时把旧玩家的化相名册合并到新玩家对象，避免死亡后名册丢失。 */
	public static void copyRoster(PlayerEntity oldPlayer, PlayerEntity newPlayer) {
		if (oldPlayer == null || newPlayer == null || oldPlayer == newPlayer) {
			return;
		}
		List<String> oldRoster = roster(oldPlayer);
		if (oldRoster.isEmpty()) {
			return;
		}
		List<String> merged = new ArrayList<>(roster(newPlayer));
		for (String type : oldRoster) {
			if (!merged.contains(type)) {
				merged.add(type);
			}
		}
		setRoster(newPlayer, merged);
	}

	private static boolean isRespawnLocked(ServerPlayerEntity player) {
		Long until = RESPAWN_LOCK_UNTIL.get(player.getUuid());
		if (until == null) {
			return false;
		}
		if (now(player) >= until) {
			RESPAWN_LOCK_UNTIL.remove(player.getUuid());
			return false;
		}
		return true;
	}

	// ------------------------------------------------------------------
	// 网络同步
	// ------------------------------------------------------------------

	public static void sync(ServerPlayerEntity player) {
		if (player == null) {
			return;
		}
		Active active = active(player);
		boolean main = isMainGuiXiang(player);
		boolean existenceAnomaly = MemoryAccess.isExistenceAnomaly(player);
		String type = active == null ? "" : active.type;
		int level = active == null ? 0 : active.level;
		// 存在异类取消化相 CD：同步给客户端 HUD 的剩余时间直接为 0。
		int remaining = active == null ? 0 : (existenceAnomaly ? 0 : remainingTicks(player));
		boolean unmasked = active != null && active.unmasked;
		int redLevel = GuiXiangDomain.isRedActive(player) ? GuiXiangDomain.redLevel(player) : 0;
		// 只有「正在化相 / 主鬼是鬼相」的人才需要看到流程 / 战斗提示；
		// 否则普通玩家被野生鬼打一下也会在左上角挂一条计时。
		String hint = "";
		if (active != null || main) {
			hint = GuiXiangCombat.hint(player);
			if (hint.isEmpty()) {
				hint = GuiXiangProcess.hint(player);
			}
		}
		ModNetworking.sendGuiXiang(player, active != null, type, level, remaining,
				unmasked, redLevel, hint, revival(player), main, existenceAnomaly);
	}

	// ------------------------------------------------------------------
	// 工具
	// ------------------------------------------------------------------

	/**
	 * 鬼相不能化相的血属鬼。
	 *
	 * <p>鬼血 / 鬼血湖（以及补丁的合并鬼血湖）会直接改写玩家血量和鬼域规则，
	 * 化相复制它们的面板会把鬼相变成第二条血湖，出现回血、血域、复活互相叠加。
	 * 这里从化相入口统一拒掉，不靠技能控制器各自判断。
	 */
	public static boolean isForbiddenMimic(String ghostType) {
		return "ghost_blood".equals(ghostType)
				|| "ghost_lake".equals(ghostType)
				|| "ghost_blood_lake".equals(ghostType);
	}

	public static BaseGhostEyeItem itemFor(String ghostType) {
		if (ghostType == null) {
			return null;
		}
		for (Item item : Registries.ITEM) {
			if (item instanceof BaseGhostEyeItem eye && ghostType.equals(eye.getGhostType())) {
				return eye;
			}
		}
		return null;
	}

	public static String displayName(String ghostType) {
		BaseGhostEyeItem item = itemFor(ghostType);
		if (item == null) {
			return ghostType;
		}
		return new ItemStack(item).getName().getString();
	}

	public static String mainGhostType(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return null;
		}
		try {
			int slot = MainGhostManager.getMainGhostSlot(player);
			if (slot < 0) {
				return null;
			}
			return api.getGhostTypeInSlot(player, slot);
		} catch (Throwable t) {
			return null;
		}
	}

	public static boolean hasTamed(PlayerEntity player, String ghostType) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null || ghostType == null) {
			return false;
		}
		try {
			return api.hasTamedGhost(player, ghostType);
		} catch (Throwable t) {
			return false;
		}
	}

	private static int tamedCount(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return 0;
		}
		try {
			return api.getTamedGhostCount(player);
		} catch (Throwable t) {
			return 0;
		}
	}

	/**
	 * 实体对应的鬼类型：玩家看主鬼，厉鬼先查本体映射，再退回实体 ID。
	 */
	public static String ghostTypeOf(Entity entity) {
		if (entity instanceof PlayerEntity player) {
			return mainGhostType(player);
		}
		if (entity instanceof GhostEntity ghost) {
			String mapped = GhostUtils.getGhostTypeFromEntity(ghost);
			if (mapped != null && !mapped.isEmpty()) {
				return mapped;
			}
			return Registries.ENTITY_TYPE.getId(ghost.getType()).getPath();
		}
		return null;
	}

	private static Text msg(String key) {
		return Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".guixiang." + key);
	}

	private static void rejectRoster(ServerPlayerEntity player, boolean fromRoster, String reason) {
		if (!fromRoster) {
			return;
		}
		ExistenceOrNothingness.LOGGER.info("[{}] 拒绝鬼相名册选择（{}）：{}",
				ExistenceOrNothingness.MOD_ID, reason, player.getName().getString());
	}

	// ------------------------------------------------------------------
	// 化相名册（独立于 eon_guixiang 的持久 NBT）
	// ------------------------------------------------------------------

	/** 该玩家所有化相过的厉鬼类型，去重保序。 */
	public static List<String> roster(PlayerEntity player) {
		List<String> out = new ArrayList<>();
		GuiXiangCarrier carrier = carrier(player);
		if (carrier == null) {
			return out;
		}
		NbtCompound data = carrier.eon$getGuiXiangRoster();
		NbtList types = data.getList("types", NbtElement.STRING_TYPE);
		for (int i = 0; i < types.size(); i++) {
			String type = types.getString(i);
			if (type != null && !type.isEmpty() && !out.contains(type)) {
				out.add(type);
			}
		}
		return out;
	}

	/** 成功化相时把类型记入名册并写回玩家 NBT；已存在则不重复、保持原顺序。 */
	public static void recordRoster(PlayerEntity player, String type) {
		if (type == null || type.isEmpty()) {
			return;
		}
		List<String> current = roster(player);
		if (current.contains(type)) {
			return;
		}
		current.add(type);
		setRoster(player, current);
	}

	private static void setRoster(PlayerEntity player, List<String> types) {
		GuiXiangCarrier carrier = carrier(player);
		if (carrier == null) {
			return;
		}
		NbtCompound data = new NbtCompound();
		NbtList list = new NbtList();
		for (String type : types) {
			if (type != null && !type.isEmpty()) {
				list.add(NbtString.of(type));
			}
		}
		data.put("types", list);
		carrier.eon$setGuiXiangRoster(data);
	}

	// ------------------------------------------------------------------
	// NBT 残留
	// ------------------------------------------------------------------

	private static GuiXiangCarrier carrier(PlayerEntity player) {
		return player instanceof GuiXiangCarrier carrier ? carrier : null;
	}

	private static void writeCarrier(ServerPlayerEntity player, Active active) {
		GuiXiangCarrier carrier = carrier(player);
		if (carrier == null) {
			return;
		}
		NbtCompound data = new NbtCompound();
		data.putBoolean("active", true);
		data.putString("type", active.type);
		data.putInt("level", active.level);
		data.putLong("start", active.startTick);
		data.putDouble("dMaxSpirit", active.deltaMaxSpirit);
		data.putDouble("dDamage", active.deltaDamage);
		data.putDouble("dResistance", active.deltaResistance);
		data.putDouble("dSanity", active.deltaSanity);
		data.putDouble("dRevival", active.deltaRevival);
		data.putDouble("prevTempMaxSpirit", active.prevTempMaxSpirit);
		data.putDouble("prevTempDamage", active.prevTempDamage);
		data.putDouble("prevTempResistance", active.prevTempResistance);
		carrier.eon$setGuiXiangData(data);
	}

	private static void clearCarrier(ServerPlayerEntity player) {
		GuiXiangCarrier carrier = carrier(player);
		if (carrier != null) {
			carrier.eon$setGuiXiangData(new NbtCompound());
		}
	}

	private static Active activeFromCarrier(PlayerEntity player) {
		GuiXiangCarrier carrier = carrier(player);
		if (carrier == null) {
			return null;
		}
		return activeFromData(carrier.eon$getGuiXiangData());
	}

	private static Active activeFromData(NbtCompound data) {
		if (data == null || !data.getBoolean("active")) {
			return null;
		}
		Active active = new Active();
		active.type = data.getString("type");
		if (active.type == null || active.type.isEmpty()) {
			return null;
		}
		active.level = data.getInt("level");
		active.startTick = data.getLong("start");
		active.deltaMaxSpirit = data.getDouble("dMaxSpirit");
		active.deltaDamage = data.getDouble("dDamage");
		active.deltaResistance = data.getDouble("dResistance");
		active.deltaSanity = data.getDouble("dSanity");
		active.deltaRevival = data.getDouble("dRevival");
		active.prevTempMaxSpirit = data.getDouble("prevTempMaxSpirit");
		active.prevTempDamage = data.getDouble("prevTempDamage");
		active.prevTempResistance = data.getDouble("prevTempResistance");
		return active;
	}

	/**
	 * 无限入侵死亡回滚后的清理。
	 *
	 * <p>回滚快照是在化相期间抓的整份玩家 NBT，里面带着 {@code eon_guixiang}
	 * 和已经加到临时属性上的 60% 面板。补丁在复活后 5 tick 才写回快照，
	 * 此时鬼相的 {@code onRespawn} 已经清过 carrier，于是会出现“面板是化相面板、
	 * ACTIVE 却是空的”的幽灵状态。这里在快照写回后按 carrier 记的 delta
	 * 把 60% 再减掉一次，并清掉残留 carrier。
	 *
	 * @param player      刚被快照写回的玩家
	 * @param carrierData 快照里原本的 {@code eon_guixiang}
	 */
	public static void restoreAfterRewind(ServerPlayerEntity player, NbtCompound carrierData) {
		if (player == null || carrierData == null) {
			return;
		}
		if (ACTIVE.containsKey(player.getUuid())) {
			// 回滚的 5 tick 内又开了化相：新的 Active 已经写好新的 carrier，
			// 这里既不能再扣面板，也不能 clearCarrier，否则会把新化相的状态抹掉。
			return;
		}
		Active active = activeFromData(carrierData);
		if (active == null) {
			clearCarrier(player);
			return;
		}
		double currentTemp = com.xie.smfs.common.events.PlayerEvents.getSpiritAttribute(
				player, com.xie.smfs.effect.SpiritAttributes.TEMP_MAX_SPIRIT);
		if (currentTemp + 1.0e-4 < active.deltaMaxSpirit) {
			// 快照没真正写回（例如目标维度不存在提前 return），别二次扣。
			clearCarrier(player);
			return;
		}
		restorePanel(player, active);
		clearCarrier(player);
		GuiXiangServerWindow.clear(player);
		sync(player);
		ExistenceOrNothingness.LOGGER.info("[{}] {} 的无限入侵回滚已剥离鬼相（{}）",
				ExistenceOrNothingness.MOD_ID, player.getName().getString(), active.type);
	}

	// ------------------------------------------------------------------
	// 数据结构
	// ------------------------------------------------------------------

	public static final class Active {
		public String type;
		public int level;
		public long startTick;
		public boolean unmasked;
		public int idleTicks;

		public double deltaMaxSpirit;
		public double deltaDamage;
		public double deltaResistance;
		public double deltaSanity;
		public double deltaRevival;

		public double prevTempMaxSpirit;
		public double prevTempDamage;
		public double prevTempResistance;
	}
}
