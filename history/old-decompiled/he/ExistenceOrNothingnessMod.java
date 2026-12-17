package he;

import he.api.SmfsApiBridge;
import he.bell.BellActions;
import he.bell.BellEcho;
import he.bell.BellSenses;
import he.bell.BellSummon;
import he.bell.SoulBellState;
import he.command.AddonCommand;
import he.config.AddonConfig;
import he.network.ModNetworking;
import he.registry.ModEffects;
import he.registry.ModEntities;
import he.registry.ModItemGroups;
import he.registry.ModItems;
import he.skill.WushiSkillController;
import he.skill.WunianSkillController;
import he.skill.WuxingSkillController;
import he.skill.WuwenHearing;
import he.skill.WuwenSkillController;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;

/**
 * Existence or Nothingness —— 通用（双端）入口。
 *
 * <p>执行顺序：
 * <pre>
 *   状态效果 -> 实体 -> 实体属性 -> 物品 -> 创造栏 -> 网络 -> 配置 -> API 接入 -> 技能 -> 命令
 * </pre>
 *
 * <p><b>不要在这里写客户端类</b>，本类会在专用服务器上执行。
 *
 * @author 长河
 * @license MIT
 */
public class ExistenceOrNothingnessMod implements ModInitializer {

	@Override
	public void onInitialize() {
		ExistenceOrNothingness.LOGGER.info("==================================================");
		ExistenceOrNothingness.LOGGER.info("  Existence or Nothingness 正在加载 ...");
		ExistenceOrNothingness.LOGGER.info("==================================================");

		// 1. 状态效果（无视失明）
		ModEffects.init();

		// 2. 实体 + 属性（属性缺了会变成 0 血的站桩怪）
		ModEntities.init();
		ModEntities.registerAttributes();

		// 3. 物品 + 创造栏
		ModItems.init();
		ModItemGroups.init();
		// 3.5 声音（仪式铃：要能被听力衰减豁免，所以必须自己注册）
		he.registry.ModSounds.init();

		// 4. 网络
		ModNetworking.init();

		// 5. 配置 + 铃的存档级唯一状态
		AddonConfig.register();
		SoulBellState.init();
		he.bell.BellLoot.init();
		he.player.PlayerFlags.init();
		he.player.DeathCompat.init();
		he.player.DeathKeep.init();
		// 跨维度重生兜底：主包的重生在 alive=false 时不 clone 背包，
		// 末地回程被打死又被幻觉复活取消时会把整包洗掉，这里留底并还原
		he.player.DimensionInventoryGuard.init();
		// 零血兜底：死亡被别的模组取消、却没有回血时，把血拉回 1 点，
		// 免得后面的重生按 alive=false 走、背包整包蒸发
		he.player.CancelledDeathGuard.init();
		net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(
				BellActions::tick);
		BellSenses.init();
		BellSummon.init();
		BellEcho.init();
		he.bell.BellBody.init();

		// 6. 接入神秘复苏 API（鬼类型映射 / 生成 / 任务）
		SmfsApiBridge.bootstrap();
		// 6.1 接入神秘复苏补丁（smfsbuding）的厉鬼继承 API（可选）：
		//     残响封生物继承 / 两个假鬼类型摘出池 / 五鬼稀有度+数值+鬼域色
		he.compat.SmfsbudingInheritCompat.init();
		// 6.5 接入鬼域附属 API（可选）：无闻/无视第 2 层、双鬼第 4 层、神域第 8 层
		he.compat.GuiyuDomainCompat.init();

		// 7. 技能逻辑（服务端 20 tick 周期）+ 失明白名单（跟存档走）
		he.skill.DomainExtensionState.init();
		// 无闻 / 无视开域自己涨复苏：本体那张鬼类型表里没有附属鬼
		he.skill.AddonDomainRevival.init();
		WushiSkillController.init();
		WuwenSkillController.init();
		WunianSkillController.init();
		WuxingSkillController.init();
		he.skill.WuwoSkillController.init();
		// 无形鬼「抹除」：被抹除的玩家重连时结算成正常死亡
		he.skill.WuxingErasure.init();
		WuwenHearing.init();
		he.skill.BlindWhitelist.init();
		// 野生鬼的感官侵蚀（3 分钟到 10 级）必须晚于技能控制器注册，
		// 这样控制器每秒先读到上一 tick 的侵蚀等级，不会把 buff 清掉。
		he.skill.WildSenseAura.init();
		he.spawn.HauntSpawner.init();
		he.omen.FourGhostOmen.init();

		// 8. 异类仪式（四无归零）+ 异类被动
		he.ritual.RitualStore.init();
		he.ritual.AnomalyRitual.init();
		he.ritual.AnomalyPassives.init();
		// 异类 ↔ 无我鬼：隐性自我值 / 五鬼重嵌 / 全存档封锁 / 无我之境唤回
		he.anomaly.WuwoAnomaly.init();
		// 转世补全：重生 / 旁观转世 / 上线，三条路都要把五鬼补回来
		he.anomaly.AnomalyGhostRestore.init();
		he.anomaly.WuwoRealmRescue.init();
		// 虚无神路线：第六鬼 / 破境 / 神域 / 抹除 / 寿命 / 终局
		he.god.GodRoute.init();
		// 虚影追踪：拿着写有失踪者名字的照片，HUD 指路 + 给虚影描边
		he.anomaly.EchoTracker.init();
		he.ritual.AnomalyPhase.init();
		// 版本标记：方便从日志确认装的是哪一版
		ExistenceOrNothingness.LOGGER.info(
				"[{}] ritual build v5 (结构模板 / 四声铃 / 成功演出 / 异类被动 / 第五声)",
				ExistenceOrNothingness.MOD_ID);
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 神域 build v3：随身域注册为真正的鬼域（guiyu 第 8 层） / 信标域自绘 / 五无压制",
				ExistenceOrNothingness.MOD_ID);

		// 9. 命令
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				AddonCommand.register(dispatcher));

		// 10. 卡死取证：主循环停 8 秒自动 dump 全线程栈（logs/eon-hang-*.txt）
		he.diag.HangWatchdog.init();

		ExistenceOrNothingness.LOGGER.info("  加载完成：/changhe 查看可用调试命令");
	}
}
