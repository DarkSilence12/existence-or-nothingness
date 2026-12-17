package he.entity;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import he.god.GodRitual;
import java.util.UUID;
import net.minecraft.class_1293;
import net.minecraft.class_1294;
import net.minecraft.class_1299;
import net.minecraft.class_1657;
import net.minecraft.class_1937;
import net.minecraft.class_2398;
import net.minecraft.class_243;
import net.minecraft.class_2487;
import net.minecraft.class_2940;
import net.minecraft.class_2943;
import net.minecraft.class_2945;
import net.minecraft.class_3218;
import net.minecraft.class_3222;
import net.minecraft.class_3532;
import net.minecraft.class_5132;
import net.minecraft.class_5134;

/**
 * 神胎 —— 虚无神破境里那具「被记得的你」。
 *
 * <p>它不是一个新规则，而是把仪式里现成的几样东西拼起来：
 * 理论神格（名）+ 喂进去的五鬼（实）+ 三座碑的确认。它没有意识，
 * 所以按规则行动：追着仪式主、抢「此刻的你」、抹记录。
 *
 * <p>三幕数值按设计表 ×10（抗性 ×3）：
 * <pre>
 *   stage 0  40,000 / 600  / 300
 *   stage 1  60,000 / 750  / 400
 *   stage 2  90,000 / 900  / 550
 *   stage 3 120,000 / 1050 / 700   （无我之境，喂最后两只前）
 *   stage 4 150,000 / 1200 / 850   （五鬼归一完成）
 * </pre>
 *
 * @author 长河
 * @license MIT
 */
public class LegendEntity extends GhostEntity implements EchoAppearance {

	private static final int ATTACK_INTERVAL = 20;
	private static final int SPECIAL_INTERVAL = 120;
	private static final double TOUCH_RANGE = 3.6;
	private static final double CHASE_SPEED = 0.30;
	private static final double SEARCH_RADIUS = 48.0;

	private static final int[] STRENGTH = {40_000, 60_000, 90_000, 120_000, 150_000};
	private static final int[] RESISTANCE = {600, 750, 900, 1_050, 1_200};
	private static final int[] DAMAGE = {300, 400, 550, 700, 850};

	private static final class_2940<String> TARGET_UUID =
			class_2945.method_12791(LegendEntity.class, class_2943.field_13326);
	private static final class_2940<String> TARGET_NAME =
			class_2945.method_12791(LegendEntity.class, class_2943.field_13326);

	private int attackCooldown;
	private int specialCooldown;
	private int deadTicks;
	private int stage;
	private boolean deadNotified;

	public LegendEntity(class_1299<? extends GhostEntity> type, class_1937 world) {
		super(type, world,
				/* hasGhostDomain       */ false,
				/* ghostDomainLevel     */ 0,
				/* ghostDomainRadius    */ 0.0,
				/* terrorLevel          */ 'S',
				/* maxSpiritualStrength */ STRENGTH[0],
				/* spiritualDamage      */ DAMAGE[0],
				/* spiritualResistance  */ RESISTANCE[0],
				/* recoveryFactor       */ 0.0f);
		this.ghostLevel = 10;
		this.attackCooldown = 20;
		this.specialCooldown = SPECIAL_INTERVAL;
		this.method_5971();
		this.method_5803(false);
		this.setGhostBehaviorsEnabled(false);
		this.setKillingRulesEnabled(false);
		this.setEnableChaseAfterRule(false);

		setAttribute(class_5134.field_23716, STRENGTH[0]);
		setAttribute(class_5134.field_23719, CHASE_SPEED);
		setAttribute(class_5134.field_23721, DAMAGE[0]);
		setAttribute(class_5134.field_23717, SEARCH_RADIUS);
		setAttribute(class_5134.field_23718, 1.0);
	}

