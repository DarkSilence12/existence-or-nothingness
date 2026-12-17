package he.item;

import he.ExistenceOrNothingness;
import com.xie.smfs.item.BaseGhostEyeItem;
import net.minecraft.client.item.TooltipContext;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.world.World;

import java.util.List;

/**
 * 无我鬼 —— 驾驭物本体（物品形态，格式与本体鬼眼物品一致）。
 *
 * <p><b>只有虚无异类能驾驭</b>：右键时先看 {@code AnomalyEffects.isAnomaly}，
 * 普通玩家会被直接拒绝，绑定流程整个不跑。
 *
 * <p>数值：强度 3200 / 抗性 100 / 力量 120 / 理智 150 / 复苏因子 0.5。
 * 强度是它唯一的判定尺子（抹除意识的时长、对撞都靠它），所以给到五只里第二高；
 * 理智最低、复苏因子最高 —— 自我最先崩。
 *
 * @author 长河
 * @license MIT
 */
public class WuwoGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT =
			"item." + ExistenceOrNothingness.MOD_ID + ".wuwo_ghost";

	public WuwoGhostItem(Settings settings) {
		// 强度 3200 / 抗性 100 / 力量 120 / 理智 150 / 复苏因子 0.5
		super(settings, 3200, 100, 120, 150, 0.5);
	}

	/**
	 * 驾驭入口：非虚无异类一律拒绝。
	 *
	 * <p>只在服务端判断——客户端读不到服务端的异类标签。
	 */
	@Override
	public TypedActionResult<ItemStack> use(World world, PlayerEntity player, Hand hand) {
		if (!world.isClient && !he.ritual.AnomalyEffects.isAnomaly(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wuwo.need_anomaly")
					.formatted(Formatting.RED), true);
			return TypedActionResult.fail(player.getStackInHand(hand));
		}
		return super.use(world, player, hand);
	}

	@Override
	public Text getName(ItemStack stack) {
		return Text.translatable(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.WUWO_GHOST;
	}

	@Override
	protected Text getBindSuccessMessage(int slot) {
		return Text.translatable(LANG_ROOT + ".bind_success");
	}

	@Override
	protected void sendSlotsFullMessage(PlayerEntity player) {
		player.sendMessage(Text.translatable(LANG_ROOT + ".slots_full")
				.formatted(Formatting.RED), true);
	}

	/**
	 * 完全按本体鬼眼物品的模板排版：
	 * 来源 / 描述 / 类型 / 五项属性 / 右键开始驾驭。
	 */
	@Override
	public void appendTooltip(ItemStack stack, World world, List<Text> tooltip, TooltipContext context) {
		tooltip.add(Text.translatable(LANG_ROOT + ".description.source"));
		tooltip.add(Text.translatable(LANG_ROOT + ".description.desc"));
		tooltip.add(Text.translatable(LANG_ROOT + ".description.type"));
		// 驾驭门槛：只有虚无异类
		tooltip.add(Text.translatable(LANG_ROOT + ".description.anomaly_only")
				.formatted(Formatting.RED));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.max_spirit", getMaxSpiritBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.spirit_resistance", getSpiritResistanceBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.spirit_damage", getSpiritDamageBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.sanity", getSanityBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.revival_factor",
				String.format("%.1f", getRevivalFactor() * 100.0)));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.usage"));
	}
}
