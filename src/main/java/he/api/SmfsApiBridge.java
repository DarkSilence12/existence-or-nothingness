package he.api;

import he.ExistenceOrNothingness;
import he.registry.ModEntities;
import he.registry.ModItems;
import com.xie.smfs.api.ConfigAPI;
import com.xie.smfs.api.GhostAPI;
import com.xie.smfs.api.QuestAPI;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.util.GhostUtils;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 神秘复苏 API 桥接层。
 *
 * <h2>为什么要延迟初始化</h2>
 * Fabric 不保证 {@code onInitialize} 顺序，本体可能晚于本模组初始化，
 * 那时 {@code GhostAPI} 还是 {@code null}。先试一次，不行就挂到
 * {@code SERVER_STARTING} 再试。注册的内容都是普通静态表，晚注册安全。
 *
 * <h2>技能描述的写法（重点）</h2>
 * 能力列表<b>必须用字面中文</b>，不能写 {@code Text.translatable(...).getString()}：
 * 这段代码在服务端执行，而服务端没有加载语言文件，
 * {@code getString()} 只会拿到 key 本身 —— 驾驭界面里就会是一大团看不懂的字符。
 * 排版也要照抄本体：代号 / 袭击 / 袭击倍率 / 一级~十级 / 鬼域，空行用空串。
 * <b>只写必要信息</b>：不要写「复苏：自动增长」这类玩家无法操作的说明，
 * 也不要把同一件事拆成好几行。
 *
 * @author 长河
 * @license MIT
 */
public final class SmfsApiBridge {

	private static final AtomicBoolean DONE = new AtomicBoolean(false);

	/** 鬼类型标识（= 本体认的 ghostType 字符串）。 */
	private static final String TYPE = ExistenceOrNothingness.WUSHI_GHOST;

	/** 无闻鬼类型标识。 */
	private static final String TYPE_WUWEN = ExistenceOrNothingness.WUWEN_GHOST;

	/** 无念鬼类型标识。 */
	private static final String TYPE_WUNIAN = ExistenceOrNothingness.WUNIAN_GHOST;

	/** 无形鬼类型标识。 */
	private static final String TYPE_WUXING = ExistenceOrNothingness.WUXING_GHOST;

	/** 无我鬼类型标识。 */
	private static final String TYPE_WUWO = ExistenceOrNothingness.WUWO_GHOST;

	/**
	 * 驾驭界面里显示的技能列表，格式与本体一致。
	 *
	 * <p>本体的驾驭成功弹窗是<b>两列布局</b>：列表下标偶数进左列、奇数进右列，
	 * 每格宽度固定约 113（字体再乘 0.8）。所以这里每一行都必须短，
	 * 否则左列文字会压到右列上（之前「——」长描述就是这样重叠的）。
	 * 一行一个短句，左右成对。
	 */
	private static final List<String> ABILITIES = List.of(
			"代号：无视",
			"袭击：有视力生物",
			"袭击倍率：100%",
			"鬼域：有",
			"被动·四级：鬼域透视",
			"技能一·七级：失明",
			"技能二·八级：感受",
			"技能三·十级：？？？",
			"驾驭副作用：视力渐失",
			"双鬼联动：鬼域飞行"
	);

	/** 无闻鬼的技能列表，同样一行一个短句，左右成对。 */
	private static final List<String> WUWEN_ABILITIES = List.of(
			"代号：无闻",
			"袭击：可听声之物",
			"袭击倍率：100%",
			"鬼域：有",
			"被动·四级：鬼域透视",
			"技能一·七级：断听",
			"技能二·八级：感受",
			"技能三·十级：？？？",
			"驾驭副作用：听力渐失",
			"双鬼联动：鬼域飞行"
	);

	/** 无念鬼的技能列表。没有鬼域，所以不占「鬼域」行以外的键位说明。 */
	private static final List<String> WUNIAN_ABILITIES = List.of(
			"代号：无念",
			"袭击：有念头之物",
			"袭击倍率：150%",
			"鬼域：无",
			"技能一·四级：断念",
			"技能二·七级：沉寂",
			"技能三·十级：？？？",
			"驾驭副作用：操作失灵"
	);


	/** 无形鬼的技能列表：没有鬼域，突出「沉寂后依旧可用」。 */
	private static final List<String> WUXING_ABILITIES = List.of(
			"代号：无形",
			"J：抹去身形·位移 3 格",
			"鬼域：无",
			"特性：沉寂后技能可用",
			"技能一·四级：放逐",
			"技能二·七级：抹除",
			"技能三·十级：？？？",
			"驾驭副作用：身形渐失"
	);

