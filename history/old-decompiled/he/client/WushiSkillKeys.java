package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import com.xie.smfs.manager.GhostSkillSystem;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.class_2540;

/**
 * 技能按键 —— <b>全部复用本体已注册的键位</b>，本模组不新建任何 KeyBinding。
 *
 * <h2>键位对照（本体 {@code KeyEventHandler} 里的原名）</h2>
 * <pre>
 *   K  打开/关闭鬼域    本体 {@code toggleGhostDomain} + 本模组的 GhostDomainExtension
 *   J  触发袭击         GhostSkillSystem.registerJSkillHandler
 *   V  鬼域：技能一       GhostSkillSystem.registerVSkillHandler
 *                        无视 = 失明，无闻 = 断听，无念 = 断念，无形 = 放逐
 *   G  鬼域：技能二       GhostSkillSystem.registerGSkillHandler
 *                        无视 = 感受，无闻 = 感受，无念 = 沉寂，无形 = 抹除
 *   N  鬼域：技能三       GhostSkillSystem.registerNSkillHandler
 *                        四只鬼都是十级预留
 * </pre>
 *
 * <h2>为什么 K 不在这里接管</h2>
 * 本体提供了 {@code GhostDomainManager#registerGhostDomainExtension}，
 * 附属鬼可以在<b>不切主鬼</b>的情况下响应本体的 K 键。
 * 本模组注册了 {@link he.skill.AddonDomainExtension}，
 * 因此这里只负责 J/V/G/N，不再轮询 K、也不再发包，
 * 避免和本体的鬼域开关各开一次。
 *
 * <h2>为什么不能自己注册按键</h2>
 * 之前用 {@code KeyBindingHelper.registerKeyBinding} 注册了同键位的 KeyBinding，
 * 按键事件被本体的绑定先消费，{@code wasPressed()} 永远 false —— 实测按 N 零反应。
 * 所以技能一律走本体的 {@code GhostSkillSystem} 扩展点。
 *
 * @author 长河
 * @license MIT
 */
public final class WushiSkillKeys {

	private WushiSkillKeys() {
	}

	public static void register() {
		String wushi = ExistenceOrNothingness.WUSHI_GHOST;

		// 无视鬼：鬼域三技能，按本体顺序挂：一 V、二 G、三 N
		GhostSkillSystem.registerVSkillHandler(wushi, () -> sendAction(ModNetworking.ACTION_TOGGLE_BLIND));
		GhostSkillSystem.registerGSkillHandler(wushi, () -> sendAction(ModNetworking.ACTION_PERCEPTION));
		GhostSkillSystem.registerNSkillHandler(wushi, () -> sendAction(ModNetworking.ACTION_TENTH));
		// J 键在本体里的名字就是「触发袭击」
		GhostSkillSystem.registerJSkillHandler(wushi, () -> sendAction(ModNetworking.ACTION_ATTACK));

		// 无闻鬼：按解锁顺序填
		//   技能一（V）= 七级 断听
		//   技能二（G）= 八级 感受
		//   技能三（N）= 十级 ？？？
		String wuwen = ExistenceOrNothingness.WUWEN_GHOST;
		GhostSkillSystem.registerVSkillHandler(wuwen, () -> sendAction(ModNetworking.ACTION_TOGGLE_DEAFEN));
		GhostSkillSystem.registerGSkillHandler(wuwen, () -> sendAction(ModNetworking.ACTION_PERCEPTION));
		GhostSkillSystem.registerNSkillHandler(wuwen, () -> sendAction(ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wuwen, () -> sendAction(ModNetworking.ACTION_ATTACK));

		// 无念鬼：没有鬼域，三个技能按 4 / 7 / 10 级解锁
		//   技能一（V）= 四级 断念
		//   技能二（G）= 七级 沉寂
		//   技能三（N）= 十级 ？？？
		String wunian = ExistenceOrNothingness.WUNIAN_GHOST;
		GhostSkillSystem.registerVSkillHandler(wunian, () -> sendAction(ModNetworking.ACTION_WUNIAN_BREAK));
		GhostSkillSystem.registerGSkillHandler(wunian, () -> sendAction(ModNetworking.ACTION_WUNIAN_SILENCE));
		GhostSkillSystem.registerNSkillHandler(wunian, () -> sendAction(ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wunian, () -> sendAction(ModNetworking.ACTION_ATTACK));

		// 无形鬼：没有鬼域，技能不需要鬼域、被沉寂也能放
		//   技能一（V）= 四级 放逐
		//   技能二（G）= 七级 抹除
		//   技能三（N）= 十级 ？？？
		// J 要额外带上移动键方向，所以走单独的发包方法
		String wuxing = ExistenceOrNothingness.WUXING_GHOST;
		GhostSkillSystem.registerVSkillHandler(wuxing, () -> sendAction(ModNetworking.ACTION_WUXING_BANISH));
		GhostSkillSystem.registerGSkillHandler(wuxing, () -> sendAction(ModNetworking.ACTION_WUXING_ERASE));
		GhostSkillSystem.registerNSkillHandler(wuxing, () -> sendAction(ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wuxing, WuxingClientState::sendVanish);

		// 无我鬼：没有鬼域，袭击不造成伤害（抹除意识）
		//   技能一（V）= 四级 丢失部分操控权
		//   技能二（G）= 七级 丢失自我
		//   技能三（N）= 十级 ？？？
		String wuwo = ExistenceOrNothingness.WUWO_GHOST;
		GhostSkillSystem.registerVSkillHandler(wuwo, () -> sendAction(ModNetworking.ACTION_WUWO_BORROW));
		GhostSkillSystem.registerGSkillHandler(wuwo, () -> sendAction(ModNetworking.ACTION_WUWO_SELFLESS));
		GhostSkillSystem.registerNSkillHandler(wuwo, () -> sendAction(ModNetworking.ACTION_TENTH));
		GhostSkillSystem.registerJSkillHandler(wuwo, () -> sendAction(ModNetworking.ACTION_WUWO_ERASE));

		ExistenceOrNothingness.LOGGER.info(
				"[{}] 已接管本体技能键：J=袭击/抹去身形 V=失明/断听/断念/放逐 G=感受/沉寂/抹除 N=十级/预留；K 交给本体鬼域扩展",
				ExistenceOrNothingness.MOD_ID);
	}

	/** 把一次技能意图发给服务端（判定全在服务端）。 */
	public static void sendAction(byte action) {
		ExistenceOrNothingness.LOGGER.info("[EON] 本体技能键触发 action={}", action);
		class_2540 buf = PacketByteBufs.create();
		buf.writeByte(action);
		ClientPlayNetworking.send(ModNetworking.C2S_SKILL, buf);
	}
}
