package he.compat;

import com.asd.api.InheritanceApi;
import com.asd.inherit.GhostInheritanceManager;
import com.asd.inherit.InheritanceData;
import com.xie.smfs.api.TameableItemAPI;
import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.manager.GhostAiProfile;
import com.xie.smfs.manager.SimpleGhostAiProfile;
import he.ExistenceOrNothingness;
import he.skill.SenseAttackImmunity;
import he.skill.WunianAttackRules;
import he.skill.WuwoAttackRules;
import he.skill.WuwoBlank;
import he.skill.WuxingAttackRules;
import he.skill.WuwenAttackRules;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * 神秘复苏补丁（{@code smfsbuding}）的厉鬼继承 API 接入层。
 *
 * <h2>先说结论：五鬼本来就已经在继承池里了</h2>
 * 补丁的 {@code GhostTypeCatalog.ensureAddonScan} 会扫实体注册表，凡是
 * 非 {@code minecraft/smfs/smfsbuding} 命名空间、能 {@code create} 出
 * {@code GhostEntity} 的类型，都按<b>裸 path</b> 收进继承池。我们的五只鬼正好符合，
 * 所以下面<b>不需要</b>注册“五鬼可被继承”，只要把<b>效果</b>挂到它们的 AI 档案上。
 *
 * <p>实测日志（补丁 0.2.0 + 本模组）：
 * <pre>
 *   附属鬼类型扫描完成 数量 6
 *   目标: [wuxing_ghost, wuwo_echo, wunian_ghost, wushi_ghost, wuwo_ghost, wuwen_ghost]
 * </pre>
 * 六个里五个是我们的鬼，多出来的 {@code wuwo_echo} 是无我之境回响
 * （它也是 {@code GhostEntity}），会被当成第六种可继承的“厉鬼”。
 * 两个假鬼类型都摘掉，池子里只留真正的五鬼。
 *
 * <h2>这层做的事</h2>
 * <ol>
 *   <li><b>封残响</b>：{@code EchoEntity} 是 {@code PathAwareEntity}，补丁的
 *       “生物继承”会在实体加载时按天数概率把它替换成 {@code InheritedGhostEntity}。
 *       我们刷残响走 {@code create + spawnEntity}，不走 {@code MobEntity#initialize}，
 *       所以 {@code spawnProcessed} 永远是 false——不封的话第 10 天后大部分残响会变成
 *       带随机继承的敌对鬼。{@link InheritanceApi#denyOutgoingInheritance} 会同时写
 *       带命名空间和裸 path 两份，补丁的 {@code isSealedForConversion} 命中的是前者。</li>
 *   <li><b>摘两个假鬼类型</b>：{@code wuwo_echo} 被实体扫描收进池；
 *       {@link he.item.GodheadItem} 因为继承 {@code BaseGhostEyeItem} 被
 *       {@code noEntityTamedTypes} 当成“无实体鬼类型”。两者都不是真的鬼，摘掉。</li>
 *   <li><b>压低五鬼稀有度 + 写死继承数值</b>：权重 0.05~0.15；加成按实体原值 50%，
 *       避免普通鬼继承无形后强度直接翻四倍。</li>
 *   <li><b>继承全部效果</b>：
 *       <ul>
 *         <li>鬼域：无视 / 无闻给本体黑域（2 层 / 32 格），宿主会合并出域；</li>
 *         <li>杀人规律：五鬼各注册一条，宿主获得之后按“有视力 / 听得见 / 有念头 /
 *             有形 / 有意识”打人；</li>
 *         <li>无形：宿主命中后隐形 1 秒 + 后撤 3 格（和实体一致）；</li>
 *         <li>无我：宿主命中后挂 80 tick「意识空白」（和实体一致）；</li>
 *         <li>感官侵蚀：{@link he.skill.WildSenseAura} 认继承账本，宿主成为
 *             失明 / 断听的光环源（范围取它自己的鬼域半径）。</li>
 *       </ul>
 *   </li>
 * </ol>
 *
 * <h2>免疫沉寂为什么不在这里</h2>
 * 无形鬼的免沉寂是 {@code WuxingGhostEntity#canHaveStatusEffect} 的<b>类覆写</b>，
 * 补丁的继承只往宿主身上挂类型 id 和 AI 档案，改不了宿主的类。所以：
 * <ul>
 *   <li>任何鬼继承 {@code wuxing_ghost} 都<b>不会</b>获得免沉寂；</li>
 *   <li>无形鬼自己去继承别人时，它自己的类覆写还在，免沉寂天然保留。</li>
 * </ul>
 * 这正是“免沉寂独属于无形”的语义，不需要也不应该注册。
 *
 * <h2>为什么检测要动态 + 延迟重试</h2>
 * 补丁是可选依赖（{@code suggests}）。实测 Fabric 0.19 的 mod 初始化顺序不保证：
 * 本模组可能<b>早于</b>本体和补丁初始化，这时 {@code isModLoaded("smfsbuding")}
 * 会返回 {@code false}（{@code modMap} 还没填全），直接判定“没装”就会整层失效。
 * 所以：
 * <ul>
 *   <li>每次都现查 {@code isModLoaded}，不缓存静态结果；</li>
 *   <li>初始化时没查到就挂 {@code SERVER_STARTING} 再试一次（和
 *       {@code SmfsApiBridge} 处理本体 API 的方式一致）；</li>
 *   <li>真没装时才只打一行 info，不会 {@code NoClassDefFoundError}。</li>
 * </ul>
 * 所有注册都是补丁侧的内存静态表，不写存档，卸载补丁后无残留。
 *
 * @author 长河
 * @license MIT
 */
public final class SmfsbudingInheritCompat {

	/** 补丁的 mod id。 */
	private static final String PATCH_MOD_ID = "smfsbuding";

	/** 只跑一次。重复调用直接返回。 */
	private static boolean applied;

	/** 意识残响的实体 id（封“生物继承”用，必须带命名空间）。 */
	private static final String ECHO_ENTITY = ExistenceOrNothingness.MOD_ID + ":echo";

	/** 鬼母记忆里的玩家影子：同样是 PathAwareEntity，必须一起封，否则会被继承池改写成敌对鬼。 */
	private static final String MEMORY_ECHO_ENTITY = ExistenceOrNothingness.MOD_ID + ":memory_echo";

	/** 无我之境回响的实体 id（它也是 GhostEntity，会被扫成可继承的鬼类型）。 */
	private static final String WUWO_ECHO = ExistenceOrNothingness.MOD_ID + ":wuwo_echo";

	/** 理论神格的“鬼类型”id（它其实不是鬼，只是借了鬼眼物品的壳）。 */
	private static final String GODHEAD = ExistenceOrNothingness.GODHEAD_GHOST;

	/** 神胎：破境里的 BOSS 实体，不是鬼类型，必须摘出继承池。 */
	private static final String LEGEND = "legend";

	/** 无视/无闻的继承鬼域色（两只都用本体黑域，和我们自己的鬼域一致）。 */
	private static final String DOMAIN_COLOR = "black";
	private static final int DOMAIN_LEVEL = 2;
	private static final float DOMAIN_RADIUS = 32.0f;

	// ------------------------------------------------------------------
	// 杀人规律
	// ------------------------------------------------------------------

	/**
	 * 继承过去的杀人规律名。
	 *
	 * <p>裸名 + {@code eon_} 前缀：补丁的 {@code GhostTypeCatalog#ruleDisplayName}
	 * 会先按冒号剥命名空间再回查，所以带冒号反而显示不出名字。这些名字和本体那
	 * 26 条裸名不会撞。
	 */
	private static final String RULE_VISION = "eon_kill_vision";
	private static final String RULE_HEARING = "eon_kill_hearing";
	private static final String RULE_THOUGHT = "eon_kill_thought";
	private static final String RULE_FORM = "eon_kill_form";
	private static final String RULE_CONSCIOUSNESS = "eon_kill_consciousness";

	/** smfs 原生死亡凝视档案（{@code death_sight_ghost}）挂的杀人规律名；补丁继承它会带走这条规律。 */
	private static final String NATIVE_RULE_LOOKING_AT = "kill_looking_at";

	/** 无形鬼命中后的隐形时长 / 后撤距离（和实体一致）。 */
	private static final int VANISH_TICKS = 20;
	private static final double VANISH_DISTANCE = 3.0;

	/** 无我鬼命中挂的「意识空白」时长（和实体一致）。 */
	private static final int BLANK_TICKS = 80;

	/**
	 * 宿主 uuid → 隐形剩余 tick。
	 *
	 * <p>用 {@code setInvisible} 是为了和无形鬼实体一样真的看不见；
	 * 这个 map 只负责计时。读档后 map 是空的，{@link #tickInheritedVanish}
	 * 会把残留的隐形兜底清掉（普通鬼没有别的隐形来源）。
	 */
	private static final Map<UUID, Integer> VANISH = new HashMap<>();

	/**
	 * 五鬼的继承档案。
	 *
	 * <p>{@code weight} 是相对权重（本体默认 1.0）；后四项是继承时加给宿主的数值，
	 * 取实体原值的 50% 取整。
	 */
	private record Inheritable(String type, double weight,
							   int strength, int damage, int resistance, float recovery) {
	}

	private static final List<Inheritable> FIVE = List.of(
			// 无视：1500/20/5/0.1 → 750/10/2/0.05
			new Inheritable(ExistenceOrNothingness.WUSHI_GHOST, 0.15, 750, 10, 2, 0.05f),
			// 无闻：1000/50/15/0.1 → 500/25/7/0.05
			new Inheritable(ExistenceOrNothingness.WUWEN_GHOST, 0.15, 500, 25, 7, 0.05f),
			// 无念：2800/100/50/0.3 → 1400/50/25/0.15
			new Inheritable(ExistenceOrNothingness.WUNIAN_GHOST, 0.10, 1400, 50, 25, 0.15f),
			// 无形：3800/150/200/0.4 → 1900/75/100/0.20
			new Inheritable(ExistenceOrNothingness.WUXING_GHOST, 0.07, 1900, 75, 100, 0.20f),
			// 无我：3200/120/100/0.5 → 1600/60/50/0.25
			new Inheritable(ExistenceOrNothingness.WUWO_GHOST, 0.05, 1600, 60, 50, 0.25f)
	);

	private SmfsbudingInheritCompat() {
	}

	/**
	 * 接入入口。必须在主初始化里调用。
	 *
	 * <p>本模组可能比本体/补丁先初始化（实测 Fabric 0.19 不保证顺序），那时
	 * {@code isModLoaded} 会短暂看不到补丁，所以这里没查到就挂到
	 * {@code SERVER_STARTING} 再试一次——注册的都是内存静态表，晚注册完全安全。
	 */
	public static void init() {
		if (applied) {
			return;
		}
		if (patchPresent()) {
			apply();
			return;
		}
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 本模组初始化时还看不到神秘复苏补丁（smfsbuding），已延迟到服务器启动时再接入",
				ExistenceOrNothingness.MOD_ID);
		ServerLifecycleEvents.SERVER_STARTING.register(server -> {
			if (applied) {
				return;
			}
			if (patchPresent()) {
				apply();
			} else {
				ExistenceOrNothingness.LOGGER.info(
						"[{}] 未安装神秘复苏补丁（smfsbuding），厉鬼继承相关注册跳过",
						ExistenceOrNothingness.MOD_ID);
			}
		});
	}

	/** 真正注册。装了但版本太老（缺某个方法）时逐组降级，不会一组失败全盘失效。 */
	private static void apply() {
		if (applied) {
			return;
		}
		StringBuilder report = new StringBuilder();
		try {
			sealEcho(report);
			denyFakeTypes(report);
			tuneFiveGhosts(report);
			registerDomains(report);
			registerCombat(report);
			immunizeNativeRules(report);
		} catch (Throwable t) {
			applied = true;
			ExistenceOrNothingness.LOGGER.warn(
					"[{}] 厉鬼继承接入中断（已注册的部分仍然生效）：{}",
					ExistenceOrNothingness.MOD_ID, report, t);
			return;
		}
		applied = true;
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 厉鬼继承接入完成：{}",
				ExistenceOrNothingness.MOD_ID, report);
	}

	/**
	 * 补丁是否在场。
	 *
	 * <p>不缓存：Fabric 初始化阶段 {@code modMap} 可能还没填全，缓存成静态字段会把
	 * “暂时看不到”错判成“没装”。
	 */
	private static boolean patchPresent() {
		try {
			return FabricLoader.getInstance().isModLoaded(PATCH_MOD_ID);
		} catch (Throwable t) {
			return false;
		}
	}

	private static void sealEcho(StringBuilder report) {
		try {
			InheritanceApi.denyOutgoingInheritance(ECHO_ENTITY);
			report.append("\n  - 残响封生物继承: ").append(ECHO_ENTITY);
		} catch (Throwable t) {
			report.append("\n  - 残响封生物继承: 失败(").append(t).append(')');
		}
		try {
			InheritanceApi.denyOutgoingInheritance(MEMORY_ECHO_ENTITY);
			report.append("\n  - 记忆影子封生物继承: ").append(MEMORY_ECHO_ENTITY);
		} catch (Throwable t) {
			report.append("\n  - 记忆影子封生物继承: 失败(").append(t).append(')');
		}
	}

	private static void denyFakeTypes(StringBuilder report) {
		// 无我之境回响：实体扫描收进来的第六种“鬼”，既没有驾驭物也没有独立数值。
		try {
			InheritanceApi.denyInheritance(WUWO_ECHO);
			report.append("\n  - 无我回响摘出继承池: ").append(WUWO_ECHO);
		} catch (Throwable t) {
			report.append("\n  - 无我回响摘出继承池: 失败(").append(t).append(')');
		}
		// 理论神格：物品扫描认出来的“无实体鬼类型”，不是鬼。
		try {
			InheritanceApi.denyInheritance(GODHEAD);
			report.append("\n  - 理论神格摘出继承池: ").append(GODHEAD);
		} catch (Throwable t) {
			report.append("\n  - 理论神格摘出继承池: 失败(").append(t).append(')');
		}
		// 神胎：破境里的 BOSS 实体，实体扫描也会把它当鬼收进来。
		try {
			InheritanceApi.denyInheritance(LEGEND);
			report.append("\n  - 神胎摘出继承池: ").append(LEGEND);
		} catch (Throwable t) {
			report.append("\n  - 神胎摘出继承池: 失败(").append(t).append(')');
		}
	}

	private static void tuneFiveGhosts(StringBuilder report) {
		for (Inheritable entry : FIVE) {
			try {
				InheritanceApi.setInheritanceWeight(entry.type(), entry.weight());
				InheritanceApi.registerBonus(entry.type(), entry.strength(),
						entry.damage(), entry.resistance(), entry.recovery());
				report.append("\n  - ").append(entry.type())
						.append(": 权重=").append(entry.weight())
						.append(" 加成=").append(entry.strength()).append('/')
						.append(entry.damage()).append('/')
						.append(entry.resistance()).append('/')
						.append(entry.recovery());
			} catch (Throwable t) {
				report.append("\n  - ").append(entry.type()).append(": 失败(").append(t).append(')');
			}
		}
	}

	private static void registerDomains(StringBuilder report) {
		domain(ExistenceOrNothingness.WUSHI_GHOST, DOMAIN_COLOR, report);
		domain(ExistenceOrNothingness.WUWEN_GHOST, DOMAIN_COLOR, report);
	}

	/**
	 * 给某个类型挂鬼域色。
	 *
	 * <p>{@code effectProfile} 在本体是 legacy（没有 {@code GhostAiProfileRegistry}）时
	 * 会返回 {@code null}——补丁只要求 {@code smfs>=1.4.0}，所以必须判空再链式，否则 NPE。
	 */
	private static void domain(String type, String color, StringBuilder report) {
		try {
			SimpleGhostAiProfile profile = InheritanceApi.effectProfile(type);
			if (profile == null) {
				report.append("\n  - ").append(type).append(": 鬼域色跳过（本体无 AI 档案系统）");
				return;
			}
			profile.domain(color, DOMAIN_LEVEL, DOMAIN_RADIUS);
			report.append("\n  - ").append(type).append(": 鬼域色=").append(color)
					.append(' ').append(DOMAIN_LEVEL).append("层/").append(DOMAIN_RADIUS);
		} catch (Throwable t) {
			report.append("\n  - ").append(type).append(": 鬼域色失败(").append(t).append(')');
		}
	}

	// ------------------------------------------------------------------
	// 战斗：杀人规律 + 命中效果
	// ------------------------------------------------------------------

	/**
	 * 把五种“打谁”的判定注册成杀人规律，并把无形 / 无我的命中效果挂到档案上。
	 *
	 * <p>补丁的判定是<b>并集</b>：宿主自己的规律为真就出手，否则再逐个查继承来的
	 * 档案。所以宿主继承之后不会“变成只能打有视力的人”，而是“除了原来会打的，
	 * 现在还会打有视力的人”——这是补丁的固有语义，不是我们改出来的。
	 */
	private static void registerCombat(StringBuilder report) {
		rule(ExistenceOrNothingness.WUSHI_GHOST, RULE_VISION,
				SmfsbudingInheritCompat::visionRule, report);
		rule(ExistenceOrNothingness.WUWEN_GHOST, RULE_HEARING,
				SmfsbudingInheritCompat::hearingRule, report);
		rule(ExistenceOrNothingness.WUNIAN_GHOST, RULE_THOUGHT,
				SmfsbudingInheritCompat::thoughtRule, report);
		rule(ExistenceOrNothingness.WUXING_GHOST, RULE_FORM,
				SmfsbudingInheritCompat::formRule, report);
		rule(ExistenceOrNothingness.WUWO_GHOST, RULE_CONSCIOUSNESS,
				SmfsbudingInheritCompat::consciousnessRule, report);

		// 无形：命中即隐形 + 后撤，和实体表现一致。
		try {
			SimpleGhostAiProfile profile = InheritanceApi.effectProfile(ExistenceOrNothingness.WUXING_GHOST);
			if (profile != null) {
				profile.onAttackHit(SmfsbudingInheritCompat::vanishOnHit)
						.onTick(SmfsbudingInheritCompat::tickInheritedVanish);
				report.append("\n  - 无形: 命中隐形 ").append(VANISH_TICKS)
						.append("tick + 后撤 ").append(VANISH_DISTANCE).append(" 格");
			}
		} catch (Throwable t) {
			report.append("\n  - 无形: 命中效果失败(").append(t).append(')');
		}

		// 无我：命中即抹意识。
		try {
			SimpleGhostAiProfile profile = InheritanceApi.effectProfile(ExistenceOrNothingness.WUWO_GHOST);
			if (profile != null) {
				profile.onAttackHit((host, target) -> {
					if (host != null && target != null && !host.getWorld().isClient()) {
						WuwoBlank.apply(target, BLANK_TICKS);
					}
				});
				report.append("\n  - 无我: 命中挂意识空白 ").append(BLANK_TICKS).append("tick");
			}
		} catch (Throwable t) {
			report.append("\n  - 无我: 命中效果失败(").append(t).append(')');
		}
	}

	/**
	 * 给 smfs 原生档案里的杀人规律补上「不可视」豁免（1.20.97）。
	 *
	 * <p>补丁的 {@code GhostAiProfileRegistry} 里，哭声/锣声/唢呐/敲门这四只只登记了
	 * 空档案或 {@code proxy}/{@code onHurt}，没有杀人规律——继承它们不会带走任何主动索敌；
	 * 唯独 {@code death_sight_ghost} 挂了 {@code killingRule("kill_looking_at")}，继承后
	 * 宿主（或 {@code InheritedGhostEntity}）会走 {@code SimpleGhostAiProfile.shouldAttackPlayer}
	 * → {@code kill_looking_at}：只看「20 格内 + 玩家视线对着它（点积 ≥ 0.5）」，
	 * 不查 {@link SenseAttackImmunity#isUnseen}。<br>
	 * 1.20.95 的 {@code DeathSightSenseMixin} 只挂真正的 {@code DeathSightGhostEntity} 类，
	 * 1.20.94 的入口兜底也只认世界里的真实 {@code DeathSightGhostEntity} 实例，都拦不到继承鬼。
	 * 这里直接包装 {@link GhostAiProfile#KILLING_RULE_PREDICATES} 里的同名谓词：
	 * 原判定为真时再要求 {@code !isUnseen(player)}，视力 10 级和虚无异类（黑白屏同样算不可视）
	 * 都不会被凝视规律选为目标。只改内存里的谓词表，不写存档；对真实死亡凝视鬼类本身无影响
	 * （它走自己的 {@code shouldAttackPlayer}，已由 1.20.95 Mixin 管住）。
	 */
	private static void immunizeNativeRules(StringBuilder report) {
		try {
			Map<String, BiPredicate<GhostEntity, PlayerEntity>> rules = GhostAiProfile.KILLING_RULE_PREDICATES;
			BiPredicate<GhostEntity, PlayerEntity> original = rules.get(NATIVE_RULE_LOOKING_AT);
			if (original == null) {
				report.append("\n  - 死亡凝视继承规律: 跳过（本体无 ").append(NATIVE_RULE_LOOKING_AT).append("）");
				return;
			}
			rules.put(NATIVE_RULE_LOOKING_AT, (host, player) ->
					original.test(host, player) && !SenseAttackImmunity.isUnseen(player));
			report.append("\n  - 死亡凝视继承规律: ").append(NATIVE_RULE_LOOKING_AT)
					.append(" 增加不可视豁免（视力 10 级 / 虚无异类不触发）");
		} catch (Throwable t) {
			report.append("\n  - 死亡凝视继承规律: 失败(").append(t).append(')');
		}
	}

	/** 注册一条规律：谓词表 + 档案列表必须同名，否则永远不会触发。 */
	private static void rule(String type, String ruleName,
							 BiPredicate<GhostEntity, PlayerEntity> predicate,
							 StringBuilder report) {
		try {
			InheritanceApi.registerKillingRule(ruleName, predicate);
			SimpleGhostAiProfile profile = InheritanceApi.effectProfile(type);
			if (profile == null) {
				report.append("\n  - ").append(type).append(": 杀人规律跳过（本体无 AI 档案系统）");
				return;
			}
			profile.killingRule(ruleName);
			report.append("\n  - ").append(type).append(": 杀人规律=").append(ruleName);
		} catch (Throwable t) {
			report.append("\n  - ").append(type).append(": 杀人规律失败(").append(t).append(')');
		}
	}

	// ------------------------------------------------------------------
	// 五条规律（判定直接复用实体那套，避免两处逻辑漂移）
	// ------------------------------------------------------------------

	/** 无视：有视力（1~9 级损失仍算有视力；虚无异类算不可视，不吃这条规律）。 */
	private static boolean visionRule(GhostEntity host, PlayerEntity player) {
		return readyPlayer(player, ExistenceOrNothingness.WUSHI_GHOST)
				&& !SenseAttackImmunity.isUnseen(player);
	}

	/**
	 * 无闻：听得见（主音量 0、本体失聪、10 级听损都算没有听力；
	 * 虚无异类按声袭免疫口径同样算听不见，见 {@link SenseAttackImmunity#isSoundImmune}）。
	 */
	private static boolean hearingRule(GhostEntity host, PlayerEntity player) {
		return readyPlayer(player, ExistenceOrNothingness.WUWEN_GHOST)
				&& WuwenAttackRules.canWildAttack(player)
				&& !SenseAttackImmunity.isSoundImmune(player);
	}

	/** 无念：有念头。 */
	private static boolean thoughtRule(GhostEntity host, PlayerEntity player) {
		return readyPlayer(player, ExistenceOrNothingness.WUNIAN_GHOST)
				&& WunianAttackRules.hasThought(player);
	}

	/** 无形：有形。 */
	private static boolean formRule(GhostEntity host, PlayerEntity player) {
		return readyPlayer(player, ExistenceOrNothingness.WUXING_GHOST)
				&& WuxingAttackRules.hasForm(player);
	}

	/** 无我：有意识。 */
	private static boolean consciousnessRule(GhostEntity host, PlayerEntity player) {
		return readyPlayer(player, ExistenceOrNothingness.WUWO_GHOST)
				&& WuwoAttackRules.hasConsciousness(player);
	}

	/** 创造 / 旁观 / 已驾驭同种鬼的玩家不算目标（和实体一致）。 */
	private static boolean readyPlayer(PlayerEntity player, String ghostType) {
		if (player == null || !player.isAlive()
				|| player.isCreative() || player.isSpectator()) {
			return false;
		}
		return !isTamer(player, ghostType);
	}

	private static boolean isTamer(PlayerEntity player, String ghostType) {
		try {
			TameableItemAPI api = ExistenceOrNothingness.tameable();
			return api != null && api.hasTamedGhost(player, ghostType);
		} catch (Throwable t) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 无形：命中遁走
	// ------------------------------------------------------------------

	private static void vanishOnHit(GhostEntity host, LivingEntity target) {
		if (host == null || target == null || host.getWorld().isClient()) {
			return;
		}
		Vec3d away = new Vec3d(
				host.getX() - target.getX(), 0.0, host.getZ() - target.getZ());
		if (away.lengthSquared() < 1.0e-4) {
			away = host.getRotationVec(1.0f).multiply(-1.0);
		}
		away = away.normalize().multiply(VANISH_DISTANCE);
		retreat(host, away.x, away.z);

		host.setInvisible(true);
		VANISH.put(host.getUuid(), VANISH_TICKS);

		if (host.getWorld() instanceof ServerWorld world) {
			world.spawnParticles(ParticleTypes.SQUID_INK,
					host.getX(), host.getBodyY(0.5), host.getZ(),
					32, 0.4, 0.8, 0.4, 0.03);
		}
	}

	/** 落点被挡住就逐格回退，和实体一致。 */
	private static void retreat(GhostEntity host, double dx, double dz) {
		for (double scale = 1.0; scale >= 0.34; scale -= 0.33) {
			double x = host.getX() + dx * scale;
			double z = host.getZ() + dz * scale;
			Box box = host.getBoundingBox().offset(x - host.getX(), 0.0, z - host.getZ());
			if (host.getWorld().isSpaceEmpty(host, box)) {
				host.requestTeleport(x, host.getY(), z);
				return;
			}
		}
	}

	/** 每秒 tick 一次（本体对每个继承类型都会调 onTick），负责恢复隐形。 */
	private static void tickInheritedVanish(GhostEntity host) {
		if (host == null || host.getWorld().isClient()) {
			return;
		}
		UUID id = host.getUuid();
		Integer left = VANISH.get(id);
		if (left == null) {
			// 计时表丢了（读档 / 重启）：普通鬼没有别的隐形来源，这里兜底恢复
			if (host.isInvisible()) {
				host.setInvisible(false);
			}
			return;
		}
		if (left <= 1) {
			VANISH.remove(id);
			host.setInvisible(false);
		} else {
			VANISH.put(id, left - 1);
		}
	}

	// ------------------------------------------------------------------
	// 查询（给 WildSenseAura 用）
	// ------------------------------------------------------------------

	/**
	 * 这只鬼身上有没有“继承来的”某个类型。
	 *
	 * <p>给 {@link he.skill.WildSenseAura} 用：补丁把继承来的类型记在 {@code GhostEntity}
	 * 的 ledger 里（{@code SmfsbudingInherit}），只有装了补丁才存在；
	 * 没装补丁时这里永远 false，光环自然只认我们自己的野生鬼。
	 *
	 * <p>用 {@code getInheritedTypes()} 而不是 {@code getStoredTypes()}：
	 * 前者已经把 {@code denyInheritance} 掉（比如 wuwo_echo / godhead）过滤掉了，
	 * 和补丁自己的判定口径一致。
	 */
	public static boolean carries(GhostEntity ghost, String type) {
		if (!patchPresent() || ghost == null || type == null || type.isEmpty()) {
			return false;
		}
		try {
			InheritanceData data = GhostInheritanceManager.ledger(ghost);
			return data != null && data.getInheritedTypes().contains(type);
		} catch (Throwable t) {
			// 补丁版本缺类 / 方法：继承光环静默失效，不影响本体流程
			return false;
		}
	}
}
