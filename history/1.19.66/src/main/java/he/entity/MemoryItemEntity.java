package he.entity;

import he.skill.memory.MemoryInvasion;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.world.World;

/**
 * 记忆里的地面复制品。
 *
 * <p>它只比原版掉落物多一个“记录批次 id”。玩家捡起时先把减少了多少件
 * 报给记忆会话，退出时按这批 id 去目标现实里追溯；不再靠进出背包的差值猜。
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
	public void onPlayerCollision(PlayerEntity player) {
		if (this.getWorld().isClient || !(player instanceof ServerPlayerEntity serverPlayer)) {
			super.onPlayerCollision(player);
			return;
		}
		ItemStack before = this.getStack().copy();
		super.onPlayerCollision(player);
		int picked = before.getCount() - this.getStack().getCount();
		if (picked > 0 && !this.causalId.isEmpty()) {
			MemoryInvasion.onMemoryItemPicked(serverPlayer, this.causalId, picked);
		}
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
