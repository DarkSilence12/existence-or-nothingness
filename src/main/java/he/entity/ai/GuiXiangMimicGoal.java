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
package he.entity.ai;

import he.entity.GuiXiangEntity;
import net.minecraft.entity.ai.goal.Goal;

import java.util.EnumSet;

/**
 * 化相状态推进器。
 *
 * <p>不占用 MOVE / LOOK / TARGET 任何控制位，所以不会把本体原有的
 * 近战、游荡、看向玩家挤掉；它只负责在合适的 tick 调
 * {@link GuiXiangEntity#tickMimic()}。
 */
public class GuiXiangMimicGoal extends Goal {

	private final GuiXiangEntity entity;

	public GuiXiangMimicGoal(GuiXiangEntity entity) {
		super();
		this.setControls(EnumSet.noneOf(Control.class));
		this.entity = entity;
	}

	@Override
	public boolean canStart() {
		return !this.entity.isRemoved();
	}

	@Override
	public boolean shouldContinue() {
		return !this.entity.isRemoved();
	}

	@Override
	public void tick() {
		this.entity.tickMimic();
	}
}
