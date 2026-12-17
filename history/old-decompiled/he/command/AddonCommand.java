package he.command;

import com.xie.smfs.common.events.PlayerEvents;
import he.ExistenceOrNothingness;
import he.api.SmfsApiBridge;
import he.bell.BellActions;
import he.bell.BellBody;
import he.bell.BellEcho;
import he.bell.BellEnergy;
import he.bell.BellMode;
import he.bell.BellSnapshot;
import he.bell.BellSummon;
import he.bell.SoulBellState;
import he.omen.FourGhostOmen;
import he.registry.ModItems;
import he.skill.WildSenseAura;
import he.skill.WushiSkillController;
import he.skill.WunianSkillController;
import he.skill.WuxingSkillController;
import he.skill.WuwenSkillController;
import he.spawn.HauntSpawner;
import he.spawn.StructureHauntState;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.xie.smfs.entity.GhostEntity;
import java.util.List;
import java.util.Map;
import net.minecraft.class_1299;
import net.minecraft.class_1799;
import net.minecraft.class_2168;
import net.minecraft.class_2170;
import net.minecraft.class_2232;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_2960;
import net.minecraft.class_3222;
import net.minecraft.class_5242;
import net.minecraft.class_7923;

/**
 * 调试命令：{@code /changhe}
 *
 * <p>整棵树只对 {@link DebugAccess#OWNER} 这个 UUID 开放（控制台也放行）：
 * 白名单以外的玩家连命令补全都看不到。根命令既然是 UUID 卡口，
 * 子命令就不再额外要求 OP 等级，免得白名单玩家没 OP 时反而用不了。
 *
 * @author 长河
 * @license MIT
 */
public final class AddonCommand {

	private AddonCommand() {
	}

