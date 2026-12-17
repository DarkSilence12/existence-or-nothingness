package he.god.domain;

import he.compat.GuiyuDomainCompat;
import he.registry.ModEntities;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.world.World;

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
public class DomainAnchorEntity extends Entity {

	/** 没有 guiyu 时的兜底半径。 */
	private static final float DEFAULT_RADIUS = 64.0f;

	private float domainRadius = DEFAULT_RADIUS;
	private float domainLayer = GuiyuDomainCompat.LEVEL_GOD;

	public DomainAnchorEntity(EntityType<? extends DomainAnchorEntity> type, World world) {
		super(type, world);
		this.setNoGravity(true);
		this.setInvulnerable(true);
	}

	public DomainAnchorEntity(World world, double x, double y, double z, float radius) {
		this(ModEntities.DOMAIN_ANCHOR, world);
		this.setPosition(x, y, z);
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
		return domainRadius > 1.0f && !this.isRemoved();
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
	protected void initDataTracker() {
		// 没有需要同步的字段：半径只给服务端的 guiyu 扫描看
	}

	@Override
	protected void readCustomDataFromNbt(NbtCompound nbt) {
		this.domainRadius = nbt.contains("DomainRadius")
				? nbt.getFloat("DomainRadius") : DEFAULT_RADIUS;
		this.domainLayer = nbt.contains("DomainLayer")
				? nbt.getFloat("DomainLayer") : GuiyuDomainCompat.LEVEL_GOD;
	}

	@Override
	protected void writeCustomDataToNbt(NbtCompound nbt) {
		nbt.putFloat("DomainRadius", this.domainRadius);
		nbt.putFloat("DomainLayer", this.domainLayer);
	}

	@Override
	public boolean isCollidable() {
		return false;
	}

	@Override
	public boolean isPushable() {
		return false;
	}

	@Override
	public boolean canHit() {
		return false;
	}

	@Override
	public boolean damage(DamageSource source, float amount) {
		return false;
	}

	@Override
	public boolean isInvulnerableTo(DamageSource source) {
		return true;
	}

	@Override
	public boolean canUsePortals() {
		return false;
	}
}
