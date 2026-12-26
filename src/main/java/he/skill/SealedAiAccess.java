package he.skill;

/**
 * 断念 / 沉寂停 AI 的每实体状态（由 he.mixin.MobTargetSealMixin 织入 MobEntity）。
 *
 * <p>{@code true} 表示：这只生物原本没开 NoAI，是被断念 / 沉寂临时停掉 AI 的，
 * 解封时只把这种还原成「AI 开启」；玩家自己用指令 / 刷怪蛋设的 NoAI 不碰。
 * 状态挂在实体实例上（不是全局表），实体卸载 / 重载 / 死亡随实例一起走，不会残留。
 *
 * @author 长河
 * @license MIT
 */
public interface SealedAiAccess {

	boolean eon$aiDisabledBySeal();

	void eon$setAiDisabledBySeal(boolean value);
}