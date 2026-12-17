package he.client;

import com.mojang.authlib.GameProfile;
import he.entity.EchoAppearance;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.class_1068;
import net.minecraft.class_1308;
import net.minecraft.class_2960;
import net.minecraft.class_310;
import net.minecraft.class_5602;
import net.minecraft.class_5617;
import net.minecraft.class_591;
import net.minecraft.class_742;
import net.minecraft.class_8136;
import net.minecraft.class_909;
import net.minecraft.class_970;
import net.minecraft.class_989;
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
public class EchoRenderer<T extends class_1308 & EchoAppearance>
		extends class_909<T, class_591<T>> {

	public EchoRenderer(class_5617.class_5618 context) {
		super(context,
				new class_591<T>(
						context.method_32170().method_32072(class_5602.field_27577), false),
				1.0F);
		// 盔甲层必须用 ArmorEntityModel：本体数据里没有 PlayerEntityModel 要的
		// ear / cloak / sleeve 这些部件，用 PlayerEntityModel 包会直接抛
		// "Can't find part ear"，把整次资源重载搞崩（安卓 FCL 上就是这么崩的）。
		try {
			this.method_4046(new class_970<>(this,
					new class_8136<T>(context.method_32170()
							.method_32072(class_5602.field_27579)),
					new class_8136<T>(context.method_32170()
							.method_32072(class_5602.field_27580)),
					context.method_48481()));
		} catch (Throwable t) {
			he.ExistenceOrNothingness.LOGGER.warn(
					"[{}] 残响盔甲层创建失败，跳过（不影响本体渲染）",
					he.ExistenceOrNothingness.MOD_ID, t);
		}
		try {
			this.method_4046(new class_989<>(this, context.method_43338()));
		} catch (Throwable t) {
			he.ExistenceOrNothingness.LOGGER.warn(
					"[{}] 残响手持物层创建失败，跳过",
					he.ExistenceOrNothingness.MOD_ID, t);
		}
	}

	@Override
	public class_2960 getTexture(T entity) {
		UUID uuid = entity.getTargetUuid();
		if (uuid == null) {
			return class_1068.method_4649();
		}
		class_310 client = class_310.method_1551();
		if (client.field_1687 != null) {
			for (class_742 player : client.field_1687.method_18456()) {
				if (player.method_5667().equals(uuid)) {
					return player.method_3117();
				}
			}
		}
		try {
			class_2960 skin = client.method_1582().method_44705(
					new GameProfile(uuid, entity.getTargetName()));
			if (skin != null) {
				return skin;
			}
		} catch (Throwable ignored) {
			// 皮肤服务失败就用默认皮肤，不影响渲染
		}
		return class_1068.method_4648(uuid);
	}
}
