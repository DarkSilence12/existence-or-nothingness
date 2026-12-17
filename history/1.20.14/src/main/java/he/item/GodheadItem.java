package he.item;

import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import he.god.GodRitual;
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
 * 理论神格（？？？）—— 第六只鬼的驾驭物。
 *
 * <p>面板全 0，不提供任何战力，只证明「你已经站在神位前面」。
 * 只有虚无异类、且五鬼齐的时候才能驾驭。
 *
 * <p><b>名字与说明全部是乱码</b>：它还没有名字。真正的名字只留在代码与日志里。
 * 交互失败的动作栏提示保留，否则玩家不知道手为什么点不动。
 *
 * @author 长河
 * @license MIT
 */
public class GodheadItem extends BaseGhostEyeItem {

	private static final String LANG_ROOT =
			"item." + ExistenceOrNothingness.MOD_ID + ".godhead";

	public GodheadItem(Settings settings) {
		super(settings, 0, 0, 0, 0, 0.0);
	}

	@Override
	public TypedActionResult<ItemStack> use(World world, PlayerEntity player, Hand hand) {
		ItemStack stack = player.getStackInHand(hand);
		if (!world.isClient) {
			// 神格归属：破境成功掉下的那一枚绑着这一趟的 owner（GodRitual 写入 eon_owner），
			// 别人捡到只能看着，不能替他去驾驭 —— 否则任何一个虚无异类都能顶掉别人的神位。
			String boundOwner = stack.getNbt() == null ? "" : stack.getNbt().getString("eon_owner");
			if (!boundOwner.isEmpty() && !boundOwner.equals(player.getUuid().toString())) {
				player.sendMessage(Text.translatable("msg.existence_or_nothingness.god.not_owner")
						.formatted(Formatting.RED), true);
				return TypedActionResult.fail(stack);
			}
			if (he.god.GodStore.stage() == he.god.GodStore.STAGE_GOD
					|| he.god.GodStore.stage() == he.god.GodStore.STAGE_ENDED) {
				player.sendMessage(Text.translatable(LANG_ROOT + ".taken")
						.formatted(Formatting.RED), true);
				return TypedActionResult.fail(stack);
			}
			if (!he.ritual.AnomalyEffects.isAnomaly(player)) {
				player.sendMessage(Text.translatable(LANG_ROOT + ".need_anomaly")
						.formatted(Formatting.RED), true);
				return TypedActionResult.fail(stack);
			}
			if (player instanceof ServerPlayerEntity serverPlayer
					&& !GodRitual.hasFiveGhosts(serverPlayer)) {
				player.sendMessage(Text.translatable(LANG_ROOT + ".need_five")
						.formatted(Formatting.RED), true);
				return TypedActionResult.fail(stack);
			}
		}
		return super.use(world, player, hand);
	}

	@Override
	public Text getName(ItemStack stack) {
		return GodRitual.garbleText();
	}

	@Override
	public String getGhostType() {
		return ExistenceOrNothingness.GODHEAD_GHOST;
	}

	@Override
	protected Text getBindSuccessMessage(int slot) {
		return GodRitual.garbleText();
	}

	@Override
	protected void sendSlotsFullMessage(PlayerEntity player) {
		player.sendMessage(GodRitual.garbleText().formatted(Formatting.RED), true);
	}

	@Override
	public void appendTooltip(ItemStack stack, World world, List<Text> tooltip, TooltipContext context) {
		tooltip.add(GodRitual.garbleText().formatted(Formatting.DARK_GRAY));
		tooltip.add(GodRitual.garbleText().formatted(Formatting.DARK_GRAY));
		tooltip.add(GodRitual.garbleText().formatted(Formatting.DARK_GRAY));
	}
}
