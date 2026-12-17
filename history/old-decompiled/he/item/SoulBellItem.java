package he.item;

import he.ExistenceOrNothingness;
import he.bell.BellActions;
import he.bell.BellCooldowns;
import he.bell.BellEnergy;
import he.bell.BellMode;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import net.minecraft.class_124;
import net.minecraft.class_1268;
import net.minecraft.class_1269;
import net.minecraft.class_1271;
import net.minecraft.class_1657;
import net.minecraft.class_1792;
import net.minecraft.class_1799;
import net.minecraft.class_1836;
import net.minecraft.class_1838;
import net.minecraft.class_1937;
import net.minecraft.class_2487;
import net.minecraft.class_2561;
import net.minecraft.class_3222;
import net.minecraft.class_5250;

/**
 * 「？？？」 —— 全存档唯一、绑定主人的铃。
 *
 * <p>没有耐久，靠「铃魂」驱动（见 {@link BellEnergy}）。
 * 视力 / 听力 / 身体 / 招鬼 / 残响均已接入；身体见 {@link he.bell.BellBody}。
 *
 * <p>物品名就是三个问号；描述是逐字渐变 + 移动高光的彩色闪光字体。
 *
 * @author 长河
 * @license MIT
 */
public class SoulBellItem extends class_1792 {

	private static final String LANG = "item." + ExistenceOrNothingness.MOD_ID + ".soul_bell";

	public SoulBellItem(class_1793 settings) {
		super(settings);
	}

	@Override
	public class_2561 method_7864(class_1799 stack) {
		return class_2561.method_43471(LANG);
	}

	@Override
	public class_1271<class_1799> method_7836(class_1937 world, class_1657 user, class_1268 hand) {
		class_1799 stack = user.method_5998(hand);
		if (!world.field_9236 && user instanceof class_3222 serverPlayer) {
			BellActions.onUse(serverPlayer, stack);
		}
		return class_1271.method_22427(stack);
	}

	@Override
	public class_1269 method_7884(class_1838 context) {
		class_1657 player = context.method_8036();
		if (player == null) {
			return class_1269.field_5811;
		}
		if (!context.method_8045().field_9236 && player instanceof class_3222 serverPlayer) {
			BellActions.onUse(serverPlayer, context.method_8041());
		}
		return class_1269.field_5812;
	}

	// ------------------------------------------------------------------
	// tooltip
	// ------------------------------------------------------------------

	@Override
	public void method_7851(class_1799 stack, @Nullable class_1937 world, List<class_2561> tooltip,
							  class_1836 context) {
		// 彩色闪光描述：逐字渐变 + 一条移动的高光
		String description = class_2561.method_43471(LANG + ".description").getString();
		tooltip.add(rainbow(description));

		class_2487 nbt = stack.method_7969();
		String owner = nbt == null ? "" : nbt.method_10558("OwnerName");
		if (owner == null || owner.isEmpty()) {
			tooltip.add(class_2561.method_43471(LANG + ".unbound")
					.method_27692(class_124.field_1063));
		} else {
			tooltip.add(class_2561.method_43469(LANG + ".bound", owner)
					.method_27692(class_124.field_1064));
		}

		int energy = BellEnergy.get(stack);
		tooltip.add(class_2561.method_43469(LANG + ".energy", energy, BellEnergy.displayMax(stack))
				.method_27692(class_124.field_1080));
		tooltip.add(class_2561.method_43469(LANG + ".thought", BellMode.get(stack).displayName())
				.method_27692(class_124.field_1080));
		// 外置独立冷却：视力、听力各算各的，不占用原版物品冷却条
		appendCooldown(tooltip, stack, BellCooldowns.VISION, "视力");
		appendCooldown(tooltip, stack, BellCooldowns.HEARING, "听力");
		appendBody(tooltip, stack);
		// 不写玩法 / 按键说明：键位和操作随时会变，写在物品上只会过时
	}

