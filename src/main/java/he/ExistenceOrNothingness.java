package he;

import com.xie.smfs.api.ConfigAPI;
import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.GhostRendererAPI;
import com.xie.smfs.api.PopupAPI;
import com.xie.smfs.api.TameableItemAPI;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Existence or Nothingness —— 全局常量与「API 安全访问器」。
 *
 * <p>神秘复苏的 {@code GhostAPI} / {@code TameableItemAPI} / {@code ConfigAPI}
 * 都是在 {@code Smfs#onInitialize()} 里才 {@code register(...)} 的。
 * 在它们注册之前调用 {@code getInstance()} 会抛 {@code IllegalStateException}。
 *
 * <p>本类的 {@link #ghost()} / {@link #tameable()} / {@link #config()} 统一做了
 * {@code isRegistered()} 判断，任何时候调用都不会崩。
 * <b>请优先使用它们，不要直接写 {@code GhostAPI.getInstance()}</b>。
 *
 * @author 长河
 * @license MIT
 */
public final class ExistenceOrNothingness {

	/** 本模组的 modId，必须与 fabric.mod.json 中的 id 保持一致。 */
	public static final String MOD_ID = "existence_or_nothingness";

	/** 神秘复苏本体的 modId。 */
	public static final String SMFS_MOD_ID = "smfs";

	/**
	 * 无视鬼的鬼类型标识符 —— <b>全模组唯一来源</b>。
	 *
	 * <p>这个字符串同时被四处使用，改名字只改这里：
	 * <ul>
	 *   <li>驾驭物 {@code BaseGhostEyeItem#getGhostType()}</li>
	 *   <li>技能派发 {@code GhostSkillSystem.registerXSkillHandler(ghostType, ...)}</li>
	 *   <li>鬼类型映射 {@code GhostUtils.registerAddon*Mapping}</li>
	 *   <li>自然生成配置键</li>
	 * </ul>
	 */
	public static final String WUSHI_GHOST = "wushi_ghost";

	/**
	 * 无闻鬼的鬼类型标识符。
	 *
	 * <p>和无视鬼一样，物品 ID、实体 ID、鬼类型字符串共用这一个名字，
	 * 它们分属不同注册表，不会冲突。
	 */
	public static final String WUWEN_GHOST = "wuwen_ghost";

	/**
	 * 无念鬼的鬼类型标识符。
	 *
	 * <p>和另外两只鬼一样，物品 ID / 实体 ID / 鬼类型字符串共用这个名字。
	 * <b>无念鬼没有鬼域</b>，所以这个类型不会出现在鬼域开关的分支里。
	 */
	public static final String WUNIAN_GHOST = "wunian_ghost";

	/**
	 * 无形鬼的鬼类型标识符。
	 *
	 * <p>物品 ID / 实体 ID / 鬼类型字符串共用这个名字。
	 * <b>无形鬼同样没有鬼域</b>：K 直接静默返回；
	 * 它的技能也<b>不要求</b>鬼域 —— 被沉寂（本体鬼域被关、面板归零）以后依旧可用，
	 * 这是它和其他鬼最大的区别。
	 */
	public static final String WUXING_GHOST = "wuxing_ghost";

	/**
	 * 无我鬼的鬼类型标识符。
	 *
	 * <p>物品 ID / 实体 ID / 鬼类型字符串共用这个名字。
	 * <b>没有鬼域</b>：K 静默返回；它吃的是「自我」——驾驭者自己也会被扣自我值。
	 * 七级 G 会主动清零自我值，把自己推进「丢失自我」。
	 */
	public static final String WUWO_GHOST = "wuwo_ghost";

	/**
	 * 鬼相的鬼类型标识。
	 *
	 * <p>物品 ID / 鬼类型字符串共用这个名字（和五鬼同一套命名惯例）。
	 * 鬼相有野生实体：张和死后从尸体位置爆出，黄金容器封印后驯服成驾驭物。
	 */
	public static final String GUIXIANG_GHOST = "guixiang_ghost";

	/**
	 * 鬼母的鬼类型标识。
	 *
	 * <p>记忆线：驾驭之后一直记录主人走过的时间，可入侵任何一段被记下的过去。
	 */
	public static final String GUIMU_GHOST = "guimu_ghost";

	/**
	 * 鬼母觉醒后的<b>显示类型</b>。
	 *
	 * <p>只用于驾驭面板的技能表替换，不是真实鬼类型：
	 * 实际鬼仍是 {@link #GUIMU_GHOST}，NBT、技能判定、鬼域都不变。
	 */
	public static final String GUIMU_AWAKENED_GHOST = "guimu_ghost_awakened";

	/** 理论神格（第六只鬼）的类型标识。 */
	public static final String GODHEAD_GHOST = "godhead";

	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static String cachedVersion;

	private ExistenceOrNothingness() {
	}

	/** @return 本模组版本号（读不到时给 {@code dev}）。 */
	public static String version() {
		if (cachedVersion == null) {
			try {
				cachedVersion = FabricLoader.getInstance().getModContainer(MOD_ID)
						.map(container -> container.getMetadata().getVersion().getFriendlyString())
						.orElse("dev");
			} catch (Throwable t) {
				cachedVersion = "dev";
			}
		}
		return cachedVersion;
	}

	// ------------------------------------------------------------------
	// 安全访问器（API 未就绪时返回 null，绝不抛异常）
	// ------------------------------------------------------------------

	/** @return GhostAPI 实例；本体尚未注册时返回 {@code null}。 */
	public static GhostAPI ghost() {
		return GhostAPI.isRegistered() ? GhostAPI.getInstance() : null;
	}

	/** @return TameableItemAPI 实例；本体尚未注册时返回 {@code null}。 */
	public static TameableItemAPI tameable() {
		return TameableItemAPI.isRegistered() ? TameableItemAPI.getInstance() : null;
	}

	/** @return ConfigAPI 实例；本体尚未注册时返回 {@code null}。 */
	public static ConfigAPI config() {
		return ConfigAPI.isRegistered() ? ConfigAPI.getInstance() : null;
	}

	/**
	 * @return GhostRendererAPI 实例。
	 *         <b>注意</b>：它只在 {@code SmfsClient} 的静态初始化块中注册，
	 *         客户端入口阶段大概率还没就绪，调用前务必判空。
	 */
	public static GhostRendererAPI renderer() {
		return GhostRendererAPI.isRegistered() ? GhostRendererAPI.getInstance() : null;
	}

	/**
	 * @return PopupAPI 实例。仅存在于客户端，服务端调用必定返回 {@code null}。
	 */
	public static PopupAPI popup() {
		return isClient() && PopupAPI.isRegistered() ? PopupAPI.getInstance() : null;
	}

	/** @return 是否为客户端（物理端判断，与 {@code @Environment} 无关）。 */
	public static boolean isClient() {
		try {
			return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
		} catch (Throwable t) {
			return false;
		}
	}
}
