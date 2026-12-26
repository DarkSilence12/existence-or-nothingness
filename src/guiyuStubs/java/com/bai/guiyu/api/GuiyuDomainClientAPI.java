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

import com.bai.guiyu.patch.client.render.DomainShape;
import com.bai.guiyu.patch.network.GhostDomainSync;

import java.util.List;
import java.util.UUID;

/**
 * 编译期 stub：只镜像 guiyu 0.9 的客户端域查询签名。
 */
public final class GuiyuDomainClientAPI {

	private GuiyuDomainClientAPI() {
	}

	public static List<GhostDomainSync.Snapshot> domains() {
		return List.of();
	}

	/** 某个域主的客户端形状缓存，{@code null} = 圆形。 */
	public static DomainShape shape(UUID owner) {
		return null;
	}

	/** 某个域主域形状的高度档位（1 = 扁平，guiyu 跳过）。 */
	public static int height(UUID owner) {
		return 0;
	}
}