	/** 无我鬼的技能列表：没有鬼域，袭击不造成伤害。 */
	private static final List<String> WUWO_ABILITIES = List.of(
			"代号：无我",
			"袭击：抹除意识",
			"鬼域：无",
			"特性：袭击不造成伤害",
			"技能一·四级：丢失部分操控权",
			"技能二·七级：丢失自我",
			"技能三·十级：？？？",
			"驾驭副作用：自我倒计时加快"
	);

	/**
	 * 鬼母未觉醒的技能列表。
	 *
	 * <p>只写技能名和所需等级；N 在成为存在异类前不显示。
	 * 等级与 {@code GuimuSkillController} 的服务端门禁保持一致：
	 * V 4 级、G 7 级、N 10 级 + 存在异类。
	 */
	private static final List<String> GUIMU_ABILITIES = List.of(
			"代号：鬼母",
			"袭击：有记忆之物",
			"袭击倍率：100%",
			"鬼域：5.5 级",
			"技能一·四级：记忆抹除",
			"技能二·七级：回忆杀"
	);

	/** 鬼母觉醒后的技能列表：只多一行三技能。 */
	private static final List<String> GUIMU_AWAKENED_ABILITIES = List.of(
			"代号：鬼母",
			"袭击：有记忆之物",
			"袭击倍率：100%",
			"鬼域：5.5 级",
			"技能一·四级：记忆抹除",
			"技能二·七级：回忆杀",
			"技能三·十级：记忆重启"
	);
	private SmfsApiBridge() {
	}

