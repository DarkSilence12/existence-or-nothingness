package he.mixin;

import he.compat.YangJianGuard;
import he.skill.SealedAiAccess;
import he.skill.WunianSeal;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.nbt.NbtCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 「断念 / 沉寂」期间<b>怪物无法重新锁定目标、也不能出手</b>。
 *
 * <p>只清空一次目标是不够的：实体 tick 的顺序是「状态效果 → AI 目标选择」，
 * 效果这一 tick 清掉目标，AI 下一步又会在同一 tick 里重新锁定并出手。
 * 所以在 {@code MobEntity#setTarget} 的 HEAD 上把<b>非空</b>的写入挡掉：
 * 清空（null）照常放行，重新索敌一律拒绝。
 *
 * <p>1.20.71 起还负责「删 AI」：真正停 AI 由 {@code WunianSeal} 走
 * {@code setAiDisabled(true)}（原版 NoAI：目标选择 / 寻路 / 近战全停），
 * 这里补两件事：
 * <ul>
 *   <li>{@code tryAttack} 在封印期间一律取消（不靠目标系统出手的生物也打不出来）；</li>
 *   <li>写存档时如果 NoAI 是断念临时给的，把 {@code NoAI} 从 NBT 里摘掉，
 *       不在存档里留「永久 NoAI」残留；重载后由 {@code WunianSeal.tickWorld} 重新接管。</li>
 * </ul>
 *
 * <p>只对挂着断念 / 沉寂的生物生效，普通怪物完全不受影响。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(MobEntity.class)
public abstract class MobTargetSealMixin implements SealedAiAccess {

	/** 本实体当前是否「被断念 / 沉寂临时停掉 AI」。 */
	@Unique
	private boolean eon$aiDisabledBySeal;

	@Override
	public boolean eon$aiDisabledBySeal() {
		return this.eon$aiDisabledBySeal;
	}

	@Override
	public void eon$setAiDisabledBySeal(boolean value) {
		this.eon$aiDisabledBySeal = value;
	}

	@Inject(method = "setTarget", at = @At("HEAD"), cancellable = true)
	private void eon$blockSealedTarget(LivingEntity target, CallbackInfo ci) {
		// 杨戬豁免：任何怪物（含本模组与主模组的鬼）都不许把他锁成目标。
		if (target != null && YangJianGuard.isProtected(target)) {
			ci.cancel();
			return;
		}
		if (target != null && WunianSeal.isSealed((MobEntity) (Object) this)) {
			ci.cancel();
		}
	}

	@Inject(method = "tryAttack", at = @At("HEAD"), cancellable = true)
	private void eon$blockSealedAttack(Entity target, CallbackInfoReturnable<Boolean> cir) {
		if (WunianSeal.isSealed((MobEntity) (Object) this)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
	private void eon$stripSealNoAiNbt(NbtCompound nbt, CallbackInfo ci) {
		// 临时停 AI 不留 NoAI 存档残留：读档后按状态效果重新判定
		if (this.eon$aiDisabledBySeal) {
			nbt.remove("NoAI");
		}
	}

	@Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
	private void eon$resetSealFlagOnLoad(NbtCompound nbt, CallbackInfo ci) {
		this.eon$aiDisabledBySeal = false;
	}
}