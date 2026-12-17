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
 * 鬼相 —— 沈林的「空脸」，一只没有自己形状的厉鬼。
 *
 * <p>鬼相本体是<b>白板</b>：2100 强度 / 100 抗性 / 50 力量 / 200 理智 / 40% 复苏因子。
 * 它本身不带任何技能，唯一的动作是<b>化相</b>：
 * 把一只厉鬼的「驾驭物」当成模板，把自己 1:1 变成那只鬼。
 *
 * <p>右键使用仍走本体 {@code BaseGhostEyeItem#use()} 的绑定流程，
 * 本类不覆写 {@code use()}。
 *
 * @author 长河
 * @license MIT
 */
public class GuiXiangGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT = "item." + ExistenceOrNothingness.MOD_ID + ".guixiang_ghost";

	public GuiXiangGhostItem(Settings settings) {
		// 强度 2100 / 抗性 100 / 力量 50 / 理智 200 / 复苏因子 0.4
		super(settings, 2100, 100, 50, 200, 0.4);
	}

	@Override
	public Text getName(ItemStack stack) {
		return Text.translatable(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.GUIXIANG_GHOST;
	}

	@Override
	protected Text getBindSuccessMessage(int slot) {
		return Text.translatable(LANG_ROOT + ".bind_success");
	}

	@Override
	protected void sendSlotsFullMessage(PlayerEntity player) {
		player.sendMessage(Text.literal("槽位已满，无法绑定更多").formatted(Formatting.RED), true);
	}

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
		tooltip.add(Text.translatable(LANG_ROOT + ".description.mode"));
		tooltip.add(Text.translatable("item.smfs.ghost_eye.usage"));
	}
}
