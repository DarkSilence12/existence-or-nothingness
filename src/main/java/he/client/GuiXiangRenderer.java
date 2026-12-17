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
package he.client;

import he.entity.GuiXiangEntity;
import net.minecraft.client.render.entity.BipedEntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.model.EntityModelLayers;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.util.Identifier;

/**
 * 野生鬼相的人形渲染。
 *
 * <p>三套贴图：人相 / 鬼相 / 红相。化相时只换名字和 AI，不换模型；
 * v2 再接 GhostRendererAPI 做目标鬼外观。
 */
public class GuiXiangRenderer
		extends BipedEntityRenderer<GuiXiangEntity, PlayerEntityModel<GuiXiangEntity>> {

	private static final Identifier HUMAN =
			new Identifier("existence_or_nothingness", "textures/entity/guixiang_human.png");
	private static final Identifier HALF =
			new Identifier("existence_or_nothingness", "textures/entity/guixiang_half.png");
	private static final Identifier RED =
			new Identifier("existence_or_nothingness", "textures/entity/guixiang_red.png");

	public GuiXiangRenderer(EntityRendererFactory.Context context) {
		super(context,
				new PlayerEntityModel<>(context.getPart(EntityModelLayers.PLAYER), false),
				0.5F);
	}

	@Override
	public Identifier getTexture(GuiXiangEntity entity) {
		return switch (entity.getStage()) {
			case 0 -> HUMAN;
			case 1 -> HALF;
			default -> RED;
		};
	}
}
