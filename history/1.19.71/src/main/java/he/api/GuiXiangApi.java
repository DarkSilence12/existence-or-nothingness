package he.api;

import he.skill.GuiXiangState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 鬼相 · 附属适配 API。
 *
 * <h2>什么时候用</h2>
 * <ul>
 *   <li>如果附属鬼走本体 {@code GhostSkillSystem} 的 V/G/N/J，或者它的鬼域能通过本体
 *       {@code GhostDomainManager} 打开，<b>不需要注册</b>；鬼相的自动桥会直接连。</li>
 *   <li>如果附属鬼有自己的按键、自己的网络包、自己的技能控制器，自动桥接不上，
 *       再注册这个 API。</li>
 * </ul>
 *
 * <h2>注册时机</h2>
 * 在主模组的 common 初始化里注册（客户端和服务端都要执行），类型字符串必须与
 * {@code BaseGhostEyeItem#getGhostType()} 完全一致。
 *
 * <pre>{@code
 * GuiXiangApi.registerSkill("my_ghost", GuiXiangApi.Skill.V, (player, type, level) -> {
 *     // 在这里执行目标鬼的 V 技能
 *     return true; // 返回 false 表示没处理，鬼相会继续走兜底
 * });
 *
 * GuiXiangApi.registerDomain("my_ghost", new GuiXiangApi.DomainHandler() {
 *     public boolean open(ServerPlayerEntity player, String type, int level) { ... return true; }
 *     public boolean close(ServerPlayerEntity player, String type) { ... return true; }
 * });
 * }</pre>
 *
 * <h2>边界</h2>
 * API 只在「鬼相化相成该鬼、且鬼相仍是主鬼」时被调用；解除化相、切走主鬼后不会再来。
 * 技能/鬼域的具体数值、冷却、副作用由适配方自己负责，鬼相只负责把调用转过来。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangApi {

	private static final Logger LOGGER = LoggerFactory.getLogger("existence_or_nothingness/guixiang-api");
	private static final Map<String, Map<Skill, SkillHandler>> SKILLS = new ConcurrentHashMap<>();
	private static final Map<String, DomainHandler> DOMAINS = new ConcurrentHashMap<>();
	private static final Map<String, PassiveHandler> PASSIVES = new ConcurrentHashMap<>();
	private static final Map<String, Listener> LISTENERS = new ConcurrentHashMap<>();
	private static final ThreadLocal<Boolean> CLOSING = new ThreadLocal<>();

	private GuiXiangApi() {
	}

	/** 鬼相的四个技能键。 */
	public enum Skill {
		V, G, N, J
	}

	/** 单个技能处理器。返回 true 表示已处理，false 交给鬼相兜底。 */
	@FunctionalInterface
	public interface SkillHandler {
		boolean use(ServerPlayerEntity player, String ghostType, int level);
	}

	/** 目标鬼的鬼域处理器。 */
	public interface DomainHandler {
		/** 打开鬼域；返回 true 表示已打开。 */
		boolean open(ServerPlayerEntity player, String ghostType, int level);

		/** 关闭鬼域；返回 true 表示已处理。 */
		boolean close(ServerPlayerEntity player, String ghostType);

		/** 自定义鬼域是否开着；不用本体效果实现时覆盖它，K 才能正常开关。 */
		default boolean isOpen(ServerPlayerEntity player, String ghostType) {
			return false;
		}
	}

	/** 每 20 tick 调一次，做目标鬼的被动。 */
	@FunctionalInterface
	public interface PassiveHandler {
		void tick(ServerPlayerEntity player, String ghostType, int level);
	}

	/** 化相开始/结束监听，适合做一次性的状态初始化与清理。 */
	public interface Listener {
		default void onBegin(ServerPlayerEntity player, String ghostType, int level) {
		}

		default void onEnd(ServerPlayerEntity player, String ghostType, int level) {
		}
	}

	public static void registerSkill(String ghostType, Skill skill, SkillHandler handler) {
		if (ghostType == null || ghostType.isEmpty() || skill == null || handler == null) {
			return;
		}
		SKILLS.computeIfAbsent(ghostType, key -> new ConcurrentHashMap<>()).put(skill, handler);
	}

	public static void registerDomain(String ghostType, DomainHandler handler) {
		if (ghostType == null || ghostType.isEmpty() || handler == null) {
			return;
		}
		DOMAINS.put(ghostType, handler);
	}

	public static void registerPassive(String ghostType, PassiveHandler handler) {
		if (ghostType == null || ghostType.isEmpty() || handler == null) {
			return;
		}
		PASSIVES.put(ghostType, handler);
	}

	public static void registerListener(String ghostType, Listener listener) {
		if (ghostType == null || ghostType.isEmpty() || listener == null) {
			return;
		}
		LISTENERS.put(ghostType, listener);
	}

	public static boolean hasSkill(String ghostType, Skill skill) {
		Map<Skill, SkillHandler> map = SKILLS.get(ghostType);
		return map != null && map.containsKey(skill);
	}

	/** 服务端：把一次 V/G/N/J 转给适配方。返回 false 表示没人接。 */
	public static boolean useSkill(ServerPlayerEntity player, String ghostType, Skill skill) {
		if (player == null || ghostType == null || skill == null) {
			return false;
		}
		Map<Skill, SkillHandler> map = SKILLS.get(ghostType);
		if (map == null) {
			return false;
		}
		SkillHandler handler = map.get(skill);
		if (handler == null) {
			return false;
		}
		try {
			return handler.use(player, ghostType, level(player));
		} catch (Throwable t) {
			LOGGER.error("鬼相 API 技能处理失败：type={} skill={}", ghostType, skill, t);
			return false;
		}
	}

	public static boolean hasDomain(String ghostType) {
		return ghostType != null && DOMAINS.containsKey(ghostType);
	}

	/** 服务端：自定义鬼域是否开着。 */
	public static boolean isDomainOpen(ServerPlayerEntity player, String ghostType) {
		if (player == null || ghostType == null) {
			return false;
		}
		DomainHandler handler = DOMAINS.get(ghostType);
		if (handler == null) {
			return false;
		}
		try {
			return handler.isOpen(player, ghostType);
		} catch (Throwable t) {
			LOGGER.error("鬼相 API 鬼域状态查询失败：type={}", ghostType, t);
			return false;
		}
	}

	/** 服务端：打开目标鬼的鬼域。返回 false 表示没接或没打开。 */
	public static boolean openDomain(ServerPlayerEntity player, String ghostType) {
		if (player == null || ghostType == null) {
			return false;
		}
		DomainHandler handler = DOMAINS.get(ghostType);
		if (handler == null) {
			return false;
		}
		try {
			return handler.open(player, ghostType, level(player));
		} catch (Throwable t) {
			LOGGER.error("鬼相 API 鬼域打开失败：type={}", ghostType, t);
			return false;
		}
	}

	/** 服务端：关闭目标鬼的鬼域。 */
	public static boolean closeDomain(ServerPlayerEntity player, String ghostType) {
		if (player == null || ghostType == null || Boolean.TRUE.equals(CLOSING.get())) {
			return false;
		}
		DomainHandler handler = DOMAINS.get(ghostType);
		if (handler == null) {
			return false;
		}
		CLOSING.set(Boolean.TRUE);
		try {
			return handler.close(player, ghostType);
		} catch (Throwable t) {
			LOGGER.error("鬼相 API 鬼域关闭失败：type={}", ghostType, t);
			return false;
		} finally {
			CLOSING.remove();
		}
	}

	public static void tick(ServerPlayerEntity player, String ghostType) {
		if (player == null || ghostType == null) {
			return;
		}
		PassiveHandler passive = PASSIVES.get(ghostType);
		if (passive != null) {
			try {
				passive.tick(player, ghostType, level(player));
			} catch (Throwable t) {
				LOGGER.error("鬼相 API 被动处理失败：type={}", ghostType, t);
			}
		}
	}

	public static void onBegin(ServerPlayerEntity player, String ghostType) {
		Listener listener = LISTENERS.get(ghostType);
		if (listener != null) {
			try {
				listener.onBegin(player, ghostType, level(player));
			} catch (Throwable t) {
				LOGGER.error("鬼相 API onBegin 失败：type={}", ghostType, t);
			}
		}
	}

	public static void onEnd(ServerPlayerEntity player, String ghostType) {
		Listener listener = LISTENERS.get(ghostType);
		if (listener != null) {
			try {
				listener.onEnd(player, ghostType, level(player));
			} catch (Throwable t) {
				LOGGER.error("鬼相 API onEnd 失败：type={}", ghostType, t);
			}
		}
	}

	/** 当前是否在化相。 */
	public static boolean isActive(PlayerEntity player) {
		return GuiXiangState.isActive(player);
	}

	/** 当前相的目标鬼类型；不在化相返回 null。 */
	public static String activeType(PlayerEntity player) {
		return GuiXiangState.activeType(player);
	}

	/** 当前相的等级快照；不在化相返回 0。 */
	public static int level(PlayerEntity player) {
		return GuiXiangState.activeLevel(player);
	}

	/** 鬼相现在是不是主鬼。 */
	public static boolean isMain(PlayerEntity player) {
		return GuiXiangState.isMainGuiXiang(player);
	}
}
