package he.skill;

import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;

/**
 * 鬼袭击的统一次级特效。
 *
 * <p>三只鬼的 J 命中都用同一套：
 * <ul>
 *   <li><b>黑色粒子</b>：{@link ParticleTypes#SQUID_INK}，数量 / 扩散和原无视鬼一致；</li>
 *   <li><b>音效</b>：本体 {@code GhostEntity#handleSkillSpiritDamage} 用的
 *       {@link SoundEvents#ENTITY_EVOKER_CAST_SPELL}（HOSTILE，1.0 / 1.0），
 *       和主包同步。</li>
 * </ul>
 *
 * <p>只做表现，不改伤害 / 目标 / 冷却；服务端调用。
 *
 * @author 长河
 * @license MIT
 */
public final class AttackFX {

	/** 黑色粒子数量，和本体技能命中的 25 颗对齐。 */
	private static final int PARTICLE_COUNT = 25;

	private AttackFX() {
	}

	/** 在目标身上播放统一的黑色粒子 + 主包施法音效。 */
	public static void play(ServerWorld world, LivingEntity target) {
		if (world == null || target == null) {
			return;
		}
		world.spawnParticles(ParticleTypes.SQUID_INK,
				target.getX(), target.getBodyY(0.5), target.getZ(),
				PARTICLE_COUNT, 0.4, 0.6, 0.4, 0.02);
		world.playSound(null,
				target.getX(), target.getY(), target.getZ(),
				SoundEvents.ENTITY_EVOKER_CAST_SPELL, SoundCategory.HOSTILE,
				1.0f, 1.0f);
	}
}
