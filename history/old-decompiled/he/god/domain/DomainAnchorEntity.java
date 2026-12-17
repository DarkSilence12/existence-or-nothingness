package he.god.domain;

import he.compat.GuiyuDomainCompat;
import he.registry.ModEntities;
import net.minecraft.class_1282;
import net.minecraft.class_1297;
import net.minecraft.class_1299;
import net.minecraft.class_1937;
import net.minecraft.class_2487;

/**
 * 神域锚：一座「真鬼域」的隐形源头。
 *
 * <h2>它是干什么的</h2>
 * 鬼域附属只认三种域源：玩家身上的域效果、<b>带鬼域方法的实体</b>、它自己的摆放域。
 * 信标域和「失去边界」的神域既不该挂在神身上（会把神的域状态搅乱），也不该走
 * 摆放域（会冻结/拉回域内实体，和神域的规则打架）。所以这里用第三种：
 * <b>一只什么都没做的实体</b>，只对外暴露 guiyu 要反射的那几个方法。
 *
 * <p>guiyu 每 2 tick 扫一遍世界里的实体，命中条件写死在
 * {@code GhostDomainSync#isSource} 里（全是大写小写完全一致的方法名）：
 * <pre>
 *   getGhostDomainLevel()   &gt;= 1
 *   getSpiritualStrength()  &gt;  0
 *   isDeadlocked()          &lt;= 0.5
 *   isSuppressed()          &lt;= 0.5
 *   hasGhostDomain()        &gt;  0.5
 *   getGhostDomainRadius()      半径
 *   getGhostDomainColor()       颜色 id（本模组注册的「黑底金边」调色板）
 * </pre>
 * 层数不从这里读，用的是 {@code GhostDomainTier}，所以 {@link DomainAnchors}
 * 还要额外写一笔 {@code GuiyuDomainAPI#setGhostLevel}。
 *
 * <h2>为什么是普通 Entity 而不是生物</h2>
 * guiyu 的推挤 / 域冲突只收 {@code LivingEntity}，普通实体既不会被顶飞、
 * 也不会被别的域 burst 掉，正好符合「神域只跟着神域规则走」。
 *
 * @author 长河
 * @license MIT
 */
public class DomainAnchorEntity extends class_1297 {

	/** 没有 guiyu 时的兜底半径。 */
	private static final float DEFAULT_RADIUS = 64.0f;

	private float domainRadius = DEFAULT_RADIUS;
	private float domainLayer = GuiyuDomainCompat.LEVEL_GOD;

	public DomainAnchorEntity(class_1299<? extends DomainAnchorEntity> type, class_1937 world) {
		super(type, world);
		this.method_5875(true);
		this.method_5684(true);
	}

	public DomainAnchorEntity(class_1937 world, double x, double y, double z, float radius) {
		this(ModEntities.DOMAIN_ANCHOR, world);
		this.method_5814(x, y, z);
		this.domainRadius = radius;
	}

	// ------------------------------------------------------------------
	// guiyu 反射读的那几个方法（名字一个字都不能改）
	// ------------------------------------------------------------------

	public float getGhostDomainLevel() {
		return domainLayer;
	}

	public float getSpiritualStrength() {
		return 1.0f;
	}

	public boolean isDeadlocked() {
		return false;
	}

	public boolean isSuppressed() {
		return false;
	}

	public boolean hasGhostDomain() {
		return domainRadius > 1.0f && !this.method_31481();
	}

	public float getGhostDomainRadius() {
		return domainRadius;
	}

	public String getGhostDomainColor() {
		return GuiyuDomainCompat.PALETTE_ID;
	}

	// ------------------------------------------------------------------
	// 状态
	// ------------------------------------------------------------------

	public void configure(float radius, float layer) {
		this.domainRadius = radius;
		this.domainLayer = layer;
	}

	public float domainRadius() {
		return domainRadius;
	}

	// ------------------------------------------------------------------
	// Entity
	// ------------------------------------------------------------------

	@Override
	protected void method_5693() {
		// 没有需要同步的字段：半径只给服务端的 guiyu 扫描看
	}

	@Override
	protected void method_5749(class_2487 nbt) {
		this.domainRadius = nbt.method_10545("DomainRadius")
				? nbt.method_10583("DomainRadius") : DEFAULT_RADIUS;
		this.domainLayer = nbt.method_10545("DomainLayer")
				? nbt.method_10583("DomainLayer") : GuiyuDomainCompat.LEVEL_GOD;
	}

	@Override
	protected void method_5652(class_2487 nbt) {
		nbt.method_10548("DomainRadius", this.domainRadius);
		nbt.method_10548("DomainLayer", this.domainLayer);
	}

	@Override
	public boolean method_30948() {
		return false;
	}

	@Override
	public boolean method_5810() {
		return false;
	}

	@Override
	public boolean method_5863() {
		return false;
	}

	@Override
	public boolean method_5643(class_1282 source, float amount) {
		return false;
	}

	@Override
	public boolean method_5679(class_1282 source) {
		return true;
	}

	@Override
	public boolean method_5822() {
		return false;
	}
}
