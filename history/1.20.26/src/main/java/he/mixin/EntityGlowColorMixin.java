package he.mixin;

import com.xie.smfs.registry.ModEffects;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 让鬼域透视的描边在黑色鬼域里保持可见。
 *
 * <h2>问题</h2>
 * 本体的 {@code com.xie.smfs.mixin.client.EntityMixin} 在
 * {@code Entity#getTeamColorValue()} 的 <b>HEAD</b> 直接取消方法并返回鬼域色调，
 * 把鬼域内生物的发光描边<b>染成鬼域颜色</b>。黑色鬼域的色调是 {@code (0,0,0)} ——
 * 描边也被染成纯黑，在本来就全黑的失明画面上等于完全看不见
 * （这就是「开鬼域后高亮消失」的原因）。
 *
 * <h2>做法</h2>
 * 在同一方法、同一个 HEAD 点再注入一次，优先级 2000（本体 SMFS 的
 * {@code EntityMixin} 是默认 1000）。
 * Mixin 0.8.7 按 priority <b>升序</b>应用 mixin（低优先级先应用）；同一个 HEAD
 * 注入点上，后应用的 mixin 会把 HEAD 回调块插到方法最前面，因此 <b>priority 越高，
 * HEAD 回调越先执行</b>，先 {@code cancel()} 的块会短路其后的 HEAD 块。
 * 本类原先用 500（低于 1000）会先被应用、HEAD 块被后应用的 SMFS 顶到后面，
 * 运行时 SMFS 先取消并染黑，本类被短路、紫描边失效。提到 2000（与同库
 * BellDeathFirstMixin 的 2000 一致）后本类后应用、HEAD 块位于最前：命中
 * 「黑域内、32 格内、正在发光的生物」就直接取消并返回本体紫色鬼域用的同款紫色
 * {@code 0x990099}（玩家指定的「开始那版紫色」），本体的黑色染色根本不会执行。
 * 其他实体不取消，保持本体行为。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = Entity.class, priority = 2000)
public abstract class EntityGlowColorMixin {

	/** 与 WushiGhostEntity.DOMAIN_RADIUS 一致（客户端常量，不加载实体类）。 */
	@Unique
	private static final double EON_GLOW_RADIUS = 32.0;

	/** 与本体紫色鬼域 {@code computeGhostDomainTintStatic} 的 (0.6,0,0.6) 同款。 */
	@Unique
	private static final int EON_GLOW_COLOR = 0x990099;

	@Unique
	private static boolean eon$logged;

	/** 虚影被照片持有人追踪时的描边色（同一个紫色）。 */
	@Unique
	private static final int EON_ECHO_COLOR = 0xC060FF;

	@Inject(method = "getTeamColorValue", at = @At("HEAD"), cancellable = true)
	private void eon$keepGlowVisible(CallbackInfoReturnable<Integer> cir) {
		Entity self = (Entity) (Object) this;
		// 被追踪的虚影：不管在不在鬼域里都固定成紫色描边
		if (self instanceof he.entity.EchoEntity && he.client.EchoTrackerClient.isHighlighted(self)) {
			cir.setReturnValue(EON_ECHO_COLOR);
			cir.cancel();
			return;
		}
		ClientPlayerEntity player = MinecraftClient.getInstance().player;
		if (player == null || self == player || !(self instanceof LivingEntity)) {
			return;
		}
		// 只处理无视鬼域（本体黑色鬼域）；别的鬼域保留本体配色
		if (!player.hasStatusEffect(ModEffects.BLACK_GHOST_DOMAIN)) {
			return;
		}
		if (!self.isGlowing()) {
			return;
		}
		if (player.squaredDistanceTo(self) > EON_GLOW_RADIUS * EON_GLOW_RADIUS) {
			return;
		}
		// 直接截胡本体 HEAD 的黑色染色，描边保持玩家认可的紫色
		cir.setReturnValue(EON_GLOW_COLOR);
		cir.cancel();
		if (!eon$logged) {
			eon$logged = true;
			he.ExistenceOrNothingness.LOGGER.info("[EON] 黑域描边已锁定为紫色 0x990099（EntityGlowColorMixin 生效）");
		}
	}
}
