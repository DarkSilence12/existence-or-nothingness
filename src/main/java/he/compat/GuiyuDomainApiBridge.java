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
}
