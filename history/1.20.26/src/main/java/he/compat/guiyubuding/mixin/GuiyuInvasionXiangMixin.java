package he.compat.guiyubuding.mixin;

import he.ExistenceOrNothingness;
import he.compat.GuiyuBudingCompat;
import he.skill.GuiXiangState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无限入侵的死亡回滚“剥离鬼相”。
 *
 * <p>回滚快照是化相期间抓的整份玩家 NBT，里面有 {@code eon_guixiang}
 * 和已经加到临时属性上的 60% 面板。补丁在复活后 5 tick 才写回快照，
 * 鬼相的 {@code onRespawn} 却已经先清过 carrier，直接还原会出现
 * “面板是化相面板、ACTIVE 是空的”的幽灵状态。
 *
 * <p>这里在快照写回前摘掉 {@code eon_guixiang}，写回后按 carrier 记的
 * delta 把 60% 再减掉一次。位置、背包、鬼槽仍然按快照回滚，只是
 * 不会把“化相中”这个状态一起回滚回来。
 *
 * <p><b>注入覆盖与脆弱点（审查核实；本轮只补注释，不改注入行为）</b>：
 * <ul>
 *   <li>RETURN 注入（{@link #eon$restorePanelAfterRewind}）未指定 ordinal，会对
 *       {@code applyPendingRevival} 的<b>所有</b> return 生效，包括「目标维度未加载」
 *       的早退（字节码 offset 41，发生在快照写回 offset 83 之前）。该早退也会触发
 *       carrier 移除与 {@code restoreAfterRewind}，但被调方已有三道显式守卫兜住：
 *       5 tick 内重开化相（{@code ACTIVE.containsKey}）、carrier 解析为空、
 *       以及快照未真正写回（当前临时属性 &lt; carrier.deltaMaxSpirit）时只清 carrier、
 *       不重复扣面板。故当前不是活跃缺陷。</li>
 *   <li>HEAD 反射硬编码字段名 {@code snapshot}（{@code getField} 只取 public 字段），
 *       guiyubuding 升级改名 / 改可见性时会静默走 catch 仅打 warn；本轮按口径不改成
 *       {@code getDeclaredField} 兜底，留待升级时回归。</li>
 *   <li>若日后要把 RETURN 收窄到「正常完成返回」，需导出字节码确认最后一个 return 的
 *       ordinal，或改在快照写回调用（{@code method_5651}）之后用 INVOKE 注入。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
@Mixin(value = com.xing.clone.InfiniteInvasionCloneManager.class, remap = false)
public abstract class GuiyuInvasionXiangMixin {

	@Unique
	private static final Map<UUID, NbtCompound> EON_GUIXIANG_CARRIERS = new HashMap<>();

	@Inject(method = "applyPendingRevival", at = @At("HEAD"))
	private static void eon$stripGuiXiang(ServerPlayerEntity player, @Coerce Object pending, CallbackInfo ci) {
		if (pending == null) {
			return;
		}
		try {
			// 反射硬编码 guiyubuding 的 public 字段名 snapshot；对方改名 / 改可见性会走 catch。
			Field field = pending.getClass().getField("snapshot");
			NbtCompound snapshot = (NbtCompound) field.get(pending);
			if (snapshot == null || !snapshot.contains("eon_guixiang")) {
				return;
			}
			NbtCompound carrier = snapshot.getCompound("eon_guixiang").copy();
			if (carrier.getBoolean("active")) {
				EON_GUIXIANG_CARRIERS.put(player.getUuid(), carrier);
				snapshot.remove("eon_guixiang");
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 剥离无限入侵快照里的鬼相失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	// 无 ordinal：对方法所有 return 生效，含快照写回前的早退；安全性由
	// GuiXiangState.restoreAfterRewind 的重入 / 空 carrier / 未写回三道守卫保证（见类注释）。
	@Inject(method = "applyPendingRevival", at = @At("RETURN"))
	private static void eon$restorePanelAfterRewind(ServerPlayerEntity player,
			@Coerce Object pending, CallbackInfo ci) {
		NbtCompound carrier = EON_GUIXIANG_CARRIERS.remove(player.getUuid());
		if (carrier == null) {
			return;
		}
		try {
			GuiXiangState.restoreAfterRewind(player, carrier);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 无限入侵回滚后恢复鬼相面板失败：{}",
					ExistenceOrNothingness.MOD_ID, t.toString());
		}
	}

	@Inject(method = "applyCloneRevival", at = @At("HEAD"), cancellable = true)
	private static void eon$invasionRevivalSixty(ServerPlayerEntity player, CallbackInfo ci) {
		if (GuiyuBudingCompat.isXiang(player, "infinite_invasion")) {
			GuiyuBudingCompat.applyInvasionRevival60(player);
			ci.cancel();
		}
	}
}
