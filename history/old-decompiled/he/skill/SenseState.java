package he.skill;

import he.registry.ModEffects;
import net.minecraft.class_1291;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1309;
import net.minecraft.class_1657;

/**
 * 视力 / 听力的统一状态与判定。
 *
 * <p>本模组只保留两条「感官损失」效果，被动副作用和鬼域技能共用同一条：
 * <ul>
 *   <li>{@link ModEffects#WUSHI_BLINDNESS}：视力损失（玩家 1~10 级）；</li>
 *   <li>{@link ModEffects#WUWEN_DEAFNESS}：听力损失（玩家 1~10 级）。</li>
 * </ul>
 *
 * <h2>十级才算「失去」</h2>
 * 所有判定（无视鬼能不能袭击、无闻鬼能不能打、铃能不能召回）都只认
 * <b>10 级</b>（amplifier 9）。1~9 级只是逐渐变差，仍然算「有视力 / 有听力」。
 * 原版失明、本体失聪药水也在这里归一化：
 * <ul>
 *   <li>原版 {@code blindness} amplifier ≥ 9 → 失去视力；</li>
 *   <li>本体 {@code smfs:deafness} 是二元失聪 → 直接视为失去听力。</li>
 * </ul>
 *
 * <h2>玩家 / 生物分开写</h2>
 * 玩家用本模组效果（客户端按等级渲染画面和音量）；
 * 普通生物用原版失明（AI 会真的看不见），不额外挂本模组效果，
 * 避免同一件事在 HUD 上出现两条 buff。
 *
 * @author 长河
 * @license MIT
 */
public final class SenseState {

	/** 感官等级上限。 */
	public static final int MAX_LEVEL = 10;

	/** 判定「失去」的等级；1~9 级仍然算拥有。 */
	public static final int LOST_LEVEL = 10;

	/** 效果刷新时长：盖过每秒一次的刷新。 */
	private static final int REFRESH_TICKS = 100;

	private SenseState() {
	}

	// ------------------------------------------------------------------
	// 判定
	// ------------------------------------------------------------------

	/** 当前视力损失等级（1~10）；0 = 没有损失。 */
	public static int visionLevel(class_1309 entity) {
		if (entity == null) {
			return 0;
		}
		int level = Math.max(
				effectLevel(entity, ModEffects.WUSHI_BLINDNESS),
				effectLevel(entity, class_1294.field_5919));
		return Math.min(MAX_LEVEL, level);
	}

	/** 是否还拥有视力：只有 10 级损失才算失去。 */
	public static boolean hasVision(class_1309 entity) {
		return entity != null && entity.method_5805() && visionLevel(entity) < LOST_LEVEL;
	}

	/** 当前听力损失等级（1~10）；0 = 没有损失。本体失聪药水按 10 级算。 */
	public static int hearingLevel(class_1309 entity) {
		if (entity == null) {
			return 0;
		}
		int level = effectLevel(entity, ModEffects.WUWEN_DEAFNESS);
		if (entity.method_6059(com.xie.smfs.registry.ModEffects.DEAFNESS)) {
			level = Math.max(level, LOST_LEVEL);
		}
		return Math.min(MAX_LEVEL, level);
	}

	/** 是否还拥有听力：只有 10 级损失（或本体失聪 / 主音量 0）才算失去。 */
	public static boolean hasHearing(class_1309 entity) {
		if (entity == null || !entity.method_5805()) {
			return false;
		}
		if (hearingLevel(entity) >= LOST_LEVEL) {
			return false;
		}
		return !(entity instanceof class_1657 player) || !WuwenHearing.isSoundOff(player);
	}

	// ------------------------------------------------------------------
	// 写入
	// ------------------------------------------------------------------

	/** 写视力损失：玩家用本模组效果，普通生物用原版失明。 */
	public static void applyVision(class_1309 entity, int level, boolean showIcon) {
		if (entity == null) {
			return;
		}
		int lv = clampLevel(level);
		if (entity instanceof class_1657) {
			setEffect(entity, ModEffects.WUSHI_BLINDNESS, lv, REFRESH_TICKS, showIcon);
		} else {
			// 普通生物没有 HUD，原版失明才会让 AI 真的看不见
			setEffect(entity, class_1294.field_5919, lv, REFRESH_TICKS, false);
		}
	}

	/** 清掉本模组写入的视力损失；玩家身上的原版失明不碰。 */
	public static void clearVision(class_1309 entity) {
		if (entity == null) {
			return;
		}
		entity.method_6016(ModEffects.WUSHI_BLINDNESS);
		if (!(entity instanceof class_1657)) {
			// 普通生物的失明是本模组写的（玩家侧只写自定义效果）
			entity.method_6016(class_1294.field_5919);
		}
	}

	/** 写听力损失（只对玩家有画面 / 音量意义，生物只当标记）。 */
	public static void applyHearing(class_1309 entity, int level, boolean showIcon) {
		if (entity == null) {
			return;
		}
		setEffect(entity, ModEffects.WUWEN_DEAFNESS, clampLevel(level), REFRESH_TICKS, showIcon);
	}

	/** 清掉听力损失。 */
	public static void clearHearing(class_1309 entity) {
		if (entity != null) {
			entity.method_6016(ModEffects.WUWEN_DEAFNESS);
		}
	}

	// ------------------------------------------------------------------
	// 内部
	// ------------------------------------------------------------------

	private static int clampLevel(int level) {
		return Math.max(1, Math.min(MAX_LEVEL, level));
	}

	private static int effectLevel(class_1309 entity, class_1291 effect) {
		class_1293 instance = entity.method_6112(effect);
		return instance == null ? 0 : instance.method_5578() + 1;
	}

	/**
	 * 写一条带等级的效果。
	 *
	 * <p>原版 {@code addStatusEffect} 只会升不会降，所以等级要下降时
	 * 必须先移除再补；等级相同且时间还够时不重复写。
	 */
	private static void setEffect(class_1309 entity, class_1291 effect, int level,
								  int ticks, boolean showIcon) {
		int amp = Math.max(0, Math.min(MAX_LEVEL - 1, level - 1));
		class_1293 current = entity.method_6112(effect);
		if (current != null && current.method_5578() == amp
				&& current.method_5584() > Math.max(40, ticks - 40)) {
			return;
		}
		if (current != null && current.method_5578() > amp) {
			entity.method_6016(effect);
		}
		entity.method_6092(new class_1293(
				effect, Math.max(20, ticks), amp, false, false, showIcon));
	}
}
