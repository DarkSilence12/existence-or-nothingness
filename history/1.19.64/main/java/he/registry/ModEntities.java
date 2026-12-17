package he.registry;

import he.ExistenceOrNothingness;
import he.entity.EchoEntity;
import he.entity.GuiXiangEntity;
import he.entity.MemoryEchoEntity;
import he.entity.MemoryItemEntity;
import he.entity.WunianGhostEntity;
import he.entity.WuxingGhostEntity;
import he.entity.WushiGhostEntity;
import he.entity.WuwenGhostEntity;
import he.entity.ZhangHeEntity;
import com.xie.smfs.entity.GhostEntity;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;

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
	public static final EntityType<WushiGhostEntity> WUSHI_GHOST = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUSHI_GHOST),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, WushiGhostEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.95f))
					.build());

	/** 无闻鬼。 */
	public static final EntityType<WuwenGhostEntity> WUWEN_GHOST = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUWEN_GHOST),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, WuwenGhostEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.95f))
					.build());

	/** 无念鬼：无鬼域，索敌半径 24。 */
	public static final EntityType<WunianGhostEntity> WUNIAN_GHOST = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUNIAN_GHOST),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, WunianGhostEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.95f))
					.build());

	/** 无形鬼：无鬼域，索敌半径 24，恐怖等级 A。 */
	public static final EntityType<WuxingGhostEntity> WUXING_GHOST = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUXING_GHOST),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, WuxingGhostEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.95f))
					.build());

	/** 无我鬼：无鬼域，索敌半径 24，恐怖等级 A。 */
	public static final EntityType<he.entity.WuwoGhostEntity> WUWO_GHOST = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.WUWO_GHOST),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, he.entity.WuwoGhostEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.95f))
					.build());

	/** 张和：学校里的单鬼驭鬼者，鬼相的上一任持有者。 */
	public static final EntityType<ZhangHeEntity> ZHANG_HE = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "zhang_he"),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, ZhangHeEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.95f))
					.trackRangeBlocks(64)
					.build());

	/** 野生鬼相：张和死后爆出，黄金容器封印后驯服成现有驾驭物。 */
	public static final EntityType<GuiXiangEntity> GUIXIANG_GHOST = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, ExistenceOrNothingness.GUIXIANG_GHOST),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, GuiXiangEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.95f))
					.trackRangeBlocks(128)
					.build());

	/** 意识残响：玩家形状的静止影子。 */
	public static final EntityType<EchoEntity> ECHO = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "echo"),
			FabricEntityTypeBuilder.create(SpawnGroup.MISC, EchoEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.8f))
					.trackRangeBlocks(64)
					.build());

	/** 记忆里的玩家影子：玩家模型、皮肤、装备，按轨迹回放。 */
	public static final EntityType<MemoryEchoEntity> MEMORY_ECHO = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "memory_echo"),
			FabricEntityTypeBuilder.create(SpawnGroup.MISC, MemoryEchoEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.8f))
					.trackRangeBlocks(128)
					.build());

	/** 记忆里的地面复制品：带记录批次 id，捡起时把数量报给结算账本。 */
	public static final EntityType<MemoryItemEntity> MEMORY_ITEM = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "memory_item"),
			FabricEntityTypeBuilder.<MemoryItemEntity>create(SpawnGroup.MISC, MemoryItemEntity::new)
					.dimensions(EntityDimensions.fixed(0.25f, 0.25f))
					.trackRangeBlocks(64)
					.build());

	/**
	 * 神域锚：信标域 / 「失去边界」的神域在鬼域附属眼里的域源。
	 *
	 * <p>不渲染、不参与推挤、不可选中；只暴露 guiyu 反射要的那几个
	 * {@code getGhostDomain*} 方法。见 {@link he.god.domain.DomainAnchorEntity}。
	 */
	public static final EntityType<he.god.domain.DomainAnchorEntity> DOMAIN_ANCHOR = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "domain_anchor"),
			FabricEntityTypeBuilder.<he.god.domain.DomainAnchorEntity>create(
							SpawnGroup.MISC, he.god.domain.DomainAnchorEntity::new)
					.dimensions(EntityDimensions.fixed(0.25f, 0.25f))
					.trackRangeBlocks(8)
					.build());

	/** 神胎：虚无神破境里「被记得的你」。 */
	public static final EntityType<he.entity.LegendEntity> LEGEND = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "legend"),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, he.entity.LegendEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.8f))
					.trackRangeBlocks(128)
					.build());

	/** 无我残影：无我之境里拦路的六只影子。 */
	public static final EntityType<he.entity.WuwoEchoEntity> WUWO_ECHO = Registry.register(
			Registries.ENTITY_TYPE,
			new Identifier(ExistenceOrNothingness.MOD_ID, "wuwo_echo"),
			FabricEntityTypeBuilder.create(SpawnGroup.MONSTER, he.entity.WuwoEchoEntity::new)
					.dimensions(EntityDimensions.fixed(0.6f, 1.8f))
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
		FabricDefaultAttributeRegistry.register(ZHANG_HE,
				com.xie.smfs.entity.GhostMasterEntity.createGhostMasterAttributes());
		FabricDefaultAttributeRegistry.register(GUIXIANG_GHOST,
				GhostEntity.createGhostAttributes());
		FabricDefaultAttributeRegistry.register(ECHO,
				EchoEntity.createEchoAttributes());
		FabricDefaultAttributeRegistry.register(MEMORY_ECHO,
				EchoEntity.createEchoAttributes());
		FabricDefaultAttributeRegistry.register(WUWO_ECHO,
				he.entity.WuwoEchoEntity.createAttributes());
		FabricDefaultAttributeRegistry.register(LEGEND,
				he.entity.LegendEntity.createAttributes());
	}

	public static void init() {
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 实体注册完成: {} / {} / {} / {} / {} / {} / {} / {} / {} / {}",
				ExistenceOrNothingness.MOD_ID,
				Registries.ENTITY_TYPE.getId(WUSHI_GHOST),
				Registries.ENTITY_TYPE.getId(WUWEN_GHOST),
				Registries.ENTITY_TYPE.getId(WUNIAN_GHOST),
				Registries.ENTITY_TYPE.getId(WUXING_GHOST),
				Registries.ENTITY_TYPE.getId(WUWO_GHOST),
				Registries.ENTITY_TYPE.getId(ECHO),
				Registries.ENTITY_TYPE.getId(MEMORY_ECHO),
				Registries.ENTITY_TYPE.getId(WUWO_ECHO),
				Registries.ENTITY_TYPE.getId(DOMAIN_ANCHOR),
				Registries.ENTITY_TYPE.getId(LEGEND));
		ExistenceOrNothingness.LOGGER.info(
				"[{}] 鬼相获取实体注册完成: {} / {}",
				ExistenceOrNothingness.MOD_ID,
				Registries.ENTITY_TYPE.getId(ZHANG_HE),
				Registries.ENTITY_TYPE.getId(GUIXIANG_GHOST));
	}
}