	public static void register(CommandDispatcher<class_2168> dispatcher) {
		dispatcher.register(class_2170.method_9247("changhe")
				// 只对白名单 UUID 生效（见 DebugAccess）：别人连补全都看不到
				.requires(DebugAccess::allowed)
				.then(class_2170.method_9247("api").executes(AddonCommand::apiStatus))
				.then(class_2170.method_9247("eye").executes(AddonCommand::giveEye))
				.then(class_2170.method_9247("slots").executes(AddonCommand::slots))
				.then(class_2170.method_9247("domain").executes(AddonCommand::domain))
				.then(class_2170.method_9247("level").executes(AddonCommand::level))
				.then(class_2170.method_9247("aura").executes(AddonCommand::aura))
				.then(class_2170.method_9247("omen")
						.executes(AddonCommand::omen)
						.then(class_2170.method_9247("reset").executes(AddonCommand::omenReset))
						.then(class_2170.method_9247("force").executes(AddonCommand::omenForce)))
				.then(class_2170.method_9247("anomaly")
						.executes(AddonCommand::anomalyState)
						.then(class_2170.method_9247("on").executes(ctx -> setAnomaly(ctx, true)))
						.then(class_2170.method_9247("off").executes(ctx -> setAnomaly(ctx, false)))
						.then(class_2170.method_9247("full").executes(AddonCommand::anomalyFull)))
				.then(class_2170.method_9247("ritual")
						.executes(AddonCommand::ritualState)
						.then(class_2170.method_9247("state").executes(AddonCommand::ritualState))
						.then(class_2170.method_9247("place").executes(AddonCommand::ritualPlace))
						.then(class_2170.method_9247("template").executes(AddonCommand::ritualTemplate))
						.then(class_2170.method_9247("skip")
								.executes(AddonCommand::ritualSkip))
						.then(class_2170.method_9247("win")
								.executes(AddonCommand::ritualWin))
						.then(class_2170.method_9247("reset")
								.executes(AddonCommand::ritualReset))
						.then(class_2170.method_9247("rescue")
								.executes(AddonCommand::ritualRescue)))
				.then(class_2170.method_9247("haunt")
						.executes(AddonCommand::haunt)
						.then(class_2170.method_9247("reset").executes(AddonCommand::hauntReset))
						.then(class_2170.method_9247("spawn")
								.then(class_2170.method_9244("type",
												com.mojang.brigadier.arguments.StringArgumentType.word())
										.executes(AddonCommand::hauntSpawn))))
				.then(class_2170.method_9247("perception").executes(AddonCommand::perception))
				.then(class_2170.method_9247("cooldown")
						.executes(AddonCommand::cooldownStatus)
						.then(class_2170.method_9247("reset").executes(AddonCommand::cooldownReset)))
				.then(class_2170.method_9247("setlevel")
						.then(class_2170.method_9244("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
								.executes(AddonCommand::setLevel)))
				.then(class_2170.method_9247("blind")
						.then(class_2170.method_9247("whitelist")
								.then(class_2170.method_9247("add")
										.then(class_2170.method_9244("player", net.minecraft.class_2186.method_9305())
												.executes(AddonCommand::whitelistAdd)))
								.then(class_2170.method_9247("remove")
										.then(class_2170.method_9244("name", com.mojang.brigadier.arguments.StringArgumentType.word())
												.executes(AddonCommand::whitelistRemove)))
								.then(class_2170.method_9247("list").executes(AddonCommand::whitelistList))))
				.then(class_2170.method_9247("wuwen")
						.then(class_2170.method_9247("eye").executes(AddonCommand::giveWuwenEye))
						.then(class_2170.method_9247("domain").executes(AddonCommand::wuwenDomain))
						.then(class_2170.method_9247("level").executes(AddonCommand::wuwenLevel))
						.then(class_2170.method_9247("perception").executes(AddonCommand::wuwenPerception))
						.then(class_2170.method_9247("attack").executes(AddonCommand::wuwenAttack))
						.then(class_2170.method_9247("setlevel")
								.then(class_2170.method_9244("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWuwenLevel))))
				.then(class_2170.method_9247("wunian")
						.then(class_2170.method_9247("eye").executes(AddonCommand::giveWunianEye))
						.then(class_2170.method_9247("level").executes(AddonCommand::wunianLevel))
						.then(class_2170.method_9247("attack").executes(AddonCommand::wunianAttack))
						.then(class_2170.method_9247("break").executes(AddonCommand::wunianBreak))
						.then(class_2170.method_9247("silence").executes(AddonCommand::wunianSilence))
						.then(class_2170.method_9247("setlevel")
								.then(class_2170.method_9244("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWunianLevel))))
				.then(class_2170.method_9247("wuxing")
						.then(class_2170.method_9247("eye").executes(AddonCommand::giveWuxingEye))
						.then(class_2170.method_9247("level").executes(AddonCommand::wuxingLevel))
						.then(class_2170.method_9247("vanish").executes(AddonCommand::wuxingVanish))
						.then(class_2170.method_9247("attack").executes(AddonCommand::wuxingVanish))
						.then(class_2170.method_9247("banish").executes(AddonCommand::wuxingBanish))
						.then(class_2170.method_9247("erase").executes(AddonCommand::wuxingErase))
						.then(class_2170.method_9247("form")
								.executes(AddonCommand::wuxingFormGet)
								.then(class_2170.method_9244("value",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 100))
										.executes(AddonCommand::wuxingFormSet)))
						.then(class_2170.method_9247("setlevel")
								.then(class_2170.method_9244("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWuxingLevel))))
				.then(class_2170.method_9247("wuwo")
						.then(class_2170.method_9247("eye").executes(AddonCommand::giveWuwoEye))
						.then(class_2170.method_9247("level").executes(AddonCommand::wuwoLevel))
						.then(class_2170.method_9247("attack").executes(AddonCommand::wuwoAttack))
						.then(class_2170.method_9247("borrow").executes(AddonCommand::wuwoBorrow))
						.then(class_2170.method_9247("selfless").executes(AddonCommand::wuwoSelfless))
						.then(class_2170.method_9247("collapse").executes(AddonCommand::wuwoCollapse))
						.then(class_2170.method_9247("restore").executes(AddonCommand::wuwoRestore))
						.then(class_2170.method_9247("self")
								.executes(AddonCommand::wuwoSelfGet)
								.then(class_2170.method_9244("value",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 100))
										.executes(AddonCommand::wuwoSelfSet)))
						.then(class_2170.method_9247("setlevel")
								.then(class_2170.method_9244("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWuwoLevel))))
				.then(class_2170.method_9247("summon")
						.then(class_2170.method_9244("entity", class_2232.method_9441())
								.executes(AddonCommand::summon)))
				.then(class_2170.method_9247("bell")
						.then(class_2170.method_9247("give").executes(AddonCommand::giveBell))
						.then(class_2170.method_9247("loot")
								.executes(AddonCommand::bellLoot)
								.then(class_2170.method_9247("reset").executes(AddonCommand::bellLootReset)))
						.then(class_2170.method_9247("pity")
								.executes(AddonCommand::bellPity)
								.then(class_2170.method_9244("count",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 100000))
										.executes(AddonCommand::bellPitySet)))
						.then(class_2170.method_9247("state").executes(AddonCommand::bellState))
						.then(class_2170.method_9247("reclaim").executes(AddonCommand::bellReclaim))
						.then(class_2170.method_9247("mode")
								.then(class_2170.method_9244("mode",
												com.mojang.brigadier.arguments.StringArgumentType.word())
										.executes(AddonCommand::bellMode)))
						.then(class_2170.method_9247("charge")
								.then(class_2170.method_9244("amount",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 10))
										.executes(AddonCommand::bellCharge)))
						.then(class_2170.method_9247("unbind")
								.executes(AddonCommand::bellUnbind))
						.then(class_2170.method_9247("peak").executes(AddonCommand::bellPeak))
						.then(class_2170.method_9247("body").executes(AddonCommand::bellBody))
						.then(class_2170.method_9247("reset")
								.executes(AddonCommand::bellReset)))
				.then(class_2170.method_9247("echo")
						.then(class_2170.method_9247("enter")
								.then(class_2170.method_9244("id", class_5242.method_27643())
										.executes(AddonCommand::echoEnter)))
						.then(class_2170.method_9247("deny")
								.then(class_2170.method_9244("id", class_5242.method_27643())
										.executes(AddonCommand::echoDeny))))
				.then(class_2170.method_9247("god")
						.executes(AddonCommand::godState)
						.then(class_2170.method_9247("state").executes(AddonCommand::godState))
						.then(class_2170.method_9247("reset").executes(context -> {
							class_3222 player = context.getSource().method_44023();
							if (player == null) {
								context.getSource().method_9213(class_2561.method_43470("只能玩家执行"));
								return 0;
							}
							he.god.GodRitual.reset(player);
							return 1;
						}))
						.then(class_2170.method_9247("skip").executes(context -> {
							class_3222 player = context.getSource().method_44023();
							if (player == null) {
								context.getSource().method_9213(class_2561.method_43470("只能玩家执行"));
								return 0;
							}
							he.god.GodRitual.skip(player);
							return 1;
						}))
						.then(class_2170.method_9247("unlock").executes(context -> {
							he.god.GodRitualStore.setUnstable(0L);
							context.getSource().method_9226(() -> class_2561.method_43470("已清掉破境失败锁"), false);
							return 1;
						}))
						.then(class_2170.method_9247("retire").executes(context -> {
							he.god.GodStore.clearGod();
							class_3222 self = context.getSource().method_44023();
							if (self != null) {
								he.god.GodFlight.revoke(self);
							}
							he.god.GodNet.syncAll(context.getSource().method_9211());
							he.god.domain.DomainNet.broadcast(context.getSource().method_9211());
							context.getSource().method_9226(() -> class_2561.method_43470(
									"已退位：神位清空，可以重新走破境"), false);
							return 1;
						}))
						.then(class_2170.method_9247("give").executes(context -> {
							class_3222 player = context.getSource().method_44023();
							if (player == null) {
								context.getSource().method_9213(class_2561.method_43470("只能玩家执行"));
								return 0;
							}
							player.method_31548().method_7394(new class_1799(he.registry.ModItems.GODHEAD));
							context.getSource().method_9226(() -> class_2561.method_43470("已发放理论神格"), false);
							return 1;
						}))
						.then(class_2170.method_9247("become").executes(context -> {
							class_3222 player = context.getSource().method_44023();
							if (player == null) {
								context.getSource().method_9213(class_2561.method_43470("只能玩家执行"));
								return 0;
							}
							int phase = he.god.GodRitualStore.phase();
							if (phase != he.god.GodRitualStore.PHASE_SEAL
									&& phase != he.god.GodRitualStore.PHASE_FINAL) {
								context.getSource().method_9213(class_2561.method_43470(
										"仪式没走到这一步：先把神胎打到死机、收进第六槽"));
								return 0;
							}
							he.god.GodRoute.becomeGod(player);
							he.god.GodImmunity.ensure(player);
							he.god.GodRitualStore.clearRun();
							he.god.GodRitualStore.setPhase(he.god.GodRitualStore.PHASE_DONE);
							return 1;
						}))
						.then(class_2170.method_9247("declare")
								.then(class_2170.method_9244("text",
												com.mojang.brigadier.arguments.StringArgumentType.greedyString())
										.executes(context -> {
											he.god.GodStore.setDeclaration(
													com.mojang.brigadier.arguments.StringArgumentType
															.getString(context, "text"));
											context.getSource().method_9226(() -> class_2561.method_43470("回归宣言已改写"), false);
											return 1;
										})))
						.then(class_2170.method_9247("end").executes(context -> {
							he.god.GodStore.setRemaining(0);
							he.god.GodRoute.announce(context.getSource().method_9211(), "终局已触发。");
							return 1;
						}))
				));
	}

	private static int godState(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		String text = player == null ? "console"
				: he.god.GodRitual.describe(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470("§d" + text), false);
		return 1;
	}

	private static int apiStatus(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		String status = "GhostAPI=" + (ExistenceOrNothingness.ghost() != null)
				+ " TameableItemAPI=" + (ExistenceOrNothingness.tameable() != null)
				+ " ConfigAPI=" + (ExistenceOrNothingness.config() != null)
				+ " GhostRendererAPI=" + (ExistenceOrNothingness.renderer() != null);
		source.method_9226(() -> class_2561.method_43470("§b" + status), false);
		return 1;
	}

	private static int giveEye(CommandContext<class_2168> ctx) {
		return giveGhostItem(ctx, new class_1799(ModItems.WUSHI_GHOST), "无视鬼");
	}

	private static int giveWuwenEye(CommandContext<class_2168> ctx) {
		return giveGhostItem(ctx, new class_1799(ModItems.WUWEN_GHOST), "无闻鬼");
	}

	private static int giveWunianEye(CommandContext<class_2168> ctx) {
		return giveGhostItem(ctx, new class_1799(ModItems.WUNIAN_GHOST), "无念鬼");
	}

	private static int giveGhostItem(CommandContext<class_2168> ctx,
									 class_1799 stack, String name) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		if (!player.method_31548().method_7394(stack)) {
			player.method_7328(stack, false);
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470("§a已获得" + name + "驾驭物"), false);
		return 1;
	}

	private static int slots(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		if (player == null) {
			return 0;
		}
		Map<Integer, String> slots = SmfsApiBridge.describeSlots(player);
		if (slots.isEmpty()) {
			source.method_9226(() -> class_2561.method_43470("§7当前没有驾驭任何厉鬼"), false);
			return 1;
		}
		slots.values().forEach(line ->
				source.method_9226(() -> class_2561.method_43470("§e" + line), false));
		return slots.size();
	}

	private static int level(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		if (player == null) {
			return 0;
		}
		int lv = WushiSkillController.ghostLevel(player);
		float revival = WushiSkillController.revivalRatio(player);
		boolean domain = he.skill.WushiDomain.isActive(player);
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§b无视鬼 等级=%d 复苏=%.0f%% 鬼域=%s | 透视(被动4级)=%s 失明(V)=%s 感受(G)=%s 十级(N)=%s",
				lv, revival * 100,
				domain ? "已张开" : "未张开",
				lv >= WushiSkillController.LV_REVEAL ? "生效" : "未解锁",
				lv >= WushiSkillController.LV_BLIND ? "可用" : "未解锁",
				lv >= WushiSkillController.LV_PERCEPTION ? "可用" : "未解锁",
				lv >= WushiSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		int wlv = WuwenSkillController.ghostLevel(player);
		float wrevival = WuwenSkillController.revivalRatio(player);
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§b无闻鬼 等级=%d 复苏=%.0f%% 鬼域=%s | 透视(被动4级)=%s 感受(G)=%s 十级(N)=%s 双鬼飞行=%s",
				wlv, wrevival * 100,
				he.skill.WuwenDomain.isActive(player) ? "已张开" : "未张开",
				wlv >= WuwenSkillController.LV_REVEAL ? "生效" : "未解锁",
				wlv >= WuwenSkillController.LV_PERCEPTION ? "可用" : "未解锁",
				wlv >= WuwenSkillController.LV_TENTH ? "已觉醒" : "未解锁",
				he.skill.WuwenFlight.hasFlight(player) ? "已启用" : "未启用")), false);
		int nlv = he.skill.WunianSkillController.ghostLevel(player);
		int[] nprogress = he.skill.WunianRevival.progress(player);
		String nrevival = nprogress == null ? "无" : nprogress[0] + "/" + nprogress[1];
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§b无念鬼 等级=%d 复苏=%s 操作失灵=%d%%（失控 %d/%d，双鬼压制 -%d%%） 鬼域=无 | 断念(V)=%s 沉寂(G)=%s 十级(N)=%s",
				nlv, nrevival, he.skill.WunianSkillController.controlLossPercent(player),
				he.skill.WunianRunaway.level(player), he.skill.WunianRunaway.MAX,
				he.skill.WunianSkillController.suppression(player),
				nlv >= he.skill.WunianSkillController.LV_BREAK ? "可用" : "未解锁",
				nlv >= he.skill.WunianSkillController.LV_SILENCE ? "可用" : "未解锁",
				nlv >= he.skill.WunianSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		int sensory = he.skill.WunianSkillController.sensorySuppression(player);
		if (sensory > 0) {
			source.method_9226(() -> class_2561.method_43470(
					"§8无念鬼压制：无闻 / 无视的视听副作用 -" + sensory + " 级"), false);
		}
		source.method_9226(() -> class_2561.method_43470("§8鬼域附属：" + (
				he.compat.GuiyuDomainCompat.available()
						? "第 " + he.compat.GuiyuDomainCompat.playerLevel(player)
						+ " 层（无闻/无视 2，双鬼 4）"
						: "未安装 / API 不可用")), false);
		return 1;
	}

	/** 直接张开 / 收起鬼域（K 键走的是同一条服务端逻辑）。 */
	private static int domain(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		if (he.god.GodStore.isGod(player.method_5667())) {
			ctx.getSource().method_9213(class_2561.method_43470("神域期间不能用附属鬼域（K 开关的是神域本体）"));
			return 0;
		}
		int lv = WushiSkillController.ghostLevel(player);
		if (lv <= 0) {
			ctx.getSource().method_9213(class_2561.method_43470("你尚未驾驭无视鬼"));
			return 0;
		}
		int domainLevel = Math.max(he.compat.GuiyuDomainCompat.LEVEL_SINGLE,
				he.compat.GuiyuDomainCompat.addonLevel(player));
		if (he.skill.WushiDomain.isActive(player)) {
			he.skill.WushiDomain.close(player);
			ctx.getSource().method_9226(() -> class_2561.method_43470("§7无视：鬼域已收起"), false);
		} else {
			he.skill.WushiDomain.open(player);
			ctx.getSource().method_9226(() -> class_2561.method_43470("§0无视：鬼域已张开（第 " + domainLevel + " 层）"), false);
		}
		return 1;
	}

	/** 调试用：绕过键位直接触发一次「感受」（等价按 G，仍检查等级 / 鬼域 / 冷却）。 */
	private static int perception(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WushiSkillController.triggerPerception(player);
		return 1;
	}

	// ------------------------------------------------------------------
	// 无闻鬼调试命令
	// ------------------------------------------------------------------

	private static int wuwenDomain(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		if (he.god.GodStore.isGod(player.method_5667())) {
			ctx.getSource().method_9213(class_2561.method_43470("神域期间不能用附属鬼域（K 开关的是神域本体）"));
			return 0;
		}
		int lv = WuwenSkillController.ghostLevel(player);
		if (lv <= 0) {
			ctx.getSource().method_9213(class_2561.method_43470("你尚未驾驭无闻鬼"));
			return 0;
		}
		int domainLevel = Math.max(he.compat.GuiyuDomainCompat.LEVEL_SINGLE,
				he.compat.GuiyuDomainCompat.addonLevel(player));
		if (he.skill.WuwenDomain.isActive(player)) {
			he.skill.WuwenDomain.close(player);
			ctx.getSource().method_9226(() -> class_2561.method_43470("§7无闻：鬼域已收起"), false);
		} else {
			he.skill.WuwenDomain.open(player);
			ctx.getSource().method_9226(() -> class_2561.method_43470("§0无闻：鬼域已张开（第 " + domainLevel + " 层）"), false);
		}
		return 1;
	}

	private static int wuwenLevel(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int lv = WuwenSkillController.ghostLevel(player);
		float revival = WuwenSkillController.revivalRatio(player);
		boolean domain = he.skill.WuwenDomain.isActive(player);
		boolean flight = he.skill.WuwenFlight.hasFlight(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§b无闻鬼 等级=%d 复苏=%.0f%% 鬼域=%s | 透视(被动4级)=%s 感受(G)=%s 十级(N)=%s 双鬼飞行=%s",
				lv, revival * 100,
				domain ? "已张开" : "未张开",
				lv >= WuwenSkillController.LV_REVEAL ? "生效" : "未解锁",
				lv >= WuwenSkillController.LV_PERCEPTION ? "可用" : "未解锁",
				lv >= WuwenSkillController.LV_TENTH ? "已觉醒" : "未解锁",
				flight ? "已启用" : "未启用")), false);
		int sensory = he.skill.WunianSkillController.sensorySuppression(player);
		if (sensory > 0) {
			ctx.getSource().method_9226(() -> class_2561.method_43470(
					"§8无念鬼压制：无闻 / 无视的视听副作用 -" + sensory + " 级"), false);
		}
		return 1;
	}

	private static int wuwenPerception(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WuwenSkillController.triggerPerception(player);
		return 1;
	}

	private static int wuwenAttack(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WuwenSkillController.triggerAttack(player);
		return 1;
	}

	// ------------------------------------------------------------------
	// 无念鬼调试命令
	// ------------------------------------------------------------------

	private static int wunianLevel(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int lv = WunianSkillController.ghostLevel(player);
		int[] progress = he.skill.WunianRevival.progress(player);
		String revival = progress == null ? "无" : progress[0] + "/" + progress[1];
		int control = WunianSkillController.controlLossPercent(player);
		int runaway = he.skill.WunianRunaway.level(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§b无念鬼 等级=%d 复苏=%s 操作失灵=%d%%（失控 %d/%d，双鬼压制 -%d%%） 鬼域=无 | 断念(V)=%s 沉寂(G)=%s 十级(N)=%s",
				lv, revival, control, runaway, he.skill.WunianRunaway.MAX,
				WunianSkillController.suppression(player),
				lv >= WunianSkillController.LV_BREAK ? "可用" : "未解锁",
				lv >= WunianSkillController.LV_SILENCE ? "可用" : "未解锁",
				lv >= WunianSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		int wuxingSupp = he.skill.WunianRunaway.wuxingSuppression(player);
		if (wuxingSupp > 0) {
			int gain = he.skill.WunianRunaway.skillGain(player);
			int decay = he.skill.WunianRunaway.decayPerSecond(player);
			ctx.getSource().method_9226(() -> class_2561.method_43470(
					"§8无形鬼压制：失控增长 -" + wuxingSupp + "%（每次 +" + gain
							+ "）、恢复 +" + wuxingSupp + "%（每秒 -" + decay + "）"), false);
		}
		return 1;
	}

	private static int wunianAttack(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WunianSkillController.triggerAttack(player);
		return 1;
	}

	private static int wunianBreak(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WunianSkillController.triggerBreak(player);
		return 1;
	}

	private static int wunianSilence(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WunianSkillController.triggerSilence(player);
		return 1;
	}

	/** 调试用：设置无念鬼的复苏等级（1~10）。 */
	private static int setWunianLevel(CommandContext<class_2168> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUNIAN_GHOST, "无念鬼");
	}

	// ------------------------------------------------------------------
	// 无形鬼调试命令
	// ------------------------------------------------------------------

	private static int giveWuxingEye(CommandContext<class_2168> ctx) {
		return giveGhostItem(ctx, new class_1799(ModItems.WUXING_GHOST), "无形鬼");
	}

	private static int wuxingLevel(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int lv = WuxingSkillController.ghostLevel(player);
		int[] progress = he.skill.WuxingRevival.progress(player);
		String revival = progress == null ? "无" : progress[0] + "/" + progress[1];
		int fade = he.skill.WuxingForm.get(player);
		int hpCut = Math.round(he.skill.WuxingForm.MAX_HEALTH_CUT * 100 * fade / he.skill.WuxingForm.MAX);
		int atkCut = Math.round(he.skill.WuxingForm.MAX_ATTACK_CUT * 100 * fade / he.skill.WuxingForm.MAX);
		int spiritCut = Math.round(he.skill.WuxingForm.MAX_SPIRIT_CUT * 100 * fade / he.skill.WuxingForm.MAX);
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§b无形鬼 等级=%d 复苏=%s 鬼域=无 | 身形消失=%d%%（生命上限 %.1f / 物攻 -%d%% / 灵异面板 %.1f） 放逐(V)=%s 抹除(G)=%s 十级(N)=%s",
				lv, revival, fade, player.method_6063(), atkCut,
				he.skill.WuxingForm.currentPanel(player),
				lv >= WuxingSkillController.LV_BANISH ? "可用" : "未解锁",
				lv >= WuxingSkillController.LV_ERASE ? "可用" : "未解锁",
				lv >= WuxingSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		int strength = he.skill.WuxingErasure.myStrength(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§8我的灵异强度 " + strength + "（抹除次数 = ceil(对方灵异强度 / 我的)）；被沉寂后技能仍可用"), false);
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§7复苏压制：" + he.skill.WuxingRevivalSuppression.describe(player)), false);
		return 1;
	}

	private static int wuxingVanish(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WuxingSkillController.triggerVanish(player);
		return 1;
	}

	private static int wuxingBanish(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WuxingSkillController.triggerBanish(player);
		return 1;
	}

	private static int wuxingErase(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		WuxingSkillController.triggerErase(player);
		return 1;
	}

	/** 查看当前身形消失度。 */
	private static int wuxingFormGet(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§b无形鬼：" + he.skill.WuxingForm.describe(player)), false);
		return 1;
	}

	/** 调试用：直接设置身形消失度（0~100）。 */
	private static int wuxingFormSet(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int value = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "value");
		he.skill.WuxingForm.set(player, value);
		he.skill.WuxingForm.applyModifiers(player, value);
		he.skill.WuxingForm.applyPanel(player, value);
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§a无形鬼：身形消失度已设为 %d%%（生命上限 %.1f / 灵异面板 %.1f / 基准 %.1f）",
				value, player.method_6063(),
				he.skill.WuxingForm.currentPanel(player),
				he.skill.WuxingForm.basePanel(player))), false);
		return 1;
	}

	/** 调试用：设置无形鬼的复苏等级（1~10）。 */
	private static int setWuxingLevel(CommandContext<class_2168> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUXING_GHOST, "无形鬼");
	}

	// ------------------------------------------------------------------
	// 技能冷却调试
	// ------------------------------------------------------------------

	private static int cooldownStatus(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int active = he.skill.SkillCooldowns.countActive(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§b鬼域技能冷却：§f" + active + " 条在走 §7（/changhe cooldown reset 全部归零）"), false);
		return 1;
	}

	private static int cooldownReset(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int cleared = he.skill.SkillCooldowns.resetAll(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§a已清空所有鬼域技能冷却（" + cleared + " 条），本模组的 V / G / J 也一起清零"), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 无我鬼调试命令
	// ------------------------------------------------------------------
	private static int giveWuwoEye(CommandContext<class_2168> ctx) {
		return giveGhostItem(ctx, new class_1799(ModItems.WUWO_GHOST), "无我鬼");
	}

	private static int wuwoLevel(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int lv = he.skill.WuwoSkillController.ghostLevel(player);
		int[] progress = he.skill.WuwoRevival.progress(player);
		String revival = progress == null ? "无" : progress[0] + "/" + progress[1];
		int self = he.skill.WuwoSelf.get(player);
		boolean anomaly = he.ritual.AnomalyEffects.isAnomaly(player);
		int burst = he.skill.WuwoSelfless.remaining(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§b无我鬼 等级=%d 复苏=%s 自我值=%d/100 鬼域=无 | 失我(V)=%s 丢失自我(G)=%s 十级(N)=%s",
				lv, revival, self,
				lv >= he.skill.WuwoSkillController.LV_BORROW ? "可用" : "未解锁",
				lv >= he.skill.WuwoSkillController.LV_SELFLESS ? "可用" : "未解锁",
				lv >= he.skill.WuwoSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		if (anomaly) {
			double perSecond = he.skill.WuwoSelf.ANOMALY_PER_DAY / 1200.0
					* (1.0 + 0.5 * Math.max(0, lv));
			double hours = perSecond <= 0 ? 0 : self / perSecond / 3600.0;
			ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
					"§8异类隐性自我丢失：约 %.2f 小时归零（在线时间；无我鬼 %d 级加速 %.1f 倍）",
					hours, lv, 1.0 + 0.5 * Math.max(0, lv))), false);
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§7丢失自我=" + he.skill.WuwoCollapse.remainingSeconds(player) + " 秒"
						+ " 爆发剩余=" + burst + " tick"
						+ " 死档标记=" + he.skill.WuwoCollapse.isDead(player)), false);
		return 1;
	}

	private static int wuwoAttack(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSkillController.triggerErase(player);
		return 1;
	}

	private static int wuwoBorrow(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSkillController.triggerBorrow(player);
		return 1;
	}

	private static int wuwoSelfless(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSkillController.triggerSelfless(player);
		return 1;
	}

	private static int wuwoCollapse(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSelf.drain(player, 100);
		return 1;
	}

	private static int wuwoRestore(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoCollapse.restore(player);
		return 1;
	}

	private static int wuwoSelfGet(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§b无我鬼：自我值 " + he.skill.WuwoSelf.get(player) + " / 100"), false);
		return 1;
	}

	private static int wuwoSelfSet(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			return 0;
		}
		int value = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "value");
		he.skill.WuwoSelf.set(player, value);
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§a无我鬼：自我值已设为 " + value + " / 100"), false);
		return 1;
	}

	private static int setWuwoLevel(CommandContext<class_2168> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUWO_GHOST, "无我鬼");
	}

