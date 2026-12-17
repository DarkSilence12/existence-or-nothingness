package he.client;

import he.god.domain.DomainAnchorEntity;
import net.minecraft.client.render.Frustum;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;

/**
 * 神域锚的渲染器：<b>什么都不画</b>。
 *
 * <p>锚是一只纯逻辑实体（给鬼域附属当域源用），玩家不该看见它。
 * 注册渲染器不是为了画，而是为了「实体存在时客户端不至于找不到渲染器」。
 *
 * @author 长河
 * @license MIT
 */
public class DomainAnchorRenderer extends EntityRenderer<DomainAnchorEntity> {

	/** 只是占位：{@link #shouldRender} 永远返回 false，这张图不会被采样。 */
	private static final Identifier TEXTURE = new Identifier("minecraft", "textures/misc/white.png");

	public DomainAnchorRenderer(EntityRendererFactory.Context context) {
		super(context);
	}

	@Override
	public void render(DomainAnchorEntity entity, float yaw, float tickDelta, MatrixStack matrices,
					   VertexConsumerProvider vertexConsumers, int light) {
		// 不可见：这里什么都不做
	}

	@Override
	public boolean shouldRender(DomainAnchorEntity entity, Frustum frustum, double x, double y, double z) {
		return false;
	}

	@Override
	public Identifier getTexture(DomainAnchorEntity entity) {
		return TEXTURE;
	}
}
