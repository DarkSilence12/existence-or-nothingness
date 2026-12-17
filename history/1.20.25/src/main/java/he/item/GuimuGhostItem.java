package he.item;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import he.skill.memory.MemoryAccess;
import he.skill.memory.MemoryUi;
import net.minecraft.client.item.TooltipContext;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.world.World;

import java.util.List;

/**
 * 鬼母 —— 记录时间的那只鬼。
 *
 * <p>面板：2800 强度 / 120 抗性 / 70 力量 / 280 理智 / 45% 复苏因子。
 * 她本身不打人；驾驭之后一直记录主人走过的时间，
 * 每 60 秒封一段，最多留 64 段。
 *
 * <p>右键仍走本体 {@code BaseGhostEyeItem#use()} 的绑定流程。
 *
 * @author 长河
 * @license MIT
 */
public class GuimuGhostItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT = "item." + ExistenceOrNothingness.MOD_ID + ".guimu_ghost";

	public GuimuGhostItem(Settings settings) {
		// 强度 2800 / 抗性 120 / 力量 70 / 理智 280 / 复苏因子 0.45
		super(settings, 2800, 120, 70, 280, 0.45);
	}

	@Override
	public Text getName(ItemStack stack) {
		return Text.translatable(LANG_ROOT);
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.GUIMU_GHOST;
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
	 * 已经驾驭鬼母时，潜行右键她打开记忆面板；没驾驭时右键仍然走本体的绑定。
	 *
	 * <p>面板能不能真的打开由 {@link MemoryUi#open} 按「存在异类 + 鬼母」再判一次：
	 * 只满足鬼母时会收到缺哪一道门的提示，而不是静默失败。
	 */
	@Override
	public TypedActionResult<ItemStack> use(World world, PlayerEntity user, Hand hand) {
		if (!world.isClient && user.isSneaking() && user instanceof ServerPlayerEntity serverPlayer
				&& MemoryAccess.hasGuimu(serverPlayer)) {
			MemoryUi.open(serverPlayer);
			return TypedActionResult.success(user.getStackInHand(hand));
		}
		return super.use(world, user, hand);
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
	}
}