	public static class_5132.class_5133 createAttributes() {
		return GhostEntity.createGhostAttributes()
				.method_26868(class_5134.field_23716, STRENGTH[0])
				.method_26868(class_5134.field_23719, CHASE_SPEED)
				.method_26868(class_5134.field_23721, DAMAGE[0])
				.method_26868(class_5134.field_23717, SEARCH_RADIUS)
				.method_26868(class_5134.field_23718, 1.0);
	}

	private void setAttribute(net.minecraft.class_1320 attribute, double value) {
		var instance = this.method_5996(attribute);
		if (instance != null) {
			instance.method_6192(value);
		}
	}

	@Override
	protected void method_5959() {
		// 不用本体 AI：追击与出手由 tick 自己判，免得寻路把它带沟里
	}

	@Override
	public boolean shouldAttackPlayer(class_1657 player) {
		return false;
	}

	@Override
	protected void method_5693() {
		super.method_5693();
		this.field_6011.method_12784(TARGET_UUID, "");
		this.field_6011.method_12784(TARGET_NAME, "");
	}

	// ------------------------------------------------------------------
	// 目标 / 阶段
	// ------------------------------------------------------------------

	public void setTargetPlayer(UUID uuid, String name) {
		this.field_6011.method_12778(TARGET_UUID, uuid == null ? "" : uuid.toString());
		this.field_6011.method_12778(TARGET_NAME, name == null ? "" : name);
	}

	@Override
	public UUID getTargetUuid() {
		try {
			String value = this.field_6011.method_12789(TARGET_UUID);
			return value == null || value.isEmpty() ? null : UUID.fromString(value);
		} catch (Throwable ignored) {
			return null;
		}
	}

	@Override
	public String getTargetName() {
		String value = this.field_6011.method_12789(TARGET_NAME);
		return value == null ? "" : value;
	}

