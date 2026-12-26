package he.compat;

import he.ExistenceOrNothingness;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;

/**
 * 本体（神秘复苏）版本差异的运行时兼容层。
 *
 * <h2>为什么要有这层</h2>
 * 本模组要同时跑在两种本体上：
 * <ul>
 *   <li><b>正式发行版</b> {@code [XIE]神秘复苏-1.20.1-fabric-1.5.0.jar}：API 少，
 *       没有 {@code SilenceHelper}，也没有 {@code GhostDomainManager.GhostDomainExtension} 扩展点；</li>
 *   <li><b>开发版</b> {@code smfs-26.10.24 / 26.11.7}：两者都有。</li>
 * </ul>
 * 直接引用老版本没有的类，会在类加载阶段 {@code NoClassDefFoundError}。
 * 所以这里只保留“探测 + 反射 / 降级”，编译目标仍然用新版。
 *
 * @author 长河
 * @license MIT
 */
public final class SmfsCompat {

	/** 新版本体才有 {@code com.xie.smfs.manager.SilenceHelper}。 */
	public static final boolean HAS_SILENCE_HELPER =
			exists("com.xie.smfs.manager.SilenceHelper");

	/** 新版本体才有 {@code GhostDomainManager.GhostDomainExtension} 扩展点。 */
	public static final boolean HAS_DOMAIN_EXTENSION =
			exists("com.xie.smfs.manager.GhostDomainManager$GhostDomainExtension");

	/** {@code SilenceHelper.applySilence} 一次性解析后的反射方法；解析失败为 null。 */
	private static boolean silenceResolved;
	private static java.lang.reflect.Method silenceApplyMethod;

	private SmfsCompat() {
	}

	/**
	 * 给目标挂本体沉寂（压制 + 关鬼域 + 停击杀规则）。
	 *
	 * <p>老本体没有 {@code SilenceHelper}：退回直接挂 {@code smfs:silence}，
	 * 效果没那么全（不会自动关鬼域），但不会崩，也不会少一个 buff。
	 */
	public static void applySilence(LivingEntity entity, int duration) {
		if (entity == null || duration <= 0) {
			return;
		}
		// 记忆回放体不挂本体沉寂（WunianSeal.apply 已先挡，这里是直接调用方的汇聚兜底）
		if (he.entity.EchoEntity.isMemoryReplay(entity)) {
			return;
		}
		// 杨戬豁免：不调用主模组 SilenceHelper，也不直接挂 smfs:silence。
		if (he.compat.YangJianGuard.isProtected(entity)) {
			return;
		}
		if (HAS_SILENCE_HELPER) {
			java.lang.reflect.Method silence = resolveSilenceMethod();
			if (silence != null) {
				try {
					silence.invoke(null, entity, duration, 0);
					return;
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn(
							"[{}] 调用本体 SilenceHelper 失败，退回直接挂 smfs:silence",
							ExistenceOrNothingness.MOD_ID, t);
				}
			}
		}
		entity.addStatusEffect(new StatusEffectInstance(
				com.xie.smfs.registry.ModEffects.SILENCE, duration, 0, false, false, false));
	}

	/** 一次性解析 {@code SilenceHelper.applySilence}；失败缓存为 null，沿用 HAS_SILENCE_HELPER 兜底语义。 */
	private static java.lang.reflect.Method resolveSilenceMethod() {
		if (!silenceResolved) {
			silenceResolved = true;
			try {
				Class<?> helper = Class.forName("com.xie.smfs.manager.SilenceHelper");
				silenceApplyMethod = helper.getMethod("applySilence", LivingEntity.class, int.class, int.class);
			} catch (Throwable ignored) {
				silenceApplyMethod = null;
			}
		}
		return silenceApplyMethod;
	}

	private static boolean exists(String className) {
		try {
			Class.forName(className, false, SmfsCompat.class.getClassLoader());
			return true;
		} catch (Throwable t) {
			return false;
		}
	}
}
