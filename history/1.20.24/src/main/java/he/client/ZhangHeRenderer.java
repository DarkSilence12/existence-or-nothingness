package he.client;

import he.entity.ZhangHeEntity;
import net.minecraft.client.render.entity.BipedEntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.model.EntityModelLayers;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.util.Identifier;

/**
 * 张和的人形渲染。
 *
 * <p>三套贴图按阶段切换：人相 / 半鬼相 / 红相。
 * 用玩家模型是为了直接吃 64×64 皮肤，不再额外做 GeckoLib 骨骼。
 */
public class ZhangHeRenderer
		extends BipedEntityRenderer<ZhangHeEntity, PlayerEntityModel<ZhangHeEntity>> {

	private static final Identifier HUMAN =
			new Identifier("existence_or_nothingness", "textures/entity/zhang_he.png");
	private static final Identifier POSSESSED =
			new Identifier("existence_or_nothingness", "textures/entity/zhang_he_possessed.png");
	private static final Identifier RED =
			new Identifier("existence_or_nothingness", "textures/entity/zhang_he_red.png");

	public ZhangHeRenderer(EntityRendererFactory.Context context) {
		super(context,
				new PlayerEntityModel<>(context.getPart(EntityModelLayers.PLAYER), false),
				0.5F);
	}

	@Override
	public Identifier getTexture(ZhangHeEntity entity) {
		return switch (entity.getStage()) {
			case 0 -> HUMAN;
			case 1 -> POSSESSED;
			default -> RED;
		};
	}
}
