package he.bell;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.effect.MusicBoxCurseEffect;
import com.xie.smfs.registry.ModEffects;
import he.ExistenceOrNothingness;
import he.item.SoulBellItem;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 「身体」召回的玩家状态快照。
 *
 * <p>只快照与「巅峰」有关的东西：背包 36 + 护甲 4 + 副手 1、选中槽、生命/饱食/饱和/
 * 经验/氧气/燃烧、状态效果、本体面板与 10 个鬼槽。任务进度、成就、末影箱、坐标都不动。
 *
 * <p><b>铃本身永远不进快照</b>：铃是锚点，换背包时必须留在玩家身上，
 * 否则会出现「铃被复制一把」「铃被换走」的问题。
 *
 * <p>巅峰物品会打 {@link #PEAK_TAG} 标记，配合丢弃/容器 mixin 防止复制；
 * 5 分钟结束后这些物品统一清掉，再还原原背包。
 *
 * @author 长河
 * @license MIT
 */
public final class BellSnapshot {

	/** 巅峰物品的虚影标记。 */
	public static final String PEAK_TAG = "eon_peak";

	/** 换身体时要还原的面板字段（其余任务/统计字段保留当前值）。 */
	private static final String[] PANEL_KEYS = {
			"GhostSlots",
			"spiritResistance",
			"spiritDamage",
			"maxSpirit",
			"currentSpirit",
			"revivalFactor",
			"sanity",
			"maxSanity",
			"maxHealth",
			"tempSpiritResistance",
			"tempSpiritResistanceMultiplier",
			"tempSpiritDamage",
			"tempSpiritDamageMultiplier",
			"tempMaxSpirit",
			"tempSanity",
			"bonusSuppressionSlots"
	};

	/** 虚弱只动数值，不动鬼槽；否则虚弱结束时会把期间新驾驭的鬼顶掉。 */
	private static final String[] SPIRIT_KEYS = {
			"spiritResistance",
			"spiritDamage",
			"maxSpirit",
			"currentSpirit",
			"revivalFactor",
			"sanity",
			"maxSanity",
			"maxHealth",
			"tempSpiritResistance",
			"tempSpiritResistanceMultiplier",
			"tempSpiritDamage",
			"tempSpiritDamageMultiplier",
			"tempMaxSpirit",
			"tempSanity",
			"bonusSuppressionSlots"
	};

	/**
	 * 全量玩家 NBT 读回时，这些字段必须保留**当前值**，不能从快照覆盖：
	 * 位置 / 身份 / 游戏模式 / 生成点 / 坐骑 / 睡眠 / 死亡动画 / 末影箱 / 能力 / 面板。
	 * 其中很多字段会被 {@code readNbt} 无条件读取，所以不能让它们缺失，也不能写成旧值。
	 */
	private static final String[] KEEP_CURRENT_KEYS = {
			"Pos", "Motion", "Rotation", "Dimension", "WorldUUID", "UUID",
			"playerGameType", "previousPlayerGameType",
			"SpawnX", "SpawnY", "SpawnZ", "SpawnAngle", "SpawnWorld",
			"SpawnForced", "SpawnDimension", "enteredNetherPosition",
			"RootVehicle", "ShoulderEntityLeft", "ShoulderEntityRight",
			"Sleeping", "SleepTimer", "DeathTime", "HurtTime", "HurtByTimestamp",
			"FallDistance", "PortalCooldown", "Invulnerable", "NoGravity",
			"FallFlying", "Pose", "TicksFrozen", "HasVisualFire", "OnGround",
			"abilities", "EnderItems", "LastDeathLocation", "DataVersion",
			"smfs_spirit_data",
			// 异类标签：黑白视觉只认它。快照里可能记的是「还不是异类」的旧值，
			// 还原时若按快照写回，刚救回来的人会立刻失去异类视觉。
			"eon_anomaly",
			// 无我鬼的死档 / 流放 / 重嵌状态：这三个键绝对不能按快照写回，
			// 否则一次「唤回巅峰」就能把死档和流放标记清掉，直接逃出无我之境。
			// 注意 eon_wuwo_self 故意不在这里：铃可以把「自我值」拉回来。
			"eon_wuwo_dead",
			"eon_wuwo_lost",
			"eon_wuwo_lost_dim",
			"eon_wuwo_lost_x",
			"eon_wuwo_lost_y",
			"eon_wuwo_lost_z",
			"eon_ghost_restore",
			"eon_wuwo_anomaly_init"
	};

	private BellSnapshot() {
	}

	// ------------------------------------------------------------------
	// 快照
	// ------------------------------------------------------------------

	/** 把玩家当前状态编码成 Base64 NBT。 */
	public static String encode(ServerPlayerEntity player) {
		if (player == null) {
			return null;
		}
		try {
			NbtCompound root = new NbtCompound();

			PlayerInventory inventory = player.getInventory();
			NbtList items = new NbtList();
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (stack.getItem() instanceof SoulBellItem) {
					stack = ItemStack.EMPTY;
				}
				items.add(stack.writeNbt(new NbtCompound()));
			}
			root.put("Inv", items);
			root.putInt("Selected", inventory.selectedSlot);

			root.putDouble("Health", player.getHealth());
			root.putDouble("Absorption", player.getAbsorptionAmount());
			root.putInt("Food", player.getHungerManager().getFoodLevel());
			root.putDouble("Saturation", player.getHungerManager().getSaturationLevel());
			root.putDouble("Exhaustion", player.getHungerManager().getExhaustion());
			root.putInt("XpLevel", player.experienceLevel);
			root.putInt("XpTotal", player.totalExperience);
			root.putFloat("XpProgress", player.experienceProgress);
			root.putInt("Air", player.getAir());
			root.putInt("Fire", player.getFireTicks());

			NbtCompound spirit = PlayerEvents.getSpiritAttributes(player);
			NbtCompound panel = new NbtCompound();
			if (spirit != null) {
				for (String key : PANEL_KEYS) {
					if (spirit.contains(key)) {
						panel.put(key, spirit.get(key).copy());
					}
				}
			}
			root.put("Panel", panel);

			// 全量玩家 NBT：自定义标签 / 属性修饰 / 队伍 / 计分板 / 配方书 / 其它模组的
			// 持久化键都在这里。应用时会过滤掉位置、身份、游戏模式、末影箱等危险字段。
			//
			// 状态效果**必须**从这里取，不能另外调一次 player.getStatusEffects()：
			// 上面 getSpiritAttributes() 会触发本体重算，等写 Full 时效果集合已经变了，
			// 两次采样会不一致（实测出现过 Effects 2 条、ActiveEffects 3 条，
			// 多出来的那条正是八音盒诅咒 —— 记录时漏掉、还原时又被 applyFull 丢弃）。
			NbtCompound full = player.writeNbt(new NbtCompound());
			root.put("Full", full);
			root.put("Effects", full.getList("ActiveEffects", NbtElement.COMPOUND_TYPE).copy());
			return encodeNbt(root);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 身体快照编码失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	public static boolean canDecode(String data) {
		return decodeNbt(data) != null;
	}

	/**
	 * 把快照应用回玩家。
	 *
	 * @param tagPeak {@code true} 表示这是巅峰快照，背包物品要打虚影标记；
	 *                {@code false} 表示还原原状，不打标记
	 */
	public static boolean apply(ServerPlayerEntity player, String data, boolean tagPeak) {
		if (player == null) {
			return false;
		}
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		PlayerInventory inventory = player.getInventory();
		// 先验背包段：老版本记的巅峰 / NBT 被截断时没有 Inv，或者条数不够（旧格式只存 36 格主背包）。
		// 以前这里是「先清空、再按 items 回填」：没有 Inv / 条数不够 就会把护甲、副手甚至整包清空。
		// 现在条数必须够填满整个背包才允许应用，否则背包保持不动。
		NbtList items = root.getList("Inv", NbtElement.COMPOUND_TYPE);
		if (items.size() < inventory.size()) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 快照背包段不完整（{}/{} 格），拒绝应用（背包保持不动）：{}",
					ExistenceOrNothingness.MOD_ID, items.size(), inventory.size(),
					player.getName().getString());
			return false;
		}
		// 应用过程出错要能把背包放回原样：先留一份备份
		ItemStack[] backup = new ItemStack[inventory.size()];
		for (int i = 0; i < inventory.size(); i++) {
			backup[i] = inventory.getStack(i).copy();
		}
		try {
			for (int i = 0; i < inventory.size(); i++) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
			for (int i = 0; i < inventory.size() && i < items.size(); i++) {
				ItemStack stack = ItemStack.fromNbt(items.getCompound(i));
				if (stack.getItem() instanceof SoulBellItem) {
					stack = ItemStack.EMPTY;
				}
				if (!stack.isEmpty() && tagPeak) {
					tagPeak(stack);
				}
				inventory.setStack(i, stack);
			}
			inventory.selectedSlot = clamp(root.getInt("Selected"), 0, 8);

			// 先还原面板（maxHealth 等），再设置生命，避免被旧上限截断
			applyPanel(player, root.getCompound("Panel"));
			applyVitals(player, root);
			applyEffects(player, root, false);

			// 全量 NBT：属性、标签、计分板、队伍、配方书、其它模组持久化键。
			// 属性/效果会互相影响，所以放在效果之后；读完再压一次面板和生命。
			NbtCompound full = root.getCompound("Full");
			if (full != null && !full.getKeys().isEmpty()) {
				applyFull(player, root, tagPeak, true);
				applyPanel(player, root.getCompound("Panel"));
				// readNbt 会重建属性修饰符，可能把效果又压掉一轮，这里补回。
				reapplyEffects(player, root, false);
			}
			clampHealth(player, root);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 身体快照应用失败，正在把背包回滚",
					ExistenceOrNothingness.MOD_ID, t);
			try {
				for (int i = 0; i < backup.length; i++) {
					inventory.setStack(i, backup[i] == null ? ItemStack.EMPTY : backup[i]);
				}
			} catch (Throwable ignored) {
				// 回滚都失败就只能这样了，至少日志里有记录
			}
			return false;
		}
	}

	/**
	 * 旁观救援：还原巅峰的**全部数据**（面板、生命、饱食、经验、所有正面/负面效果、
	 * 属性、标签、计分板、配方书、其它模组持久化 NBT），但**不动背包/坐标/游戏模式**。
	 */
	public static boolean applyRescue(ServerPlayerEntity player, String data) {
		if (player == null) {
			return false;
		}
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		try {
			applyPanel(player, root.getCompound("Panel"));
			applyVitals(player, root);
			applyEffects(player, root, true);
			NbtCompound full = root.getCompound("Full");
			if (full != null && !full.getKeys().isEmpty()) {
				applyFull(player, root, false, false);
				applyPanel(player, root.getCompound("Panel"));
				reapplyEffects(player, root, true);
			}
			clampHealth(player, root);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 旁观救援全量还原失败",
					ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	/** 生命 / 吸收 / 饱食 / 经验 / 氧气 / 燃烧。 */
	private static void applyVitals(ServerPlayerEntity player, NbtCompound root) {
		float health = (float) root.getDouble("Health");
		player.setHealth(Math.max(1.0F, Math.min(player.getMaxHealth(), health)));
		player.setAbsorptionAmount((float) root.getDouble("Absorption"));
		player.getHungerManager().setFoodLevel(root.getInt("Food"));
		player.getHungerManager().setSaturationLevel((float) root.getDouble("Saturation"));
		player.getHungerManager().setExhaustion((float) root.getDouble("Exhaustion"));
		player.experienceLevel = root.getInt("XpLevel");
		player.totalExperience = root.getInt("XpTotal");
		player.experienceProgress = root.getFloat("XpProgress");
		player.setAir(root.getInt("Air"));
		player.setFireTicks(root.getInt("Fire"));
	}

	/**
	 * 还原状态效果。
	 *
	 * <p>先安全移除「八音盒诅咒」：它的 {@code onRemoved} 会立刻秒杀玩家并关掉八音盒，
	 * 直接 {@code clearStatusEffects} 会在应用快照时把玩家杀掉。本体提供了
	 * {@code MusicBoxCurseEffect.safelyRemoveEffect(player)} 来安全移除。
	 *
	 * <p>八音盒诅咒**最后单独加回**，并且给一个最小时长（安全窗）：快照里那条诅咒
	 * 可能只剩几秒，若照原样加回，还原后马上到期，{@code onRemoved} 又会秒杀玩家。
	 *
	 * @param skipSpectatorCurses 旁观救援时跳过致幻 / 旁观类诅咒，避免刚救回来又被拉回旁观
	 */
	private static void applyEffects(ServerPlayerEntity player, NbtCompound root,
									 boolean skipSpectatorCurses) {
		safelyRemoveMusicBox(player);
		player.clearStatusEffects();
		NbtList effects = root.getList("Effects", NbtElement.COMPOUND_TYPE);
		List<StatusEffectInstance> normal = new ArrayList<>();
		StatusEffectInstance musicBox = null;
		for (int i = 0; i < effects.size(); i++) {
			StatusEffectInstance effect = StatusEffectInstance.fromNbt(effects.getCompound(i));
			if (effect == null) {
				continue;
			}
			if (skipSpectatorCurses && isSpectatorCurse(effect.getEffectType())) {
				continue;
			}
			if (isMusicBoxCurse(effect.getEffectType())) {
				musicBox = withMinDuration(effect);
				continue;
			}
			normal.add(effect);
		}
		for (StatusEffectInstance effect : normal) {
			player.addStatusEffect(effect);
		}
		if (musicBox != null) {
			player.addStatusEffect(musicBox);
		}
	}

	/**
	 * 八音盒诅咒的最小时长（安全窗）。
	 *
	 * <p>快照记录时这条诅咒可能只剩几秒。若原样加回，还原后立刻到期并触发
	 * {@code onRemoved} 的秒杀。给一个下限，保证还原动作本身不会马上把玩家打死。
	 */
	private static final int MUSIC_BOX_MIN_TICKS = 20 * 60;

	/** 是不是八音盒诅咒。 */
	private static boolean isMusicBoxCurse(StatusEffect type) {
		if (type == null) {
			return false;
		}
		try {
			return type == ModEffects.MUSIC_BOX_CURSE;
		} catch (Throwable t) {
			return "effect.smfs.music_box_curse".equals(type.getTranslationKey());
		}
	}

	/** 把八音盒诅咒的剩余时长抬到安全窗下限。 */
	private static StatusEffectInstance withMinDuration(StatusEffectInstance effect) {
		if (effect.getDuration() >= MUSIC_BOX_MIN_TICKS) {
			return effect;
		}
		return new StatusEffectInstance(effect.getEffectType(), MUSIC_BOX_MIN_TICKS,
				effect.getAmplifier(), effect.isAmbient(),
				effect.shouldShowParticles(), effect.shouldShowIcon());
	}

	/**
	 * 在 {@code applyFull} 的 {@code readNbt} **之后**把快照里缺失的效果补回去。
	 *
	 * <h2>为什么还要补</h2>
	 * 效果先由 {@link #applyEffects} 用 {@code addStatusEffect} 逐条加，但紧随其后的
	 * {@code player.readNbt(overlay)} 会重建属性、重算生命上限，可能把带
	 * {@code onApplied / onRemoved} 回调的诅咒效果（八音盒、致幻、敲门…）连带冲掉或降级。
	 * 这里做一道兜底，保证还原结束后身上状态与快照一致。
	 *
	 * <p>只补 <b>缺失或低于快照</b> 的效果，不动已经更强的，避免把玩家的效果时长重置。
	 *
	 * <p>注意：真正导致「诅咒记录不进去」的是 {@code encode} 里对状态效果采了两次样，
	 * 已在 {@code encode} 中改为统一从全量 NBT 的 {@code ActiveEffects} 取。
	 *
	 * @param skipSpectatorCurses 旁观救援时跳过致幻 / 旁观类诅咒
	 */
	private static void reapplyEffects(ServerPlayerEntity player, NbtCompound root,
									   boolean skipSpectatorCurses) {
		if (player == null || root == null) {
			return;
		}
		NbtList effects = root.getList("Effects", NbtElement.COMPOUND_TYPE);
		StatusEffectInstance musicBox = null;
		for (int i = 0; i < effects.size(); i++) {
			StatusEffectInstance saved = StatusEffectInstance.fromNbt(effects.getCompound(i));
			if (saved == null) {
				continue;
			}
			if (skipSpectatorCurses && isSpectatorCurse(saved.getEffectType())) {
				continue;
			}
			// 八音盒诅咒留到最后单独处理，避免被这里的补写逻辑顺带移除
			if (isMusicBoxCurse(saved.getEffectType())) {
				musicBox = saved;
				continue;
			}
			StatusEffectInstance current = player.getStatusEffect(saved.getEffectType());
			if (current == null) {
				player.addStatusEffect(saved);
				continue;
			}
			// 回调类诅咒被 readNbt 降级成裸效果时，用快照里的等级/时长覆盖回来
			if (current.getAmplifier() != saved.getAmplifier()
					|| current.getDuration() < saved.getDuration()) {
				current.upgrade(saved);
			}
		}
		if (musicBox != null) {
			StatusEffectInstance current = player.getStatusEffect(musicBox.getEffectType());
			if (current == null) {
				player.addStatusEffect(withMinDuration(musicBox));
			} else if (current.getDuration() < MUSIC_BOX_MIN_TICKS) {
				player.addStatusEffect(withMinDuration(musicBox));
			}
		}
	}

	private static void safelyRemoveMusicBox(ServerPlayerEntity player) {
		try {
			MusicBoxCurseEffect.safelyRemoveEffect(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 安全移除八音盒诅咒失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 会不会把玩家拉进旁观的诅咒。 */
	private static boolean isSpectatorCurse(StatusEffect effect) {
		if (effect == null) {
			return false;
		}
		Identifier id = Registries.STATUS_EFFECT.getId(effect);
		if (id == null || !"smfs".equals(id.getNamespace())) {
			return false;
		}
		String path = id.getPath();
		return path.contains("illusion") || path.contains("dream") || path.contains("spectator");
	}

	/** 调试：列出玩家当前身上的效果（不是快照里的）。 */
	public static List<String> currentEffectNames(ServerPlayerEntity player) {
		List<String> names = new ArrayList<>();
		if (player == null) {
			return names;
		}
		for (StatusEffectInstance effect : player.getStatusEffects()) {
			Identifier id = Registries.STATUS_EFFECT.getId(effect.getEffectType());
			names.add((id == null ? "unknown" : id.toString())
					+ " " + (effect.getDuration() / 20) + "s");
		}
		return names;
	}

	/** 调试：列出快照里记录的效果（id + 剩余秒数），确认诅咒有没有被记进去。 */
	public static List<String> effectNames(String data) {
		List<String> names = new ArrayList<>();
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return names;
		}
		NbtList effects = root.getList("Effects", NbtElement.COMPOUND_TYPE);
		for (int i = 0; i < effects.size(); i++) {
			StatusEffectInstance effect = StatusEffectInstance.fromNbt(effects.getCompound(i));
			if (effect == null) {
				continue;
			}
			Identifier id = Registries.STATUS_EFFECT.getId(effect.getEffectType());
			names.add((id == null ? "unknown" : id.toString())
					+ " " + (effect.getDuration() / 20) + "s");
		}
		return names;
	}

	/**
	 * 调试：只列快照里的**非原版**效果（诅咒类）。
	 *
	 * <p>八音盒诅咒 {@code smfs:music_box_curse} 的 {@code shouldShowIcon()} 和
	 * {@code shouldShowParticles()} 都返回 {@code false}，玩家在 HUD 上看不到图标，
	 * 很容易误以为「没记录」。用这个单独列出来就能确认到底记没记。
	 */
	public static List<String> curseNames(String data) {
		List<String> names = new ArrayList<>();
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return names;
		}
		NbtList effects = root.getList("Effects", NbtElement.COMPOUND_TYPE);
		for (int i = 0; i < effects.size(); i++) {
			StatusEffectInstance effect = StatusEffectInstance.fromNbt(effects.getCompound(i));
			if (effect == null) {
				continue;
			}
			Identifier id = Registries.STATUS_EFFECT.getId(effect.getEffectType());
			if (id == null || "minecraft".equals(id.getNamespace())) {
				continue;
			}
			names.add(id + " " + (effect.getDuration() / 20) + "s");
		}
		return names;
	}

	private static void clampHealth(ServerPlayerEntity player, NbtCompound root) {
		float health = (float) root.getDouble("Health");
		player.setHealth(Math.max(1.0F, Math.min(player.getMaxHealth(), health)));
	}

	/**
	 * 把全量玩家 NBT 中「结构化快照之外」的部分读回玩家：
	 * 背包（可选，虚影物品会打标记）、所有效果、属性、标签、计分板、队伍、配方书、
	 * 其它模组持久化键。
	 *
	 * <p>做法不是拿快照直接 {@code readNbt}（本体很多字段会无条件读取，缺位置/旋转会
	 * 把玩家传送到 0,0,0），而是**以玩家当前 NBT 为底**，只覆盖快照里的安全字段；
	 * 位置、身份、游戏模式、生成点、末影箱、能力等保留当前值。
	 *
	 * @param includeInventory {@code true} 时连背包一起换（身体）；{@code false} 时保留
	 *                         当前背包（旁观救援）
	 */
	private static void applyFull(ServerPlayerEntity player, NbtCompound root,
								  boolean tagPeak, boolean includeInventory) {
		if (player == null || root == null) {
			return;
		}
		NbtCompound full = root.getCompound("Full");
		if (full == null || full.getKeys().isEmpty()) {
			return;
		}
		NbtCompound overlay = player.writeNbt(new NbtCompound());
		for (String key : full.getKeys()) {
			if (isKeepCurrent(key, includeInventory)) {
				continue;
			}
			if ("Inventory".equals(key)) {
				overlay.put("Inventory", sanitizeInventory(
						full.getList("Inventory", NbtElement.COMPOUND_TYPE), tagPeak));
				continue;
			}
			overlay.put(key, full.get(key).copy());
		}
		// 效果由 applyEffects 用 addStatusEffect 逐条加（带 onApplied 回调）。
		// 注意本体的键是 ActiveEffects（大写 A）；这里把它从 overlay 去掉，
		// 否则 readNbt 会直接往 map 里 put 当前/快照效果，覆盖掉刚加的回调效果。
		overlay.remove("ActiveEffects");
		player.readNbt(overlay);
	}

	private static boolean isKeepCurrent(String key, boolean includeInventory) {
		if (!includeInventory
				&& ("Inventory".equals(key) || "SelectedItemSlot".equals(key))) {
			return true;
		}
		for (String keep : KEEP_CURRENT_KEYS) {
			if (keep.equals(key)) {
				return true;
			}
		}
		return false;
	}

	/** 全量 NBT 里的背包：去掉铃，巅峰物品打虚影标记，保留 Slot 字节。 */
	private static NbtList sanitizeInventory(NbtList raw, boolean tagPeak) {
		NbtList clean = new NbtList();
		if (raw == null) {
			return clean;
		}
		for (int i = 0; i < raw.size(); i++) {
			NbtCompound compound = raw.getCompound(i);
			ItemStack stack = ItemStack.fromNbt(compound);
			if (stack.getItem() instanceof SoulBellItem) {
				continue;
			}
			if (tagPeak && !stack.isEmpty()) {
				tagPeak(stack);
				NbtCompound itemNbt = stack.writeNbt(new NbtCompound());
				itemNbt.putByte("Slot", compound.getByte("Slot"));
				clean.add(itemNbt);
			} else {
				clean.add(compound.copy());
			}
		}
		return clean;
	}

	/**
	 * 只还原面板（鬼槽 + 灵异属性），不动背包/生命。
	 * 旁观救援用这个，避免碰玩家的背包。
	 */
	public static boolean applyPanelOnly(ServerPlayerEntity player, String data) {
		if (player == null) {
			return false;
		}
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		applyPanel(player, root.getCompound("Panel"));
		return true;
	}

	/** 只还原生命/饱食/经验等 vitals（旁观救援旧入口；背包不动）。 */
	public static boolean applyVitalsOnly(ServerPlayerEntity player, String data) {
		if (player == null) {
			return false;
		}
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		try {
			applyVitals(player, root);
			clampHealth(player, root);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 身体生命还原失败",
					ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	private static void applyPanel(ServerPlayerEntity player, NbtCompound panel) {
		if (panel == null || panel.getKeys().isEmpty()) {
			return;
		}
		NbtCompound current = PlayerEvents.getSpiritAttributes(player);
		if (current == null) {
			current = new NbtCompound();
		}
		for (String key : PANEL_KEYS) {
			if (panel.contains(key)) {
				current.put(key, panel.get(key).copy());
			}
		}
		PlayerEvents.setSpiritAttributes(player, current);
		PlayerEvents.syncAttributesFromNbt(player, current);
	}

	// ------------------------------------------------------------------
	// 面板工具（虚弱 / 永久 10%）
	// ------------------------------------------------------------------

	/** 只把面板字段编码成 Base64，用于虚弱前后还原。 */
	public static String encodePanel(ServerPlayerEntity player) {
		if (player == null) {
			return null;
		}
		try {
			NbtCompound spirit = PlayerEvents.getSpiritAttributes(player);
			NbtCompound panel = new NbtCompound();
			if (spirit != null) {
				for (String key : SPIRIT_KEYS) {
					if (spirit.contains(key)) {
						panel.put(key, spirit.get(key).copy());
					}
				}
			}
			return encodeNbt(panel);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 面板快照编码失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	public static boolean applyPanelData(ServerPlayerEntity player, String data) {
		if (player == null) {
			return false;
		}
		NbtCompound panel = decodeNbt(data);
		if (panel == null) {
			return false;
		}
		applyPanel(player, panel);
		return true;
	}

	/** 虚弱：灵异强度上限、当前值、灵异伤害三样 ×0.5。 */
	public static void halveSpirit(ServerPlayerEntity player) {
		scaleCurrentPanel(player,
				new String[]{"maxSpirit", "currentSpirit", "spiritDamage"}, 0.5D);
	}

	/** 永久 10%：本体每次重算面板后，把面板七项再压 0.9。 */
	public static void applyTenPercent(ServerPlayerEntity player) {
		scaleCurrentPanel(player, new String[]{
				"spiritResistance",
				"spiritDamage",
				"maxSpirit",
				"currentSpirit",
				"revivalFactor",
				"sanity",
				"maxSanity"
		}, 0.9D);
	}

	/** 异类仪式救援：面板七项 ×0.8（-20%）。 */
	public static void applyRescuePenalty(ServerPlayerEntity player) {
		scaleCurrentPanel(player, new String[]{
				"spiritResistance",
				"spiritDamage",
				"maxSpirit",
				"currentSpirit",
				"revivalFactor",
				"sanity",
				"maxSanity"
		}, 0.8D);
	}

	private static void scaleCurrentPanel(ServerPlayerEntity player, String[] keys, double factor) {
		if (player == null) {
			return;
		}
		NbtCompound current = PlayerEvents.getSpiritAttributes(player);
		if (current == null) {
			return;
		}
		for (String key : keys) {
			if (current.contains(key)) {
				current.putDouble(key, current.getDouble(key) * factor);
			}
		}
		PlayerEvents.setSpiritAttributes(player, current);
		PlayerEvents.syncAttributesFromNbt(player, current);
	}

	/**
	 * 把一份快照里的面板按倍率缩放后重新编码。
	 * 用于「永久 10% 标记」落地时，把已记录的巅峰也同步压 0.9，
	 * 避免之后再用身体时绕过惩罚。
	 */
	public static String scaleSnapshotPanel(String data, double factor) {
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return null;
		}
		NbtCompound panel = root.getCompound("Panel");
		if (panel.getKeys().isEmpty()) {
			return data;
		}
		for (String key : new String[]{
				"spiritResistance",
				"spiritDamage",
				"maxSpirit",
				"currentSpirit",
				"revivalFactor",
				"sanity",
				"maxSanity"
		}) {
			if (panel.contains(key)) {
				panel.putDouble(key, panel.getDouble(key) * factor);
			}
		}
		root.put("Panel", panel);
		try {
			return encodeNbt(root);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 巅峰面板缩放失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	/** 只还原背包（死亡时用；生命/效果交给正常死亡流程）。 */
	public static boolean restoreInventory(ServerPlayerEntity player, String data) {
		if (player == null) {
			return false;
		}
		NbtCompound root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		try {
			PlayerInventory inventory = player.getInventory();
			for (int i = 0; i < inventory.size(); i++) {
				inventory.setStack(i, ItemStack.EMPTY);
			}
			NbtList items = root.getList("Inv", NbtElement.COMPOUND_TYPE);
			for (int i = 0; i < inventory.size() && i < items.size(); i++) {
				ItemStack stack = ItemStack.fromNbt(items.getCompound(i));
				if (stack.getItem() instanceof SoulBellItem) {
					stack = ItemStack.EMPTY;
				}
				inventory.setStack(i, stack);
			}
			inventory.selectedSlot = clamp(root.getInt("Selected"), 0, 8);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 身体背包还原失败",
					ExistenceOrNothingness.MOD_ID, t);
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 虚影标记 / 拾取新物品
	// ------------------------------------------------------------------

	public static boolean isPeak(ItemStack stack) {
		return stack != null && !stack.isEmpty() && stack.hasNbt()
				&& stack.getNbt().getBoolean(PEAK_TAG);
	}

	/** 虚影物品和铃本身都不允许丢出 / 放进非玩家容器。 */
	public static boolean isLocked(ItemStack stack) {
		return isPeak(stack) || (stack != null && !stack.isEmpty()
				&& stack.getItem() instanceof SoulBellItem);
	}

	public static void tagPeak(ItemStack stack) {
		if (stack != null && !stack.isEmpty()) {
			stack.getOrCreateNbt().putBoolean(PEAK_TAG, true);
		}
	}

	public static void stripPeak(ItemStack stack) {
		if (stack != null && !stack.isEmpty() && stack.hasNbt()) {
			stack.getNbt().remove(PEAK_TAG);
		}
	}

	/**
	 * 收走玩家当前身上「不是虚影、也不是铃」的物品。
	 * 5 分钟里新捡到的东西要保留，不能跟着巅峰背包一起消失。
	 */
	public static List<ItemStack> collectExtras(ServerPlayerEntity player) {
		List<ItemStack> extras = new ArrayList<>();
		if (player == null) {
			return extras;
		}
		PlayerInventory inventory = player.getInventory();
		for (int i = 0; i < inventory.size(); i++) {
			ItemStack stack = inventory.getStack(i);
			if (!stack.isEmpty() && !isPeak(stack) && !(stack.getItem() instanceof SoulBellItem)) {
				extras.add(stack.copy());
			}
		}
		ItemStack cursor = player.currentScreenHandler == null
				? ItemStack.EMPTY
				: player.currentScreenHandler.getCursorStack();
		if (!cursor.isEmpty()) {
			if (isPeak(cursor)) {
				// 虚影物品直接清掉
				player.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
			} else if (!(cursor.getItem() instanceof SoulBellItem)) {
				// 新捡到的普通物品保留
				extras.add(cursor.copy());
				player.currentScreenHandler.setCursorStack(ItemStack.EMPTY);
			}
			// 铃留在光标上：它是锚点，不能被当成新物品收走
		}
		return extras;
	}

	/** 把新捡到的物品塞回背包；塞不下的掉在脚下。 */
	public static void insertExtras(ServerPlayerEntity player, List<ItemStack> extras) {
		if (player == null || extras == null || extras.isEmpty()) {
			return;
		}
		for (ItemStack stack : extras) {
			if (stack == null || stack.isEmpty()) {
				continue;
			}
			stripPeak(stack);
			if (!player.getInventory().insertStack(stack)) {
				player.dropItem(stack, false);
			}
		}
	}

	/** 在玩家背包里找铃的槽位；找不到返回 -1。 */
	public static int findBellSlot(ServerPlayerEntity player) {
		if (player == null) {
			return -1;
		}
		PlayerInventory inventory = player.getInventory();
		if (inventory.getMainHandStack().getItem() instanceof SoulBellItem) {
			return inventory.selectedSlot;
		}
		if (inventory.getStack(40).getItem() instanceof SoulBellItem) {
			return 40;
		}
		for (int i = 0; i < 36; i++) {
			if (inventory.getStack(i).getItem() instanceof SoulBellItem) {
				return i;
			}
		}
		return -1;
	}

	// ------------------------------------------------------------------
	// 编解码
	// ------------------------------------------------------------------

	private static String encodeNbt(NbtCompound nbt) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			NbtIo.write(nbt, out);
		}
		return Base64.getEncoder().encodeToString(bytes.toByteArray());
	}

	private static NbtCompound decodeNbt(String data) {
		if (data == null || data.isEmpty()) {
			return null;
		}
		try {
			byte[] bytes = Base64.getDecoder().decode(data);
			try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
				return NbtIo.read(in);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 身体快照解码失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}
}
