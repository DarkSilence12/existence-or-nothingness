package he.mixin;

import com.xie.smfs.event.FootprintGeneratorEventHandler;
import he.entity.EchoEntity;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.UUID;

/**
 * 让「意识残响」留下的脚印媒介记在本尊头上。
 *
 * <h2>为什么需要这个</h2>
 * 本体生成脚印时，脚印方块里存的是“踩出脚印的实体 UUID”
 * （{@code FootprintGeneratorEventHandler#generateFootprintAtEntityFeet}）。
 * 柴刀/长枪的「肢解」会站在脚印上找这个 UUID 对应的实体：
 * <ul>
 *   <li>目标是玩家 → 按玩家灵异面板扣最大灵异值（真·肢解）；</li>
 *   <li>目标不是玩家也不是鬼（我们的残响就是）→ 直接吃
 *       {@code getSpiritDamageBonus() * 4} 的灵异伤害，残响当场消散，本尊一点事没有。</li>
 * </ul>
 *
 * <p>残响是本尊的影子，它踩出来的脚印当然应该算本尊的。这里把脚印里存的 UUID
 * 换成残响锁定的本尊 UUID：肢解落在脚印上时，找到的就是本尊本人，
 * 该扣灵异面板扣灵异面板，该反噬反噬，残响也不会再被“肢解”掉。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(FootprintGeneratorEventHandler.class)
public abstract class FootprintEchoOwnerMixin {

	@Redirect(
			method = "generateFootprintAtEntityFeet",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/entity/LivingEntity;getUuidAsString()Ljava/lang/String;"
			),
			require = 0
	)
	private static String eon$echoFootprintUsesOwner(LivingEntity entity) {
		if (entity instanceof EchoEntity echo) {
			UUID owner = echo.getTargetUuid();
			if (owner != null) {
				return owner.toString();
			}
		}
		return entity.getUuidAsString();
	}
}
