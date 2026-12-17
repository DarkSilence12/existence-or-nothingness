package he.entity.ai;

import he.entity.GuiXiangEntity;
import net.minecraft.entity.ai.goal.Goal;

import java.util.EnumSet;

/**
 * 鬼相红域的节奏控制。
 *
 * <p>同样不抢控制位；红域大的压制由 {@code GhostEntity} 自己每 tick 施加，
 * 这个 goal 只负责按阶段触发一次“红域脉冲”（粒子 + 额外压制）。
 */
public class GuiXiangDomainGoal extends Goal {

	private final GuiXiangEntity entity;

	public GuiXiangDomainGoal(GuiXiangEntity entity) {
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
		this.entity.tickDomainBurst();
	}
}
