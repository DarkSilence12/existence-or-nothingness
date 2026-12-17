package he.skill;

import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import he.player.FormCarrier;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无形鬼的驾驭副作用：<b>身形逐渐消失</b>。
 *
 * <h2>怎么涨</h2>
 * 驾驭期间每 <b>10 秒 +1 点</b>（100 点 ≈ 17 分钟），随玩家 NBT 存盘。
 * 不再驾驭无形鬼时立刻归零，所有削减一起撤掉。
 *
 * <h2>消失度带来什么</h2>
 * <pre>
 *   生命上限    -60% × 消失度   （GENERIC_MAX_HEALTH，MULTIPLY_TOTAL 修饰符）
 *   物理攻击    -60% × 消失度   （GENERIC_ATTACK_DAMAGE 修饰符）
 *   灵异面板    -10% × 消失度   （写本体玩家 NBT 的 spiritDamage）
 *   视觉         身躯按比例变淡（客户端渲染，所有玩家都看得到）
 * </pre>
 *
 * <p>生命 / 物攻走属性修饰符；灵异面板<b>必须写 NBT</b>：
 * 本体的 {@code smfs:spirit_damage} 属性在玩家身上没有实例，
 * 修饰符挂不上去（实测 {@code getAttributeValue} 会直接抛异常）。
 *
 * <p>每秒只做一次：涨点 → 补削减 → 变化时同步给所有客户端。
 *
 * @author 长河
 * @license MIT
 */
public final class WuxingForm {

	/** 消失度上限。 */
	public static final int MAX = 100;

	/** 每涨 1 点需要的 tick 数（10 秒）。 */
	private static final int GROW_TICKS = 200;

	/** 生命上限最多削减的比例。 */
	public static final float MAX_HEALTH_CUT = 0.60f;

	/** 物理攻击最多削减的比例。 */
	public static final float MAX_ATTACK_CUT = 0.60f;

	/** 灵异攻击面板最多削减的比例。 */
	public static final float MAX_SPIRIT_CUT = 0.10f;

	private static final UUID HP_MODIFIER_ID = UUID.fromString("8f0d5a52-6f4b-4c3e-9a11-5b7d2c9e4a01");
	private static final UUID ATTACK_MODIFIER_ID = UUID.fromString("8f0d5a52-6f4b-4c3e-9a11-5b7d2c9e4a02");

	/** 上次下发给客户端的值（只在变化时发包）。 */
	private static final Map<UUID, Integer> LAST_SYNC = new HashMap<>();

	/** 上一次写面板时的消失度；只有从「有消失度」回到 0 才把面板恢复回基准。 */
	private static final Map<UUID, Integer> LAST_PANEL_FADE = new HashMap<>();

	private WuxingForm() {
	}

	// ------------------------------------------------------------------
	// 读写
	// ------------------------------------------------------------------

	/** 当前消失度（0~100）；没有载体时按 0 处理。 */
	public static int get(PlayerEntity player) {
		if (player instanceof FormCarrier carrier) {
			return MathHelper.clamp(carrier.eon$getWuxingForm(), 0, MAX);
		}
		return 0;
	}

	/** 设置消失度（自动夹到 0~100）。 */
	public static void set(PlayerEntity player, int value) {
		if (player instanceof FormCarrier carrier) {
			carrier.eon$setWuxingForm(MathHelper.clamp(value, 0, MAX));
		}
	}

	// ------------------------------------------------------------------
	// 每秒一次
	// ------------------------------------------------------------------

