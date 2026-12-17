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
package he.compat;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

/**
 * 主模组「杨戬」实体的统一豁免。
 *
 * <p>神秘复苏的杨戬是剧情/召唤物，本体已经把 {@code damage} 与 {@code isPushable}
 * 写成 false；但附加模组的技能、鬼域、放逐、抹除、状态效果仍然可能绕过伤害
 * 直接改他的状态。这里用一个集中判定，所有会“作用到任意生物”的入口都先问它。
 *
 * <p>注册 id 以主模组实际代码为准：{@code smfs:yangjian}（无下划线）。
 * 同时兼容未来可能改成 {@code smfs:yang_jian} 的写法。
 */
public final class YangJianGuard {

	private static final Identifier YANG_JIAN = new Identifier("smfs", "yangjian");
	private static final Identifier YANG_JIAN_ALT = new Identifier("smfs", "yang_jian");

	private YangJianGuard() {
	}

	/** 该实体是否是主模组的杨戬。 */
	public static boolean isProtected(Entity entity) {
		return entity != null && isProtected(entity.getType());
	}

	/** 该实体类型是否是主模组的杨戬。 */
	public static boolean isProtected(EntityType<?> type) {
		if (type == null) {
			return false;
		}
		Identifier id = Registries.ENTITY_TYPE.getId(type);
		return YANG_JIAN.equals(id) || YANG_JIAN_ALT.equals(id);
	}
}
