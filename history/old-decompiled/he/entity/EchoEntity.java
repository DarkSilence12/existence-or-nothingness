package he.entity;

import he.bell.BellEcho;
import java.util.UUID;
import net.minecraft.class_1282;
import net.minecraft.class_1299;
import net.minecraft.class_1304;
import net.minecraft.class_1314;
import net.minecraft.class_1657;
import net.minecraft.class_1799;
import net.minecraft.class_1937;
import net.minecraft.class_243;
import net.minecraft.class_2487;
import net.minecraft.class_2940;
import net.minecraft.class_2943;
import net.minecraft.class_2945;
import net.minecraft.class_5132;
import net.minecraft.class_5134;

/**
 * 「意识残响」——我们自己实现的全新实体，一比一复刻原主本尊的外观。
 *
 * <p>为什么不用本体的 {@code PlayerGhostEntity}：
 * <ul>
 *   <li>它带本体的鬼逻辑（灵异强度、鬼域、鬼槽、AI），不是纯粹的“人形影子”；</li>
 *   <li>它的 {@code damage} 完全覆写，Fabric 的 {@code ALLOW_DAMAGE} 不会触发，
 *       隔着残响传伤害只能再写 mixin；</li>
 *   <li>它的渲染器固定 0.5 倍缩放、不画盔甲和手持物。</li>
 * </ul>
 *
 * <p>本实体只做三件事：站着、被看见、被打。它的外观（皮肤 UUID、名字、装备、
 * 姿势）在召唤时从本尊快照复制；AI 关闭、无重力、不移动、不会攻击。
 *
 * @author 长河
 * @license MIT
 */
public class EchoEntity extends class_1314 implements EchoAppearance {

	private static final class_2940<String> TARGET_UUID =
			class_2945.method_12791(EchoEntity.class, class_2943.field_13326);
	private static final class_2940<String> TARGET_NAME =
			class_2945.method_12791(EchoEntity.class, class_2943.field_13326);

	public EchoEntity(class_1299<? extends EchoEntity> type, class_1937 world) {
		super(type, world);
		this.method_5875(true);
		this.method_5971();
		this.method_5803(true);
	}

	public static class_5132.class_5133 createEchoAttributes() {
		return class_1314.method_26828()
				.method_26868(class_5134.field_23716, 100.0D)
				.method_26868(class_5134.field_23719, 0.0D)
				.method_26868(class_5134.field_23718, 1.0D);
	}

	@Override
	protected void method_5693() {
		super.method_5693();
		this.field_6011.method_12784(TARGET_UUID, "");
		this.field_6011.method_12784(TARGET_NAME, "");
	}

	@Override
	protected void method_5959() {
		// 静止影子：没有任何 AI 目标
	}

	@Override
	public void method_5773() {
		super.method_5773();
		if (!this.method_37908().field_9236 && this.isStaticEcho()) {
			this.method_18799(class_243.field_1353);
			this.method_5977(true);
		}
	}

	/** 是不是「站着不动的影子」。 */
	protected boolean isStaticEcho() {
		return true;
	}

	/**
	 * 挨打时要不要把伤害传导给本尊。
	 *
	 * <p>无我之境里的拦路残影是真正的 {@code GhostEntity}（灵异强度），
	 * 不再走这套回声伤害流程，所以这里只在死档点虚影 / 意识残响上生效。
	 */
	protected boolean forwardsEchoDamage() {
		return true;
	}

	/**
	 * 残响挨打：先把伤害传给本尊，再走正常受伤流程。
	 *
	 * <p>必须放在 {@code damage} 里，不能只挂 {@code ALLOW_DAMAGE}——
	 * 那个事件有人先返回 false 就会短路，后面的监听器直接不执行。
	 */
	@Override
	public boolean method_5643(class_1282 source, float amount) {
		if (!this.method_37908().field_9236 && this.forwardsEchoDamage()) {
			BellEcho.forwardEchoDamage(this, source, amount);
		}
		return super.method_5643(source, amount);
	}

	@Override
	public boolean method_5810() {
		return false;
	}

	/** 召唤时复制本尊的装备；之后固定不变。 */
	public void copyEquipmentFrom(class_1657 player) {
		if (player == null) {
			return;
		}
		for (class_1304 slot : new class_1304[]{
				class_1304.field_6173, class_1304.field_6171,
				class_1304.field_6169, class_1304.field_6174, class_1304.field_6172, class_1304.field_6166}) {
			class_1799 stack = player.method_6118(slot);
			this.method_5673(slot, stack.method_7960() ? class_1799.field_8037 : stack.method_7972());
		}
	}

	public void setTargetPlayer(UUID uuid, String name) {
		this.field_6011.method_12778(TARGET_UUID, uuid == null ? "" : uuid.toString());
		this.field_6011.method_12778(TARGET_NAME, name == null ? "" : name);
	}

	public UUID getTargetUuid() {
		try {
			String value = this.field_6011.method_12789(TARGET_UUID);
			return value == null || value.isEmpty() ? null : UUID.fromString(value);
		} catch (Throwable ignored) {
			return null;
		}
	}

	public String getTargetName() {
		String value = this.field_6011.method_12789(TARGET_NAME);
		return value == null ? "" : value;
	}

	@Override
	public void method_5652(class_2487 nbt) {
		super.method_5652(nbt);
		nbt.method_10582("EchoTarget", this.field_6011.method_12789(TARGET_UUID));
		nbt.method_10582("EchoName", this.field_6011.method_12789(TARGET_NAME));
	}

	@Override
	public void method_5749(class_2487 nbt) {
		super.method_5749(nbt);
		if (nbt.method_10545("EchoTarget")) {
			this.field_6011.method_12778(TARGET_UUID, nbt.method_10558("EchoTarget"));
		}
		if (nbt.method_10545("EchoName")) {
			this.field_6011.method_12778(TARGET_NAME, nbt.method_10558("EchoName"));
		}
	}
}
