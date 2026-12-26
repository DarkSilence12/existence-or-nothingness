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
package com.bai.guiyu.patch.client.render;

/**
 * 编译期 stub：只镜像 guiyu 0.9 的调色板注册签名。
 */
public final class DomainPalette {

	private DomainPalette() {
	}

	public static final class Entry {
		public Entry(float[] tint, float[] skyTop, float[] skyBottom,
					 float[] edge, float[] wall, float[] scan, float[] scanBoost,
					 float[] bloom, float[] flame) {
		}

		/**
		 * guiyu 0.9 真实签名（javap 校验过 {@code DomainPalette$Entry}）：
		 * 第 10 个参数 {@code mode} 对应 shader 的 {@code U_FogMode}（0 = 普通域膜，1 = 白雾，2 = 鬼烟）。
		 * 旧 9 参构造在真实 jar 里同样存在（转发 mode=0）。
		 */
		public Entry(float[] tint, float[] skyTop, float[] skyBottom,
					 float[] edge, float[] wall, float[] scan, float[] scanBoost,
					 float[] bloom, float[] flame, float mode) {
		}
	}
}
