package he.entity;

import he.skill.memory.MemoryRecorder;
import he.skill.memory.MemorySegment;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.UUID;

/**
 * 记忆里的玩家影子。
 *
 * <p>它继承 {@link EchoEntity}，所以直接复用玩家模型、皮肤、盔甲和手持物渲染；
 * 服务端按 {@link MemorySegment.Track} 的 10Hz 轨迹点插值移动、转向、切换姿态，
 * 并在动作点上挥手。它没有 AI、没有碰撞、不会掉血，也不会影响现实。
 *
 * <p>F14/N6：回放播完就冻结在轨迹的最后一帧，不再按 60 秒一段循环重播，
 * 免得同一段影子无限重复走路。
 *
 * @author 长河
 * @license MIT
 */
public class MemoryEchoEntity extends EchoEntity {

	private MemorySegment segment;
	private MemorySegment.Track track;
	private int originX;
	private int originY;
	private int originZ;
	private int age;
	private int frameIndex;
	private int gearIndex = -1;
	private int actionIndex;
	private int loop = -1;
	private int appliedGear = -1;
	private int lastFlags;
	private double prevX;
	private double prevY;
	private double prevZ;
	/** 显式结束标记：播完末帧 / 被强制死亡兜底后置 true，此后不再写任何位移。 */
	private boolean finished;

	public MemoryEchoEntity(EntityType<? extends EchoEntity> type, World world) {
		super(type, world);
		this.setNoGravity(true);
		this.noClip = true;
		this.setInvulnerable(true);
		// 自标记为记忆回放体：即使有入口只认命令标签，也能被 EchoEntity.isMemoryReplay 跳过。
		this.addCommandTag(EchoEntity.REPLAY_TAG);
		this.setCustomNameVisible(true);
		this.setPersistent();
		// 回放体只负责走位和挥手，不能捡东西、不能碰容器。
		// 它一旦能拾取，记忆里地上的复制品会被影子一点点吸走，看起来像影子在开箱。
		this.setCanPickUpLoot(false);
		this.setAiDisabled(true);
		// 回放换手/换装备只是换渲染，不许把旧装备当成生物战利品掉出来。
		for (EquipmentSlot slot : EquipmentSlot.values()) {
			this.setEquipmentDropChance(slot, 0.0f);
		}
	}

	@Override
	protected boolean isStaticEcho() {
		return false;
	}

	@Override
	public boolean damage(DamageSource source, float amount) {
		// 任何伤害都不结算：影子只负责演出。
		return false;
	}

	/**
	 * 记忆影子是纯演出实体，任何来源都不能把它写成 0 血 / 尸体。
	 *
	 * <p>夹到 [1, getMaxHealth()]；{@code max<=0}（含 NaN）时不写。
	 * 初始化期风险：{@code LivingEntity} 构造函数会在属性容器就绪后调用一次
	 * {@code setHealth(getMaxHealth())}，本实体注册上限为 100（见 ModEntities），
	 * 正常构造不受影响；{@code max<=0} 的守卫只为属性被外部压到 0/负值的极端情况兜底，
	 * 此时直接跳过本次写入，避免 clamp 出 0 或把异常带进初始化。本方法不递归、不触发死亡流程。
	 */
	@Override
	public void setHealth(float health) {
		float max = this.getMaxHealth();
		if (!(max > 0.0F)) {
			return;
		}
		float value = Float.isNaN(health) ? 1.0F : health;
		super.setHealth(MathHelper.clamp(value, 1.0F, max));
	}

	/**
	 * 任何来源的 {@code kill()} 都不许让影子进入死亡流程（vanilla kill 内部走
	 * {@code damage(genericKill, MAX_VALUE)}，本类 damage 已直接 return false；这里再显式兜底）：
	 * 只标记 finished 并冻结末帧，不调 super.kill、不 onDeath、不 remove。
	 */
	@Override
	public void kill() {
		this.finishReplay();
	}

	/**
	 * 死亡兜底：即使有路径绕过 damage / setHealth 直接触发 onDeath，也不调 super
	 * （不掉落、不发死亡状态包、不进入死亡计时、不移除），只进入 finished 冻结。
	 */
	@Override
	public void onDeath(DamageSource source) {
		this.finishReplay();
	}

	@Override
	public boolean isPushable() {
		return false;
	}

	@Override
	public void setTargetPlayer(UUID uuid, String name) {
		super.setTargetPlayer(uuid, name);
		if (name != null && !name.isEmpty()) {
			this.setCustomName(Text.literal(name));
			this.setCustomNameVisible(true);
		}
	}

