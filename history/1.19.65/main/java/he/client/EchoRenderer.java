package he.client;

import com.mojang.authlib.GameProfile;
import he.entity.EchoAppearance;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.BipedEntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.client.render.entity.feature.ArmorFeatureRenderer;
import net.minecraft.client.render.entity.feature.HeldItemFeatureRenderer;
import net.minecraft.client.render.entity.model.ArmorEntityModel;
import net.minecraft.client.render.entity.model.EntityModelLayers;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.util.Identifier;

import java.util.UUID;

/**
 * 残响的渲染器：玩家模型 + 原主皮肤 + 盔甲 + 手持物。
 *
 * <p>泛型化以同时服务两种残响：
 * <ul>
 *   <li>{@link he.entity.EchoEntity} —— 死档点站着不动的虚影；</li>
 *   <li>{@link he.entity.WuwoEchoEntity} —— 无我之境里会追人的拦路残影。</li>
 * </ul>
 *
 * <p>皮肤按目标 UUID 找：在线玩家直接取 {@code getSkinTexture()}；
 * 离线玩家走 {@code PlayerSkinProvider.loadSkin(GameProfile)}；都失败就用默认皮肤。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public class EchoRenderer<T extends MobEntity & EchoAppearance>
		extends BipedEntityRenderer<T, PlayerEntityModel<T>> {

	public EchoRenderer(EntityRendererFactory.Context context) {
		super(context,
				new PlayerEntityModel<T>(
						context.getModelLoader().getModelPart(EntityModelLayers.PLAYER), false),
				1.0F);
		// 盔甲层必须用 ArmorEntityModel：本体数据里没有 PlayerEntityModel 要的
		// ear / cloak / sleeve 这些部件，用 PlayerEntityModel 包会直接抛
		// "Can't find part ear"，把整次资源重载搞崩（安卓 FCL 上就是这么崩的）。
		try {
			this.addFeature(new ArmorFeatureRenderer<>(this,
					new ArmorEntityModel<T>(context.getModelLoader()
							.getModelPart(EntityModelLayers.PLAYER_INNER_ARMOR)),
					new ArmorEntityModel<T>(context.getModelLoader()
							.getModelPart(EntityModelLayers.PLAYER_OUTER_ARMOR)),
					context.getModelManager()));
		} catch (Throwable t) {
			he.ExistenceOrNothingness.LOGGER.warn(
					"[{}] 残响盔甲层创建失败，跳过（不影响本体渲染）",
					he.ExistenceOrNothingness.MOD_ID, t);
		}
		try {
			this.addFeature(new HeldItemFeatureRenderer<>(this, context.getHeldItemRenderer()));
		} catch (Throwable t) {
			he.ExistenceOrNothingness.LOGGER.warn(
					"[{}] 残响手持物层创建失败，跳过",
					he.ExistenceOrNothingness.MOD_ID, t);
		}
	}

	@Override
	public Identifier getTexture(T entity) {
		UUID uuid = entity.getTargetUuid();
		if (uuid == null) {
			return DefaultSkinHelper.getTexture();
		}
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.world != null) {
			for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
				if (player.getUuid().equals(uuid)) {
					return player.getSkinTexture();
				}
			}
		}
		try {
			Identifier skin = client.getSkinProvider().loadSkin(
					new GameProfile(uuid, entity.getTargetName()));
			if (skin != null) {
				return skin;
			}
		} catch (Throwable ignored) {
			// 皮肤服务失败就用默认皮肤，不影响渲染
		}
		return DefaultSkinHelper.getTexture(uuid);
	}
}
