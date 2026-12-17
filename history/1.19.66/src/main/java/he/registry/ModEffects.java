package he.registry;

import he.ExistenceOrNothingness;
import he.effect.WunianSealEffect;
import he.effect.WuxingErasureEffect;
import he.effect.WushiBlindnessEffect;
import he.effect.WuwenHearingLossEffect;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;

/**
 * 状态效果注册。
 *
 * <p>自定义状态效果直接用原版注册表注册即可，不需要经过神秘复苏的 API。
 * 语言 key 为 {@code effect.<modid>.<path>}，
 * HUD 图标放在 {@code assets/<modid>/textures/mob_effect/<path>.png}。
 *
 * <h2>四条轴，同一件事只有一条 buff</h2>
 * <pre>
 *   wushi_blindness          10 级  无视鬼 · 视力损失（被动 + 失明技能共用）
 *   wuwen_deafness           10 级  无闻鬼 · 听力损失（被动 + 断听技能共用）
 *   wunian_thought_severed    1 级  无念鬼 · 念头被压住（断念 + 沉寂共用）
 *   wuxing_erasure         层数     无形鬼 · 被抹除（七级抹除的进度标记）
 * </pre>
 * 前两条影响视野 / 客户端音量；第三条是封印标记，服务端清目标、
 * Mixin 取消攻击与技能派发；最后一条只累计层数，不做 tick，
 * 但仍会显示自己的抹除进度图标。
 *
 * @author 长河
 * @license MIT
 */
public final class ModEffects {

	/** 视力损失（10 级；无视鬼被动副作用与「失明」技能共用一条）。 */
	public static final WushiBlindnessEffect WUSHI_BLINDNESS =
			register("wushi_blindness", new WushiBlindnessEffect(10, 0x0B0B10));

	/** 听力损失（10 级；无闻鬼被动副作用与「断听」技能共用一条）。 */
	public static final WuwenHearingLossEffect WUWEN_DEAFNESS =
			register("wuwen_deafness", new WuwenHearingLossEffect(10, 0x0A0A12));

	/** 念头被压住（断念 / 沉寂共用；不能攻击、不能使用厉鬼技能）。 */
	public static final WunianSealEffect WUNIAN_THOUGHT_SEVERED =
			register("wunian_thought_severed", new WunianSealEffect(0x0D1117));

	/** 被抹除（七级 · 抹除的进度标记，amplifier = 层数 - 1）。 */
	public static final WuxingErasureEffect WUXING_ERASURE =
			register("wuxing_erasure", new WuxingErasureEffect(0x101014));

	/**
	 * 异类 · 黑白视觉标记。
	 *
	 * <p>效果本身不做任何事，只当「这个玩家是四无异类」的客户端可见标记：
	 * 客户端看到它就挂上去色后处理（见 {@code WushiGrayscale}）。
	 * 用 buff 而不是自定义网络包，是因为原版状态效果本来就会同步给客户端。
	 */
	public static final StatusEffect ANOMALY_VISION = register("anomaly_vision",
			new StatusEffect(net.minecraft.entity.effect.StatusEffectCategory.NEUTRAL,
					0x141418) {
			});

	/** 无我鬼 · 意识空白（不能行动、不能攻击、不能用技能）。 */
	public static final he.effect.WuwoBlankEffect WUWO_BLANK =
			register("wuwo_blank", new he.effect.WuwoBlankEffect(0x05060A));

	private ModEffects() {
	}

	private static <T extends StatusEffect> T register(String path, T effect) {
		return Registry.register(Registries.STATUS_EFFECT,
				new Identifier(ExistenceOrNothingness.MOD_ID, path), effect);
	}

	/** 触发类加载。 */
	public static void init() {
		ExistenceOrNothingness.LOGGER.info("[{}] 状态效果注册完成: {} / {} / {} / {} / {} / {}",
				ExistenceOrNothingness.MOD_ID,
				Registries.STATUS_EFFECT.getId(WUSHI_BLINDNESS),
				Registries.STATUS_EFFECT.getId(WUWEN_DEAFNESS),
				Registries.STATUS_EFFECT.getId(WUNIAN_THOUGHT_SEVERED),
				Registries.STATUS_EFFECT.getId(WUXING_ERASURE),
				Registries.STATUS_EFFECT.getId(ANOMALY_VISION),
				Registries.STATUS_EFFECT.getId(WUWO_BLANK));
	}
}