	/** 绑定一段轨迹；必须在服务端 spawn 前调用。 */
	public void bind(MemorySegment segment, MemorySegment.Track track,
			int originX, int originY, int originZ) {
		this.segment = segment;
		this.track = track;
		this.originX = originX;
		this.originY = originY;
		this.originZ = originZ;
		this.age = 0;
		this.frameIndex = 0;
		this.gearIndex = -1;
		this.actionIndex = 0;
		this.loop = -1;
		this.appliedGear = -1;
		this.finished = false;
		if (track != null) {
			try {
				this.setTargetPlayer(UUID.fromString(track.uuid), track.name);
			} catch (RuntimeException ignored) {
				this.setTargetPlayer(null, track.name);
			}
			if (!track.frames.isEmpty()) {
				MemorySegment.Frame first = track.frames.get(0);
				this.setPosition(originX + first.x, originY + first.y, originZ + first.z);
				this.prevX = this.getX();
				this.prevY = this.getY();
				this.prevZ = this.getZ();
				this.setYaw(first.yaw);
				this.setBodyYaw(first.yaw);
				this.setHeadYaw(first.yaw);
				this.setPitch(first.pitch);
			}
		}
	}

	@Override
	public void tick() {
		// 已结束（播完末帧 / 被强制冻结）：直接返回，不再走 super.tick 的任何位移，彻底停在末帧。
		if (this.finished) {
			return;
		}
		// 硬保护：任何路径把血量弄到 0、或进入死亡计时，都立刻恢复末帧姿态并冻结，
		// 绝不允许「死在地上还继续 setPosition 跑轨迹」。
		if (this.isDead() || this.getHealth() <= 0.0F || this.deathTime > 0) {
			if (this.deathTime > 0) {
				this.deathTime = 0;
			}
			if (this.getHealth() <= 0.0F) {
				this.setHealth(1.0F);
			}
			// onDeath 可能已把姿态改成 DYING：用最后一帧记录的 flags 恢复成末帧姿态。
			this.applyPose(this.lastFlags);
			this.finishReplay();
			return;
		}
		super.tick();
		if (this.getWorld().isClient || this.track == null || this.track.frames.isEmpty()) {
			return;
		}
		this.replay();
	}

	/**
	 * 显式结束回放并冻结末帧：清掉轨迹引用（杜绝后续插值 / 位移）、清零速度；
	 * 位置 / 朝向 / 姿态保持最后一次 replay 写入的值。幂等。
	 */
	private void finishReplay() {
		if (this.finished) {
			return;
		}
		this.finished = true;
		this.track = null;
		this.setVelocity(Vec3d.ZERO);
	}

	private void replay() {
		// 入口兜底：finished 后绝不允许再写 setPosition / setVelocity。
		if (this.finished) {
			return;
		}
		// F14/N6：轨迹播完就冻结在末帧，不再按 60 秒一段循环重播。
		// 原来的 age % segmentTicks 循环会让 120 秒的会话把同一段路走两遍，
		// 看起来像影子在原地打转；这里直接用 age 夹到末帧 tick，后面一直停在末帧。
		int endTick = Math.max(0, this.track.frames.get(this.track.frames.size() - 1).t);
		int t = Math.min(Math.max(0, this.age), endTick);
		// 单次回放不会回头重放，帧索引只前进；keep 这段逻辑只为兼容 age 回退（不应发生）。
		if (this.loop != 0) {
			// 第一次进入回放：清空上一次的帧/装备/动作游标。
			this.loop = 0;
			this.frameIndex = 0;
			this.gearIndex = -1;
			this.actionIndex = 0;
			this.appliedGear = -1;
		}

		MemorySegment.Frame from = this.frameAt(t);
		MemorySegment.Frame to = this.nextFrame();
		float alpha = 0.0f;
		if (to != from) {
			int span = to.t - from.t;
			alpha = span <= 0 ? 0.0f : MathHelper.clamp((t - from.t) / (float) span, 0.0f, 1.0f);
		}
		double x = this.originX + MathHelper.lerp(alpha, from.x, to.x);
		double y = this.originY + MathHelper.lerp(alpha, from.y, to.y);
		double z = this.originZ + MathHelper.lerp(alpha, from.z, to.z);
		float yaw = from.yaw + MathHelper.wrapDegrees(to.yaw - from.yaw) * alpha;
		float pitch = MathHelper.lerp(alpha, from.pitch, to.pitch);

		this.setPosition(x, y, z);
		this.setYaw(yaw);
		this.setBodyYaw(yaw);
		this.setHeadYaw(yaw);
		this.setPitch(pitch);
		this.setVelocity(new Vec3d(x - this.prevX, y - this.prevY, z - this.prevZ));
		this.prevX = x;
		this.prevY = y;
		this.prevZ = z;

		this.lastFlags = from.flags;
		this.applyPose(from.flags);
		this.applyGear(t);
		this.applyActions(t);
		this.age++;
		// 显式末帧冻结：age 到达末帧 tick 后，最后一帧已在上面写入；下一 tick 起 finished，
		// 不再每 tick 重写 setPosition/setVelocity（原实现靠 age 夹取反复写同一帧）。
		if (this.age >= endTick) {
			this.finishReplay();
		}
	}

