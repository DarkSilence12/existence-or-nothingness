package he.mixin;

import com.xie.smfs.entity.ghost.CryingGhostEntity;
import he.skill.SenseAttackImmunity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 哭丧鬼【从根源上不选声袭免疫的玩家】（1.20.95）。
 *
 * <p>smfs 的 {@code CryingGhostEntity} 只认它自己的二元失聪效果 {@code smfs:deafness}：
 * <ul>
 *   <li>{@code lambda$findTargetPlayer$0}：36 格里找攻击目标——原本不滤失聪，这里补滤声袭免疫，
 *       鬼不会再把「无闻 10 级听损 / 虚无异类」锁定为目标、也不会为其开哭丧阶段；</li>
 *   <li>{@code lambda$applyCryingDamageToAllPlayers$1}：哭声阶段 36 格范围伤害的玩家过滤；</li>
 *   <li>{@code lambda$executeDirectKill$2}：哭声收尾直杀的玩家过滤。</li>
 * </ul>
 * 命中 {@link SenseAttackImmunity#isSoundImmune} 的玩家直接从候选里剔掉（返回 false），
 * 等价于 smfs 自己「失聪玩家不在名单里」的语义。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(CryingGhostEntity.class)
public abstract class CryingGhostSenseMixin {

	@Inject(method = "lambda$findTargetPlayer$0", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneTarget(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "lambda$applyCryingDamageToAllPlayers$1", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneAreaDamage(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "lambda$executeDirectKill$2", at = @At("HEAD"), cancellable = true)
	private static void eon$skipImmuneDirectKill(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
		if (SenseAttackImmunity.isSoundImmune(player)) {
			cir.setReturnValue(false);
		}
	}
}