	/** 0..4，对应设计表的五档。 */
	public void setStage(int value) {
		this.stage = class_3532.method_15340(value, 0, STRENGTH.length - 1);
		this.deadNotified = false;
		try {
			setDeadlocked(false);
			// 先抬上限，再写当前值：否则会被上一档的血量上限夹住
			setAttribute(class_5134.field_23716, STRENGTH[this.stage]);
			setAttribute(class_5134.field_23721, DAMAGE[this.stage]);
			setSpiritualResistance(RESISTANCE[this.stage]);
			setSpiritualDamage(DAMAGE[this.stage]);
			setSpiritualStrength(STRENGTH[this.stage]);
			method_6033(STRENGTH[this.stage]);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 神胎阶段设置失败 stage={}",
					ExistenceOrNothingness.MOD_ID, this.stage, t);
		}
	}

	/** 刚完整 / 刚复活时给玩家一点叠层时间。 */
	public void grace() {
		this.attackCooldown = 100;
		this.specialCooldown = 200;
	}

	public int stage() {
		return stage;
	}

	// ------------------------------------------------------------------
	// tick
	// ------------------------------------------------------------------

	@Override
	public void method_5773() {
		super.method_5773();
		if (this.method_37908().field_9236) {
			return;
		}
		if (this.attackCooldown > 0) {
			this.attackCooldown--;
		}
		if (this.specialCooldown > 0) {
			this.specialCooldown--;
		}

		// 强度归零：本体已经标了死机，这里停住并通知仪式
		if (this.isDeadlocked() || this.getSpiritualStrength() <= 0) {
			this.method_18799(class_243.field_1353);
			if (!this.deadNotified) {
				this.deadNotified = true;
				GodRitual.onLegendDeadlocked(this);
			}
			this.deadTicks++;
			return;
		}
		this.deadTicks = 0;

		if (this.method_37908() instanceof class_3218 world && this.field_6012 % 4 == 0) {
			world.method_14199(class_2398.field_22246,
					this.method_23317(), this.method_23323(0.6), this.method_23321(), 2, 0.25, 0.5, 0.25, 0.01);
		}

		class_3222 target = findTarget();
		if (target == null) {
			this.method_18799(class_243.field_1353);
			return;
		}
		double dx = target.method_23317() - this.method_23317();
		double dz = target.method_23321() - this.method_23321();
		double dist = Math.sqrt(dx * dx + dz * dz);
		// 被墙卡住 / 拉太远：直接挪到目标旁边，免得被地形赖掉
		if (dist > 24.0 && this.field_6012 % 40 == 0) {
			this.method_20620(target.method_23317() + 1.0, target.method_23318(), target.method_23321() + 1.0);
			this.method_18799(class_243.field_1353);
			return;
		}
		if (dist > TOUCH_RANGE) {
			this.method_18800(dx / dist * CHASE_SPEED, this.method_18798().field_1351, dz / dist * CHASE_SPEED);
			this.field_6037 = true;
			float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
			this.method_36456(yaw);
			this.method_5847(yaw);
			this.method_5636(yaw);
		} else {
			this.method_18799(class_243.field_1353);
			if (this.attackCooldown <= 0) {
				this.attackCooldown = ATTACK_INTERVAL;
				boolean hit = this.method_6121(target);
				// 无我之境里伤害被维度取消，但「抹记录」照样要结算
				if (hit || GodRitual.inFinale()) {
					GodRitual.onLegendAttack(target, this);
				}
			}
		}

		if (this.specialCooldown <= 0) {
			this.specialCooldown = SPECIAL_INTERVAL;
			special(target);
		}
	}

	/** 每 6 秒：一次规则层面的事（失明 / 抹记录）。 */
	private void special(class_3222 target) {
		try {
			if (GodRitual.inFinale()) {
				// 无我之境：不靠血量，靠抹记录
				GodRitual.onLegendErase(target);
			} else {
				target.method_6092(new class_1293(
						class_1294.field_5919, 60, 0, false, false, false));
				target.method_6092(new class_1293(
						class_1294.field_5909, 60, 1, false, false, false));
			}
			if (this.method_37908() instanceof class_3218 world) {
				world.method_43128(null, this.method_23317(), this.method_23318(), this.method_23321(),
						net.minecraft.class_3417.field_38075,
						net.minecraft.class_3419.field_15251, 0.6f, 0.4f);
			}
		} catch (Throwable ignored) {
			// 目标刚好下线
		}
	}

	private class_3222 findTarget() {
		UUID id = getTargetUuid();
		if (id == null || !(this.method_37908() instanceof class_3218 world)) {
			return null;
		}
		try {
			class_1657 player = world.method_18470(id);
			return player instanceof class_3222 serverPlayer && serverPlayer.method_5805()
					? serverPlayer : null;
		} catch (Throwable ignored) {
			return null;
		}
	}

	// ------------------------------------------------------------------
	// NBT
	// ------------------------------------------------------------------

	@Override
	public void method_5652(class_2487 nbt) {
		super.method_5652(nbt);
		nbt.method_10582("LegendTarget", this.field_6011.method_12789(TARGET_UUID));
		nbt.method_10582("LegendName", this.field_6011.method_12789(TARGET_NAME));
		nbt.method_10569("LegendStage", stage);
	}

	@Override
	public void method_5749(class_2487 nbt) {
		super.method_5749(nbt);
		if (nbt.method_10545("LegendTarget")) {
			this.field_6011.method_12778(TARGET_UUID, nbt.method_10558("LegendTarget"));
		}
		if (nbt.method_10545("LegendName")) {
			this.field_6011.method_12778(TARGET_NAME, nbt.method_10558("LegendName"));
		}
		if (nbt.method_10545("LegendStage")) {
			setStage(nbt.method_10550("LegendStage"));
		}
	}

	/** 被仪式丢弃时不掉任何东西。 */
	@Override
	public boolean method_5947() {
		return true;
	}

	@Override
	public boolean method_5974(double distanceSquared) {
		return false;
	}

	/** 不让别的模组把它当成普通生物清掉。 */
	@Override
	public boolean method_5679(net.minecraft.class_1282 source) {
		if (source.method_5529() instanceof class_3222 player
				&& GodRitual.isRitualOwner(player)) {
			return false;
		}
		return true;
	}
}
