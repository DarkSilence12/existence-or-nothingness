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
		// 4.1 聊天栏快捷口令：开 / 关 / 面板 / 记忆入侵
		he.chat.ChatShortcuts.init();
		// 4.2 鬼母面板：主鬼状态 + 觉醒状态同步
		he.skill.GuimuPanelSync.init();

		// 5. 配置 + 铃的存档级唯一状态
		AddonConfig.register();
		SoulBellState.init();
		he.bell.BellLoot.init();
		he.player.PlayerFlags.init();
		he.player.DeathCompat.init();
		he.player.DeathKeep.init();
		// 背包失真根因在 AnomalyGhostRestore 的 NBT 回读：以新玩家完整 NBT 为底再覆盖自定义键，
		// 不再注册任何背包兜底（RespawnInventoryFix / DimensionInventoryGuard / CancelledDeathGuard）。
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
		// 鬼母：V/G/J 引导、永久死机、复苏、5.5 灰白域、记忆重启占位
		he.skill.GuimuSkillController.init();
		// 鬼相：化相状态机 / 60% 面板 / 红域 / 复制鬼域 / 流程计时
		he.skill.GuiXiangDomainExtension.register();
		he.skill.GuiXiangSkillController.init();
		// 无形鬼「抹除」：被抹除的玩家重连时结算成正常死亡
		he.skill.WuxingErasure.init();
		WuwenHearing.init();
		he.skill.BlindWhitelist.init();
		// 野生鬼的感官侵蚀（3 分钟到 10 级）必须晚于技能控制器注册，
		// 这样控制器每秒先读到上一 tick 的侵蚀等级，不会把 buff 清掉。
		he.skill.WildSenseAura.init();
		he.spawn.HauntSpawner.init();
		// 鬼相获取链：学校张和 → 死亡爆鬼相 → 黄金容器封印 → 驯服
		he.spawn.ZhangHeWorldState.init();
		he.spawn.SchoolZhangHeSpawner.init();
		he.spawn.ZhangHeDeathHandler.init();
		// 开发期自测：只有显式打开系统属性才注册。
		// 正式包里它一旦因为运行目录存在 eon_selftest.flag 而生效，就会真的生成张和、
		// 真的 kill、真的走死亡爆鬼相链，等于往玩家存档里灌测试数据。
		if (Boolean.getBoolean("eon.zhangheSelftest")) {
			he.spawn.ZhangHeSelfTest.init();
		}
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
		// 存在线：独立的「存在异类」占位状态；不触发虚无异类规则，能力后续接入
		he.anomaly.ExistenceAnomaly.init();
		// 鬼母线：连续记录 / 时间线 / 因果账本 / 容器册 / 入侵结算
		he.skill.memory.MemoryTimeline.init();
		he.skill.memory.CausalLedger.init();
		he.skill.memory.ContainerBook.init();
		he.skill.memory.MemoryRecorder.init();
		he.skill.memory.MemoryInvasion.init();
		// 鬼母记忆基地：持久维度 / 每玩家 128×128 地块 / 出界拉回 / 5 tick 清理
		he.skill.memory.GuimuMemoryBase.init();
		// 鬼母记忆线：相处记录 + N 强行植入（管理器内部挂 MemoryLineState 的 JSON 存档）
		he.skill.memory.MemoryLineManager.init();
		// 死亡取消 / 待复活 / 选线复活 + S2C 列表包
		he.skill.memory.MemoryLineEvents.init();
		// 别人的记忆：只读投影副本（临时世界，用完即毁）
		he.skill.memory.MemoryProjection.init();
		// (owner, visitor) 授权表 + /changhe memory 授权子命令
		he.skill.memory.GuimuMemoryAccess.init();
		// 记忆投影：控制线（面板/同意）+ 推流线（抓帧/天幕）装配入口
		he.watch.WatchModule.init();
		// G 对人：记忆死斗副本 / 20% 壳 / 结算
		he.skill.memory.GuimuMemoryCombat.init();
		// 虚无神路线：第六鬼 / 破境 / 神域 / 抹除 / 寿命 / 终局
		he.god.GodRoute.init();
		// 感官效果统一来源仲裁维护（10 秒持续 / 5 秒续期 / 缺失下一 tick 立即补）；
		// 注册在最后，保证同一 tick 内先收齐神域、仪式、野生鬼等来源再结算。
		he.skill.SenseState.init();
		// 虚影追踪：拿着写有失踪者名字的照片，HUD 指路 + 给虚影描边
		he.anomaly.EchoTracker.init();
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
		// 10.5 感官链路探针：只在 -Deon.senseProbe=true 时说话，默认完全静默
		he.diag.SenseProbe.init();

		ExistenceOrNothingness.LOGGER.info("  加载完成：/changhe 查看可用调试命令");
	}
}