	/**
	 * 每秒的副作用结算：涨点 → 属性修饰符 → 同步。
	 */
	public static void tick(ServerPlayerEntity player) {
		// 神格免疫 · 五无归一：神的「身形」不会被无形鬼一点点削掉
		if (he.god.GodImmunity.active(player)) {
			if (get(player) != 0) {
				set(player, 0);
			}
			applyModifiers(player, 0);
			applyPanel(player, 0);
			sync(player, 0);
			return;
		}
		int level = WuxingSkillController.ghostLevel(player);
		int fade = get(player);

		if (level <= 0) {
			// 不再驾驭：副作用立刻清空
			if (fade != 0) {
				set(player, 0);
				fade = 0;
			}
			applyModifiers(player, 0);
			applyPanel(player, 0);
			sync(player, 0);
			return;
		}

		if (player.getWorld().getTime() % GROW_TICKS == 0 && fade < MAX) {
			fade = Math.min(MAX, fade + 1);
			set(player, fade);
			if (fade % 10 == 0) {
				// 每 10% 提示一次，方便确认副作用在走
				player.sendMessage(Text.translatable(
						"msg." + ExistenceOrNothingness.MOD_ID + ".wuxing.form_grow",
						fade, Math.round(MAX_HEALTH_CUT * 100 * fade / MAX),
						Math.round(MAX_ATTACK_CUT * 100 * fade / MAX),
						Math.round(MAX_SPIRIT_CUT * 100 * fade / MAX)), true);
			}
		}
		applyModifiers(player, fade);
		applyPanel(player, fade);
		spawnMist(player, fade);
		sync(player, fade);
	}

	/** 消失度过半后，身上偶尔飘出黑雾（和半透明渲染一起表现「身形在散」）。 */
	private static void spawnMist(ServerPlayerEntity player, int fade) {
		if (fade < 50 || player.getWorld().getTime() % 100 != 0) {
			return;
		}
		if (!(player.getWorld() instanceof net.minecraft.server.world.ServerWorld world)) {
			return;
		}
		world.spawnParticles(net.minecraft.particle.ParticleTypes.SQUID_INK,
				player.getX(), player.getBodyY(0.5), player.getZ(),
				6, 0.3, 0.7, 0.3, 0.01);
	}

	/** 按当前消失度设置 / 撤销生命上限、物理攻击两条属性修饰符。 */
	public static void applyModifiers(PlayerEntity player, int fade) {
		float ratio = MathHelper.clamp(fade, 0, MAX) / (float) MAX;
		setModifier(player, EntityAttributes.GENERIC_MAX_HEALTH, HP_MODIFIER_ID,
				"eon_wuxing_health", -MAX_HEALTH_CUT * ratio);
		setModifier(player, EntityAttributes.GENERIC_ATTACK_DAMAGE, ATTACK_MODIFIER_ID,
				"eon_wuxing_attack", -MAX_ATTACK_CUT * ratio);

		// 生命上限被削下来时把当前血量夹回上限
		if (player.getHealth() > player.getMaxHealth()) {
			player.setHealth(player.getMaxHealth());
		}
	}

