package he.mixin;

import com.xie.smfs.manager.GhostSkillManager;
import he.compat.GuiyuBudingCompat;
import he.skill.GuiXiangState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 化相成鬼差时的压制名额六成，以及禁止吞噬厉鬼刷永久名额。
 *
 * <p>本体 {@code handleGhostOfficerPassiveSkill} 的名额 = 占用鬼槽 + 额外名额。
 * 化相期间把这个总数乘 0.6 再向下取整：两个鬼槽 → 1.6 → 只能压一个。
 *
 * <p>G 键吞噬鬼实体会 {@code addBonusSuppressionSlot(+1)}，这是永久成长，
 * 化相期间直接拦掉，避免借鬼相刷本体鬼差的压制槽。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(GhostSkillManager.class)
public abstract class GhostOfficerQuotaMixin {

	@Unique
	private static final ThreadLocal<Boolean> EON_XIANG_OFFICER = ThreadLocal.withInitial(() -> false);

	@Inject(method = "handleGhostOfficerPassiveSkill", at = @At("HEAD"), require = 0)
	private static void eon$quotaHead(PlayerEntity player, CallbackInfo ci) {
		EON_XIANG_OFFICER.set(GuiyuBudingCompat.isXiang(player, "ghost_officer"));
	}

	@Inject(method = "handleGhostOfficerPassiveSkill", at = @At("RETURN"), require = 0)
	private static void eon$quotaReturn(PlayerEntity player, CallbackInfo ci) {
		EON_XIANG_OFFICER.remove();
	}

	@ModifyArg(
			method = "handleGhostOfficerPassiveSkill",
			at = @At(value = "INVOKE",
					target = "Lcom/xie/smfs/manager/GhostSkillManager;calculateSuppressionTargets(Lnet/minecraft/entity/player/PlayerEntity;Ljava/util/List;I)[Ljava/lang/Object;"),
			index = 2, require = 0)
	private static int eon$quotaSixty(int maxSlots) {
		if (!EON_XIANG_OFFICER.get()) {
			return maxSlots;
		}
		return (int) Math.floor(maxSlots * GuiyuBudingCompat.SIXTY);
	}

	@Inject(method = "addBonusSuppressionSlot", at = @At("HEAD"), cancellable = true, require = 0)
	private static void eon$noDevourSlot(PlayerEntity player, int amount, CallbackInfo ci) {
		if (GuiyuBudingCompat.isXiang(player, "ghost_officer")) {
			if (player instanceof ServerPlayerEntity serverPlayer) {
				GuiyuBudingCompat.warnNoDevour(serverPlayer);
			}
			ci.cancel();
		}
	}

	/**
	 * 把 HUD 上的名额也显示成六成，避免“显示 2 个、实际只能压 1 个”。
	 */
	@Redirect(
			method = "handleGhostOfficerPassiveSkill",
			at = @At(value = "INVOKE",
					target = "Lcom/xie/smfs/manager/GhostSkillManager;syncGhostOfficerQuotaToClient(Lnet/minecraft/entity/player/PlayerEntity;II)V"),
			require = 0)
	private static void eon$syncQuota(PlayerEntity player, int remainingQuota, int maxQuota) {
		if (!(player instanceof ServerPlayerEntity serverPlayer) || player.getWorld().isClient()) {
			return;
		}
		if (EON_XIANG_OFFICER.get()) {
			int scaledMax = (int) Math.floor(maxQuota * GuiyuBudingCompat.SIXTY);
			int used = maxQuota - remainingQuota;
			int scaledRemaining = Math.max(0, scaledMax - used);
			eon$sendQuota(serverPlayer, scaledRemaining, scaledMax);
			return;
		}
		if (GhostSkillManager.hasGhostOfficerEquipped(player)) {
			eon$sendQuota(serverPlayer, remainingQuota, maxQuota);
		}
	}

	@Unique
	private static boolean quotaResolved;
	@Unique
	private static java.lang.reflect.Method quotaSendMethod;

	/**
	 * 反射发名额包：不让本 Mixin 在类加载期硬依赖 26.11.7 才有的包名。
	 * 类 + 方法一次性解析并缓存；旧版 smfs 没有这个包时静默跳过，HUD 不刷新但不会把游戏带崩。
	 */
	@Unique
	private static void eon$sendQuota(ServerPlayerEntity player, int remaining, int max) {
		java.lang.reflect.Method method = resolveQuotaMethod();
		if (method == null) {
			return;
		}
		try {
			method.invoke(null, player, remaining, max);
		} catch (Throwable ignored) {
			// 包名/签名对不上：HUD 名额不刷新，不影响实际压制逻辑
		}
	}

	@Unique
	private static java.lang.reflect.Method resolveQuotaMethod() {
		if (!quotaResolved) {
			quotaResolved = true;
			try {
				Class<?> c = Class.forName("com.xie.smfs.network.packets.skills.s2c.SyncGhostOfficerQuotaS2CPacket");
				quotaSendMethod = c.getMethod("sendToPlayer", ServerPlayerEntity.class, int.class, int.class);
			} catch (Throwable ignored) {
				quotaSendMethod = null;
			}
		}
		return quotaSendMethod;
	}
}