	/** 身体：巅峰是否已记录 + 当前是巅峰/冷却/虚弱。 */
	private static void appendBody(List<class_2561> tooltip, class_1799 stack) {
		boolean peak = stack.method_7985() && stack.method_7969().method_10577("PeakRecorded");
		// 不写按键介绍：键位随时会改，写在物品上只会过时
		tooltip.add(class_2561.method_43470(peak
				? "§7巅峰：§a已记录"
				: "§7巅峰：§8未记录"));
		long active = BellCooldowns.remainingFromStackKey(stack, "BodyEnd");
		if (active > 0L) {
			tooltip.add(class_2561.method_43470("§7身体：§d巅峰 " + BellCooldowns.format(active)));
		} else {
			long cooldown = BellCooldowns.remainingFromStack(stack, BellCooldowns.BODY);
			if (cooldown > 0L) {
				tooltip.add(class_2561.method_43470("§7身体：§c冷却 " + BellCooldowns.format(cooldown)));
			} else {
				tooltip.add(class_2561.method_43470("§7身体：§a就绪"));
			}
		}
		long weak = BellCooldowns.remainingFromStackKey(stack, "WeakEnd");
		if (weak > 0L) {
			tooltip.add(class_2561.method_43470("§7虚弱：§4" + BellCooldowns.format(weak)
					+ " §8（灵异强度/伤害减半）"));
		}
	}

	private static void appendCooldown(List<class_2561> tooltip, class_1799 stack, String key, String label) {
		long remaining = BellCooldowns.remainingFromStack(stack, key);
		if (remaining > 0L) {
			tooltip.add(class_2561.method_43470("§7" + label + "：§c冷却 "
					+ BellCooldowns.format(remaining)));
		} else {
			tooltip.add(class_2561.method_43470("§7" + label + "：§a就绪"));
		}
		long restore = BellCooldowns.remainingFromStackKey(stack, "Restore_" + key);
		long penalty = BellCooldowns.remainingFromStackKey(stack, "Penalty_" + key);
		if (restore > 0L) {
			tooltip.add(class_2561.method_43470("§7" + label + "：§a恢复中 "
					+ BellCooldowns.format(restore)));
		} else if (penalty > 0L) {
			tooltip.add(class_2561.method_43470("§7" + label + "：§4强制丧失 "
					+ BellCooldowns.format(penalty)));
		}
	}

	/** 逐字 HSV 渐变，高光随时间移动。 */
	private static class_2561 rainbow(String text) {
		class_5250 result = class_2561.method_43473();
		long time = System.currentTimeMillis();
		for (int i = 0; i < text.length(); i++) {
			float hue = ((time / 30.0f) + i * 16.0f) % 360.0f;
			int rgb = hsvToRgb(hue, 0.72f, 1.0f);
			long shimmer = (time / 90L + i) % 14L;
			if (shimmer < 2L) {
				rgb = 0xFFFFFF;
			}
			final int color = rgb;
			result.method_10852(class_2561.method_43470(String.valueOf(text.charAt(i)))
					.method_27694(style -> style.method_36139(color)));
		}
		return result;
	}

	private static int hsvToRgb(float h, float s, float v) {
		float c = v * s;
		float x = c * (1.0f - Math.abs((h / 60.0f) % 2.0f - 1.0f));
		float m = v - c;
		float r = 0.0f;
		float g = 0.0f;
		float b = 0.0f;
		if (h < 60.0f) {
			r = c;
			g = x;
		} else if (h < 120.0f) {
			r = x;
			g = c;
		} else if (h < 180.0f) {
			g = c;
			b = x;
		} else if (h < 240.0f) {
			g = x;
			b = c;
		} else if (h < 300.0f) {
			r = x;
			b = c;
		} else {
			r = c;
			b = x;
		}
		int ri = Math.round((r + m) * 255.0f);
		int gi = Math.round((g + m) * 255.0f);
		int bi = Math.round((b + m) * 255.0f);
		return (ri << 16) | (gi << 8) | bi;
	}

	// ------------------------------------------------------------------
	// 铃魂条：直接借用原版物品耐久条，不再额外画 HUD
	// ------------------------------------------------------------------

	@Override
	public boolean method_31567(class_1799 stack) {
		return true;
	}

	@Override
	public int method_31569(class_1799 stack) {
		return Math.round(Math.min(13.0f, BellEnergy.get(stack) * 13.0f / 10.0f));
	}

	@Override
	public int method_31571(class_1799 stack) {
		return 0x9B59B6;
	}

	@Override
	public boolean method_7886(class_1799 stack) {
		return true;
	}
}