	/**
	 * 灵异面板削减：直接写本体玩家 NBT 的 {@code spiritDamage}。
	 *
	 * <p>基准值按本体自己的换算式从鬼槽重算：
	 * {@code 每只鬼的 spiritDamageBonus × (等级<10 ? 0.5 + (等级-1)×0.05 : 1)}。
	 * 这样升级 / 换鬼 / 本体重算面板以后也能自动纠回来，不需要额外存基准。
	 *
	 * <p>只在面板值和目标值不一致时写一次（写一次会同步客户端）。
	 * 消失度为 0 时只把「被我们压低过」的面板恢复回基准，不会动别的加成。
	 */
	public static void applyPanel(PlayerEntity player, int fade) {
		double base = basePanel(player);
		if (base <= 0.0) {
			return;
		}
		try {
			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			if (data == null) {
				return;
			}
			double current = data.getDouble("spiritDamage");
			Integer lastFade = LAST_PANEL_FADE.get(player.getUuid());
			boolean wasFaded = lastFade != null && lastFade > 0;
			if (fade <= 0) {
				// 只有「本来被我们压低过」才恢复，避免把别的机制的临时减益顶回去
				if (wasFaded && current < base - 0.05) {
					writePanel(player, data, base);
				}
				LAST_PANEL_FADE.put(player.getUuid(), 0);
				return;
			}
			double scale = 1.0 - MAX_SPIRIT_CUT * (MathHelper.clamp(fade, 0, MAX) / (double) MAX);
			double target = Math.round(base * scale * 10.0) / 10.0;
			if (Math.abs(current - target) >= 0.05) {
				writePanel(player, data, target);
			}
			LAST_PANEL_FADE.put(player.getUuid(), fade);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 削减灵异面板失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static void writePanel(PlayerEntity player, NbtCompound data, double value) {
		data.putDouble("spiritDamage", Math.max(0.0, value));
		PlayerEvents.setSpiritAttributes(player, data);
	}

	/** 本体面板里的灵异攻击基准值（按鬼槽重算，和本体换算式一致）。 */
	public static double basePanel(PlayerEntity player) {
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return 0.0;
		}
		double sum = 0.0;
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				ItemStack stack = PlayerEvents.getGhostSlotItem(player, i);
				if (stack == null || stack.isEmpty()
						|| !(stack.getItem() instanceof BaseGhostEyeItem eye)) {
					continue;
				}
				int level = Math.max(1, api.getGhostSlotLevel(player, i));
				double multiplier = level < 10 ? 0.5 + (level - 1) * 0.05 : 1.0;
				sum += eye.getSpiritDamageBonus() * multiplier;
			} catch (Throwable ignored) {
				// 槽位不可读
			}
		}
		return sum;
	}

	private static void setModifier(PlayerEntity player, EntityAttribute attribute,
									UUID id, String name, double value) {
		EntityAttributeInstance instance = player.getAttributeInstance(attribute);
		if (instance == null) {
			return;
		}
		if (value <= 0.0) {
			if (instance.getModifier(id) != null) {
				instance.removeModifier(id);
			}
			return;
		}
		EntityAttributeModifier existing = instance.getModifier(id);
		if (existing != null && Math.abs(existing.getValue() - value) < 1.0e-6) {
			return;
		}
		// 1.20.1 的 addTemporaryModifier 只是转调 addModifier：
		// 同 UUID 已存在时会抛 IllegalArgumentException，必须先移除旧值。
		if (existing != null) {
			instance.removeModifier(id);
		}
		instance.addTemporaryModifier(new EntityAttributeModifier(
				id, name, value, EntityAttributeModifier.Operation.MULTIPLY_TOTAL));
	}

	// ------------------------------------------------------------------
	// 客户端同步（只同步给需要的客户端，渲染时按 UUID 查表）
	// ------------------------------------------------------------------

	private static void sync(ServerPlayerEntity player, int fade) {
		Integer last = LAST_SYNC.get(player.getUuid());
		if (last != null && last.intValue() == fade) {
			return;
		}
		LAST_SYNC.put(player.getUuid(), fade);
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
			ModNetworking.sendForm(viewer, player.getUuid(), fade);
		}
	}

	/** 玩家刚进服：把他的当前值发给所有人，并把别人的值补给他。 */
	public static void onJoin(ServerPlayerEntity player) {
		MinecraftServer server = player.getServer();
		if (server == null) {
			return;
		}
		int fade = get(player);
		LAST_SYNC.put(player.getUuid(), fade);
		if (fade > 0) {
			LAST_PANEL_FADE.put(player.getUuid(), fade);
		}
		for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
			ModNetworking.sendForm(viewer, player.getUuid(), fade);
			ModNetworking.sendForm(player, viewer.getUuid(), get(viewer));
			LAST_SYNC.put(viewer.getUuid(), get(viewer));
		}
	}

	public static void forget(UUID id) {
		LAST_SYNC.remove(id);
		LAST_PANEL_FADE.remove(id);
	}

	public static void clear() {
		LAST_SYNC.clear();
		LAST_PANEL_FADE.clear();
	}

	/** 当前面板里的灵异攻击值（NBT）。 */
	public static double currentPanel(PlayerEntity player) {
		try {
			NbtCompound data = PlayerEvents.getSpiritAttributes(player);
			return data == null ? 0.0 : data.getDouble("spiritDamage");
		} catch (Throwable t) {
			return 0.0;
		}
	}

	/** 日志用：一句话说明当前副作用（带实际面板 / 生命上限）。 */
	public static String describe(PlayerEntity player) {
		int fade = get(player);
		return String.format("身形消失=%d%%（生命上限 %.1f / 物攻 -%d%% / 灵异面板 %.1f，基准 %.1f）",
				fade,
				player.getMaxHealth(),
				Math.round(MAX_ATTACK_CUT * 100 * fade / MAX),
				currentPanel(player),
				basePanel(player));
	}

}
