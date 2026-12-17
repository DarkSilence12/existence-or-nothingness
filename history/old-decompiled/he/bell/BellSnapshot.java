package he.bell;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.effect.MusicBoxCurseEffect;
import com.xie.smfs.registry.ModEffects;
import he.ExistenceOrNothingness;
import he.item.SoulBellItem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import net.minecraft.class_1291;
import net.minecraft.class_1293;
import net.minecraft.class_1661;
import net.minecraft.class_1799;
import net.minecraft.class_2487;
import net.minecraft.class_2499;
import net.minecraft.class_2507;
import net.minecraft.class_2520;
import net.minecraft.class_2960;
import net.minecraft.class_3222;
import net.minecraft.class_7923;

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
	public static String encode(class_3222 player) {
		if (player == null) {
			return null;
		}
		try {
			class_2487 root = new class_2487();

			class_1661 inventory = player.method_31548();
			class_2499 items = new class_2499();
			for (int i = 0; i < inventory.method_5439(); i++) {
				class_1799 stack = inventory.method_5438(i);
				if (stack.method_7909() instanceof SoulBellItem) {
					stack = class_1799.field_8037;
				}
				items.add(stack.method_7953(new class_2487()));
			}
			root.method_10566("Inv", items);
			root.method_10569("Selected", inventory.field_7545);

			root.method_10549("Health", player.method_6032());
			root.method_10549("Absorption", player.method_6067());
			root.method_10569("Food", player.method_7344().method_7586());
			root.method_10549("Saturation", player.method_7344().method_7589());
			root.method_10549("Exhaustion", player.method_7344().method_35219());
			root.method_10569("XpLevel", player.field_7520);
			root.method_10569("XpTotal", player.field_7495);
			root.method_10548("XpProgress", player.field_7510);
			root.method_10569("Air", player.method_5669());
			root.method_10569("Fire", player.method_20802());

			class_2487 spirit = PlayerEvents.getSpiritAttributes(player);
			class_2487 panel = new class_2487();
			if (spirit != null) {
				for (String key : PANEL_KEYS) {
					if (spirit.method_10545(key)) {
						panel.method_10566(key, spirit.method_10580(key).method_10707());
					}
				}
			}
			root.method_10566("Panel", panel);

			// 全量玩家 NBT：自定义标签 / 属性修饰 / 队伍 / 计分板 / 配方书 / 其它模组的
			// 持久化键都在这里。应用时会过滤掉位置、身份、游戏模式、末影箱等危险字段。
			//
			// 状态效果**必须**从这里取，不能另外调一次 player.getStatusEffects()：
			// 上面 getSpiritAttributes() 会触发本体重算，等写 Full 时效果集合已经变了，
			// 两次采样会不一致（实测出现过 Effects 2 条、ActiveEffects 3 条，
			// 多出来的那条正是八音盒诅咒 —— 记录时漏掉、还原时又被 applyFull 丢弃）。
			class_2487 full = player.method_5647(new class_2487());
			root.method_10566("Full", full);
			root.method_10566("Effects", full.method_10554("ActiveEffects", class_2520.field_33260).method_10612());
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
	public static boolean apply(class_3222 player, String data, boolean tagPeak) {
		if (player == null) {
			return false;
		}
		class_2487 root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		class_1661 inventory = player.method_31548();
		// 先验背包段：老版本记的巅峰 / NBT 被截断时没有 Inv，或者条数不够（旧格式只存 36 格主背包）。
		// 以前这里是「先清空、再按 items 回填」：没有 Inv / 条数不够 就会把护甲、副手甚至整包清空。
		// 现在条数必须够填满整个背包才允许应用，否则背包保持不动。
		class_2499 items = root.method_10554("Inv", class_2520.field_33260);
		if (items.size() < inventory.method_5439()) {
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 快照背包段不完整（{}/{} 格），拒绝应用（背包保持不动）：{}",
					ExistenceOrNothingness.MOD_ID, items.size(), inventory.method_5439(),
					player.method_5477().getString());
			return false;
		}
		// 应用过程出错要能把背包放回原样：先留一份备份
		class_1799[] backup = new class_1799[inventory.method_5439()];
		for (int i = 0; i < inventory.method_5439(); i++) {
			backup[i] = inventory.method_5438(i).method_7972();
		}
		try {
			for (int i = 0; i < inventory.method_5439(); i++) {
				inventory.method_5447(i, class_1799.field_8037);
			}
			for (int i = 0; i < inventory.method_5439() && i < items.size(); i++) {
				class_1799 stack = class_1799.method_7915(items.method_10602(i));
				if (stack.method_7909() instanceof SoulBellItem) {
					stack = class_1799.field_8037;
				}
				if (!stack.method_7960() && tagPeak) {
					tagPeak(stack);
				}
				inventory.method_5447(i, stack);
			}
			inventory.field_7545 = clamp(root.method_10550("Selected"), 0, 8);

			// 先还原面板（maxHealth 等），再设置生命，避免被旧上限截断
			applyPanel(player, root.method_10562("Panel"));
			applyVitals(player, root);
			applyEffects(player, root, false);

			// 全量 NBT：属性、标签、计分板、队伍、配方书、其它模组持久化键。
			// 属性/效果会互相影响，所以放在效果之后；读完再压一次面板和生命。
			class_2487 full = root.method_10562("Full");
			if (full != null && !full.method_10541().isEmpty()) {
				applyFull(player, root, tagPeak, true);
				applyPanel(player, root.method_10562("Panel"));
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
					inventory.method_5447(i, backup[i] == null ? class_1799.field_8037 : backup[i]);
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
	public static boolean applyRescue(class_3222 player, String data) {
		if (player == null) {
			return false;
		}
		class_2487 root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		try {
			applyPanel(player, root.method_10562("Panel"));
			applyVitals(player, root);
			applyEffects(player, root, true);
			class_2487 full = root.method_10562("Full");
			if (full != null && !full.method_10541().isEmpty()) {
				applyFull(player, root, false, false);
				applyPanel(player, root.method_10562("Panel"));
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
	private static void applyVitals(class_3222 player, class_2487 root) {
		float health = (float) root.method_10574("Health");
		player.method_6033(Math.max(1.0F, Math.min(player.method_6063(), health)));
		player.method_6073((float) root.method_10574("Absorption"));
		player.method_7344().method_7580(root.method_10550("Food"));
		player.method_7344().method_7581((float) root.method_10574("Saturation"));
		player.method_7344().method_35218((float) root.method_10574("Exhaustion"));
		player.field_7520 = root.method_10550("XpLevel");
		player.field_7495 = root.method_10550("XpTotal");
		player.field_7510 = root.method_10583("XpProgress");
		player.method_5855(root.method_10550("Air"));
		player.method_20803(root.method_10550("Fire"));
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
	private static void applyEffects(class_3222 player, class_2487 root,
									 boolean skipSpectatorCurses) {
		safelyRemoveMusicBox(player);
		player.method_6012();
		class_2499 effects = root.method_10554("Effects", class_2520.field_33260);
		List<class_1293> normal = new ArrayList<>();
		class_1293 musicBox = null;
		for (int i = 0; i < effects.size(); i++) {
			class_1293 effect = class_1293.method_5583(effects.method_10602(i));
			if (effect == null) {
				continue;
			}
			if (skipSpectatorCurses && isSpectatorCurse(effect.method_5579())) {
				continue;
			}
			if (isMusicBoxCurse(effect.method_5579())) {
				musicBox = withMinDuration(effect);
				continue;
			}
			normal.add(effect);
		}
		for (class_1293 effect : normal) {
			player.method_6092(effect);
		}
		if (musicBox != null) {
			player.method_6092(musicBox);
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
	private static boolean isMusicBoxCurse(class_1291 type) {
		if (type == null) {
			return false;
		}
		try {
			return type == ModEffects.MUSIC_BOX_CURSE;
		} catch (Throwable t) {
			return "effect.smfs.music_box_curse".equals(type.method_5567());
		}
	}

	/** 把八音盒诅咒的剩余时长抬到安全窗下限。 */
	private static class_1293 withMinDuration(class_1293 effect) {
		if (effect.method_5584() >= MUSIC_BOX_MIN_TICKS) {
			return effect;
		}
		return new class_1293(effect.method_5579(), MUSIC_BOX_MIN_TICKS,
				effect.method_5578(), effect.method_5591(),
				effect.method_5581(), effect.method_5592());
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
	private static void reapplyEffects(class_3222 player, class_2487 root,
									   boolean skipSpectatorCurses) {
		if (player == null || root == null) {
			return;
		}
		class_2499 effects = root.method_10554("Effects", class_2520.field_33260);
		class_1293 musicBox = null;
		for (int i = 0; i < effects.size(); i++) {
			class_1293 saved = class_1293.method_5583(effects.method_10602(i));
			if (saved == null) {
				continue;
			}
			if (skipSpectatorCurses && isSpectatorCurse(saved.method_5579())) {
				continue;
			}
			// 八音盒诅咒留到最后单独处理，避免被这里的补写逻辑顺带移除
			if (isMusicBoxCurse(saved.method_5579())) {
				musicBox = saved;
				continue;
			}
			class_1293 current = player.method_6112(saved.method_5579());
			if (current == null) {
				player.method_6092(saved);
				continue;
			}
			// 回调类诅咒被 readNbt 降级成裸效果时，用快照里的等级/时长覆盖回来
			if (current.method_5578() != saved.method_5578()
					|| current.method_5584() < saved.method_5584()) {
				current.method_5590(saved);
			}
		}
		if (musicBox != null) {
			class_1293 current = player.method_6112(musicBox.method_5579());
			if (current == null) {
				player.method_6092(withMinDuration(musicBox));
			} else if (current.method_5584() < MUSIC_BOX_MIN_TICKS) {
				player.method_6092(withMinDuration(musicBox));
			}
		}
	}

	private static void safelyRemoveMusicBox(class_3222 player) {
		try {
			MusicBoxCurseEffect.safelyRemoveEffect(player);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 安全移除八音盒诅咒失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	/** 会不会把玩家拉进旁观的诅咒。 */
	private static boolean isSpectatorCurse(class_1291 effect) {
		if (effect == null) {
			return false;
		}
		class_2960 id = class_7923.field_41174.method_10221(effect);
		if (id == null || !"smfs".equals(id.method_12836())) {
			return false;
		}
		String path = id.method_12832();
		return path.contains("illusion") || path.contains("dream") || path.contains("spectator");
	}

	/** 调试：列出玩家当前身上的效果（不是快照里的）。 */
	public static List<String> currentEffectNames(class_3222 player) {
		List<String> names = new ArrayList<>();
		if (player == null) {
			return names;
		}
		for (class_1293 effect : player.method_6026()) {
			class_2960 id = class_7923.field_41174.method_10221(effect.method_5579());
			names.add((id == null ? "unknown" : id.toString())
					+ " " + (effect.method_5584() / 20) + "s");
		}
		return names;
	}

	/** 调试：列出快照里记录的效果（id + 剩余秒数），确认诅咒有没有被记进去。 */
	public static List<String> effectNames(String data) {
		List<String> names = new ArrayList<>();
		class_2487 root = decodeNbt(data);
		if (root == null) {
			return names;
		}
		class_2499 effects = root.method_10554("Effects", class_2520.field_33260);
		for (int i = 0; i < effects.size(); i++) {
			class_1293 effect = class_1293.method_5583(effects.method_10602(i));
			if (effect == null) {
				continue;
			}
			class_2960 id = class_7923.field_41174.method_10221(effect.method_5579());
			names.add((id == null ? "unknown" : id.toString())
					+ " " + (effect.method_5584() / 20) + "s");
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
		class_2487 root = decodeNbt(data);
		if (root == null) {
			return names;
		}
		class_2499 effects = root.method_10554("Effects", class_2520.field_33260);
		for (int i = 0; i < effects.size(); i++) {
			class_1293 effect = class_1293.method_5583(effects.method_10602(i));
			if (effect == null) {
				continue;
			}
			class_2960 id = class_7923.field_41174.method_10221(effect.method_5579());
			if (id == null || "minecraft".equals(id.method_12836())) {
				continue;
			}
			names.add(id + " " + (effect.method_5584() / 20) + "s");
		}
		return names;
	}

	private static void clampHealth(class_3222 player, class_2487 root) {
		float health = (float) root.method_10574("Health");
		player.method_6033(Math.max(1.0F, Math.min(player.method_6063(), health)));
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
	private static void applyFull(class_3222 player, class_2487 root,
								  boolean tagPeak, boolean includeInventory) {
		if (player == null || root == null) {
			return;
		}
		class_2487 full = root.method_10562("Full");
		if (full == null || full.method_10541().isEmpty()) {
			return;
		}
		class_2487 overlay = player.method_5647(new class_2487());
		for (String key : full.method_10541()) {
			if (isKeepCurrent(key, includeInventory)) {
				continue;
			}
			if ("Inventory".equals(key)) {
				overlay.method_10566("Inventory", sanitizeInventory(
						full.method_10554("Inventory", class_2520.field_33260), tagPeak));
				continue;
			}
			overlay.method_10566(key, full.method_10580(key).method_10707());
		}
		// 效果由 applyEffects 用 addStatusEffect 逐条加（带 onApplied 回调）。
		// 注意本体的键是 ActiveEffects（大写 A）；这里把它从 overlay 去掉，
		// 否则 readNbt 会直接往 map 里 put 当前/快照效果，覆盖掉刚加的回调效果。
		overlay.method_10551("ActiveEffects");
		player.method_5651(overlay);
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
	private static class_2499 sanitizeInventory(class_2499 raw, boolean tagPeak) {
		class_2499 clean = new class_2499();
		if (raw == null) {
			return clean;
		}
		for (int i = 0; i < raw.size(); i++) {
			class_2487 compound = raw.method_10602(i);
			class_1799 stack = class_1799.method_7915(compound);
			if (stack.method_7909() instanceof SoulBellItem) {
				continue;
			}
			if (tagPeak && !stack.method_7960()) {
				tagPeak(stack);
				class_2487 itemNbt = stack.method_7953(new class_2487());
				itemNbt.method_10567("Slot", compound.method_10571("Slot"));
				clean.add(itemNbt);
			} else {
				clean.add(compound.method_10553());
			}
		}
		return clean;
	}

	/**
	 * 只还原面板（鬼槽 + 灵异属性），不动背包/生命。
	 * 旁观救援用这个，避免碰玩家的背包。
	 */
	public static boolean applyPanelOnly(class_3222 player, String data) {
		if (player == null) {
			return false;
		}
		class_2487 root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		applyPanel(player, root.method_10562("Panel"));
		return true;
	}

	/** 只还原生命/饱食/经验等 vitals（旁观救援旧入口；背包不动）。 */
	public static boolean applyVitalsOnly(class_3222 player, String data) {
		if (player == null) {
			return false;
		}
		class_2487 root = decodeNbt(data);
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

	private static void applyPanel(class_3222 player, class_2487 panel) {
		if (panel == null || panel.method_10541().isEmpty()) {
			return;
		}
		class_2487 current = PlayerEvents.getSpiritAttributes(player);
		if (current == null) {
			current = new class_2487();
		}
		for (String key : PANEL_KEYS) {
			if (panel.method_10545(key)) {
				current.method_10566(key, panel.method_10580(key).method_10707());
			}
		}
		PlayerEvents.setSpiritAttributes(player, current);
		PlayerEvents.syncAttributesFromNbt(player, current);
	}

	// ------------------------------------------------------------------
	// 面板工具（虚弱 / 永久 10%）
	// ------------------------------------------------------------------

	/** 只把面板字段编码成 Base64，用于虚弱前后还原。 */
	public static String encodePanel(class_3222 player) {
		if (player == null) {
			return null;
		}
		try {
			class_2487 spirit = PlayerEvents.getSpiritAttributes(player);
			class_2487 panel = new class_2487();
			if (spirit != null) {
				for (String key : SPIRIT_KEYS) {
					if (spirit.method_10545(key)) {
						panel.method_10566(key, spirit.method_10580(key).method_10707());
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

	public static boolean applyPanelData(class_3222 player, String data) {
		if (player == null) {
			return false;
		}
		class_2487 panel = decodeNbt(data);
		if (panel == null) {
			return false;
		}
		applyPanel(player, panel);
		return true;
	}

	/** 虚弱：灵异强度上限、当前值、灵异伤害三样 ×0.5。 */
	public static void halveSpirit(class_3222 player) {
		scaleCurrentPanel(player,
				new String[]{"maxSpirit", "currentSpirit", "spiritDamage"}, 0.5D);
	}

	/** 永久 10%：本体每次重算面板后，把面板七项再压 0.9。 */
	public static void applyTenPercent(class_3222 player) {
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
	public static void applyRescuePenalty(class_3222 player) {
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

	private static void scaleCurrentPanel(class_3222 player, String[] keys, double factor) {
		if (player == null) {
			return;
		}
		class_2487 current = PlayerEvents.getSpiritAttributes(player);
		if (current == null) {
			return;
		}
		for (String key : keys) {
			if (current.method_10545(key)) {
				current.method_10549(key, current.method_10574(key) * factor);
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
		class_2487 root = decodeNbt(data);
		if (root == null) {
			return null;
		}
		class_2487 panel = root.method_10562("Panel");
		if (panel.method_10541().isEmpty()) {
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
			if (panel.method_10545(key)) {
				panel.method_10549(key, panel.method_10574(key) * factor);
			}
		}
		root.method_10566("Panel", panel);
		try {
			return encodeNbt(root);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 巅峰面板缩放失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	/** 只还原背包（死亡时用；生命/效果交给正常死亡流程）。 */
	public static boolean restoreInventory(class_3222 player, String data) {
		if (player == null) {
			return false;
		}
		class_2487 root = decodeNbt(data);
		if (root == null) {
			return false;
		}
		try {
			class_1661 inventory = player.method_31548();
			for (int i = 0; i < inventory.method_5439(); i++) {
				inventory.method_5447(i, class_1799.field_8037);
			}
			class_2499 items = root.method_10554("Inv", class_2520.field_33260);
			for (int i = 0; i < inventory.method_5439() && i < items.size(); i++) {
				class_1799 stack = class_1799.method_7915(items.method_10602(i));
				if (stack.method_7909() instanceof SoulBellItem) {
					stack = class_1799.field_8037;
				}
				inventory.method_5447(i, stack);
			}
			inventory.field_7545 = clamp(root.method_10550("Selected"), 0, 8);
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

	public static boolean isPeak(class_1799 stack) {
		return stack != null && !stack.method_7960() && stack.method_7985()
				&& stack.method_7969().method_10577(PEAK_TAG);
	}

	/** 虚影物品和铃本身都不允许丢出 / 放进非玩家容器。 */
	public static boolean isLocked(class_1799 stack) {
		return isPeak(stack) || (stack != null && !stack.method_7960()
				&& stack.method_7909() instanceof SoulBellItem);
	}

	public static void tagPeak(class_1799 stack) {
		if (stack != null && !stack.method_7960()) {
			stack.method_7948().method_10556(PEAK_TAG, true);
		}
	}

	public static void stripPeak(class_1799 stack) {
		if (stack != null && !stack.method_7960() && stack.method_7985()) {
			stack.method_7969().method_10551(PEAK_TAG);
		}
	}

	/**
	 * 收走玩家当前身上「不是虚影、也不是铃」的物品。
	 * 5 分钟里新捡到的东西要保留，不能跟着巅峰背包一起消失。
	 */
	public static List<class_1799> collectExtras(class_3222 player) {
		List<class_1799> extras = new ArrayList<>();
		if (player == null) {
			return extras;
		}
		class_1661 inventory = player.method_31548();
		for (int i = 0; i < inventory.method_5439(); i++) {
			class_1799 stack = inventory.method_5438(i);
			if (!stack.method_7960() && !isPeak(stack) && !(stack.method_7909() instanceof SoulBellItem)) {
				extras.add(stack.method_7972());
			}
		}
		class_1799 cursor = player.field_7512 == null
				? class_1799.field_8037
				: player.field_7512.method_34255();
		if (!cursor.method_7960()) {
			if (isPeak(cursor)) {
				// 虚影物品直接清掉
				player.field_7512.method_34254(class_1799.field_8037);
			} else if (!(cursor.method_7909() instanceof SoulBellItem)) {
				// 新捡到的普通物品保留
				extras.add(cursor.method_7972());
				player.field_7512.method_34254(class_1799.field_8037);
			}
			// 铃留在光标上：它是锚点，不能被当成新物品收走
		}
		return extras;
	}

	/** 把新捡到的物品塞回背包；塞不下的掉在脚下。 */
	public static void insertExtras(class_3222 player, List<class_1799> extras) {
		if (player == null || extras == null || extras.isEmpty()) {
			return;
		}
		for (class_1799 stack : extras) {
			if (stack == null || stack.method_7960()) {
				continue;
			}
			stripPeak(stack);
			if (!player.method_31548().method_7394(stack)) {
				player.method_7328(stack, false);
			}
		}
	}

	/** 在玩家背包里找铃的槽位；找不到返回 -1。 */
	public static int findBellSlot(class_3222 player) {
		if (player == null) {
			return -1;
		}
		class_1661 inventory = player.method_31548();
		if (inventory.method_7391().method_7909() instanceof SoulBellItem) {
			return inventory.field_7545;
		}
		if (inventory.method_5438(40).method_7909() instanceof SoulBellItem) {
			return 40;
		}
		for (int i = 0; i < 36; i++) {
			if (inventory.method_5438(i).method_7909() instanceof SoulBellItem) {
				return i;
			}
		}
		return -1;
	}

	// ------------------------------------------------------------------
	// 编解码
	// ------------------------------------------------------------------

	private static String encodeNbt(class_2487 nbt) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			class_2507.method_10628(nbt, out);
		}
		return Base64.getEncoder().encodeToString(bytes.toByteArray());
	}

	private static class_2487 decodeNbt(String data) {
		if (data == null || data.isEmpty()) {
			return null;
		}
		try {
			byte[] bytes = Base64.getDecoder().decode(data);
			try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
				return class_2507.method_10627(in);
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