	/** 调试用：直接设置无视鬼的复苏等级（1~10），跳过养成直接测技能。 */
	private static int setLevel(CommandContext<class_2168> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUSHI_GHOST, "无视鬼");
	}

	/** 调试用：设置无闻鬼的复苏等级（1~10）。 */
	private static int setWuwenLevel(CommandContext<class_2168> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUWEN_GHOST, "无闻鬼");
	}

	private static int setGhostLevel(CommandContext<class_2168> ctx,
									 String type, String displayName) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		if (player == null) {
			return 0;
		}
		int value = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "value");
		var api = ExistenceOrNothingness.tameable();
		if (api == null) {
			source.method_9213(class_2561.method_43470("TameableItemAPI 未就绪"));
			return 0;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (type.equals(api.getGhostTypeInSlot(player, i))) {
					api.setGhostSlotLevel(player, i, value);
					source.method_9226(() -> class_2561.method_43470(
							"§a" + displayName + "等级已设为 " + value), false);
					return 1;
				}
			} catch (Throwable ignored) {
				// 跳过未解锁槽位
			}
		}
		source.method_9213(class_2561.method_43470("没有找到已驾驭的" + displayName));
		return 0;
	}

	// ------------------------------------------------------------------
	// 失明白名单
	// ------------------------------------------------------------------

	private static int whitelistAdd(CommandContext<class_2168> ctx)
			throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		class_3222 target = net.minecraft.class_2186.method_9315(ctx, "player");
		boolean added = he.skill.BlindWhitelist.add(target);
		String name = target.method_5477().getString();
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§a已把 " + name + (added ? " 加入" : " 更新到") + " 失明白名单"), false);
		return 1;
	}

	private static int whitelistRemove(CommandContext<class_2168> ctx) {
		String key = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "name");
		String removed = he.skill.BlindWhitelist.remove(key);
		if (removed == null) {
			ctx.getSource().method_9213(class_2561.method_43470("白名单里没有 " + key));
			return 0;
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470("§7已把 " + removed + " 移出失明白名单"), false);
		return 1;
	}

	private static int whitelistList(CommandContext<class_2168> ctx) {
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§b失明白名单：" + he.skill.BlindWhitelist.describe()), false);
		return 1;
	}

	private static int summon(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		if (ExistenceOrNothingness.ghost() == null) {
			source.method_9213(class_2561.method_43470("GhostAPI 未就绪"));
			return 0;
		}
		class_2960 id = class_2232.method_9443(ctx, "entity");
		class_1299<?> raw = class_7923.field_41177.method_10223(id);
		if (raw == null) {
			source.method_9213(class_2561.method_43470("未知实体: " + id));
			return 0;
		}
		class_1299<? extends GhostEntity> type = SmfsApiBridge.asGhostType(raw);
		if (type == null) {
			source.method_9213(class_2561.method_43470("不是有效的厉鬼实体: " + id));
			return 0;
		}
		class_243 pos = source.method_9222();
		// 无念鬼的设定是「鬼域：无」，本体 spawnGhost 会强行把鬼域打开，这里按类型改回关
		boolean domain = type != he.registry.ModEntities.WUNIAN_GHOST;
		int domainLevel = domain ? 2 : 0;
		double domainRadius = domain ? 32.0 : 0.0;
		char terror = domain ? 'C' : 'B';
		GhostEntity ghost = ExistenceOrNothingness.ghost()
				.spawnGhost(type, source.method_9225(), pos.field_1352, pos.field_1351, pos.field_1350,
						domain, domainLevel, domainRadius, terror);
		if (ghost == null) {
			source.method_9213(class_2561.method_43470("生成失败: " + id));
			return 0;
		}
		source.method_9226(() -> class_2561.method_43470("§c已生成: " + id), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 「？？？」铃
	// ------------------------------------------------------------------

	private static int giveBell(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		if (player == null) {
			source.method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		if (SoulBellState.exists() && !SoulBellState.isOwner(player)) {
			source.method_9213(class_2561.method_43470("这把铃已认主：" + SoulBellState.ownerName()));
			return 0;
		}
		if (SoulBellState.exists() && BellActions.hasBell(player)) {
			source.method_9226(() -> class_2561.method_43470("§7你身上已经有这把铃了"), false);
			return 0;
		}
		if (SoulBellState.hasPending()) {
			source.method_9226(() -> class_2561.method_43470("§7铃正在归还途中，稍等。"), false);
			return 0;
		}
		if (!SoulBellState.exists()) {
			SoulBellState.bind(player);
		}
		boolean given = BellActions.giveTo(player);
		source.method_9226(() -> class_2561.method_43470(given
				? "§5铃已交到你手里。"
				: "§7背包满了，铃在暂存区。"), false);
		return 1;
	}

	private static int bellState(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§5铃：owner=%s exists=%s pending=%s",
				SoulBellState.ownerName(),
				SoulBellState.exists(),
				SoulBellState.hasPending())), false);
		if (player == null) {
			return 1;
		}
		class_1799 stack = BellActions.findBell(player);
		if (stack.method_7960()) {
			source.method_9226(() -> class_2561.method_43470("§7你身上没有铃"), false);
			return 1;
		}
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§7铃魂=%d/%s 念头=%s",
				BellEnergy.get(stack), BellEnergy.displayMax(stack),
				BellMode.get(stack).id())), false);
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§7当前灵异强度（面板）=%.0f / 上限=%.0f",
				BellEnergy.currentSpirit(player),
				PlayerEvents.getMaxSpirit(player))), false);
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§7召唤：%d/%d",
				BellSummon.count(player.method_5682(), player.method_5667()),
				BellSummon.cap(player))), false);
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§7巅峰=%s 身体=%s 虚弱=%s 10%%=%s 旁观救援用过=%s",
				SoulBellState.peakData(player.method_5667()) != null,
				SoulBellState.bodyActive(player.method_5667()) != null,
				SoulBellState.weak(player.method_5667()) != null,
				SoulBellState.tenPercent(player.method_5667()),
				SoulBellState.spectatorUsed(player.method_5667()))), false);
		String peak = SoulBellState.peakData(player.method_5667());
		if (peak != null) {
			List<String> effects = BellSnapshot.effectNames(peak);
			source.method_9226(() -> class_2561.method_43470(
					"§7巅峰效果(" + effects.size() + "): §f"
							+ String.join("§7, §f", effects)), false);
		}
		List<String> current = BellSnapshot.currentEffectNames(player);
		source.method_9226(() -> class_2561.method_43470(
				"§7当前效果(" + current.size() + "): §f"
						+ String.join("§7, §f", current)), false);
		// 本体 26.10.24 的 getCurrentSpirit 读实体属性，而玩家没有注册该属性，恒为 0。
		// 留一行调试值，方便下次对照：面板值 / 旧属性值 不一致就说明走的是 NBT。
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§8[调试] 旧属性 currentSpirit=%.0f",
				PlayerEvents.getCurrentSpirit(player))), false);
		return 1;
	}

	private static int bellReclaim(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		if (player == null) {
			source.method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		if (!SoulBellState.exists() || !SoulBellState.isOwner(player)) {
			source.method_9213(class_2561.method_43470("这把铃不认你"));
			return 0;
		}
		if (BellActions.hasBell(player)) {
			source.method_9226(() -> class_2561.method_43470("§7你身上已经有这把铃了"), false);
			return 0;
		}
		if (SoulBellState.hasPending()) {
			source.method_9226(() -> class_2561.method_43470("§7铃正在归还途中，稍等。"), false);
			return 0;
		}
		boolean given = BellActions.giveTo(player);
		source.method_9226(() -> class_2561.method_43470(given
				? "§5铃回到了你手里。"
				: "§7背包满了，铃在暂存区。"), false);
		return 1;
	}

	private static int bellMode(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		if (player == null) {
			return 0;
		}
		String id = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "mode");
		BellMode mode = BellMode.byId(id);
		if (mode == null) {
			source.method_9213(class_2561.method_43470("未知念头：" + id + "（vision / hearing / body）"));
			return 0;
		}
		class_1799 stack = BellActions.findBell(player);
		if (stack.method_7960()) {
			source.method_9213(class_2561.method_43470("你身上没有铃"));
			return 0;
		}
		BellMode.set(stack, mode);
		source.method_9226(() -> class_2561.method_43470("§7念头已设为：" + mode.id()), false);
		return 1;
	}

	/** 调试用：直接加铃魂，不消耗灵异强度。 */
	private static int bellCharge(CommandContext<class_2168> ctx) {
		class_2168 source = ctx.getSource();
		class_3222 player = source.method_44023();
		if (player == null) {
			return 0;
		}
		int amount = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "amount");
		class_1799 stack = BellActions.findBell(player);
		if (stack.method_7960()) {
			source.method_9213(class_2561.method_43470("你身上没有铃"));
			return 0;
		}
		BellEnergy.set(stack, BellEnergy.get(stack) + amount);
		source.method_9226(() -> class_2561.method_43470(String.format(
				"§d铃魂=%d/%s（调试：不消耗灵异强度）",
				BellEnergy.get(stack), BellEnergy.displayMax(stack))), false);
		return 1;
	}

	private static int bellUnbind(CommandContext<class_2168> ctx) {
		SoulBellState.unbind();
		ctx.getSource().method_9226(() -> class_2561.method_43470("§7铃已解除绑定"), false);
		return 1;
	}

	private static int bellPeak(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		return BellBody.recordPeak(player) ? 1 : 0;
	}

	private static int bellBody(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		class_1799 stack = BellActions.findBell(player);
		if (stack.method_7960()) {
			ctx.getSource().method_9213(class_2561.method_43470("你身上没有铃"));
			return 0;
		}
		return BellBody.trigger(player, stack) ? 1 : 0;
	}

	private static int bellReset(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		BellBody.reset(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470("§7铃的身体/巅峰/虚弱/10% 状态已清空"), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 野生侵蚀 / 地点刷新 / 四鬼提示 / 铃的掉落
	// ------------------------------------------------------------------

	private static int aura(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§d野生侵蚀：" + WildSenseAura.describe(player)), false);
		return 1;
	}

	private static int omen(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		if (!FourGhostOmen.hasAllFour(player)) {
			ctx.getSource().method_9213(class_2561.method_43470("四只鬼还没凑齐（无视 / 无闻 / 无念 / 无形）"));
			return 0;
		}
		FourGhostOmen.replay(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470("§d三条提示已重新排队"), false);
		return 1;
	}

	private static int omenReset(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		FourGhostOmen.reset(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470("§7四鬼提示状态已清空"), false);
		return 1;
	}

	private static int omenForce(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		FourGhostOmen.replay(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470("§d三条提示已强制播放"), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 异类仪式
	// ------------------------------------------------------------------

	private static int ritualState(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§5异类仪式：" + he.ritual.AnomalyRitual.describe(player)), false);
		return 1;
	}

	/** 诊断：模板管理器里到底有没有我们的结构，尺寸是多少。 */
	private static int ritualTemplate(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		class_2960 id = new class_2960(ExistenceOrNothingness.MOD_ID, "ritual_hall");
		try {
			var manager = player.method_5682().method_27727();
			var opt = manager.method_15094(id);
			if (opt.isEmpty()) {
				ctx.getSource().method_9213(class_2561.method_43470(
						"§c模板不在：找不到 " + id
								+ "（应为 data/existence_or_nothingness/structures/ritual_hall.nbt）"));
				return 0;
			}
			var template = opt.get();
			var size = template.method_15160();
			ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
					"§a模板已加载：%s 尺寸 %dx%dx%d",
					id, size.method_10263(), size.method_10264(), size.method_10260())), false);
			return 1;
		} catch (Throwable t) {
			ctx.getSource().method_9213(class_2561.method_43470("§c读取模板异常：" + t));
			return 0;
		}
	}

	/** 诊断：把结构直接贴到脚下，验证模板本身能不能放。 */
	private static int ritualPlace(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		class_2960 id = new class_2960(ExistenceOrNothingness.MOD_ID, "ritual_hall");
		try {
			var manager = player.method_5682().method_27727();
			var opt = manager.method_15094(id);
			if (opt.isEmpty()) {
				ctx.getSource().method_9213(class_2561.method_43470("§c模板不在：" + id));
				return 0;
			}
			var template = opt.get();
			var data = new net.minecraft.class_3492()
					.method_15133(true);
			// 必须给 bounding box，否则 place 内部按空盒子过滤，
			// getInfos 返回空列表，于是一律返回 false。原版 /place 就是靠这条。
			var size = template.method_15160();
			data.method_15126(net.minecraft.class_3341.method_14665());
			boolean placed = template.method_15172(player.method_51469(), player.method_24515(),
					net.minecraft.class_2338.field_10980, data,
					player.method_6051(), net.minecraft.class_2248.field_31036);
			ctx.getSource().method_9226(() -> class_2561.method_43470(placed
					? "§a已把四相堂贴在你脚下（起点 " + player.method_24515().method_23854() + "）"
					: "§c放置返回 false"), false);
			return placed ? 1 : 0;
		} catch (Throwable t) {
			ctx.getSource().method_9213(class_2561.method_43470("§c放置异常：" + t));
			return 0;
		}
	}

	/** 调试：跳过 180 秒，直接进 5 秒逆转窗口。 */
	private static int ritualSkip(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		boolean ok = he.ritual.AnomalyRitual.skipToWindow(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(ok
				? "§7已跳到逆转窗口，5 秒内右键铃"
				: "§c现在没有正在进行的 180 秒阶段"), false);
		return ok ? 1 : 0;
	}

	/** 调试：跳过掷骰，直接看成功演出。 */
	private static int ritualWin(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		boolean ok = he.ritual.AnomalyRitual.forceCinematic(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(ok
				? "§d已强制进入成功演出"
				: "§c现在没有正在进行的仪式"), false);
		return ok ? 1 : 0;
	}

	private static int anomalyState(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§5异类标签=%s §7| 仪式记录=%s",
				he.ritual.AnomalyFlag.has(player),
				he.ritual.RitualStore.isAnomaly(player.method_5667()))), false);
		return 1;
	}

	private static int setAnomaly(CommandContext<class_2168> ctx, boolean value) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		he.ritual.AnomalyFlag.set(player, value);
		if (value) {
			he.ritual.RitualStore.markAnomaly(player.method_5667());
		} else {
			he.ritual.RitualStore.clearAnomaly(player.method_5667());
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(value
				? "§5异类标签已设置（黑白视觉开启）"
				: "§7异类标签已清除（恢复彩色）"), false);
		return 1;
	}

	/**
	 * 一键「完整成为虚无异类」：标签 + 仪式记录 + 0/3 槽 + 五鬼顶配 + 刷新封锁。
	 *
	 * <p>不走仪式演出，直接把仪式成功后的全部状态补齐，方便测试。
	 */
	private static int anomalyFull(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		he.ritual.AnomalyFlag.set(player, true);
		he.ritual.RitualStore.markAnomaly(player.method_5667());
		unlockAnomalySlots(player);
		he.anomaly.WuwoAnomaly.ensureSelfInit(player);
		he.anomaly.WuwoAnomaly.lockSpawns(player);
		// 先锁无我鬼：ensureFiveGhosts 只补「驾驭过」的无我鬼（看封锁状态）
		he.anomaly.WuwoAnomaly.lockWuwo(player);
		he.anomaly.WuwoAnomaly.ensureFiveGhosts(player, false);
		if (he.skill.WuwoSkillController.ghostLevel(player) > 0) {
			he.anomaly.WuwoAnomaly.lockWuwo(player);
		}
		try {
			com.xie.smfs.manager.AdvancementManager.unlockAdvancement(
					player, "smfs:become_aberration");
		} catch (Throwable ignored) {
			// 成就拿不到不影响状态
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§5虚无异类：标签 / 仪式记录 / 0-3 鬼槽 / 五鬼顶配 / 刷新封锁 已就绪"), false);
		return 1;
	}

	/** 解锁 0 号和 3 号鬼槽（和本体鬼湖路径一致）。 */
	private static void unlockAnomalySlots(class_3222 player) {
		try {
			net.minecraft.class_2487 data =
					com.xie.smfs.common.events.PlayerEvents.getCachedData(player);
			net.minecraft.class_2487 slots = data.method_10562("GhostSlots");
			for (String key : new String[]{"Slot0", "Slot3"}) {
				if (!slots.method_10545(key)) {
					continue;
				}
				net.minecraft.class_2487 slot = slots.method_10562(key);
				slot.method_10556("unlocked", true);
				slots.method_10566(key, slot);
			}
			data.method_10566("GhostSlots", slots);
			com.xie.smfs.common.events.PlayerEvents.setSpiritAttributes(player, data);
		} catch (Throwable t) {
			he.ExistenceOrNothingness.LOGGER.warn("[{}] 解锁 0/3 号鬼槽失败",
					he.ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static int ritualReset(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		he.ritual.AnomalyRitual.reset(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§7异类标记、存在不稳、铃锁定、仪式会话已全部清空"), false);
		return 1;
	}

	private static int ritualRescue(CommandContext<class_2168> ctx) {		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		boolean ok = he.ritual.AnomalyRitual.forceRescue(player);
		ctx.getSource().method_9226(() -> class_2561.method_43470(ok
				? "§d已从残影拉回（面板 -20%）；三天内不能再开仪式"
				: "§7你不在旁观状态，没有可救援的残影"), false);
		return ok ? 1 : 0;
	}

	private static int haunt(CommandContext<class_2168> ctx) {		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§d地点刷新：" + HauntSpawner.describe(player)), false);
		return 1;
	}

	private static int hauntReset(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		StructureHauntState.resetAll();
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§7所有结构的刷新判定已清空（重新加载结构会重新判定）"), false);
		return 1;
	}

	private static int hauntSpawn(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		String type = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "type");
		boolean spawned = HauntSpawner.forceSpawn(player, type);
		ctx.getSource().method_9226(() -> class_2561.method_43470(spawned
				? "§c已强制刷新：" + type
				: "§7刷新失败：未知类型或没有合法位置（wushi/wuwen/wunian/wuxing）"), false);
		return spawned ? 1 : 0;
	}

	private static int bellLoot(CommandContext<class_2168> ctx) {
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§5铃的掉落：obtained=%s exists=%s",
				SoulBellState.obtained(), SoulBellState.exists())), false);
		return 1;
	}

	private static int bellLootReset(CommandContext<class_2168> ctx) {
		SoulBellState.clearObtained();
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§7已允许宝藏箱重新生成铃（调试用；已存在的铃不会被删除）"), false);
		return 1;
	}

	/** 保底进度：已经开了多少个宝藏箱。 */
	private static int bellPity(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		int count = SoulBellState.chestOpens(player.method_5667());
		int pity = he.bell.BellDropLootCondition.PITY;
		int remain = pity - Math.floorMod(count, pity);
		ctx.getSource().method_9226(() -> class_2561.method_43470(String.format(
				"§5铃的保底：已开 §f%d §5个宝藏箱，再开 §f%d §5个必出"
						+ "（obtained=%s）",
				count, remain, SoulBellState.obtained())), false);
		return 1;
	}

	/** 调试：直接改保底计数（设为 199 再开一箱就能验保底）。 */
	private static int bellPitySet(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		int count = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count");
		SoulBellState.setChestOpens(player.method_5667(), count);
		ctx.getSource().method_9226(() -> class_2561.method_43470(
				"§7保底计数已设为 §f" + count), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 意识残响：聊天消息里的可点击按钮
	// ------------------------------------------------------------------

	private static int echoEnter(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		return BellEcho.enter(player, class_5242.method_27645(ctx, "id")) ? 1 : 0;
	}

	private static int echoDeny(CommandContext<class_2168> ctx) {
		class_3222 player = ctx.getSource().method_44023();
		if (player == null) {
			ctx.getSource().method_9213(class_2561.method_43470("该命令只能由玩家执行"));
			return 0;
		}
		return BellEcho.deny(player, class_5242.method_27645(ctx, "id")) ? 1 : 0;
	}
}