	public static void bootstrap() {
		// 无论 GhostAPI 是否已就绪，服务器启动时都再尝试一次：
		// 初次 run() 可能因 ConfigAPI 晚到而回滚 DONE，纯服务端没有客户端 tick 来补。
		ServerLifecycleEvents.SERVER_STARTING.register(server -> {
			try {
				he.config.AddonConfig.register();
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] 服务器启动时注册配置异常",
						ExistenceOrNothingness.MOD_ID, t);
			}
			if (GhostAPI.isRegistered()) {
				run();
			} else {
				ExistenceOrNothingness.LOGGER.error(
						"[{}] 服务器启动后 GhostAPI 仍未注册，请确认神秘复苏已安装",
						ExistenceOrNothingness.MOD_ID);
			}
		});
		if (ghostApiReady()) {
			run();
			return;
		}
		ExistenceOrNothingness.LOGGER.warn(
				"[{}] GhostAPI 尚未注册（本体晚于本模组加载），已延迟到服务器启动时接入",
				ExistenceOrNothingness.MOD_ID);
	}

	private static boolean ghostApiReady() {
		return GhostAPI.isRegistered();
	}

	public static void tryInitNow() {
		if (!DONE.get() && GhostAPI.isRegistered()) {
			run();
		}
	}

	public static void run() {
		if (!DONE.compareAndSet(false, true)) {
			return;
		}
		int ok = 0;
		StringBuilder report = new StringBuilder();

		if (ExistenceOrNothingness.ghost() != null) {
			ok++;
			report.append("\n  - GhostAPI: OK");
		} else {
			report.append("\n  - GhostAPI: 未就绪");
		}

		TameableItemAPI tameable = ExistenceOrNothingness.tameable();
		if (tameable != null) {
			ok++;
			report.append("\n  - TameableItemAPI: OK");
		} else {
			report.append("\n  - TameableItemAPI: 未就绪");
		}

		ConfigAPI configApi = ExistenceOrNothingness.config();
		if (configApi != null) {
			ok++;
			report.append("\n  - ConfigAPI: OK");
		} else {
			report.append("\n  - ConfigAPI: 未就绪");
		}

		if (ok < 3) {
			// 本体没装全，回滚标记以便之后重试
			DONE.set(false);
			ExistenceOrNothingness.LOGGER.error("[{}] 本体 API 未全部就绪，接入中止：{}",
					ExistenceOrNothingness.MOD_ID, report);
			return;
		}

		registerSpawns();
		registerMappings();
		registerQuests();
		verifyAddonGhostRecognition();

		// ConfigAPI 就绪后再注册配置项；本方法挂在本体 API 启动之后，
		// 比模组构造期更可靠（构造期 ConfigAPI 往往还是 null）。
		try {
			he.config.AddonConfig.register();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 注册配置项异常",
					ExistenceOrNothingness.MOD_ID, t);
		}

		ExistenceOrNothingness.LOGGER.info("[{}] 神秘复苏 API 接入完成，可用 API {} 个：{}",
				ExistenceOrNothingness.MOD_ID, ok, report);
	}

	/**
	 * 自检：本体的 {@code isGhostEntityType} 能不能认出本模组的鬼。
	 *
	 * <p>靠 {@code AddonGhostTypeMixin} 在白名单里返回 true；
	 * 如果这里打出 false，说明 mixin 没应用，黑棺存鬼 / 标记鬼类型会失效。
	 */
	private static void verifyAddonGhostRecognition() {
		try {
			boolean recognized = com.xie.smfs.manager.AdvancementManager
					.isGhostEntityType(ModEntities.WUSHI_GHOST);
			if (recognized) {
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 本体鬼类型识别自检：无视鬼 = OK", ExistenceOrNothingness.MOD_ID);
			} else {
				ExistenceOrNothingness.LOGGER.warn(
						"[{}] 本体鬼类型识别自检失败：AddonGhostTypeMixin 没有生效，"
								+ "黑棺将无法识别四鬼",
						ExistenceOrNothingness.MOD_ID);
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 本体鬼类型识别自检异常",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void registerSpawns() {
		// 四只鬼**不**注册进本体的 GhostSpawnManager：
		//   1. 本体困难模式会跳过概率判定，chance=0 也照样全图刷；
		//   2. 本体的鬼门会直接对 getSpawnedGhostTypes() 的 keySet 做 remove，
		//      注册进去反而会被玩家拆掉配置。
		// 但黑棺存鬼 / 标记鬼类型 / 进度需要本体认它们是鬼，
		// 所以用 AddonGhostTypeMixin 只重写 AdvancementManager.isGhostEntityType。
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 四鬼刷新由 HauntSpawner 接管（本体生成器不注册）",
				ExistenceOrNothingness.MOD_ID);
	}

	public static void registerMappings() {
		try {
			GhostUtils.registerAddonGhostMapping(TYPE, new ItemStack(ModItems.WUSHI_GHOST));
			GhostUtils.registerAddonDisplayNameMapping(TYPE, "无视鬼");
			GhostUtils.registerAddonAbilityMapping(TYPE, ABILITIES);
			GhostUtils.registerAddonEntityCreationMapping(TYPE, ModEntities.WUSHI_GHOST);

			GhostUtils.registerAddonGhostMapping(TYPE_WUWEN, new ItemStack(ModItems.WUWEN_GHOST));
			GhostUtils.registerAddonDisplayNameMapping(TYPE_WUWEN, "无闻鬼");
			GhostUtils.registerAddonAbilityMapping(TYPE_WUWEN, WUWEN_ABILITIES);
			GhostUtils.registerAddonEntityCreationMapping(TYPE_WUWEN, ModEntities.WUWEN_GHOST);

			GhostUtils.registerAddonGhostMapping(TYPE_WUNIAN, new ItemStack(ModItems.WUNIAN_GHOST));
			GhostUtils.registerAddonDisplayNameMapping(TYPE_WUNIAN, "无念鬼");
			GhostUtils.registerAddonAbilityMapping(TYPE_WUNIAN, WUNIAN_ABILITIES);
			GhostUtils.registerAddonEntityCreationMapping(TYPE_WUNIAN, ModEntities.WUNIAN_GHOST);

			GhostUtils.registerAddonGhostMapping(TYPE_WUXING, new ItemStack(ModItems.WUXING_GHOST));
			GhostUtils.registerAddonDisplayNameMapping(TYPE_WUXING, "无形鬼");
			GhostUtils.registerAddonAbilityMapping(TYPE_WUXING, WUXING_ABILITIES);
			GhostUtils.registerAddonEntityCreationMapping(TYPE_WUXING, ModEntities.WUXING_GHOST);

			GhostUtils.registerAddonGhostMapping(TYPE_WUWO, new ItemStack(ModItems.WUWO_GHOST));
			GhostUtils.registerAddonDisplayNameMapping(TYPE_WUWO, "无我鬼");
			GhostUtils.registerAddonAbilityMapping(TYPE_WUWO, WUWO_ABILITIES);
			GhostUtils.registerAddonEntityCreationMapping(TYPE_WUWO, ModEntities.WUWO_GHOST);

			// 鬼相现在有野生实体（张和死后爆出），但获取链仍走黄金容器；
			// 这里补实体创建映射，让本体界面 / 容器释放能按类型创建它。
			GhostUtils.registerAddonGhostMapping(ExistenceOrNothingness.GUIXIANG_GHOST,
					new ItemStack(ModItems.GUIXIANG_GHOST));
			GhostUtils.registerAddonDisplayNameMapping(ExistenceOrNothingness.GUIXIANG_GHOST, "鬼相");
			GhostUtils.registerAddonEntityCreationMapping(
					ExistenceOrNothingness.GUIXIANG_GHOST, ModEntities.GUIXIANG_GHOST);

			// 鬼母暂时没有野生实体：只登记驾驭物、显示名和两套技能表。
			// guimu_ghost_awakened 是面板显示类型，不是真实鬼类型。
			GhostUtils.registerAddonGhostMapping(ExistenceOrNothingness.GUIMU_GHOST,
					new ItemStack(ModItems.GUIMU_GHOST));
			GhostUtils.registerAddonDisplayNameMapping(ExistenceOrNothingness.GUIMU_GHOST, "鬼母");
			GhostUtils.registerAddonAbilityMapping(
					ExistenceOrNothingness.GUIMU_GHOST, GUIMU_ABILITIES);
			GhostUtils.registerAddonDisplayNameMapping(
					ExistenceOrNothingness.GUIMU_AWAKENED_GHOST, "鬼母");
			GhostUtils.registerAddonAbilityMapping(
					ExistenceOrNothingness.GUIMU_AWAKENED_GHOST, GUIMU_AWAKENED_ABILITIES);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 鬼类型映射注册失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static void registerQuests() {
		try {
			Map<String, Object> rewards = new LinkedHashMap<>();
			rewards.put("items", "minecraft:emerald:5");
			QuestAPI.registerSimpleQuest(
					ExistenceOrNothingness.MOD_ID + "_wushi",
					"无视",
					"驾驭无视鬼，从此你再也看不见它。",
					QuestAPI.QUEST_TYPE_SIDE,
					"tame_ghost",
					"驾驭无视鬼",
					1,
					rewards,
					List.of());
			QuestAPI.registerSimpleQuest(
					ExistenceOrNothingness.MOD_ID + "_wuwen",
					"无闻",
					"驾驭无闻鬼，世界在你耳边逐渐安静。",
					QuestAPI.QUEST_TYPE_SIDE,
					"tame_ghost",
					"驾驭无闻鬼",
					1,
					rewards,
					List.of());
			QuestAPI.registerSimpleQuest(
					ExistenceOrNothingness.MOD_ID + "_wunian",
					"无念",
					"驾驭无念鬼，从此连念头都不再属于你。",
					QuestAPI.QUEST_TYPE_SIDE,
					"tame_ghost",
					"驾驭无念鬼",
					1,
					rewards,
					List.of());
			QuestAPI.registerSimpleQuest(
					ExistenceOrNothingness.MOD_ID + "_wuxing",
					"无形",
					"驾驭无形鬼，你的身形从此不再属于你。",
					QuestAPI.QUEST_TYPE_SIDE,
					"tame_ghost",
					"驾驭无形鬼",
					1,
					rewards,
					List.of());
			QuestAPI.registerSimpleQuest(
					ExistenceOrNothingness.MOD_ID + "_wuwo",
					"无我",
					"驾驭无我鬼，连「我」都不再属于你。",
					QuestAPI.QUEST_TYPE_SIDE,
					"tame_ghost",
					"驾驭无我鬼",
					1,
					rewards,
					List.of());
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 任务注册失败", ExistenceOrNothingness.MOD_ID, t);
		}
	}

	public static Map<Integer, String> describeSlots(PlayerEntity player) {
		Map<Integer, String> result = new LinkedHashMap<>();
		TameableItemAPI api = ExistenceOrNothingness.tameable();
		if (api == null || player == null) {
			return result;
		}
		for (int i = 0; i < 10; i++) {
			try {
				if (!api.isGhostSlotOccupied(player, i)) {
					continue;
				}
				result.put(i, String.format("槽%d: 类型=%s 等级=%d 复苏=%d/%d",
						i + 1,
						api.getGhostTypeInSlot(player, i),
						api.getGhostSlotLevel(player, i),
						api.getGhostSlotRevivalDegree(player, i),
						api.getGhostSlotRequiredRevivalDegree(player, i)));
			} catch (Throwable ignored) {
				// 未解锁槽位
			}
		}
		return result;
	}

	@SuppressWarnings("unchecked")
	public static EntityType<? extends com.xie.smfs.entity.GhostEntity> asGhostType(EntityType<?> raw) {
		if (raw == null) {
			return null;
		}
		if (!com.xie.smfs.entity.GhostEntity.class.isAssignableFrom(raw.getBaseClass())) {
			return null;
		}
		return (EntityType<? extends com.xie.smfs.entity.GhostEntity>) raw;
	}
}
