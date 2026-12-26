package he.mixin;

import com.xie.smfs.common.events.PlayerEvents;
import he.ExistenceOrNothingness;
import he.skill.GuiXiangCombat;
import he.skill.GuiXiangProcess;
import he.skill.SenseAttackImmunity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 鬼打人记一笔。
 *
 * <p>本体把厉鬼打人的伤害转成灵异伤害走 {@code PlayerEvents.handleSpiritDamage}，
 * 这条路不一定过原版 {@code ALLOW_DAMAGE}，所以在这里补一刀，
 * 让「被击中 -30 秒」和看相的「知律」真的记得上。
 *
 * <p>伤害源是 {@code ModDamageSources.ghost(world)} 造出来的，不带施害者，
 * 具体是哪只鬼交给 {@link GuiXiangCombat#resolveGhostAttacker} 认。
 *
 * <p>1.20.94 起还负责感官免疫：无闻 10 级听损 / 虚无异类 挡 smfs 声音四鬼
 * （哭丧 / 敲锣 / 唢呐 / 敲门）的灵异伤害；不可视（无视 10 级失明 / 虚无异类）
 * 挡死亡凝视鬼。判定见 {@link SenseAttackImmunity}。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(PlayerEvents.class)
public class SpiritDamageHookMixin {

	@Inject(method = "handleSpiritDamage", at = @At("HEAD"), cancellable = true)
	private static void eon$onSpiritDamage(PlayerEntity player, float spiritDamage, float baseAmount,
			DamageSource source, CallbackInfoReturnable<Float> cir) {
		if (!(player instanceof ServerPlayerEntity serverPlayer) || source == null) {
			return;
		}
		try {
			// 听不见 / 看不见 → 声音四鬼 / 死亡凝视鬼的袭击打不到：归零，也不记「被击中」
			if (SenseAttackImmunity.shouldNullifySpiritDamage(serverPlayer)) {
				cir.setReturnValue(0.0F);
				return;
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 感官袭击免疫判定失败，已跳过本次",
					ExistenceOrNothingness.MOD_ID, t);
		}
		try {
			GuiXiangCombat.onGhostHit(serverPlayer, source);
			GuiXiangProcess.onTargetHit(serverPlayer,
					GuiXiangCombat.resolveGhostAttacker(serverPlayer, source));
		} catch (Throwable t) {
			// 鬼相计时不能把本体的伤害流程带崩；只在真的异常时留痕，不阻断原伤害流程
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼相受击计时注入失败，已跳过本次",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}
}
