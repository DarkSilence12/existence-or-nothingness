package he.entity;

import net.minecraft.entity.EntityType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.world.World;

/**
 * 记忆里的地面复制品。
 *
 * <p>它只比原版掉落物多一个“记录批次 id”。玩家捡起时把「这一批实际进了背包多少件」
 * 报给记忆会话，退出时按这批 id 去目标现实里追溯；不再靠进出背包的差值猜。
 *
 * <p><b>拾取事件不在这里算（1.19.68）</b>：原版 1.20.1
 * {@code ItemEntity.onPlayerCollision} 在整叠被拾走后会先 {@code discard()}、
 * 紧接着 {@code stack.setCount(拾取前的数量)} 把实体栈恢复回去（javap 字节码偏移 80-87）。
 * 因此在 {@code super.onPlayerCollision} 返回之后再算
 * {@code before.getCount() - getStack().getCount()} 恒为 0，整叠拾取永远报不出来，
 * 记忆地面物就没有拿取订单，退出时只会被统一清掉。
 * 现在统一由 {@code he.mixin.PickupMixin} 在 {@code ServerPlayerEntity.sendPickup}
 * HEAD 上报（那一刻 {@code insertStack} 已改写实体栈、原版恢复尚未发生），
 * 计数口径与 {@code MemoryRecorder#onPickup} 完全一致。
 *
 * @author 长河
 * @license MIT
 */
public class MemoryItemEntity extends ItemEntity {

	private String causalId = "";

	public MemoryItemEntity(EntityType<MemoryItemEntity> type, World world) {
		super(type, world);
		this.setNeverDespawn();
	}

	public MemoryItemEntity(World world, double x, double y, double z, ItemStack stack) {
		super(world, x, y, z, stack);
		this.setNeverDespawn();
	}

	public void setCausalId(String causalId) {
		this.causalId = causalId == null ? "" : causalId;
	}

	public String getCausalId() {
		return this.causalId;
	}

	@Override
	public void writeCustomDataToNbt(NbtCompound nbt) {
		super.writeCustomDataToNbt(nbt);
		if (!this.causalId.isEmpty()) {
			nbt.putString("MemoryCausalId", this.causalId);
		}
	}

	@Override
	public void readCustomDataFromNbt(NbtCompound nbt) {
		super.readCustomDataFromNbt(nbt);
		this.causalId = nbt.getString("MemoryCausalId");
	}
}
