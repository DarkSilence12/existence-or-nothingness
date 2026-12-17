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
import net.minecraft.command.argument.IdentifierArgumentType;
import net.minecraft.command.argument.UuidArgumentType;
import net.minecraft.entity.EntityType;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Map;

/**
 * 调试命令：{@code /changhe}
 *
 * <p>整棵树只对 {@link DebugAccess#OWNER} 这个 UUID 开放（控制台也放行）：
 * 白名单以外的玩家连命令补全都看不到。根命令既然是 UUID 卡口，
 * 子命令就不再额外要求 OP 等级，免得白名单玩家没 OP 时反而用不了。
 *
 * <p>普通玩家必须能用的意识残响邀请响应 {@code /eon echo enter|deny}
 * 已拆到独立根命令（见 {@link #register}），不挂白名单；
 * 其余调试子命令仍全部留在 {@code /changhe} 树下。
 *
 * @author 长河
 * @license MIT
 */
public final class AddonCommand {

	private AddonCommand() {
	}

	public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
		dispatcher.register(CommandManager.literal("changhe")
				// 只对白名单 UUID 生效（见 DebugAccess）：别人连补全都看不到
				.requires(DebugAccess::allowed)
				.then(CommandManager.literal("api").executes(AddonCommand::apiStatus))
				.then(CommandManager.literal("eye").executes(AddonCommand::giveEye))
				.then(CommandManager.literal("slots").executes(AddonCommand::slots))
				.then(CommandManager.literal("domain").executes(AddonCommand::domain))
				.then(CommandManager.literal("level").executes(AddonCommand::level))
				.then(CommandManager.literal("aura").executes(AddonCommand::aura))
				.then(CommandManager.literal("omen")
						.executes(AddonCommand::omen)
						.then(CommandManager.literal("reset").executes(AddonCommand::omenReset))
						.then(CommandManager.literal("force").executes(AddonCommand::omenForce)))
				.then(CommandManager.literal("anomaly")
						.executes(AddonCommand::anomalyState)
						.then(CommandManager.literal("on").executes(ctx -> setAnomaly(ctx, true)))
						.then(CommandManager.literal("off").executes(ctx -> setAnomaly(ctx, false)))
						.then(CommandManager.literal("full").executes(AddonCommand::anomalyFull)))
				.then(CommandManager.literal("existence")
						.executes(AddonCommand::existenceState)
						.then(CommandManager.literal("state").executes(AddonCommand::existenceState))
						.then(CommandManager.literal("placeholder").executes(AddonCommand::existencePlaceholder))
						.then(CommandManager.literal("clear").executes(AddonCommand::existenceClear)))
				.then(CommandManager.literal("memory")
						.executes(AddonCommand::memoryList)
						.then(CommandManager.literal("list").executes(AddonCommand::memoryList))
						.then(CommandManager.literal("enter")
								.then(CommandManager.argument("index",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0))
										.executes(AddonCommand::memoryEnter)))
						.then(CommandManager.literal("invade")
								.then(CommandManager.argument("player",
												net.minecraft.command.argument.EntityArgumentType.player())
										.then(CommandManager.argument("index",
														com.mojang.brigadier.arguments.IntegerArgumentType.integer(0))
												.executes(AddonCommand::memoryInvade))))
						.then(CommandManager.literal("ui").executes(AddonCommand::memoryUi))
						.then(CommandManager.literal("tracks")
								.then(CommandManager.argument("index",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0))
										.executes(AddonCommand::memoryTracks)))
						.then(CommandManager.literal("exit").executes(AddonCommand::memoryExit))
						.then(CommandManager.literal("on").executes(ctx -> memoryToggle(ctx, true)))
						.then(CommandManager.literal("off").executes(ctx -> memoryToggle(ctx, false)))
						.then(CommandManager.literal("guimu").executes(AddonCommand::giveGuimu))
						.then(CommandManager.literal("ledger").executes(AddonCommand::memoryLedger)))
				.then(CommandManager.literal("ritual")
						.executes(AddonCommand::ritualState)
						.then(CommandManager.literal("state").executes(AddonCommand::ritualState))
						.then(CommandManager.literal("place").executes(AddonCommand::ritualPlace))
						.then(CommandManager.literal("template").executes(AddonCommand::ritualTemplate))
						.then(CommandManager.literal("skip")
								.executes(AddonCommand::ritualSkip))
						.then(CommandManager.literal("win")
								.executes(AddonCommand::ritualWin))
						.then(CommandManager.literal("reset")
								.executes(AddonCommand::ritualReset))
						.then(CommandManager.literal("rescue")
								.executes(AddonCommand::ritualRescue)))
				.then(CommandManager.literal("haunt")
						.executes(AddonCommand::haunt)
						.then(CommandManager.literal("reset").executes(AddonCommand::hauntReset))
						.then(CommandManager.literal("spawn")
								.then(CommandManager.argument("type",
												com.mojang.brigadier.arguments.StringArgumentType.word())
										.executes(AddonCommand::hauntSpawn))))
				.then(CommandManager.literal("perception").executes(AddonCommand::perception))
				.then(CommandManager.literal("cooldown")
						.executes(AddonCommand::cooldownStatus)
						.then(CommandManager.literal("reset").executes(AddonCommand::cooldownReset)))
				.then(CommandManager.literal("setlevel")
						.then(CommandManager.argument("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
								.executes(AddonCommand::setLevel)))
				.then(CommandManager.literal("blind")
						.then(CommandManager.literal("whitelist")
								.then(CommandManager.literal("add")
										.then(CommandManager.argument("player", net.minecraft.command.argument.EntityArgumentType.player())
												.executes(AddonCommand::whitelistAdd)))
								.then(CommandManager.literal("remove")
										.then(CommandManager.argument("name", com.mojang.brigadier.arguments.StringArgumentType.word())
												.executes(AddonCommand::whitelistRemove)))
								.then(CommandManager.literal("list").executes(AddonCommand::whitelistList))))
				.then(CommandManager.literal("wuwen")
						.then(CommandManager.literal("eye").executes(AddonCommand::giveWuwenEye))
						.then(CommandManager.literal("domain").executes(AddonCommand::wuwenDomain))
						.then(CommandManager.literal("level").executes(AddonCommand::wuwenLevel))
						.then(CommandManager.literal("perception").executes(AddonCommand::wuwenPerception))
						.then(CommandManager.literal("attack").executes(AddonCommand::wuwenAttack))
						.then(CommandManager.literal("setlevel")
								.then(CommandManager.argument("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWuwenLevel))))
				.then(CommandManager.literal("wunian")
						.then(CommandManager.literal("eye").executes(AddonCommand::giveWunianEye))
						.then(CommandManager.literal("level").executes(AddonCommand::wunianLevel))
						.then(CommandManager.literal("attack").executes(AddonCommand::wunianAttack))
						.then(CommandManager.literal("break").executes(AddonCommand::wunianBreak))
						.then(CommandManager.literal("silence").executes(AddonCommand::wunianSilence))
						.then(CommandManager.literal("setlevel")
								.then(CommandManager.argument("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWunianLevel))))
				.then(CommandManager.literal("wuxing")
						.then(CommandManager.literal("eye").executes(AddonCommand::giveWuxingEye))
						.then(CommandManager.literal("level").executes(AddonCommand::wuxingLevel))
						.then(CommandManager.literal("vanish").executes(AddonCommand::wuxingVanish))
						.then(CommandManager.literal("attack").executes(AddonCommand::wuxingVanish))
						.then(CommandManager.literal("banish").executes(AddonCommand::wuxingBanish))
						.then(CommandManager.literal("erase").executes(AddonCommand::wuxingErase))
						.then(CommandManager.literal("form")
								.executes(AddonCommand::wuxingFormGet)
								.then(CommandManager.argument("value",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 100))
										.executes(AddonCommand::wuxingFormSet)))
						.then(CommandManager.literal("setlevel")
								.then(CommandManager.argument("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWuxingLevel))))
				.then(CommandManager.literal("wuwo")
						.then(CommandManager.literal("eye").executes(AddonCommand::giveWuwoEye))
						.then(CommandManager.literal("level").executes(AddonCommand::wuwoLevel))
						.then(CommandManager.literal("attack").executes(AddonCommand::wuwoAttack))
						.then(CommandManager.literal("borrow").executes(AddonCommand::wuwoBorrow))
						.then(CommandManager.literal("selfless").executes(AddonCommand::wuwoSelfless))
						.then(CommandManager.literal("collapse").executes(AddonCommand::wuwoCollapse))
						.then(CommandManager.literal("restore").executes(AddonCommand::wuwoRestore))
						.then(CommandManager.literal("self")
								.executes(AddonCommand::wuwoSelfGet)
								.then(CommandManager.argument("value",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 100))
										.executes(AddonCommand::wuwoSelfSet)))
						.then(CommandManager.literal("setlevel")
								.then(CommandManager.argument("value", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::setWuwoLevel))))
				.then(CommandManager.literal("xiang")
						.executes(AddonCommand::xiangState)
						.then(CommandManager.literal("give").executes(AddonCommand::xiangGive))
						.then(CommandManager.literal("state").executes(AddonCommand::xiangState))
						.then(CommandManager.literal("end").executes(AddonCommand::xiangEnd))
						.then(CommandManager.literal("unmask").executes(AddonCommand::xiangUnmask))
						.then(CommandManager.literal("red").executes(AddonCommand::xiangRed))
						.then(CommandManager.literal("start")
								.then(CommandManager.argument("type",
												com.mojang.brigadier.arguments.StringArgumentType.word())
										.executes(AddonCommand::xiangStart)))
						.then(CommandManager.literal("process")
								.then(CommandManager.argument("type",
												com.mojang.brigadier.arguments.StringArgumentType.word())
										.executes(AddonCommand::xiangProcess)))
						.then(CommandManager.literal("setlevel")
								.then(CommandManager.argument("value",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 10))
										.executes(AddonCommand::xiangSetLevel))))
				.then(CommandManager.literal("summon")
						.then(CommandManager.argument("entity", IdentifierArgumentType.identifier())
								.executes(AddonCommand::summon)))
				.then(CommandManager.literal("bell")
						.then(CommandManager.literal("give").executes(AddonCommand::giveBell))
						.then(CommandManager.literal("loot")
								.executes(AddonCommand::bellLoot)
								.then(CommandManager.literal("reset").executes(AddonCommand::bellLootReset)))
						.then(CommandManager.literal("pity")
								.executes(AddonCommand::bellPity)
								.then(CommandManager.argument("count",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 100000))
										.executes(AddonCommand::bellPitySet)))
						.then(CommandManager.literal("state").executes(AddonCommand::bellState))
						.then(CommandManager.literal("reclaim").executes(AddonCommand::bellReclaim))
						.then(CommandManager.literal("mode")
								.then(CommandManager.argument("mode",
												com.mojang.brigadier.arguments.StringArgumentType.word())
										.executes(AddonCommand::bellMode)))
						.then(CommandManager.literal("charge")
								.then(CommandManager.argument("amount",
												com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 10))
										.executes(AddonCommand::bellCharge)))
						.then(CommandManager.literal("unbind")
								.executes(AddonCommand::bellUnbind))
						.then(CommandManager.literal("peak").executes(AddonCommand::bellPeak))
						.then(CommandManager.literal("body").executes(AddonCommand::bellBody))
						.then(CommandManager.literal("reset")
								.executes(AddonCommand::bellReset)))
				// echo enter/deny 已拆到玩家根 /eon：Brigadier 子节点无法覆盖父节点
				// 的 requires，挂在 changhe 白名单根下会把普通玩家的邀请接受/拒绝一起锁死。
				.then(CommandManager.literal("god")
						.executes(AddonCommand::godState)
						.then(CommandManager.literal("state").executes(AddonCommand::godState))
						.then(CommandManager.literal("reset").executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player == null) {
								context.getSource().sendError(Text.literal("只能玩家执行"));
								return 0;
							}
							he.god.GodRitual.reset(player);
							return 1;
						}))
						.then(CommandManager.literal("skip").executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player == null) {
								context.getSource().sendError(Text.literal("只能玩家执行"));
								return 0;
							}
							he.god.GodRitual.skip(player);
							return 1;
						}))
						.then(CommandManager.literal("unlock").executes(context -> {
							he.god.GodRitualStore.setUnstable(0L);
							context.getSource().sendFeedback(() -> Text.literal("已清掉破境失败锁"), false);
							return 1;
						}))
						.then(CommandManager.literal("retire").executes(context -> {
							he.god.GodStore.clearGod();
							ServerPlayerEntity self = context.getSource().getPlayer();
							if (self != null) {
								he.god.GodFlight.revoke(self);
							}
							he.god.GodNet.syncAll(context.getSource().getServer());
							he.god.domain.DomainNet.broadcast(context.getSource().getServer());
							context.getSource().sendFeedback(() -> Text.literal(
									"已退位：神位清空，可以重新走破境"), false);
							return 1;
						}))
						.then(CommandManager.literal("give").executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player == null) {
								context.getSource().sendError(Text.literal("只能玩家执行"));
								return 0;
							}
							ItemStack godhead = new ItemStack(he.registry.ModItems.GODHEAD);
							// 与 GodRitual 发神格同口径：绑定本次 owner，否则 GodheadItem 的归属校验形同虚设
							godhead.getOrCreateNbt().putString("eon_owner", player.getUuid().toString());
							player.getInventory().insertStack(godhead);
							context.getSource().sendFeedback(() -> Text.literal("已发放理论神格"), false);
							return 1;
						}))
						.then(CommandManager.literal("become").executes(context -> {
							ServerPlayerEntity player = context.getSource().getPlayer();
							if (player == null) {
								context.getSource().sendError(Text.literal("只能玩家执行"));
								return 0;
							}
							// 真正的「一键」：不再要求仪式先走到 SEAL / FINAL，
							// 直接从任意状态补齐成神后的全部状态（清五鬼 / 神位 / 十槽免疫 / 送离无我之境）。
							he.god.GodRitual.forceBecome(player);
							context.getSource().sendFeedback(() -> Text.literal(
									"§6已直接成为虚无神（跳过全部仪式前置）"), false);
							return 1;
						}))
						.then(CommandManager.literal("declare")
								.then(CommandManager.argument("text",
												com.mojang.brigadier.arguments.StringArgumentType.greedyString())
										.executes(context -> {
											he.god.GodStore.setDeclaration(
													com.mojang.brigadier.arguments.StringArgumentType
															.getString(context, "text"));
											context.getSource().sendFeedback(() -> Text.literal("回归宣言已改写"), false);
											return 1;
										})))
						.then(CommandManager.literal("end").executes(context -> {
							he.god.GodStore.setRemaining(0);
							he.god.GodRoute.announce(context.getSource().getServer(), "终局已触发。");
							return 1;
						}))
				));

		// 玩家根命令 /eon：只放普通玩家必须能用的子命令（意识残响邀请的进入/拒绝）。
		// 必须与 /changhe 调试根拆开：Brigadier 子节点无法覆盖父节点的 requires，
		// echo 若留在 changhe 树下会被 DebugAccess 白名单一起锁死。
		// 执行体复用本类 echoEnter/echoDeny（内部仍校验玩家实体，BellEcho 内另有归属校验）。
		dispatcher.register(CommandManager.literal("eon")
				.requires(src -> true)
				.then(CommandManager.literal("echo")
						.then(CommandManager.literal("enter")
								.then(CommandManager.argument("id", UuidArgumentType.uuid())
										.executes(AddonCommand::echoEnter)))
						.then(CommandManager.literal("deny")
								.then(CommandManager.argument("id", UuidArgumentType.uuid())
										.executes(AddonCommand::echoDeny))))
				// 神白名单游戏内入口：仅当代神可改（GodStore.isGod）。
				// 玩家按在线名解析（与 GodNet.eraseByName 同口径，离线玩家请先上线）；
				// 鬼类型参数取实体 registry path（与 DomainSuppression.isGodsGhost 的 getPath 口径一致）。
				.then(CommandManager.literal("whitelist")
						.then(CommandManager.literal("player")
								.then(CommandManager.literal("add")
										.then(CommandManager.argument("player", com.mojang.brigadier.arguments.StringArgumentType.word())
												.executes(AddonCommand::whitelistPlayerAdd)))
								.then(CommandManager.literal("remove")
										.then(CommandManager.argument("player", com.mojang.brigadier.arguments.StringArgumentType.word())
												.executes(AddonCommand::whitelistPlayerRemove))))
						.then(CommandManager.literal("ghost")
								.then(CommandManager.literal("add")
										.then(CommandManager.argument("type", IdentifierArgumentType.identifier())
												.executes(AddonCommand::whitelistGhostAdd)))
								.then(CommandManager.literal("remove")
										.then(CommandManager.argument("type", IdentifierArgumentType.identifier())
												.executes(AddonCommand::whitelistGhostRemove))))));
	}

	private static int godState(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		String text = player == null ? "console"
				: he.god.GodRitual.describe(player);
		ctx.getSource().sendFeedback(() -> Text.literal("§d" + text), false);
		return 1;
	}

	private static int apiStatus(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		String status = "GhostAPI=" + (ExistenceOrNothingness.ghost() != null)
				+ " TameableItemAPI=" + (ExistenceOrNothingness.tameable() != null)
				+ " ConfigAPI=" + (ExistenceOrNothingness.config() != null)
				+ " GhostRendererAPI=" + (ExistenceOrNothingness.renderer() != null);
		source.sendFeedback(() -> Text.literal("§b" + status), false);
		return 1;
	}

	private static int giveEye(CommandContext<ServerCommandSource> ctx) {
		return giveGhostItem(ctx, new ItemStack(ModItems.WUSHI_GHOST), "无视鬼");
	}

	private static int giveWuwenEye(CommandContext<ServerCommandSource> ctx) {
		return giveGhostItem(ctx, new ItemStack(ModItems.WUWEN_GHOST), "无闻鬼");
	}

	private static int giveWunianEye(CommandContext<ServerCommandSource> ctx) {
		return giveGhostItem(ctx, new ItemStack(ModItems.WUNIAN_GHOST), "无念鬼");
	}

	private static int giveGhostItem(CommandContext<ServerCommandSource> ctx,
									 ItemStack stack, String name) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		if (!player.getInventory().insertStack(stack)) {
			player.dropItem(stack, false);
		}
		ctx.getSource().sendFeedback(() -> Text.literal("§a已获得" + name + "驾驭物"), false);
		return 1;
	}

	private static int slots(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		if (player == null) {
			return 0;
		}
		Map<Integer, String> slots = SmfsApiBridge.describeSlots(player);
		if (slots.isEmpty()) {
			source.sendFeedback(() -> Text.literal("§7当前没有驾驭任何厉鬼"), false);
			return 1;
		}
		slots.values().forEach(line ->
				source.sendFeedback(() -> Text.literal("§e" + line), false));
		return slots.size();
	}

	private static int level(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		if (player == null) {
			return 0;
		}
		int lv = WushiSkillController.ghostLevel(player);
		float revival = WushiSkillController.revivalRatio(player);
		boolean domain = he.skill.WushiDomain.isActive(player);
		source.sendFeedback(() -> Text.literal(String.format(
				"§b无视鬼 等级=%d 复苏=%.0f%% 鬼域=%s | 透视(被动4级)=%s 失明(V)=%s 感受(G)=%s 十级(N)=%s",
				lv, revival * 100,
				domain ? "已张开" : "未张开",
				lv >= WushiSkillController.LV_REVEAL ? "生效" : "未解锁",
				lv >= WushiSkillController.LV_BLIND ? "可用" : "未解锁",
				lv >= WushiSkillController.LV_PERCEPTION ? "可用" : "未解锁",
				lv >= WushiSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		int wlv = WuwenSkillController.ghostLevel(player);
		float wrevival = WuwenSkillController.revivalRatio(player);
		source.sendFeedback(() -> Text.literal(String.format(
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
		source.sendFeedback(() -> Text.literal(String.format(
				"§b无念鬼 等级=%d 复苏=%s 操作失灵=%d%%（失控 %d/%d，双鬼压制 -%d%%） 鬼域=无 | 断念(V)=%s 沉寂(G)=%s 十级(N)=%s",
				nlv, nrevival, he.skill.WunianSkillController.controlLossPercent(player),
				he.skill.WunianRunaway.level(player), he.skill.WunianRunaway.MAX,
				he.skill.WunianSkillController.suppression(player),
				nlv >= he.skill.WunianSkillController.LV_BREAK ? "可用" : "未解锁",
				nlv >= he.skill.WunianSkillController.LV_SILENCE ? "可用" : "未解锁",
				nlv >= he.skill.WunianSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		int sensory = he.skill.WunianSkillController.sensorySuppression(player);
		if (sensory > 0) {
			source.sendFeedback(() -> Text.literal(
					"§8无念鬼压制：无闻 / 无视的视听副作用 -" + sensory + " 级"), false);
		}
		source.sendFeedback(() -> Text.literal("§8鬼域附属：" + (
				he.compat.GuiyuDomainCompat.available()
						? "第 " + he.compat.GuiyuDomainCompat.playerLevel(player)
						+ " 层（无闻/无视 2，双鬼 4）"
						: "未安装 / API 不可用")), false);
		return 1;
	}

	/** 直接张开 / 收起鬼域（K 键走的是同一条服务端逻辑）。 */
	private static int domain(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		if (he.god.GodStore.isGod(player.getUuid())) {
			ctx.getSource().sendError(Text.literal("神域期间不能用附属鬼域（K 开关的是神域本体）"));
			return 0;
		}
		int lv = WushiSkillController.ghostLevel(player);
		if (lv <= 0) {
			ctx.getSource().sendError(Text.literal("你尚未驾驭无视鬼"));
			return 0;
		}
		int domainLevel = Math.max(he.compat.GuiyuDomainCompat.LEVEL_SINGLE,
				he.compat.GuiyuDomainCompat.addonLevel(player));
		if (he.skill.WushiDomain.isActive(player)) {
			he.skill.WushiDomain.close(player);
			ctx.getSource().sendFeedback(() -> Text.literal("§7无视：鬼域已收起"), false);
		} else {
			he.skill.WushiDomain.open(player);
			ctx.getSource().sendFeedback(() -> Text.literal("§0无视：鬼域已张开（第 " + domainLevel + " 层）"), false);
		}
		return 1;
	}

	/** 调试用：绕过键位直接触发一次「感受」（等价按 G，仍检查等级 / 鬼域 / 冷却）。 */
	private static int perception(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WushiSkillController.triggerPerception(player);
		return 1;
	}

	// ------------------------------------------------------------------
	// 无闻鬼调试命令
	// ------------------------------------------------------------------

	private static int wuwenDomain(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		if (he.god.GodStore.isGod(player.getUuid())) {
			ctx.getSource().sendError(Text.literal("神域期间不能用附属鬼域（K 开关的是神域本体）"));
			return 0;
		}
		int lv = WuwenSkillController.ghostLevel(player);
		if (lv <= 0) {
			ctx.getSource().sendError(Text.literal("你尚未驾驭无闻鬼"));
			return 0;
		}
		int domainLevel = Math.max(he.compat.GuiyuDomainCompat.LEVEL_SINGLE,
				he.compat.GuiyuDomainCompat.addonLevel(player));
		if (he.skill.WuwenDomain.isActive(player)) {
			he.skill.WuwenDomain.close(player);
			ctx.getSource().sendFeedback(() -> Text.literal("§7无闻：鬼域已收起"), false);
		} else {
			he.skill.WuwenDomain.open(player);
			ctx.getSource().sendFeedback(() -> Text.literal("§0无闻：鬼域已张开（第 " + domainLevel + " 层）"), false);
		}
		return 1;
	}

	private static int wuwenLevel(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int lv = WuwenSkillController.ghostLevel(player);
		float revival = WuwenSkillController.revivalRatio(player);
		boolean domain = he.skill.WuwenDomain.isActive(player);
		boolean flight = he.skill.WuwenFlight.hasFlight(player);
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§b无闻鬼 等级=%d 复苏=%.0f%% 鬼域=%s | 透视(被动4级)=%s 感受(G)=%s 十级(N)=%s 双鬼飞行=%s",
				lv, revival * 100,
				domain ? "已张开" : "未张开",
				lv >= WuwenSkillController.LV_REVEAL ? "生效" : "未解锁",
				lv >= WuwenSkillController.LV_PERCEPTION ? "可用" : "未解锁",
				lv >= WuwenSkillController.LV_TENTH ? "已觉醒" : "未解锁",
				flight ? "已启用" : "未启用")), false);
		int sensory = he.skill.WunianSkillController.sensorySuppression(player);
		if (sensory > 0) {
			ctx.getSource().sendFeedback(() -> Text.literal(
					"§8无念鬼压制：无闻 / 无视的视听副作用 -" + sensory + " 级"), false);
		}
		return 1;
	}

	private static int wuwenPerception(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WuwenSkillController.triggerPerception(player);
		return 1;
	}

	private static int wuwenAttack(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WuwenSkillController.triggerAttack(player);
		return 1;
	}

	// ------------------------------------------------------------------
	// 无念鬼调试命令
	// ------------------------------------------------------------------

	private static int wunianLevel(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int lv = WunianSkillController.ghostLevel(player);
		int[] progress = he.skill.WunianRevival.progress(player);
		String revival = progress == null ? "无" : progress[0] + "/" + progress[1];
		int control = WunianSkillController.controlLossPercent(player);
		int runaway = he.skill.WunianRunaway.level(player);
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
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
			ctx.getSource().sendFeedback(() -> Text.literal(
					"§8无形鬼压制：失控增长 -" + wuxingSupp + "%（每次 +" + gain
							+ "）、恢复 +" + wuxingSupp + "%（每秒 -" + decay + "）"), false);
		}
		return 1;
	}

	private static int wunianAttack(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WunianSkillController.triggerAttack(player);
		return 1;
	}

	private static int wunianBreak(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WunianSkillController.triggerBreak(player);
		return 1;
	}

	private static int wunianSilence(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WunianSkillController.triggerSilence(player);
		return 1;
	}

	/** 调试用：设置无念鬼的复苏等级（1~10）。 */
	private static int setWunianLevel(CommandContext<ServerCommandSource> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUNIAN_GHOST, "无念鬼");
	}

	// ------------------------------------------------------------------
	// 无形鬼调试命令
	// ------------------------------------------------------------------

	private static int giveWuxingEye(CommandContext<ServerCommandSource> ctx) {
		return giveGhostItem(ctx, new ItemStack(ModItems.WUXING_GHOST), "无形鬼");
	}

	private static int wuxingLevel(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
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
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§b无形鬼 等级=%d 复苏=%s 鬼域=无 | 身形消失=%d%%（生命上限 %.1f / 物攻 -%d%% / 灵异面板 %.1f） 放逐(V)=%s 抹除(G)=%s 十级(N)=%s",
				lv, revival, fade, player.getMaxHealth(), atkCut,
				he.skill.WuxingForm.currentPanel(player),
				lv >= WuxingSkillController.LV_BANISH ? "可用" : "未解锁",
				lv >= WuxingSkillController.LV_ERASE ? "可用" : "未解锁",
				lv >= WuxingSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		int strength = he.skill.WuxingErasure.myStrength(player);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§8我的灵异强度 " + strength + "（抹除次数 = ceil(对方灵异强度 / 我的)）；被沉寂后技能仍可用"), false);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§7复苏压制：" + he.skill.WuxingRevivalSuppression.describe(player)), false);
		return 1;
	}

	private static int wuxingVanish(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WuxingSkillController.triggerVanish(player);
		return 1;
	}

	private static int wuxingBanish(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WuxingSkillController.triggerBanish(player);
		return 1;
	}

	private static int wuxingErase(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		WuxingSkillController.triggerErase(player);
		return 1;
	}

	/** 查看当前身形消失度。 */
	private static int wuxingFormGet(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§b无形鬼：" + he.skill.WuxingForm.describe(player)), false);
		return 1;
	}

	/** 调试用：直接设置身形消失度（0~100）。 */
	private static int wuxingFormSet(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int value = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "value");
		he.skill.WuxingForm.set(player, value);
		he.skill.WuxingForm.applyModifiers(player, value);
		he.skill.WuxingForm.applyPanel(player, value);
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§a无形鬼：身形消失度已设为 %d%%（生命上限 %.1f / 灵异面板 %.1f / 基准 %.1f）",
				value, player.getMaxHealth(),
				he.skill.WuxingForm.currentPanel(player),
				he.skill.WuxingForm.basePanel(player))), false);
		return 1;
	}

	/** 调试用：设置无形鬼的复苏等级（1~10）。 */
	private static int setWuxingLevel(CommandContext<ServerCommandSource> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUXING_GHOST, "无形鬼");
	}

	// ------------------------------------------------------------------
	// 技能冷却调试
	// ------------------------------------------------------------------

	private static int cooldownStatus(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int active = he.skill.SkillCooldowns.countActive(player);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§b鬼域技能冷却：§f" + active + " 条在走 §7（/changhe cooldown reset 全部归零）"), false);
		return 1;
	}

	private static int cooldownReset(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int cleared = he.skill.SkillCooldowns.resetAll(player);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§a已清空所有鬼域技能冷却（" + cleared + " 条），本模组的 V / G / J 也一起清零"), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 无我鬼调试命令
	// ------------------------------------------------------------------
	private static int giveWuwoEye(CommandContext<ServerCommandSource> ctx) {
		return giveGhostItem(ctx, new ItemStack(ModItems.WUWO_GHOST), "无我鬼");
	}

	private static int wuwoLevel(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int lv = he.skill.WuwoSkillController.ghostLevel(player);
		int[] progress = he.skill.WuwoRevival.progress(player);
		String revival = progress == null ? "无" : progress[0] + "/" + progress[1];
		int self = he.skill.WuwoSelf.get(player);
		boolean anomaly = he.ritual.AnomalyEffects.isAnomaly(player);
		int burst = he.skill.WuwoSelfless.remaining(player);
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§b无我鬼 等级=%d 复苏=%s 自我值=%d/100 鬼域=无 | 失我(V)=%s 丢失自我(G)=%s 十级(N)=%s",
				lv, revival, self,
				lv >= he.skill.WuwoSkillController.LV_BORROW ? "可用" : "未解锁",
				lv >= he.skill.WuwoSkillController.LV_SELFLESS ? "可用" : "未解锁",
				lv >= he.skill.WuwoSkillController.LV_TENTH ? "已觉醒" : "未解锁")), false);
		if (anomaly) {
			double perSecond = he.skill.WuwoSelf.ANOMALY_PER_DAY / 1200.0
					* (1.0 + 0.5 * Math.max(0, lv));
			double hours = perSecond <= 0 ? 0 : self / perSecond / 3600.0;
			ctx.getSource().sendFeedback(() -> Text.literal(String.format(
					"§8异类隐性自我丢失：约 %.2f 小时归零（在线时间；无我鬼 %d 级加速 %.1f 倍）",
					hours, lv, 1.0 + 0.5 * Math.max(0, lv))), false);
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§7丢失自我=" + he.skill.WuwoCollapse.remainingSeconds(player) + " 秒"
						+ " 爆发剩余=" + burst + " tick"
						+ " 死档标记=" + he.skill.WuwoCollapse.isDead(player)), false);
		return 1;
	}

	private static int wuwoAttack(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSkillController.triggerErase(player);
		return 1;
	}

	private static int wuwoBorrow(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSkillController.triggerBorrow(player);
		return 1;
	}

	private static int wuwoSelfless(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSkillController.triggerSelfless(player);
		return 1;
	}

	private static int wuwoCollapse(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoSelf.drain(player, 100);
		return 1;
	}

	private static int wuwoRestore(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		he.skill.WuwoCollapse.restore(player);
		return 1;
	}

	private static int wuwoSelfGet(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§b无我鬼：自我值 " + he.skill.WuwoSelf.get(player) + " / 100"), false);
		return 1;
	}

	private static int wuwoSelfSet(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int value = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "value");
		he.skill.WuwoSelf.set(player, value);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§a无我鬼：自我值已设为 " + value + " / 100"), false);
		return 1;
	}

	private static int setWuwoLevel(CommandContext<ServerCommandSource> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUWO_GHOST, "无我鬼");
	}

	// ------------------------------------------------------------------
	// 鬼相 / 化相
	// ------------------------------------------------------------------

	private static int xiangGive(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		player.giveItemStack(new ItemStack(ModItems.GUIXIANG_GHOST));
		ctx.getSource().sendFeedback(() -> Text.literal("已给予鬼相驾驭物"), false);
		return 1;
	}

	private static int xiangState(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int level = he.skill.GuiXiangState.guiXiangLevel(player);
		String type = he.skill.GuiXiangState.activeType(player);
		int remaining = he.skill.GuiXiangState.remainingTicks(player);
		int red = he.skill.GuiXiangDomain.redLevel(player);
		String combatHint = he.skill.GuiXiangCombat.hint(player);
		final String hint = combatHint.isEmpty()
				? he.skill.GuiXiangProcess.hint(player) : combatHint;
		String line = "鬼相 Lv." + level
				+ " / 相=" + (type == null ? "无" : he.skill.GuiXiangState.displayName(type))
				+ " / 解除=" + ((remaining + 19) / 20) + "s"
				+ " / 无面=" + he.skill.GuiXiangState.isUnmasked(player)
				+ " / 红域=" + red
				+ " / 复苏=" + he.skill.GuiXiangState.revival(player)
				+ " / 见过=" + he.skill.GuiXiangProcess.seenCount(player) + "只";
		ctx.getSource().sendFeedback(() -> Text.literal(line), false);
		if (!hint.isEmpty()) {
			ctx.getSource().sendFeedback(() -> Text.literal(hint), false);
		}
		return 1;
	}

	private static int xiangEnd(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		he.skill.GuiXiangState.end(player, false);
		return 1;
	}

	private static int xiangUnmask(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		boolean next = !he.skill.GuiXiangState.isUnmasked(player);
		if (!he.skill.GuiXiangState.setUnmasked(player, next)) {
			ctx.getSource().sendError(Text.literal("当前没有化相"));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal("无面=" + next), false);
		return 1;
	}

	private static int xiangRed(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		if (he.skill.GuiXiangDomain.isRedActive(player)) {
			he.skill.GuiXiangDomain.closeRed(player);
		} else {
			he.skill.GuiXiangDomain.openRed(player);
		}
		return 1;
	}

	private static int xiangStart(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		String type = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "type");
		return he.skill.GuiXiangState.begin(player, type) ? 1 : 0;
	}

	private static int xiangProcess(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		String type = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "type");
		net.minecraft.entity.Entity target = findXiangTarget(player, type);
		if (target == null) {
			ctx.getSource().sendError(Text.literal("32 格内没有 " + type));
			return 0;
		}
		he.skill.GuiXiangProcess.start(player, target);
		ctx.getSource().sendFeedback(() -> Text.literal("已开始看相：" + type), false);
		return 1;
	}

	private static int xiangSetLevel(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			return 0;
		}
		int value = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "value");
		int slot = he.skill.GuiXiangState.guiXiangSlot(player);
		var api = ExistenceOrNothingness.tameable();
		if (slot < 0 || api == null) {
			ctx.getSource().sendError(Text.literal("没有驾驭鬼相"));
			return 0;
		}
		api.setGhostSlotLevel(player, slot, value);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"鬼相等级 = " + value + "（已化相则需解除后重新化相才生效）"), false);
		return 1;
	}

	private static net.minecraft.entity.Entity findXiangTarget(ServerPlayerEntity player, String type) {
		net.minecraft.entity.Entity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (net.minecraft.entity.Entity entity : player.getWorld().getOtherEntities(
				player, player.getBoundingBox().expand(32))) {
			if (!type.equals(he.skill.GuiXiangState.ghostTypeOf(entity))) {
				continue;
			}
			double distance = entity.squaredDistanceTo(player);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = entity;
			}
		}
		return best;
	}

	/** 调试用：直接设置无视鬼的复苏等级（1~10），跳过养成直接测技能。 */
	private static int setLevel(CommandContext<ServerCommandSource> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUSHI_GHOST, "无视鬼");
	}

	/** 调试用：设置无闻鬼的复苏等级（1~10）。 */
	private static int setWuwenLevel(CommandContext<ServerCommandSource> ctx) {
		return setGhostLevel(ctx, ExistenceOrNothingness.WUWEN_GHOST, "无闻鬼");
	}

	private static int setGhostLevel(CommandContext<ServerCommandSource> ctx,
									 String type, String displayName) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		if (player == null) {
			return 0;
		}
		int value = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "value");
		var api = ExistenceOrNothingness.tameable();
		if (api == null) {
			source.sendError(Text.literal("TameableItemAPI 未就绪"));
			return 0;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				if (type.equals(api.getGhostTypeInSlot(player, i))) {
					api.setGhostSlotLevel(player, i, value);
					source.sendFeedback(() -> Text.literal(
							"§a" + displayName + "等级已设为 " + value), false);
					return 1;
				}
			} catch (Throwable ignored) {
				// 跳过未解锁槽位
			}
		}
		source.sendError(Text.literal("没有找到已驾驭的" + displayName));
		return 0;
	}

	// ------------------------------------------------------------------
	// 失明白名单
	// ------------------------------------------------------------------

	private static int whitelistAdd(CommandContext<ServerCommandSource> ctx)
			throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		ServerPlayerEntity target = net.minecraft.command.argument.EntityArgumentType.getPlayer(ctx, "player");
		boolean added = he.skill.BlindWhitelist.add(target);
		String name = target.getName().getString();
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§a已把 " + name + (added ? " 加入" : " 更新到") + " 失明白名单"), false);
		return 1;
	}

	private static int whitelistRemove(CommandContext<ServerCommandSource> ctx) {
		String key = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "name");
		String removed = he.skill.BlindWhitelist.remove(key);
		if (removed == null) {
			ctx.getSource().sendError(Text.literal("白名单里没有 " + key));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal("§7已把 " + removed + " 移出失明白名单"), false);
		return 1;
	}

	private static int whitelistList(CommandContext<ServerCommandSource> ctx) {
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§b失明白名单：" + he.skill.BlindWhitelist.describe()), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 神域白名单命令（/eon whitelist player|ghost add|remove，仅当代神）
	// ------------------------------------------------------------------

	/** 执行者必须是当代神（{@link he.god.GodStore#isGod}：stage=GOD 且 UUID 匹配）；否则发 lang 拒绝。 */
	private static boolean requireGodForWhitelist(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player != null && he.god.GodStore.isGod(player.getUuid())) {
			return true;
		}
		ctx.getSource().sendError(
				Text.translatable("msg.existence_or_nothingness.god.whitelist.not_god"));
		return false;
	}

	private static int whitelistPlayerAdd(CommandContext<ServerCommandSource> ctx) {
		if (!requireGodForWhitelist(ctx)) {
			return 0;
		}
		String name = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "player");
		ServerPlayerEntity target = ctx.getSource().getServer().getPlayerManager().getPlayer(name);
		if (target == null) {
			ctx.getSource().sendError(
					Text.translatable("msg.existence_or_nothingness.god.no_player"));
			return 0;
		}
		// addPlayerWhitelist 幂等（返回值仅表示是否真的新增）；反馈统一走 result 键。
		he.god.GodStore.addPlayerWhitelist(target.getUuid());
		whitelistResult(ctx, target.getName().getString());
		return 1;
	}

	private static int whitelistPlayerRemove(CommandContext<ServerCommandSource> ctx) {
		if (!requireGodForWhitelist(ctx)) {
			return 0;
		}
		String name = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "player");
		ServerPlayerEntity target = ctx.getSource().getServer().getPlayerManager().getPlayer(name);
		if (target == null) {
			ctx.getSource().sendError(
					Text.translatable("msg.existence_or_nothingness.god.no_player"));
			return 0;
		}
		he.god.GodStore.removePlayerWhitelist(target.getUuid());
		whitelistResult(ctx, target.getName().getString());
		return 1;
	}

	private static int whitelistGhostAdd(CommandContext<ServerCommandSource> ctx) {
		if (!requireGodForWhitelist(ctx)) {
			return 0;
		}
		// 与 DomainSuppression.isGodsGhost 一致：只存实体 registry path（去掉命名空间）。
		String type = IdentifierArgumentType.getIdentifier(ctx, "type").getPath();
		he.god.GodStore.addGhostWhitelist(type);
		whitelistResult(ctx, type);
		return 1;
	}

	private static int whitelistGhostRemove(CommandContext<ServerCommandSource> ctx) {
		if (!requireGodForWhitelist(ctx)) {
			return 0;
		}
		String type = IdentifierArgumentType.getIdentifier(ctx, "type").getPath();
		he.god.GodStore.removeGhostWhitelist(type);
		whitelistResult(ctx, type);
		return 1;
	}

	/** 四类操作共用的成功反馈（translatable，单一 result 键，参数为玩家名或鬼类型 path）。 */
	private static void whitelistResult(CommandContext<ServerCommandSource> ctx, String target) {
		ctx.getSource().sendFeedback(() -> Text.translatable(
				"msg.existence_or_nothingness.god.whitelist.result", target), false);
	}

	private static int summon(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		if (ExistenceOrNothingness.ghost() == null) {
			source.sendError(Text.literal("GhostAPI 未就绪"));
			return 0;
		}
		Identifier id = IdentifierArgumentType.getIdentifier(ctx, "entity");
		EntityType<?> raw = Registries.ENTITY_TYPE.get(id);
		if (raw == null) {
			source.sendError(Text.literal("未知实体: " + id));
			return 0;
		}
		EntityType<? extends GhostEntity> type = SmfsApiBridge.asGhostType(raw);
		if (type == null) {
			source.sendError(Text.literal("不是有效的厉鬼实体: " + id));
			return 0;
		}
		Vec3d pos = source.getPosition();
		// 无念鬼的设定是「鬼域：无」，本体 spawnGhost 会强行把鬼域打开，这里按类型改回关
		boolean domain = type != he.registry.ModEntities.WUNIAN_GHOST;
		int domainLevel = domain ? 2 : 0;
		double domainRadius = domain ? 32.0 : 0.0;
		char terror = domain ? 'C' : 'B';
		GhostEntity ghost = ExistenceOrNothingness.ghost()
				.spawnGhost(type, source.getWorld(), pos.x, pos.y, pos.z,
						domain, domainLevel, domainRadius, terror);
		if (ghost == null) {
			source.sendError(Text.literal("生成失败: " + id));
			return 0;
		}
		source.sendFeedback(() -> Text.literal("§c已生成: " + id), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 「？？？」铃
	// ------------------------------------------------------------------

	private static int giveBell(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		if (player == null) {
			source.sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		if (SoulBellState.exists() && !SoulBellState.isOwner(player)) {
			source.sendError(Text.literal("这把铃已认主：" + SoulBellState.ownerName()));
			return 0;
		}
		if (SoulBellState.exists() && BellActions.hasBell(player)) {
			source.sendFeedback(() -> Text.literal("§7你身上已经有这把铃了"), false);
			return 0;
		}
		if (SoulBellState.hasPending()) {
			source.sendFeedback(() -> Text.literal("§7铃正在归还途中，稍等。"), false);
			return 0;
		}
		if (!SoulBellState.exists()) {
			SoulBellState.bind(player);
		}
		boolean given = BellActions.giveTo(player);
		source.sendFeedback(() -> Text.literal(given
				? "§5铃已交到你手里。"
				: "§7背包满了，铃在暂存区。"), false);
		return 1;
	}

	private static int bellState(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		source.sendFeedback(() -> Text.literal(String.format(
				"§5铃：owner=%s exists=%s pending=%s",
				SoulBellState.ownerName(),
				SoulBellState.exists(),
				SoulBellState.hasPending())), false);
		if (player == null) {
			return 1;
		}
		ItemStack stack = BellActions.findBell(player);
		if (stack.isEmpty()) {
			source.sendFeedback(() -> Text.literal("§7你身上没有铃"), false);
			return 1;
		}
		source.sendFeedback(() -> Text.literal(String.format(
				"§7铃魂=%d/%s 念头=%s",
				BellEnergy.get(stack), BellEnergy.displayMax(stack),
				BellMode.get(stack).id())), false);
		source.sendFeedback(() -> Text.literal(String.format(
				"§7当前灵异强度（面板）=%.0f / 上限=%.0f",
				BellEnergy.currentSpirit(player),
				PlayerEvents.getMaxSpirit(player))), false);
		source.sendFeedback(() -> Text.literal(String.format(
				"§7召唤：%d/%d",
				BellSummon.count(player.getServer(), player.getUuid()),
				BellSummon.cap(player))), false);
		source.sendFeedback(() -> Text.literal(String.format(
				"§7巅峰=%s 身体=%s 虚弱=%s 10%%=%s 旁观救援用过=%s",
				SoulBellState.peakData(player.getUuid()) != null,
				SoulBellState.bodyActive(player.getUuid()) != null,
				SoulBellState.weak(player.getUuid()) != null,
				SoulBellState.tenPercent(player.getUuid()),
				SoulBellState.spectatorUsed(player.getUuid()))), false);
		String peak = SoulBellState.peakData(player.getUuid());
		if (peak != null) {
			List<String> effects = BellSnapshot.effectNames(peak);
			source.sendFeedback(() -> Text.literal(
					"§7巅峰效果(" + effects.size() + "): §f"
							+ String.join("§7, §f", effects)), false);
		}
		List<String> current = BellSnapshot.currentEffectNames(player);
		source.sendFeedback(() -> Text.literal(
				"§7当前效果(" + current.size() + "): §f"
						+ String.join("§7, §f", current)), false);
		// 本体 26.10.24 的 getCurrentSpirit 读实体属性，而玩家没有注册该属性，恒为 0。
		// 留一行调试值，方便下次对照：面板值 / 旧属性值 不一致就说明走的是 NBT。
		source.sendFeedback(() -> Text.literal(String.format(
				"§8[调试] 旧属性 currentSpirit=%.0f",
				PlayerEvents.getCurrentSpirit(player))), false);
		return 1;
	}

	private static int bellReclaim(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		if (player == null) {
			source.sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		if (!SoulBellState.exists() || !SoulBellState.isOwner(player)) {
			source.sendError(Text.literal("这把铃不认你"));
			return 0;
		}
		if (BellActions.hasBell(player)) {
			source.sendFeedback(() -> Text.literal("§7你身上已经有这把铃了"), false);
			return 0;
		}
		if (SoulBellState.hasPending()) {
			source.sendFeedback(() -> Text.literal("§7铃正在归还途中，稍等。"), false);
			return 0;
		}
		boolean given = BellActions.giveTo(player);
		source.sendFeedback(() -> Text.literal(given
				? "§5铃回到了你手里。"
				: "§7背包满了，铃在暂存区。"), false);
		return 1;
	}

	private static int bellMode(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		if (player == null) {
			return 0;
		}
		String id = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "mode");
		BellMode mode = BellMode.byId(id);
		if (mode == null) {
			source.sendError(Text.literal("未知念头：" + id + "（vision / hearing / body）"));
			return 0;
		}
		ItemStack stack = BellActions.findBell(player);
		if (stack.isEmpty()) {
			source.sendError(Text.literal("你身上没有铃"));
			return 0;
		}
		BellMode.set(stack, mode);
		source.sendFeedback(() -> Text.literal("§7念头已设为：" + mode.id()), false);
		return 1;
	}

	/** 调试用：直接加铃魂，不消耗灵异强度。 */
	private static int bellCharge(CommandContext<ServerCommandSource> ctx) {
		ServerCommandSource source = ctx.getSource();
		ServerPlayerEntity player = source.getPlayer();
		if (player == null) {
			return 0;
		}
		int amount = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "amount");
		ItemStack stack = BellActions.findBell(player);
		if (stack.isEmpty()) {
			source.sendError(Text.literal("你身上没有铃"));
			return 0;
		}
		BellEnergy.set(stack, BellEnergy.get(stack) + amount);
		source.sendFeedback(() -> Text.literal(String.format(
				"§d铃魂=%d/%s（调试：不消耗灵异强度）",
				BellEnergy.get(stack), BellEnergy.displayMax(stack))), false);
		return 1;
	}

	private static int bellUnbind(CommandContext<ServerCommandSource> ctx) {
		SoulBellState.unbind();
		ctx.getSource().sendFeedback(() -> Text.literal("§7铃已解除绑定"), false);
		return 1;
	}

	private static int bellPeak(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		return BellBody.recordPeak(player) ? 1 : 0;
	}

	private static int bellBody(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ItemStack stack = BellActions.findBell(player);
		if (stack.isEmpty()) {
			ctx.getSource().sendError(Text.literal("你身上没有铃"));
			return 0;
		}
		return BellBody.trigger(player, stack) ? 1 : 0;
	}

	private static int bellReset(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		BellBody.reset(player);
		ctx.getSource().sendFeedback(() -> Text.literal("§7铃的身体/巅峰/虚弱/10% 状态已清空"), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 野生侵蚀 / 地点刷新 / 四鬼提示 / 铃的掉落
	// ------------------------------------------------------------------

	private static int aura(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§d野生侵蚀：" + WildSenseAura.describe(player)), false);
		return 1;
	}

	private static int omen(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		if (!FourGhostOmen.hasAllFour(player)) {
			ctx.getSource().sendError(Text.literal("四只鬼还没凑齐（无视 / 无闻 / 无念 / 无形）"));
			return 0;
		}
		FourGhostOmen.replay(player);
		ctx.getSource().sendFeedback(() -> Text.literal("§d三条提示已重新排队"), false);
		return 1;
	}

	private static int omenReset(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		FourGhostOmen.reset(player);
		ctx.getSource().sendFeedback(() -> Text.literal("§7四鬼提示状态已清空"), false);
		return 1;
	}

	private static int omenForce(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		FourGhostOmen.replay(player);
		ctx.getSource().sendFeedback(() -> Text.literal("§d三条提示已强制播放"), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 异类仪式
	// ------------------------------------------------------------------

	private static int ritualState(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§5异类仪式：" + he.ritual.AnomalyRitual.describe(player)), false);
		return 1;
	}

	/** 诊断：模板管理器里到底有没有我们的结构，尺寸是多少。 */
	private static int ritualTemplate(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		Identifier id = new Identifier(ExistenceOrNothingness.MOD_ID, "ritual_hall");
		try {
			var manager = player.getServer().getStructureTemplateManager();
			var opt = manager.getTemplate(id);
			if (opt.isEmpty()) {
				ctx.getSource().sendError(Text.literal(
						"§c模板不在：找不到 " + id
								+ "（应为 data/existence_or_nothingness/structures/ritual_hall.nbt）"));
				return 0;
			}
			var template = opt.get();
			var size = template.getSize();
			ctx.getSource().sendFeedback(() -> Text.literal(String.format(
					"§a模板已加载：%s 尺寸 %dx%dx%d",
					id, size.getX(), size.getY(), size.getZ())), false);
			return 1;
		} catch (Throwable t) {
			ctx.getSource().sendError(Text.literal("§c读取模板异常：" + t));
			return 0;
		}
	}

	/** 诊断：把结构直接贴到脚下，验证模板本身能不能放。 */
	private static int ritualPlace(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		Identifier id = new Identifier(ExistenceOrNothingness.MOD_ID, "ritual_hall");
		try {
			var manager = player.getServer().getStructureTemplateManager();
			var opt = manager.getTemplate(id);
			if (opt.isEmpty()) {
				ctx.getSource().sendError(Text.literal("§c模板不在：" + id));
				return 0;
			}
			var template = opt.get();
			var data = new net.minecraft.structure.StructurePlacementData()
					.setIgnoreEntities(true);
			// 必须给 bounding box，否则 place 内部按空盒子过滤，
			// getInfos 返回空列表，于是一律返回 false。原版 /place 就是靠这条。
			var size = template.getSize();
			data.setBoundingBox(net.minecraft.util.math.BlockBox.infinite());
			boolean placed = template.place(player.getServerWorld(), player.getBlockPos(),
					net.minecraft.util.math.BlockPos.ORIGIN, data,
					player.getRandom(), net.minecraft.block.Block.NOTIFY_ALL);
			ctx.getSource().sendFeedback(() -> Text.literal(placed
					? "§a已把四相堂贴在你脚下（起点 " + player.getBlockPos().toShortString() + "）"
					: "§c放置返回 false"), false);
			return placed ? 1 : 0;
		} catch (Throwable t) {
			ctx.getSource().sendError(Text.literal("§c放置异常：" + t));
			return 0;
		}
	}

	/** 调试：跳过 180 秒，直接进 5 秒逆转窗口。 */
	private static int ritualSkip(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		boolean ok = he.ritual.AnomalyRitual.skipToWindow(player);
		ctx.getSource().sendFeedback(() -> Text.literal(ok
				? "§7已跳到逆转窗口，5 秒内右键铃"
				: "§c现在没有正在进行的 180 秒阶段"), false);
		return ok ? 1 : 0;
	}

	/** 调试：跳过掷骰，直接看成功演出。 */
	private static int ritualWin(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		boolean ok = he.ritual.AnomalyRitual.forceCinematic(player);
		ctx.getSource().sendFeedback(() -> Text.literal(ok
				? "§d已强制进入成功演出"
				: "§c现在没有正在进行的仪式"), false);
		return ok ? 1 : 0;
	}

	private static int existenceState(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§d存在异类占位=%s §7| 阶段=%d §8（仅状态壳，未启用能力）",
				he.anomaly.ExistenceAnomaly.isPlaceholder(player),
				he.anomaly.ExistenceAnomaly.stage(player))), false);
		return 1;
	}

	private static int existencePlaceholder(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		he.anomaly.ExistenceAnomaly.markPlaceholder(player);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§d已写入存在异类占位标记 §8（不改变面板、鬼槽、死亡或记忆机制）"), false);
		return 1;
	}

	private static int existenceClear(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		he.anomaly.ExistenceAnomaly.clear(player);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§7已清除存在异类占位数据；虚无异类状态不受影响"), false);
		return 1;
	}

	private static int anomalyState(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§5异类标签=%s §7| 仪式记录=%s",
				he.ritual.AnomalyFlag.has(player),
				he.ritual.RitualStore.isAnomaly(player.getUuid()))), false);
		return 1;
	}

	private static int setAnomaly(CommandContext<ServerCommandSource> ctx, boolean value) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		he.ritual.AnomalyFlag.set(player, value);
		if (value) {
			he.ritual.RitualStore.markAnomaly(player.getUuid());
		} else {
			he.ritual.RitualStore.clearAnomaly(player.getUuid());
		}
		ctx.getSource().sendFeedback(() -> Text.literal(value
				? "§5异类标签已设置（黑白视觉开启）"
				: "§7异类标签已清除（恢复彩色）"), false);
		return 1;
	}

	/**
	 * 一键「完整成为虚无异类」：标签 + 仪式记录 + 0/3 槽 + 五鬼顶配 + 刷新封锁。
	 *
	 * <p>不走仪式演出，直接把仪式成功后的全部状态补齐，方便测试。
	 */
	private static int anomalyFull(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		he.ritual.AnomalyFlag.set(player, true);
		he.ritual.RitualStore.markAnomaly(player.getUuid());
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
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§5虚无异类：标签 / 仪式记录 / 0-3 鬼槽 / 五鬼顶配 / 刷新封锁 已就绪"), false);
		return 1;
	}

	/** 解锁 0 号和 3 号鬼槽（和本体鬼湖路径一致）。 */
	private static void unlockAnomalySlots(ServerPlayerEntity player) {
		try {
			net.minecraft.nbt.NbtCompound data =
					com.xie.smfs.common.events.PlayerEvents.getCachedData(player);
			net.minecraft.nbt.NbtCompound slots = data.getCompound("GhostSlots");
			for (String key : new String[]{"Slot0", "Slot3"}) {
				if (!slots.contains(key)) {
					continue;
				}
				net.minecraft.nbt.NbtCompound slot = slots.getCompound(key);
				slot.putBoolean("unlocked", true);
				slots.put(key, slot);
			}
			data.put("GhostSlots", slots);
			com.xie.smfs.common.events.PlayerEvents.setSpiritAttributes(player, data);
		} catch (Throwable t) {
			he.ExistenceOrNothingness.LOGGER.warn("[{}] 解锁 0/3 号鬼槽失败",
					he.ExistenceOrNothingness.MOD_ID, t);
		}
	}

	private static int ritualReset(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		he.ritual.AnomalyRitual.reset(player);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§7异类标记、存在不稳、铃锁定、仪式会话已全部清空"), false);
		return 1;
	}

	private static int ritualRescue(CommandContext<ServerCommandSource> ctx) {		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		boolean ok = he.ritual.AnomalyRitual.forceRescue(player);
		ctx.getSource().sendFeedback(() -> Text.literal(ok
				? "§d已从残影拉回（面板 -20%）；三天内不能再开仪式"
				: "§7你不在旁观状态，没有可救援的残影"), false);
		return ok ? 1 : 0;
	}

	private static int haunt(CommandContext<ServerCommandSource> ctx) {		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§d地点刷新：" + HauntSpawner.describe(player)), false);
		return 1;
	}

	private static int hauntReset(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		StructureHauntState.resetAll();
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§7所有结构的刷新判定已清空（重新加载结构会重新判定）"), false);
		return 1;
	}

	private static int hauntSpawn(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		String type = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "type");
		boolean spawned = HauntSpawner.forceSpawn(player, type);
		ctx.getSource().sendFeedback(() -> Text.literal(spawned
				? "§c已强制刷新：" + type
				: "§7刷新失败：未知类型或没有合法位置（wushi/wuwen/wunian/wuxing）"), false);
		return spawned ? 1 : 0;
	}

	private static int bellLoot(CommandContext<ServerCommandSource> ctx) {
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§5铃的掉落：obtained=%s exists=%s",
				SoulBellState.obtained(), SoulBellState.exists())), false);
		return 1;
	}

	private static int bellLootReset(CommandContext<ServerCommandSource> ctx) {
		SoulBellState.clearObtained();
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§7已允许宝藏箱重新生成铃（调试用；已存在的铃不会被删除）"), false);
		return 1;
	}

	/** 保底进度：已经开了多少个宝藏箱。 */
	private static int bellPity(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		int count = SoulBellState.chestOpens(player.getUuid());
		int pity = he.bell.BellDropLootCondition.PITY;
		int remain = pity - Math.floorMod(count, pity);
		ctx.getSource().sendFeedback(() -> Text.literal(String.format(
				"§5铃的保底：已开 §f%d §5个宝藏箱，再开 §f%d §5个必出"
						+ "（obtained=%s）",
				count, remain, SoulBellState.obtained())), false);
		return 1;
	}

	/** 调试：直接改保底计数（设为 199 再开一箱就能验保底）。 */
	private static int bellPitySet(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		int count = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count");
		SoulBellState.setChestOpens(player.getUuid(), count);
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§7保底计数已设为 §f" + count), false);
		return 1;
	}

	// ------------------------------------------------------------------
	// 意识残响：聊天消息里的可点击按钮
	// ------------------------------------------------------------------

	private static int echoEnter(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		return BellEcho.enter(player, UuidArgumentType.getUuid(ctx, "id")) ? 1 : 0;
	}

	private static int echoDeny(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		return BellEcho.deny(player, UuidArgumentType.getUuid(ctx, "id")) ? 1 : 0;
	}

	private static int memoryList(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		he.skill.memory.MemoryRecorder.suspend(player);
		var list = he.skill.memory.MemoryTimeline.list(player.getUuid());
		if (list.isEmpty()) {
			ctx.getSource().sendFeedback(() -> Text.literal("§7鬼母还没有记下任何时间"), false);
			return 1;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§d鬼母记忆：§f" + list.size() + " §7段（最多 64 段，60 秒一段）"), false);
		int start = Math.max(0, list.size() - 10);
		for (int i = start; i < list.size(); i++) {
			var segment = list.get(i);
			int index = i;
			String time = java.time.Instant.ofEpochMilli(segment.startEpoch)
					.atZone(java.time.ZoneId.systemDefault())
					.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
			StringBuilder people = new StringBuilder();
			for (var participant : segment.participants) {
				if (people.indexOf(participant.name) >= 0) {
					continue;
				}
				if (!people.isEmpty()) {
					people.append("、");
				}
				people.append(participant.name);
			}
			String who = people.isEmpty() ? "无人" : people.toString();
			ctx.getSource().sendFeedback(() -> Text.literal(
					"§7[" + index + "] §f" + time + " §7| " + segment.dimension
							+ " §7| " + who + " §7| 可拿 " + segment.objects.size()), false);
		}
		return 1;
	}

	private static int memoryEnter(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		int index = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "index");
		String error = he.skill.memory.MemoryInvasion.enter(player, index);
		if (error != null) {
			ctx.getSource().sendError(Text.literal(error));
			return 0;
		}
		return 1;
	}

	/** 指定目标玩家进入某一段：/changhe memory invade <player> <index>。 */
	private static int memoryInvade(CommandContext<ServerCommandSource> ctx)
			throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ServerPlayerEntity target = net.minecraft.command.argument.EntityArgumentType.getPlayer(ctx, "player");
		int index = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "index");
		String error = he.skill.memory.MemoryInvasion.enter(player, target.getUuid(), index);
		if (error != null) {
			ctx.getSource().sendError(Text.literal(error));
			return 0;
		}
		return 1;
	}

	private static int memoryUi(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		he.skill.memory.MemoryUi.open(player);
		return 1;
	}

	/** 调试：看某一段里每个玩家的轨迹点数、首尾位置和动作数。 */
	private static int memoryTracks(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		int index = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "index");
		var segment = he.skill.memory.MemoryTimeline.get(player.getUuid(), index);
		if (segment == null) {
			ctx.getSource().sendError(Text.literal("没有第 " + index + " 段记忆"));
			return 0;
		}
		ctx.getSource().sendFeedback(() -> Text.literal(
				"§d第 " + index + " 段轨迹：§f" + segment.tracks.size() + " §7人"), false);
		for (var track : segment.tracks) {
			StringBuilder line = new StringBuilder("§f").append(track.name)
					.append(" §7点 ").append(track.frames.size())
					.append(" 动作 ").append(track.actions.size());
			if (!track.frames.isEmpty()) {
				var first = track.frames.get(0);
				var last = track.frames.get(track.frames.size() - 1);
				line.append(" §8[")
						.append(String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", first.x, first.y, first.z))
						.append(" → ")
						.append(String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", last.x, last.y, last.z))
						.append("] t=").append(last.t);
			}
			ctx.getSource().sendFeedback(() -> Text.literal(line.toString()), false);
		}
		return Math.max(1, segment.tracks.size());
	}

	private static int memoryExit(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		if (he.skill.memory.MemoryInvasion.exit(player)) {
			ctx.getSource().sendFeedback(() -> Text.literal("§7已退出记忆"), false);
			return 1;
		}
		ctx.getSource().sendError(Text.literal("你不在记忆里"));
		return 0;
	}

	private static int memoryToggle(CommandContext<ServerCommandSource> ctx, boolean on) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		boolean state = he.skill.memory.MemoryRecorder.isDebug(player);
		if (state != on) {
			he.skill.memory.MemoryRecorder.toggleDebug(player);
		}
		ctx.getSource().sendFeedback(() -> Text.literal(on
				? "§a已开启持续记录（调试，不需要鬼母）"
				: "§7已关闭持续记录（调试）"), false);
		return 1;
	}

	private static int giveGuimu(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		ItemStack stack = new ItemStack(ModItems.GUIMU_GHOST);
		if (!player.getInventory().insertStack(stack)) {
			player.dropItem(stack, false);
		}
		ctx.getSource().sendFeedback(() -> Text.literal("§d鬼母驾驭物已发放"), false);
		return 1;
	}

	private static int memoryLedger(CommandContext<ServerCommandSource> ctx) {
		ServerPlayerEntity player = ctx.getSource().getPlayer();
		if (player == null) {
			ctx.getSource().sendError(Text.literal("该命令只能由玩家执行"));
			return 0;
		}
		String owner = player.getUuid().toString();
		int total = 0;
		for (var record : he.skill.memory.CausalLedger.all()) {
			if (!owner.equals(record.ownerUuid)) {
				continue;
			}
			total++;
			if (total <= 10) {
				ctx.getSource().sendFeedback(() -> Text.literal(
						"§7" + (record.ghostType.isEmpty() ? record.itemId : record.ghostType)
								+ " §7| " + (record.claimed ? "§a已追溯" : "§f在账")
								+ (record.consumed ? " §8(已合成)" : "")), false);
			}
		}
		int count = total;
		ctx.getSource().sendFeedback(() -> Text.literal("§d账本里属于你的东西：§f" + count + " §7件"), false);
		return 1;
	}
}