	private MemorySegment.Frame frameAt(int t) {
		while (this.frameIndex + 1 < this.track.frames.size()
				&& this.track.frames.get(this.frameIndex + 1).t <= t) {
			this.frameIndex++;
		}
		while (this.frameIndex > 0 && this.track.frames.get(this.frameIndex).t > t) {
			this.frameIndex--;
		}
		return this.track.frames.get(this.frameIndex);
	}

	private MemorySegment.Frame nextFrame() {
		int next = Math.min(this.frameIndex + 1, this.track.frames.size() - 1);
		return this.track.frames.get(next);
	}

	private void applyPose(int flags) {
		if ((flags & MemorySegment.FLAG_SLEEP) != 0) {
			this.setPose(EntityPose.SLEEPING);
		} else if ((flags & MemorySegment.FLAG_SWIM) != 0) {
			this.setPose(EntityPose.SWIMMING);
		} else if ((flags & MemorySegment.FLAG_GLIDE) != 0) {
			this.setPose(EntityPose.FALL_FLYING);
		} else if ((flags & MemorySegment.FLAG_SNEAK) != 0) {
			this.setPose(EntityPose.CROUCHING);
		} else {
			this.setPose(EntityPose.STANDING);
		}
		this.setSprinting((flags & MemorySegment.FLAG_SPRINT) != 0);
		this.setInvisible((flags & MemorySegment.FLAG_INVISIBLE) != 0);
	}

	private void applyGear(int t) {
		if (this.track.gear.isEmpty()) {
			return;
		}
		if (this.gearIndex < 0) {
			this.gearIndex = 0;
		}
		while (this.gearIndex + 1 < this.track.gear.size()
				&& this.track.gear.get(this.gearIndex + 1).t <= t) {
			this.gearIndex++;
		}
		if (this.appliedGear == this.gearIndex) {
			return;
		}
		this.appliedGear = this.gearIndex;
		MemorySegment.Gear gear = this.track.gear.get(this.gearIndex);
		this.equipStack(EquipmentSlot.MAINHAND, parse(gear.main));
		this.equipStack(EquipmentSlot.OFFHAND, parse(gear.off));
		this.equipStack(EquipmentSlot.HEAD, parse(gear.head));
		this.equipStack(EquipmentSlot.CHEST, parse(gear.chest));
		this.equipStack(EquipmentSlot.LEGS, parse(gear.legs));
		this.equipStack(EquipmentSlot.FEET, parse(gear.feet));
		// MobEntity.equipStack 会把掉落率重新设成默认值，这里每换一次再压回 0。
		for (EquipmentSlot slot : EquipmentSlot.values()) {
			this.setEquipmentDropChance(slot, 0.0f);
		}
	}

	private void applyActions(int t) {
		while (this.actionIndex < this.track.actions.size()
				&& this.track.actions.get(this.actionIndex).t <= t) {
			MemorySegment.Action action = this.track.actions.get(this.actionIndex++);
			if (action.type != MemoryRecorder.ACTION_SWING
					&& action.type != MemoryRecorder.ACTION_USE
					&& action.type != MemoryRecorder.ACTION_ATTACK
					&& action.type != MemoryRecorder.ACTION_BREAK) {
				continue;
			}
			Hand hand = action.hand == 1 ? Hand.OFF_HAND : Hand.MAIN_HAND;
			this.swingHand(hand);
			if (this.getWorld() instanceof ServerWorld serverWorld) {
				serverWorld.sendEntityStatus(this, (byte) (hand == Hand.OFF_HAND ? 3 : 1));
			}
		}
	}

	private static ItemStack parse(String snbt) {
		if (snbt == null || snbt.isEmpty()) {
			return ItemStack.EMPTY;
		}
		try {
			return ItemStack.fromNbt(StringNbtReader.parse(snbt));
		} catch (Exception ignored) {
			return ItemStack.EMPTY;
		}
	}
}
