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
package com.bai.guiyu.patch.network;

import java.util.UUID;

/**
 * 编译期 stub：只镜像 guiyu 0.9 客户端域快照的访问器。
 */
public final class GhostDomainSync {

	private GhostDomainSync() {
	}

	public static final class Snapshot {
		public UUID owner() {
			return null;
		}

		public boolean player() {
			return false;
		}

		/** 域半径：guiyu 的新鬼域网格渲染器对 {@code radius <= 1} 直接跳过。 */
		public float radius() {
			return 0.0f;
		}

		/** 外发光轮廓：非域主视角要么开它，要么相机在域内，才会被画出来。 */
		public boolean outline() {
			return false;
		}

		/** 颜色档位：guiyu 按它选域渲染器，开域计时也按它取。 */
		public int color() {
			return 0;
		}
	}
}
