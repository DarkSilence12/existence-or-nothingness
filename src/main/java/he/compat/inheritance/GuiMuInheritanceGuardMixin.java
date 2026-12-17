package he.compat.inheritance;

import com.asd.inherit.GhostInheritanceManager;
import he.skill.memory.GuimuMemoryBase;
import he.skill.memory.MemoryProjection;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 鬼母记忆线的继承补丁守卫（接口契约「三 · D」）。
 *
 * <p>神秘复苏补丁（{@code smfsbuding}）的 {@link GhostInheritanceManager#onEntityLoaded}
 * 会在实体加载时按天数概率把厉鬼 / 记忆影子等改写成「继承鬼」。鬼母记忆线有两类不该被
 * 继承逻辑改写的维度：
 * <ul>
 *   <li>{@link GuimuMemoryBase#KEY}：鬼母自己的持久记忆基地维度（{@code guimu_memory}），
 *       里面的记忆影子 / 玩家残影是剧情与地块的一部分；</li>
 *   <li>{@link MemoryProjection#isProjection}：别人的记忆只读副本、回忆杀战斗副本
 *       （{@code guimu_mirror_*} 临时世界），用完即删，绝不能让补丁在副本里落地继承
 *       实体，更不能把副本实体写进继承账本 / 存档。</li>
 * </ul>
 *
 * <p>在 {@code onEntityLoaded} 的 HEAD 直接 {@code ci.cancel()}，整个继承改写流程都不执行。
 *
 * <p><b>为什么放 compat 配置而不是主 mixins.json</b>：目标类来自可选依赖
 * {@code smfsbuding}（{@code com.asd.inherit.GhostInheritanceManager}，注意契约初稿里
 * 写的 {@code com.xie.smfsbuding...} 是错的，真实全类名以
 * {@code he.compat.SmfsbudingInheritCompat} 的 import 与补丁 jar 反编译为准）。
 * 本 mixin 注册在 {@code existence_or_nothingness.compat.inheritance.mixins.json}
 * （{@code required:false} + {@code defaultRequire:0}），没装补丁时整份配置跳过、不崩。
 *
 * <p>目标方法签名（补丁 0.2.0 生产字节码，javap 核实）：
 * {@code public static void onEntityLoaded(net.minecraft.class_1297, net.minecraft.class_3218)}，
 * 即 Yarn 映射下的 {@code (Entity, ServerWorld)}，静态方法，所以注入处理器也必须是 static。
 * 第三方类不在映射表，整只 mixin 与注入点都 {@code remap = false}。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = GhostInheritanceManager.class, remap = false)
public abstract class GuiMuInheritanceGuardMixin {

	@Inject(method = "onEntityLoaded", at = @At("HEAD"), cancellable = true,
			require = 0, remap = false)
	private static void eon$guardMemoryProjection(Entity entity, ServerWorld world, CallbackInfo ci) {
		if (world == null) {
			return;
		}
		if (MemoryProjection.isProjection(world)
				|| world.getRegistryKey().equals(GuimuMemoryBase.KEY)) {
			ci.cancel();
		}
	}
}
