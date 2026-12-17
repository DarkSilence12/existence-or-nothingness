package com.bai.guiyu.patch.feature;

import net.minecraft.server.network.ServerPlayerEntity;

/**
 * 编译期 stub：只给 mixin 注解处理器一个目标类。
 *
 * <p>真实方法在 guiyu 0.9 的 {@code RangeRestartSystem} 里，运行期由 guiyu 提供。
 */
public final class RangeRestartSystem {

	private RangeRestartSystem() {
	}

	private static boolean canRecordWorldState(ServerPlayerEntity player) {
		return false;
	}
}
