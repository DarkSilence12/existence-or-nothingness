package he.item;

import he.ExistenceOrNothingness;
import com.xie.smfs.item.BaseGhostEyeItem;
import net.minecraft.client.item.TooltipContext;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.world.World;

import java.util.List;

/**
 * 无形鬼 —— 驾驭物本体（物品形态，格式与本体鬼眼物品一致）。
 *
 * <p>右键使用即可驾驭。绑定流程由 {@code BaseGhostEyeItem#use()} 负责，
 * 本类不覆写 {@code use()}。
 *
 * <p>数值：强度 3200 / 抗性 100 / 力量 120 / 理智 150 / 复苏因子 0.5。
 * 驾驭越久，身形越淡（身形消失副作用保持不变）。
 *
 * @author 长河
 * @license MIT
 */
public class WuxingGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT =
			"item." + ExistenceOrNothingness.MOD_ID + ".wuxing_ghost";

	public WuxingGhostItem(Settings settings) {
		// 强度 3200 / 抗性 100 / 力量 120 / 理智 150 / 复苏因子 0.5
		super(settings, 3200, 100, 120, 150, 0.5);
	}

	@Override
	public Text getName(ItemStack stack) {
		return Text.translatable(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.WUXING_GHOST;
	}

	@Override
	protected Text getBindSuccessMessage(int slot) {
		return Text.translatable(LANG_ROOT + ".bind_success");
	}

	@Override
	protected void sendSlotsFullMessage(PlayerEntity player) {
		player.sendMessage(Text.literal("槽位已满，无法绑定更多").formatted(Formatting.RED), true);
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
		tooltip.add(Text.translatable("item.smfs.ghost_eye.max_spirit", getMaxSpiritBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.spirit_resistance", getSpiritResistanceBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.spirit_damage", getSpiritDamageBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.sanity", getSanityBonus()));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.revival_factor",
				String.format("%.1f", getRevivalFactor() * 100.0)));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.usage"));
	}
}
