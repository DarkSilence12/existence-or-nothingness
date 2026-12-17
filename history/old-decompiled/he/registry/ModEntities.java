package he.registry;

import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.entity.WunianGhostEntity;
import he.entity.WuxingGhostEntity;
import he.entity.WushiGhostEntity;
import he.entity.WuwenGhostEntity;
import com.xie.smfs.entity.GhostEntity;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.class_1299;
import net.minecraft.class_1311;
import net.minecraft.class_2378;
import net.minecraft.class_2960;
import net.minecraft.class_4048;
import net.minecraft.class_7923;

/**
 * 实体注册。
 *
 * <h2>为什么不用 {@code GhostAPI#registerCustomGhost}</h2>
 * <b>加载顺序问题</b>：Fabric <b>不保证</b> {@code onInitialize} 按依赖顺序执行。
 * 实测本体 {@code Smfs#onInitialize()} 比本模组晚约 1 秒，那时
 * {@code GhostAPI} 还没 {@code register(...)}，直接调用会拿到 {@code null} 并抛异常。
 *
 * <p>而 {@code registerCustomGhost} 内部做的事只有：
 * <pre>
 *   校验 class 继承 GhostEntity
 *   Registry.register(Registries.ENTITY_TYPE, id,
 *       FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, ctor).dimensions(size).build())
 * </pre>
 * 完全等价于下面这段纯 Fabric 代码，而且<b>不依赖任何本体初始化</b>。
 * 所以实体注册走原生 API，本体的 API 只用于运行期功能（生成 / 映射 / 技能）。
 *
 * @author 长河
 * @license MIT
 */
public final class ModEntities {

	/** 无视鬼。 */
	public static final class_1299<WushiGhostEntity> WUSHI_GHOST = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUSHI_GHOST),
			FabricEntityTypeBuilder.create(class_1311.field_6302, WushiGhostEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.95f))
					.build());

	/** 无闻鬼。 */
	public static final class_1299<WuwenGhostEntity> WUWEN_GHOST = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUWEN_GHOST),
			FabricEntityTypeBuilder.create(class_1311.field_6302, WuwenGhostEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.95f))
					.build());

	/** 无念鬼：无鬼域，索敌半径 24。 */
	public static final class_1299<WunianGhostEntity> WUNIAN_GHOST = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUNIAN_GHOST),
			FabricEntityTypeBuilder.create(class_1311.field_6302, WunianGhostEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.95f))
					.build());

	/** 无形鬼：无鬼域，索敌半径 24，恐怖等级 A。 */
	public static final class_1299<WuxingGhostEntity> WUXING_GHOST = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUXING_GHOST),
			FabricEntityTypeBuilder.create(class_1311.field_6302, WuxingGhostEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.95f))
					.build());

	/** 无我鬼：无鬼域，索敌半径 24，恐怖等级 A。 */
	public static final class_1299<he.entity.WuwoGhostEntity> WUWO_GHOST = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUWO_GHOST),
			FabricEntityTypeBuilder.create(class_1311.field_6302, he.entity.WuwoGhostEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.95f))
					.build());

	/** 意识残响：玩家形状的静止影子。 */
	public static final class_1299<EchoEntity> ECHO = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, "echo"),
			FabricEntityTypeBuilder.create(class_1311.field_17715, EchoEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.8f))
					.trackRangeBlocks(64)
					.build());

	/**
	 * 神域锚：信标域 / 「失去边界」的神域在鬼域附属眼里的域源。
	 *
	 * <p>不渲染、不参与推挤、不可选中；只暴露 guiyu 反射要的那几个
	 * {@code getGhostDomain*} 方法。见 {@link he.god.domain.DomainAnchorEntity}。
	 */
	public static final class_1299<he.god.domain.DomainAnchorEntity> DOMAIN_ANCHOR = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, "domain_anchor"),
			FabricEntityTypeBuilder.<he.god.domain.DomainAnchorEntity>create(
							class_1311.field_17715, he.god.domain.DomainAnchorEntity::new)
					.dimensions(class_4048.method_18385(0.25f, 0.25f))
					.trackRangeBlocks(8)
					.build());

	/** 神胎：虚无神破境里「被记得的你」。 */
	public static final class_1299<he.entity.LegendEntity> LEGEND = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, "legend"),
			FabricEntityTypeBuilder.create(class_1311.field_6302, he.entity.LegendEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.8f))
					.trackRangeBlocks(128)
					.build());

	/** 无我残影：无我之境里拦路的六只影子。 */
	public static final class_1299<he.entity.WuwoEchoEntity> WUWO_ECHO = class_2378.method_10230(
			class_7923.field_41177,
			new class_2960(ExistenceOrNothingness.MOD_ID, "wuwo_echo"),
			FabricEntityTypeBuilder.create(class_1311.field_6302, he.entity.WuwoEchoEntity::new)
					.dimensions(class_4048.method_18385(0.6f, 1.8f))
					.trackRangeBlocks(64)
					.build());

	private ModEntities() {
	}

	/**
	 * 注册默认属性。
	 * <b>缺这一步实体生成后血量 = 0、移速 = 0</b>，表现为站桩且一刀就死。
	 *
	 * <p>这里用 {@link GhostEntity#createGhostAttributes()}——它是纯静态方法，
	 * 不依赖本体是否已完成初始化。
	 */
	public static void registerAttributes() {
		FabricDefaultAttributeRegistry.register(WUSHI_GHOST,
				GhostEntity.createGhostAttributes());
		FabricDefaultAttributeRegistry.register(WUWEN_GHOST,
				GhostEntity.createGhostAttributes());
		FabricDefaultAttributeRegistry.register(WUNIAN_GHOST,
				GhostEntity.createGhostAttributes());
		FabricDefaultAttributeRegistry.register(WUXING_GHOST,
				GhostEntity.createGhostAttributes());
		FabricDefaultAttributeRegistry.register(WUWO_GHOST,
				GhostEntity.createGhostAttributes());
		FabricDefaultAttributeRegistry.register(ECHO,
				EchoEntity.createEchoAttributes());
		FabricDefaultAttributeRegistry.register(WUWO_ECHO,
				he.entity.WuwoEchoEntity.createAttributes());
		FabricDefaultAttributeRegistry.register(LEGEND,
				he.entity.LegendEntity.createAttributes());
	}

	public static void init() {
		ExistenceOrNothingness.LOGGER.info("[{}] 实体注册完成: {} / {} / {} / {} / {} / {} / {}",
				ExistenceOrNothingness.MOD_ID,
				class_7923.field_41177.method_10221(WUSHI_GHOST),
				class_7923.field_41177.method_10221(WUWEN_GHOST),
				class_7923.field_41177.method_10221(WUNIAN_GHOST),
				class_7923.field_41177.method_10221(WUXING_GHOST),
				class_7923.field_41177.method_10221(WUWO_GHOST),
				class_7923.field_41177.method_10221(ECHO),
				class_7923.field_41177.method_10221(WUWO_ECHO));
	}
}
