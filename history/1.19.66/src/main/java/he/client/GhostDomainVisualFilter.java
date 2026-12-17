package he.client;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.registry.Registries;

import java.util.HashSet;
import java.util.Set;

/**
 * 隐藏「没有鬼域等级却挂着鬼域标记」的厉鬼的<b>黑色鬼域球</b>。
 *
 * <h2>为什么需要它</h2>
 * 本体给每只厉鬼传了一个 {@code hasGhostDomain} 标记和一个鬼域等级：
 * 抬头鬼（{@code smfs:taitou_ghost}）传的是<b>有鬼域、等级 0、半径 32</b>，
 * 而 {@code GhostEntity} 的构造函数里 {@code ghostDomainEnabled} 默认是 {@code true}。
 * 于是本体自己的 {@code GhostDomainClientTracker} 会把它当成一座生效中的鬼域，
 * 由 {@code GhostDomainWorldRenderer} 画成一颗 32 格半径的<b>纯黑球</b>
 * （{@code getGhostDomainColor()} 默认返回 {@code "black"}）——
 * 玩家看到的「抬头鬼哪里来的鬼域」就是这个球，和本模组的神域没有任何关系。
 *
 * <h2>做什么</h2>
 * 只改<b>客户端</b>的这一份实体状态：把「有域标记、但域等级 ≤ 0」的鬼
 * {@code setGhostDomainEnabled(false)}。本体每 tick 的 tracker 会跳过它，
 * 球就不画了；服务端的规律 / 判定 / 域内效果一律不动，
 * 也没有任何网络包，别的玩家看到的还是原样。
 *
 * <h2>为什么不用 mixin 拦 tracker</h2>
 * {@code GhostDomainClientTracker} 是本体内部类，换个本体版本名字就可能变。
 * 改客户端实体状态只用到 {@link GhostEntity} 上早就公开的四个方法，
 * 版本差异只会「多隐藏 / 少隐藏」，不会崩。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class GhostDomainVisualFilter {

	/** 扫描间隔（tick）：一秒一次足够，实体加载后最多一秒内被处理。 */
	private static final int SCAN_INTERVAL = 20;

	/**
	 * 是否隐藏「域等级 ≤ 0」的鬼域球。
	 *
	 * <p>关掉它就回到原版表现：抬头鬼这种只有域标记的鬼也会挂一颗黑球。
	 */
	private static final boolean HIDE_LEVEL_ZERO = true;

	/** 已经打过日志的实体类型，避免刷屏。 */
	private static final Set<String> LOGGED = new HashSet<>();

	private static int ticks;

	private GhostDomainVisualFilter() {
	}

	public static void register() {
		if (!HIDE_LEVEL_ZERO) {
			return;
		}
		ClientTickEvents.END_CLIENT_TICK.register(GhostDomainVisualFilter::tick);
	}

	private static void tick(MinecraftClient client) {
		if (++ticks % SCAN_INTERVAL != 0) {
			return;
		}
		ClientWorld world = client.world;
		if (world == null) {
			return;
		}
		for (Entity entity : world.getEntities()) {
			if (!(entity instanceof GhostEntity ghost)) {
				continue;
			}
			if (!ghost.hasGhostDomain() || !ghost.isGhostDomainEnabled()) {
				continue;
			}
			// 有等级的是真鬼域（本模组的无视 / 无闻传的就是 1 级），保持原样
			if (ghost.getGhostDomainLevel() > 0) {
				continue;
			}
			ghost.setGhostDomainEnabled(false);
			String id = Registries.ENTITY_TYPE.getId(ghost.getType()).toString();
			if (LOGGED.add(id)) {
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 已隐藏 {} 的无等级鬼域球（本体只给了域标记，没给域等级）",
						ExistenceOrNothingness.MOD_ID, id);
			}
		}
	}
}
