package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import com.xie.smfs.item.BaseGhostEyeItem;
import com.xie.smfs.manager.GhostSkillSystem;
import com.xie.smfs.manager.MainGhostManager;
import he.skill.GuimuSkillLock;
import he.skill.WunianSeal;
import he.skill.WuxingBanish;
import he.skill.WuxingRoute;
import he.skill.memory.GuimuMemoryCombat;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 「断念 / 沉寂」期间<b>不能动用厉鬼技能</b>。
 *
 * <p>本体的 J / V / G / N 最终都会走
 * {@code GhostSkillSystem.handleXKeySkill(PlayerEntity)} 这四个静态入口，
 * 本模组自己注册的技能也是从这里面派发出去的。
 * 在这四个 HEAD 上拦一次，等于把「本体鬼 + 附属鬼」的主动技能一次性封住，
 * 不用逐个鬼去改。
 *
 * <p>只对<b>被封印的玩家</b>生效；正常玩家按 J/V/G/N 完全不受影响。
 * 只取消技能派发，不动按键绑定、不发冷却，所以封印结束后技能立刻可用。
 *
 * <p><b>例外与特殊分支</b>：
 * <ul>
 *   <li>无形鬼：「被沉寂以后，该鬼能力依旧可用」，主鬼是无形鬼时放行；</li>
 *   <li>被放逐进虚无的玩家：什么技能都不能放（包括无形鬼）；</li>
 *   <li>记忆死斗副本内（{@link GuimuMemoryCombat#inCombat} 且非施法者
 *       {@link GuimuMemoryCombat#isCaster}）：白名单只约束被拉入的「对方」，仅放行意识类鬼
 *       {@code ghost_dream}（入梦）/ {@code lost_ghost}（失魂），其余鬼技能一律拒绝；施法者不拦。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostSkillSystem.class)
public abstract class GhostSkillSealMixin {

	@Inject(method = "handleVKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealV(PlayerEntity player, CallbackInfo ci) {
		if (eon$locked(player, GuimuSkillLock.SKILL_V, ci)) {
			return;
		}
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	@Inject(method = "handleGKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealG(PlayerEntity player, CallbackInfo ci) {
		if (eon$locked(player, GuimuSkillLock.SKILL_G, ci)) {
			return;
		}
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	@Inject(method = "handleNKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealN(PlayerEntity player, CallbackInfo ci) {
		if (eon$locked(player, GuimuSkillLock.SKILL_N, ci)) {
			return;
		}
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	@Inject(method = "handleJKeySkill", at = @At("HEAD"), cancellable = true)
	private static void eon$sealJ(PlayerEntity player, CallbackInfo ci) {
		if (eon$locked(player, GuimuSkillLock.SKILL_J, ci)) {
			return;
		}
		if (eon$shouldBlock(player)) {
			WunianSeal.notifySealed(player);
			ci.cancel();
		}
	}

	/** 鬼母 V 的随机技能封锁：只封一个键，和沉寂/意识空白分开提示。 */
	private static boolean eon$locked(PlayerEntity player, int skill, CallbackInfo ci) {
		if (player == null || !GuimuSkillLock.isLocked(player, skill)) {
			return false;
		}
		GuimuSkillLock.notifyLocked(player, skill);
		ci.cancel();
		return true;
	}

	/** 该玩家这次按键要不要拦。 */
	private static boolean eon$shouldBlock(PlayerEntity player) {
		if (player == null) {
			return false;
		}
		// 虚无里：任何厉鬼技能都不能放
		if (WuxingBanish.isBanished(player)) {
			return true;
		}
		// 意识空白：什么技能都想不起来（无形鬼也一样）
		if (player.hasStatusEffect(he.registry.ModEffects.WUWO_BLANK)) {
			return true;
		}
		// 记忆死斗副本内只约束「对方」（非施法者）：仅放行意识类鬼（入梦 / 失魂），其余拒绝；施法者技能照常
		if (player instanceof ServerPlayerEntity serverPlayer
				&& GuimuMemoryCombat.inCombat(serverPlayer)
				&& !GuimuMemoryCombat.isCaster(serverPlayer)) {
			return !eon$isConsciousGhost(player);
		}
		// 无形鬼不受沉寂影响
		if (WuxingRoute.isWuxingCurrent(player)) {
			return false;
		}
		return WunianSeal.isSealed(player);
	}

	/** 意识类鬼 id：入梦（sMFS 本体鬼 id，已在 smfs-26.11.7.jar 核实）。 */
	private static final String GHOST_DREAM_ID = "ghost_dream";
	/** 意识类鬼 id：失魂（sMFS 本体鬼 id，已在 smfs-26.11.7.jar 核实）。 */
	private static final String GHOST_LOST_ID = "lost_ghost";

	/** 记忆死斗白名单：当前按键实际派发的鬼是不是意识类（入梦 / 失魂）。 */
	private static boolean eon$isConsciousGhost(PlayerEntity player) {
		String type = eon$activeGhostType(player);
		return GHOST_DREAM_ID.equals(type) || GHOST_LOST_ID.equals(type);
	}

	/**
	 * 当前按键实际派发的鬼类型，口径与本体
	 * {@code GhostSkillSystem#getCurrentSkillType} 完全一致：
	 * 手持厉鬼碎片（shard）时碎片类型优先，否则取主鬼槽；都没有时返回 {@code null}
	 * （按非白名单处理，宁可误拦不可放行）。
	 */
	private static String eon$activeGhostType(PlayerEntity player) {
		try {
			for (Hand hand : Hand.values()) {
				ItemStack stack = player.getStackInHand(hand);
				if (stack.getItem() instanceof BaseGhostEyeItem eye
						&& BaseGhostEyeItem.isShard(stack)) {
					return eye.getGhostType();
				}
			}
			if (MainGhostManager.hasMainGhost(player)) {
				int slot = MainGhostManager.getMainGhostSlot(player);
				String type = PlayerEvents.getGhostTypeInSlot(player, slot);
				if (type != null && !type.isEmpty()) {
					return type;
				}
			}
		} catch (Throwable t) {
			// 本体槽位 NBT 异常时按“非意识类”拒绝
			return null;
		}
		return null;
	}
}
