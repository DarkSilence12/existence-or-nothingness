package he.mixin;

import he.skill.WuwoSelfless;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 无我鬼 12 秒爆发的「免死」兜底。
 *
 * <p>本体的灵异穿透是直接 {@code setHealth(血 - 穿透)}，不经过
 * {@code PlayerEntity#damage}，只拦伤害入口会被写到 0 血，
 * 进而触发铃的「死亡召回」——那是另一套东西，会把这里的爆发打断。
 *
 * <p>在 {@code setHealth} 的<b>入参上</b>把它夹到最低 1 点：
 * 这样 0 血根本写不进去，铃的 setHealth 兜底也不会被惊动。
 * <b>抹除放行</b>：{@link WuwoSelfless#markLethal} 标记过的致命结算不夹。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(LivingEntity.class)
public abstract class WuwoBurstFloorMixin {

	@ModifyVariable(method = "setHealth", at = @At("HEAD"), argsOnly = true)
	private float eon$wuwoBurstFloor(float health) {
		if (!((Object) this instanceof ServerPlayerEntity player)) {
			return health;
		}
		// 无我之境：血量永远写不满就拉满（那里面不该死人）
		if (player.getWorld() != null
				&& he.skill.WuwoRealm.REALM.equals(player.getWorld().getRegistryKey())) {
			return player.getMaxHealth();
		}
		if (health > 0.0F) {
			return health;
		}
		if (!WuwoSelfless.isBursting(player) || WuwoSelfless.isLethalAllowed(player)) {
			return health;
		}
		return 1.0F;
	}
}
