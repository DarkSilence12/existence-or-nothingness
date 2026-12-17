package he.skill;

import com.xie.smfs.manager.GhostDomainManager;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无我代打期间「借」用玩家其他厉鬼的技能。
 *
 * <h2>规则</h2>
 * <ul>
 *   <li>只有<b>鬼在替你打</b>的时候才借：V 失我 / G 丢失自我 / 60 秒丢失自我，
 *       三处代打循环各调一次 {@link #tick}；</li>
 *   <li>每 {@link #INTERVAL} tick（1 秒）借一次，按 {@link #ORDER} 轮转，
 *       所以一次 6 秒的失我能借到 1~2 门，12 秒的丢失自我能借到 3 门左右；</li>
 *   <li>只借<b>一次性、目标明确</b>的技能：无念断念 / 无形抹除 / 无形放逐 / 无念沉寂。
 *       失明、断听是「域开关」，借了会每秒开开关关，反而乱；J 袭击本身是普通攻击，
 *       代打每 0.5 秒已经在打，不重复叠。</li>
 *   <li>全部走各自控制器的原判定：等级、技能冷却、复苏值、操作失灵一个都不跳过。
 *       唯一放宽的是「必须张着鬼域」——无我鬼自己没有域，代打时也常常不开域。</li>
 * </ul>
 *
 * <p>轮转游标按玩家记，掉线/重进从头发车，不需要持久化。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoBorrowedSkills {

	/** 借技间隔（tick）。 */
	public static final int INTERVAL = 20;

	/** 轮转顺序：先控制、后抹除，最后才是范围封印。 */
	private static final int ORDER = 4;

	private static final int SLOT_BREAK = 0;
	private static final int SLOT_ERASE = 1;
	private static final int SLOT_BANISH = 2;
	private static final int SLOT_SILENCE = 3;

	/** 各自控制器里的冷却键，先在借之前问一句，冷却中的直接跳过。 */
	private static final String KEY_BREAK = "eon_wunian_break";
	private static final String KEY_ERASE = "eon_wuxing_erase";
	private static final String KEY_BANISH = "eon_wuxing_banish";
	private static final String KEY_SILENCE = "eon_wunian_silence";

	/** uuid -> 下一次从哪一门开始试。 */
	private static final Map<UUID, Integer> CURSOR = new HashMap<>();

	private WuwoBorrowedSkills() {
	}

	/**
	 * 代打每 tick 调一次；内部自己按 {@link #INTERVAL} 节流。
	 *
	 * @param target 代打当前锁定的目标，可以为 null（范围技不挑目标）
	 * @param ticks  代打剩余 tick（用作节流基准，三处代打各自传自己的计数）
	 */
	public static void tick(ServerPlayerEntity player, LivingEntity target, int ticks) {
		if (player == null) {
			return;
		}
		if (ticks % INTERVAL != 0) {
			return;
		}
		int start = CURSOR.getOrDefault(player.getUuid(), 0);
		for (int i = 0; i < ORDER; i++) {
			int slot = (start + i) % ORDER;
			if (cast(slot, player, target)) {
				CURSOR.put(player.getUuid(), (slot + 1) % ORDER);
				return;
			}
		}
	}

	/** 试一门；能放就放掉并返回 true。 */
	private static boolean cast(int slot, ServerPlayerEntity player, LivingEntity target) {
		switch (slot) {
			case SLOT_BREAK -> {
				if (!ready(player, WunianSkillController.ghostLevel(player),
						WunianSkillController.LV_BREAK, KEY_BREAK)) {
					return false;
				}
				if (target == null || !WunianAttackRules.hasThought(target)) {
					return false;
				}
				WunianSkillController.castBreakOn(player, target);
				announce(player, "无念·断念");
				return true;
			}
			case SLOT_ERASE -> {
				if (!ready(player, WuxingSkillController.ghostLevel(player),
						WuxingSkillController.LV_ERASE, KEY_ERASE)) {
					return false;
				}
				if (target == null || !WuxingAttackRules.canPlayerAttack(target)) {
					return false;
				}
				WuxingSkillController.castEraseOn(player, target);
				announce(player, "无形·抹除");
				return true;
			}
			case SLOT_BANISH -> {
				if (!ready(player, WuxingSkillController.ghostLevel(player),
						WuxingSkillController.LV_BANISH, KEY_BANISH)) {
					return false;
				}
				if (target == null || !WuxingAttackRules.canPlayerAttack(target)) {
					return false;
				}
				WuxingSkillController.castBanishOn(player, target);
				announce(player, "无形·放逐");
				return true;
			}
			case SLOT_SILENCE -> {
				if (!ready(player, WunianSkillController.ghostLevel(player),
						WunianSkillController.LV_SILENCE, KEY_SILENCE)) {
					return false;
				}
				WunianSkillController.castSilence(player);
				announce(player, "无念·沉寂");
				return true;
			}
			default -> {
				return false;
			}
		}
	}

	/** 驾驭够、等级够、不在冷却。 */
	private static boolean ready(ServerPlayerEntity player, int ghostLevel,
								 int needLevel, String cooldownKey) {
		if (ghostLevel < needLevel) {
			return false;
		}
		try {
			return !GhostDomainManager.isSkillOnCooldown(player, cooldownKey);
		} catch (Throwable t) {
			// 本体冷却系统出问题时，宁可这次不借，也不要丢异常出去
			return false;
		}
	}

	/** 借到手的一句提示（灰色 actionbar，别盖掉伤害数字）。 */
	private static void announce(ServerPlayerEntity player, String skill) {
		player.sendMessage(Text.literal("§8无我借技：§7" + skill), true);
	}

	/** 玩家掉线 / 换存档：把游标丢掉。 */
	public static void forget(UUID id) {
		if (id != null) {
			CURSOR.remove(id);
		}
	}

	public static void clear() {
		CURSOR.clear();
	}
}
