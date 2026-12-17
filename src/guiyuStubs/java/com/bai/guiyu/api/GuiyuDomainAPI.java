/*
 * Existence or Nothingness（存在与虚无）
 * Copyright (c) 2026 长河 (ChangHe)
 *
 * 源代码：MIT License（仅限代码，详见工程根目录 LICENSE）。
 * 美术与内容资产：All Rights Reserved（详见 LICENSE-ASSETS）。
 *
 * @author 长河
 * @license MIT
 */
package com.bai.guiyu.api;

import com.bai.guiyu.patch.client.render.DomainPalette;
import net.minecraft.entity.player.PlayerEntity;

import java.util.UUID;

/**
 * 编译期 stub：只镜像 guiyu 0.9 的公开 API 签名。
 *
 * <p>不是运行时代码，也不会进产物 jar；运行期由玩家安装的真实 guiyu 提供实现。
 * 改这里之前必须对照 guiyu 的 {@code 新鬼域api} 文档/jar，不能凭记忆加方法。
 */
public final class GuiyuDomainAPI {

	private GuiyuDomainAPI() {
	}

	public static void setPlayerDomainLevel(PlayerEntity player, int level) {
	}

	public static void clearPlayerDomainLevel(PlayerEntity player) {
	}

	/**
	 * 标记当前鬼域的来源。
	 *
	 * <p>guiyu 0.9 的新接口：只要这个标记在，{@code DomainConflict.ghostEyeSource}
	 * 就返回 false，不再把这座域当成鬼眼域。开域时调用，2 分钟内要续一次；
	 * 关域时用 {@link #clearPlayerDomainSource(PlayerEntity)} 清掉。
	 *
	 * @param sourceGhostId 来源鬼实体 UUID；玩家驾驭物没有实体时传 null
	 * @param sourceSlot    来源鬼槽位；-1 表示不指定
	 */
	public static void setPlayerDomainSource(PlayerEntity player, UUID sourceGhostId, int sourceSlot) {
	}

	public static void clearPlayerDomainSource(PlayerEntity player) {
	}

	public static int playerDomainLayer(PlayerEntity player) {
		return 0;
	}

	public static boolean isGhostEye(PlayerEntity player) {
		return false;
	}

	public static void setGhostLevel(UUID id, float level) {
	}

	public static void setGhostAdversarial(UUID id, float ar) {
	}

	public static float ghostLevel(net.minecraft.entity.Entity entity) {
		return 0f;
	}

	public static void clearGhost(UUID id) {
	}

	public static void setPlayerDomainColor(PlayerEntity player, String colorId) {
	}

	public static void clearPlayerDomainColor(PlayerEntity player) {
	}

	public static int registerColor(String id, DomainPalette.Entry entry) {
		return -1;
	}

	public static int colorCount() {
		return 0;
	}
}
