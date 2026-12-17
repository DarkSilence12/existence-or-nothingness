package he.compat.guiyubuding.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import he.compat.GuiyuBudingCompat;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 鬼血湖的六成数值。
 *
 * <p>补丁的血湖技能没有等级门槛，化相借壳后会全量生效。这里按 0.6 收口：
 * J 的 30 秒控制 → 18 秒，G 的 64 格 → 38 格，N 的半径 +4 → +2，
 * 所有 +20/-10、+100/-20 复苏调整统一在 {@code balanceRevival} 里乘 0.6。
 *
 * <p><b>常量替换范围（审查核实；本轮只补注释，不加 ordinal、不改行为）</b>：
 * 三处 {@code @ModifyConstant} 均未指定 ordinal，会替换目标方法里<b>所有</b>同值常量：
 * <ul>
 *   <li>{@code handleJSkillShoot} 的 {@code 600} 恰好 5 处（五个 debuff 时长），全改 360；</li>
 *   <li>{@code handleGSkill} 的 {@code 64.0} 恰好 6 处（同一 AABB 六面），全改 38.0；</li>
 *   <li>{@code tickNSkill} 的 {@code 4} 恰好 2 处：扩张步长 {@code +4} 与收缩步长
 *       {@code -4}（字节码偏移 96 / 143），两者都被改成 2，即收缩节奏也一并放慢成 -2。
 *       旧注释只声明了扩张，此处补记；若日后要只改扩张，需加 {@code ordinal = 0}
 *       （扩张在前）并以导出字节码复核序号。</li>
 * </ul>
 * 另：compat 注入点处于 {@code defaultRequire:0} 的软配置下，对方版本漂移导致 0 匹配时
 * 会静默失效（血湖六成收口整体不生效且无报错），升级 guiyubuding 后需回归。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = com.xing.handler.GhostBloodLakeSkillHandler.class, remap = false)
public abstract class GuiyuBloodLakeXiangMixin {

	@Unique
	private static final ThreadLocal<Boolean> EON_XIANG_BLOOD_LAKE = ThreadLocal.withInitial(() -> false);

	// ------------------------------------------------------------------
	// J：控制时长 600 tick → 360 tick
	// ------------------------------------------------------------------

	@Inject(method = "handleJSkillShoot", at = @At("HEAD"))
	private static void eon$jHead(ServerPlayerEntity player, CallbackInfo ci) {
		EON_XIANG_BLOOD_LAKE.set(GuiyuBudingCompat.isXiang(player, "ghost_blood_lake"));
	}

	@Inject(method = "handleJSkillShoot", at = @At("RETURN"))
	private static void eon$jReturn(ServerPlayerEntity player, CallbackInfo ci) {
		EON_XIANG_BLOOD_LAKE.remove();
	}

	// 无 ordinal：handleJSkillShoot 内 600 恰好 5 处（五个 debuff 时长），全部替换为 360。
	@ModifyConstant(method = "handleJSkillShoot", constant = @Constant(intValue = 600))
	private static int eon$jDuration(int ticks) {
		return EON_XIANG_BLOOD_LAKE.get() ? 360 : ticks;
	}

	// ------------------------------------------------------------------
	// G：64 格 → 38 格
	// ------------------------------------------------------------------

	@Inject(method = "handleGSkill", at = @At("HEAD"))
	private static void eon$gHead(ServerPlayerEntity player, CallbackInfo ci) {
		EON_XIANG_BLOOD_LAKE.set(GuiyuBudingCompat.isXiang(player, "ghost_blood_lake"));
	}

	@Inject(method = "handleGSkill", at = @At("RETURN"))
	private static void eon$gReturn(ServerPlayerEntity player, CallbackInfo ci) {
		EON_XIANG_BLOOD_LAKE.remove();
	}

	// 无 ordinal：handleGSkill 内 64.0 恰好 6 处（同一 AABB 六面），全部替换为 38.0。
	@ModifyConstant(method = "handleGSkill", constant = @Constant(doubleValue = 64.0))
	private static double eon$gRange(double range) {
		return EON_XIANG_BLOOD_LAKE.get() ? 38.0 : range;
	}

	// ------------------------------------------------------------------
	// N：半径每 5 tick +4 → +2
	// ------------------------------------------------------------------

	@Inject(method = "tickNSkill", at = @At("HEAD"))
	private static void eon$nHead(ServerPlayerEntity player, CallbackInfo ci) {
		EON_XIANG_BLOOD_LAKE.set(GuiyuBudingCompat.isXiang(player, "ghost_blood_lake"));
	}

	@Inject(method = "tickNSkill", at = @At("RETURN"))
	private static void eon$nReturn(ServerPlayerEntity player, CallbackInfo ci) {
		EON_XIANG_BLOOD_LAKE.remove();
	}

	// 无 ordinal：tickNSkill 内 4 恰好 2 处——扩张 +4（偏移 96）与收缩 -4（偏移 143），
	// 都会被改成 2，收缩步长也被放慢；本轮按口径不加 ordinal，详见类注释。
	@ModifyConstant(method = "tickNSkill", constant = @Constant(intValue = 4))
	private static int eon$nStep(int step) {
		return EON_XIANG_BLOOD_LAKE.get() ? 2 : step;
	}

	// ------------------------------------------------------------------
	// 复苏调整：所有调用点统一 +20/-10、+100/-20 → 六成
	// ------------------------------------------------------------------

	@Inject(method = "balanceRevival", at = @At("HEAD"), cancellable = true)
	private static void eon$balanceRevival(ServerPlayerEntity player, int add, int subtract, CallbackInfo ci) {
		if (GuiyuBudingCompat.isXiang(player, "ghost_blood_lake")) {
			try {
				PlayerEvents.balanceRevivalDegree(player,
						Math.round(add * GuiyuBudingCompat.SIXTY),
						Math.round(subtract * GuiyuBudingCompat.SIXTY));
			} catch (Throwable t) {
				he.ExistenceOrNothingness.LOGGER.warn(
						"[{}] 化相鬼血湖复苏调整失败：{}",
						he.ExistenceOrNothingness.MOD_ID, t.toString());
			}
			// 原方法体自带 try/catch；HEAD 取消后必须自己兜住，不能再把异常抛回技能入口。
			ci.cancel();
		}
	}
}
