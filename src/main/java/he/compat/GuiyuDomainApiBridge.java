package he.compat;

import com.bai.guiyu.api.GuiyuDomainAPI;
import com.bai.guiyu.patch.client.render.DomainPalette;
import net.minecraft.entity.player.PlayerEntity;

import java.util.UUID;

/**
 * guiyu 0.9 公开 API 的直接调用桥。
 *
 * <p>本类只在 {@code guiyu} 已加载时才会被 {@link GuiyuDomainCompat} 触碰；
 * guiyu 不在场时类加载失败会被上层捕获，不会把本模组带崩。
 *
 * <p>这里只放 {@code com.bai.guiyu.api} 的公开能力。层数表 / 显式等级 /
 * 开域鬼槽等级是 guiyu 内部实现，公开 API 没有等价入口，仍由
 * {@link GuiyuDomainCompat} 单独做反射兜底。
 *
 * @author 长河
 * @license MIT
 */
final class GuiyuDomainApiBridge {

	private GuiyuDomainApiBridge() {
	}

	/** 触发类加载并确认核心 API 真的可调用。 */
	static void ping() {
		GuiyuDomainAPI.colorCount();
	}

	static void setPlayerLevel(PlayerEntity player, int level) {
		GuiyuDomainAPI.setPlayerDomainLevel(player, level);
	}

	static void clearPlayerLevel(PlayerEntity player) {
		GuiyuDomainAPI.clearPlayerDomainLevel(player);
	}

	/** 写玩家域的对抗度（1.20.71：对齐成「对抗度 = 域级」）。 */
	static void setPlayerAdversarial(UUID id, float ar) {
		GuiyuDomainAPI.setGhostAdversarial(id, ar);
	}

	/** 清对抗度（guiyu 公开 API 没有单独清对抗度的入口，反射内部表方法）。 */
	static void clearPlayerAdversarial(UUID id) {
		if (id == null) {
			return;
		}
		try {
			Class<?> tier = Class.forName("com.bai.guiyu.patch.feature.GhostDomainTier");
			tier.getMethod("clearAdversarial", UUID.class).invoke(null, id);
		} catch (Throwable ignored) {
			// 旧版 guiyu 没有这个方法：忽略
		}
	}

	static int playerDomainLayer(PlayerEntity player) {
		return GuiyuDomainAPI.playerDomainLayer(player);
	}

	static boolean isGhostEye(PlayerEntity player) {
		return GuiyuDomainAPI.isGhostEye(player);
	}

	static void setPlayerDomainSource(PlayerEntity player, UUID sourceGhostId, int sourceSlot) {
		GuiyuDomainAPI.setPlayerDomainSource(player, sourceGhostId, sourceSlot);
	}

	static void clearPlayerDomainSource(PlayerEntity player) {
		GuiyuDomainAPI.clearPlayerDomainSource(player);
	}

	static void setEntityTier(UUID id, float tier) {
		GuiyuDomainAPI.setGhostLevel(id, tier);
		GuiyuDomainAPI.setGhostAdversarial(id, tier);
	}

	static void setGhostLevel(UUID id, float level) {
		GuiyuDomainAPI.setGhostLevel(id, level);
	}

	/** 读实体当前鬼域等级（float，guiyu 的 5.5 这类值不会丢）。 */
	static float ghostLevel(net.minecraft.entity.Entity entity) {
		return GuiyuDomainAPI.ghostLevel(entity);
	}

	static void clearEntityTier(UUID id) {
		GuiyuDomainAPI.clearGhost(id);
	}

	static void setPlayerColor(PlayerEntity player, String colorId) {
		GuiyuDomainAPI.setPlayerDomainColor(player, colorId);
	}

	static void clearPlayerColor(PlayerEntity player) {
		GuiyuDomainAPI.clearPlayerDomainColor(player);
	}

	/** 注册调色板；返回 guiyu 分配的颜色号。 */
	static int registerPalette(String id,
							  float[] tint, float[] skyTop, float[] skyBottom,
							  float[] edge, float[] wall, float[] scan, float[] scanBoost,
							  float[] bloom, float[] flame) {
		return GuiyuDomainAPI.registerColor(id, new DomainPalette.Entry(
				tint, skyTop, skyBottom, edge, wall, scan, scanBoost, bloom, flame));
	}

	/**
	 * 注册带雾模式的调色板（1.20.71）。
	 *
	 * <p>guiyu 0.9 的 {@code DomainPalette.Entry} 还有一个 10 参构造：第 10 个 {@code mode}
	 * 即 shader 的 {@code U_FogMode}（0 = 普通域膜；1 = 白雾；2 = 鬼烟）。
	 * 鬼母灰白域用它注册成「白雾模式 + 灰白配色」，由 guiyu 原生 {@code ghost_domain} 着色器渲染。
	 */
	static int registerPalette(String id,
							  float[] tint, float[] skyTop, float[] skyBottom,
							  float[] edge, float[] wall, float[] scan, float[] scanBoost,
							  float[] bloom, float[] flame, float mode) {
		return GuiyuDomainAPI.registerColor(id, new DomainPalette.Entry(
				tint, skyTop, skyBottom, edge, wall, scan, scanBoost, bloom, flame, mode));
	}
}
