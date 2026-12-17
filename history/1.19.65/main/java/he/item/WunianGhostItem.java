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
 * 无念鬼 —— 驾驭物本体（物品形态，格式与本体鬼眼物品一致）。
 *
 * <p>右键使用即可驾驭。绑定流程由 {@code BaseGhostEyeItem#use()} 负责，
 * 本类不覆写 {@code use()}。
 *
 * <p>数值：强度 2800 / 抗性 50 / 力量 100 / 理智 300 / 复苏因子 0.3。
 * 比另外两只鬼高出一档，且是唯一带理智加成的鬼。
 *
 * @author 长河
 * @license MIT
 */
public class WunianGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT =
			"item." + ExistenceOrNothingness.MOD_ID + ".wunian_ghost";

	public WunianGhostItem(Settings settings) {
		// 强度 2800 / 抗性 50 / 力量 100 / 理智 300 / 复苏因子 0.3
		super(settings, 2800, 50, 100, 300, 0.3);
	}

	@Override
	public Text getName(ItemStack stack) {
		return Text.translatable(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.WUNIAN_GHOST;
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
