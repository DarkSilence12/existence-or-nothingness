package he.god;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.manager.AdvancementManager;
import he.ExistenceOrNothingness;
import he.skill.WuwoCollapse;
import he.skill.WuwoRealm;
import he.skill.WuwoSelf;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffectCategory;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.UUID;

/**
 * 神格免疫 —— 虚无神不该再被「世界」管着。
 *
 * <h2>为什么要有这一层</h2>
 * <p>本体成神（鬼童融合）走的是 {@code AdvancementManager#checkAndUnlockBecomeGod}，
 * 那里面顺手做了四件事：写 {@code BecameGod}、解锁 <b>6~9 号鬼槽</b>（合起来正好十槽）、
 * 把已驾驭的鬼全拉到 10 级、继承鬼童面板。本模组的破境只发了一条
 * {@code advancement grant}，这四件事一件都没做 —— 所以「成了神还是四个槽」。
 *
 * <h2>拦什么</h2>
 * <ul>
 *   <li><b>负面状态</b>：神身上不再挂得上 {@link StatusEffectCategory#HARMFUL} 的效果，
 *       已有的每秒清一次（对应「五无归一：失明 / 失聪 / 断念」）；</li>
 *   <li><b>灵异伤害</b>：本体 {@code PlayerEvents#handleSpiritDamage} 一进来就返回 0，
 *       灵异值不掉、血不掉（见 {@code GodSpiritDamageMixin}）；</li>
 *   <li><b>直写血量</b>：{@code setHealth} 的兜底，秒杀 / 灵异穿透 / 复苏值处决都写不进来
 *       （见 {@code GodHealthGuardMixin}）；</li>
 *   <li><b>五鬼副作用</b>：自我值恒满、丢失自我 / 死档 / 无我之境都进不去。</li>
 * </ul>
 *
 * <p>终局（240000 tick 到点后的 90 秒）<b>不免疫</b>：那时候失明、缓慢、抹除都是演出的一部分。
 *
 * @author 长河
 * @license MIT
 */
public final class GodImmunity {

	private GodImmunity() {
	}

	/** 已经补过十槽的玩家（本会话内），避免每秒都去读 NBT / 查成就。 */
	private static final java.util.Set<UUID> GUARANTEED = java.util.concurrent.ConcurrentHashMap.newKeySet();

	/** 这一帧神格免疫在不在（终局期间关掉）。 */
	public static boolean active(PlayerEntity player) {
		return player instanceof ServerPlayerEntity serverPlayer && active(serverPlayer.getUuid());
	}

	public static boolean active(Entity entity) {
		return entity instanceof ServerPlayerEntity serverPlayer && active(serverPlayer.getUuid());
	}

	public static boolean active(UUID id) {
		return id != null && GodStore.isGod(id) && !GodRoute.isEnding();
	}

	/** 这条效果算不算「负面」。 */
	public static boolean isHarmful(StatusEffectInstance effect) {
		return effect != null
				&& effect.getEffectType().getCategory() == StatusEffectCategory.HARMFUL;
	}

	/**
	 * 鬼域类效果是不是<b>神域本体</b>。
	 *
	 * <p>主包把七种鬼域都注册成 HARMFUL，所以神格免疫会把它们一并当成负面清掉 ——
	 * 结果是神身上的黑域每一秒被剥一次、我们每 tick 再挂回去：buff 一直在闪，
	 * guiyu 那边的座域跟着开了又关，永远画不完整。
	 *
	 * <p>这座域不是「挂在神身上的负面状态」，是神本身的领域。免疫要放过它。
	 */
	public static boolean isDomainEffect(StatusEffectInstance effect) {
		if (effect == null) {
			return false;
		}
		var type = effect.getEffectType();
		return type == com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN
				|| type == com.xie.smfs.registry.ModEffects.BLACK_GHOST_DOMAIN_TARGET
				|| type == com.xie.smfs.registry.ModEffects.THICK_FOG
				|| type == com.xie.smfs.registry.ModEffects.THICK_FOG_TARGET;
	}

	/**
	 * 清掉神身上所有负面效果。
	 *
	 * <p>{@code addStatusEffect} 已经被 mixin 拦住了，这里只是兜底：
	 * 读档、别的模组直接写 statusEffects、终局结束后的残留，每秒扫一次最省事。
	 *
	 * <p><b>鬼域类效果不清</b>：那是神域本体，见 {@link #isDomainEffect}。
	 */
	public static void purify(ServerPlayerEntity player) {
		if (player == null || !active(player)) {
			return;
		}
		for (StatusEffectInstance instance : new ArrayList<>(player.getStatusEffects())) {
			if (isHarmful(instance) && !isDomainEffect(instance)) {
				player.removeStatusEffect(instance.getEffectType());
			}
		}
	}

