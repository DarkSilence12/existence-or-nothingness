package he.mixin;

import he.client.AnomalyHearingClient;
import he.client.WuwenHearingClient;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.client.sound.SoundSystem;
import net.minecraft.sound.SoundCategory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 客户端音量整形：无闻鬼 / 异类的听力衰减，外加两条豁免。
 *
 * <h2>衰减点</h2>
 * 目标方法是 {@code SoundSystem#getAdjustedVolume(float, SoundCategory)}：
 * 开新声音、以及播放中的循环声音每 tick 更新音量时都会走它。
 *
 * <h2>四类处理</h2>
 * <ol>
 *   <li><b>完全豁免</b>（八音盒音乐、本模组仪式铃）：原样返回，
 *       连无闻鬼的系数都不乘 —— 仪式最后几十秒听力被抹到 10 级也要听得见铃；</li>
 *   <li><b>异类 · 灵异层的耳朵</b>：鬼 / 棺材 / 铃类音源 ×5 把音量抬回来，
 *       普通声音 ×0.4 再压下去（见 {@link AnomalyHearingClient}）；</li>
 *   <li><b>无闻鬼</b>：整体按等级乘系数（{@link WuwenHearingClient#factor()}）。</li>
 * </ol>
 *
 * <p>这个方法只有音量与分类，<b>拿不到具体音源</b>，所以在
 * {@code play(SoundInstance)} 与 {@code getAdjustedVolume(SoundInstance)}
 * 两个能拿到音源的入口用 ThreadLocal 记下「豁免 + 额外系数」，
 * 回到这里读。用 ThreadLocal 是因为声音更新可能发生在声音线程。
 *
 * <p><b>不修改 {@code GameOptions} 的主音量</b>，也不影响别的玩家。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(SoundSystem.class)
public abstract class SoundVolumeMixin {

	/** 当前线程处理的音源是否完全豁免听力衰减。 */
	private static final ThreadLocal<Boolean> EON_EXEMPT =
			ThreadLocal.withInitial(() -> Boolean.FALSE);

	/** 当前线程处理的音源要额外乘的系数（异类的灵异层耳朵）。 */
	private static final ThreadLocal<Float> EON_FACTOR =
			ThreadLocal.withInitial(() -> 1.0f);

	@Inject(
			method = "getAdjustedVolume(FLnet/minecraft/sound/SoundCategory;)F",
			at = @At("RETURN"),
			cancellable = true
	)
	private void eon$applyHearingLoss(float volume, SoundCategory category,
									  CallbackInfoReturnable<Float> cir) {
		// 1）八音盒 / 仪式铃：一点都不能压
		if (EON_EXEMPT.get()) {
			return;
		}
		// 3）无闻鬼等级系数（没有该效果时为 1.0）
		float factor = WuwenHearingClient.factor();
		// 2）异类的按音源分层（非异类时为 1.0）
		factor *= EON_FACTOR.get();
		if (factor >= 0.9999F) {
			return;
		}
		float adjusted = cir.getReturnValue() * Math.max(0.0F, Math.min(1.0F, factor));
		cir.setReturnValue(adjusted);
	}

	/** 开新声：标记这条音源的豁免与额外系数。 */
	@Inject(method = "play(Lnet/minecraft/client/sound/SoundInstance;)V", at = @At("HEAD"))
	private void eon$markPlay(SoundInstance instance, CallbackInfo ci) {
		mark(instance);
	}

	@Inject(method = "play(Lnet/minecraft/client/sound/SoundInstance;)V", at = @At("RETURN"))
	private void eon$clearPlay(SoundInstance instance, CallbackInfo ci) {
		clear();
	}

	/** 播放中的音量更新：标记后由内层 getAdjustedVolume(float, category) 读取。 */
	@Inject(
			method = "getAdjustedVolume(Lnet/minecraft/client/sound/SoundInstance;)F",
			at = @At("HEAD")
	)
	private void eon$markInstance(SoundInstance instance, CallbackInfoReturnable<Float> cir) {
		mark(instance);
	}

	@Inject(
			method = "getAdjustedVolume(Lnet/minecraft/client/sound/SoundInstance;)F",
			at = @At("RETURN")
	)
	private void eon$clearInstance(SoundInstance instance, CallbackInfoReturnable<Float> cir) {
		clear();
	}

	private static void mark(SoundInstance instance) {
		boolean exempt = WuwenHearingClient.isHearingExempt(instance);
		EON_EXEMPT.set(exempt);
		EON_FACTOR.set(exempt ? 1.0f : AnomalyHearingClient.factorFor(instance));
	}

	private static void clear() {
		EON_EXEMPT.set(Boolean.FALSE);
		EON_FACTOR.set(1.0f);
	}
}