	/**
	 * 成神 / 上线 / 重生时的修补：十槽、满级、BecameGod、自我值、脱离无我之境。
	 *
	 * <p>幂等：已经修好的存档不会重复写 NBT，也不会重复刷提示。
	 */
	public static void ensure(ServerPlayerEntity player) {
		if (player == null || !active(player)) {
			return;
		}
		// 十槽 / 满级 / BecameGod 一个会话只跑一次：每秒跑一遍纯属浪费，
		// 而且 AdvancementManager 每次都要查一遍进度。重登 / 重生的玩家还在集合里，
		// 因为 NBT 已经写好了，不需要再补。
		// 必须 grant 成功后才入集合：缓存未就绪 / 异常时返回 null，不占位，下一秒重试，
		// 否则一次失败会让十槽修复在整个会话里永久跳过。
		if (!GUARANTEED.contains(player.getUuid())) {
			Boolean changed = grant(player);
			if (changed != null) {
				GUARANTEED.add(player.getUuid());
				if (changed) {
					player.sendMessage(Text.translatable(
							"msg." + ExistenceOrNothingness.MOD_ID + ".god.slots_unlocked")
							.formatted(Formatting.GOLD), false);
				}
			}
		}
		purify(player);
		// 五无归一 · 自我值永清：神没有可以丢的东西
		WuwoSelf.set(player, WuwoSelf.MAX);
		release(player);
	}

	/**
	 * 十槽 + 满级 + {@code BecameGod} + 成神成就。
	 *
	 * @return {@code true} 真的动了鬼槽（第一次成神 / 老存档修复）；{@code false} 已修好、
	 *         本次无改动；{@code null} 缓存未就绪或抛异常（调用方不占位，下一秒重试）
	 */
	private static Boolean grant(ServerPlayerEntity player) {
		try {
			NbtCompound data = PlayerEvents.getCachedData(player);
			if (data == null) {
				return null;
			}
			NbtCompound slots = data.getCompound("GhostSlots");
			boolean slotsChanged = false;
			boolean levelsChanged = false;
			for (int i = 0; i < 10; i++) {
				String key = "Slot" + i;
				NbtCompound entry = slots.contains(key) ? slots.getCompound(key) : new NbtCompound();
				if (!entry.getBoolean("unlocked")) {
					entry.putBoolean("unlocked", true);
					slotsChanged = true;
				}
				if (entry.getBoolean("occupied") && entry.getInt("level") < 10) {
					entry.putInt("level", 10);
					entry.putInt("revivalDegree", 0);
					levelsChanged = true;
				}
				slots.put(key, entry);
			}
			boolean nbtChanged = false;
			if (!data.getBoolean("BecameGod")) {
				// 和本体 markBecomeGod 同一个键，本体 isBecomeGod 会先读它
				data.putBoolean("BecameGod", true);
				nbtChanged = true;
			}
			if (slotsChanged || levelsChanged || nbtChanged) {
				data.put("GhostSlots", slots);
				PlayerEvents.setSpiritAttributes(player, data);
				PlayerEvents.recalculateAllSpiritAttributesFromSlots(player);
			}
			// 成就本身也要在：本体拿它当 isGhostChildFused 的另一条判据
			AdvancementManager.unlockAdvancement(player, AdvancementManager.BECOME_GOD_ADVANCEMENT);
			return slotsChanged;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神格十槽修复失败",
					ExistenceOrNothingness.MOD_ID, t);
			return null;
		}
	}

	/** 被五鬼副作用流放进无我之境的神：捞回死档点。 */
	private static void release(ServerPlayerEntity player) {
		releaseFromRealm(player);
	}

	/**
	 * 神格免疫 · 无我之境关不住神。
	 *
	 * <p>触发条件认三种：内存里的流放记录、玩家 NBT 上的「丢失自我」标记、
	 * 或者人已经不在主世界还挂着那个标记。<b>不能只认 {@code isLost}</b>——
	 * 那张表是内存表，重启之后是空的，神就会被永远关在里面。
	 *
	 * <p>只捞「被流放」的人：神自己走进去（终局「跟进去」那一步）不撵人。
	 * 每 tick 调也安全：捞出来之后标记被清掉，下一 tick 直接返回。
	 */
	public static void releaseFromRealm(ServerPlayerEntity player) {
		if (player == null || !active(player)) {
			return;
		}
		boolean lostTag = player instanceof he.player.SelfCarrier carrier
				&& carrier.eon$isWuwoLost();
		if (lostTag || WuwoRealm.isLost(player)) {
			try {
				WuwoCollapse.restore(player);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 神格脱离无我之境失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
			return;
		}
		// 没被流放、但神还站在那个维度里（终局打完成神、或被别的模组塞进来）：
		// 直接送回主世界。域关不住神，就不该让神在里面找出口。
		boolean inRealm = player.getWorld() != null
				&& WuwoRealm.REALM.equals(player.getWorld().getRegistryKey());
		if (inRealm && GodRitualStore.phase() == GodRitualStore.PHASE_DONE) {
			GodRitual.leaveWuwoRealm(player);
		}
	}
}
