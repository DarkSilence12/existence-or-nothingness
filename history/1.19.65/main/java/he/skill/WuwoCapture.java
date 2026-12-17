package he.skill;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无我鬼代打 · 自动关押。
 *
 * <h2>行为</h2>
 * <p>代打（V 失我 / G 丢失自我 / 60 秒丢失自我）每次挥击之后检查目标：
 * <b>只要它是一只鬼实体</b>，而且玩家背包里正好有空黄金容器，
 * 就直接用容器把它关进去——不看它有没有被压制、有没有棺材钉、是不是死机，
 * 也不管它是有主的玩家鬼、鬼童、高大男尸、罗千还是鬼差。
 *
 * <h2>怎么绕过本体的限制</h2>
 * <p>本体 {@code GoldenContainerItem#useOnEntity} 会拒绝上面这些类型和未压制状态；
 * 这里直接调它内部的 {@code captureGhost}（见 {@link GoldenContainerBridge}），
 * NBT 保存 / 实体移除 / 任务 / 成就 / 声望仍然走同一套原生逻辑。
 *
 * <h2>为什么分成两个类</h2>
 * <p>{@code GoldenContainerItem} 只在较新的本体里存在。这里只做
 * {@code Class.forName} 探测，真正碰类的是 {@link GoldenContainerBridge}；
 * 探测失败就整个机制静默跳过，旧本体会连类都不加载。
 *
 * @author 长河
 * @license MIT
 */
public final class WuwoCapture {

	/**
	 * 同一玩家两次自动关押的最小间隔。
	 *
	 * <p>代打是 0.5 秒（10 tick）一击，这里取 400ms 比它略短：
	 * 每一次命中只要背包里还有空容器，就能收一只，不会因为毫秒差漏掉。
	 */
	private static final long COOLDOWN_MS = 400L;

	/** 黄金容器类是否探测过 / 是否存在。 */
	private static boolean probed;
	private static boolean available;

	/** uuid -> 下次可关押的时间戳。 */
	private static final Map<UUID, Long> NEXT_READY = new HashMap<>();

	private WuwoCapture() {
	}

	/** 关押结果：成功 / 没有空容器 / 其它失败。 */
	public enum CaptureResult {
		SUCCESS,
		NO_CONTAINER,
		FAILED
	}

	/**
	 * 代打命中后调用：是鬼就关。
	 *
	 * @return 是否真的关押成功
	 */
	public static boolean tryCapture(ServerPlayerEntity player, LivingEntity target) {
		return capture(player, target,
				"msg.existence_or_nothingness.wuwo.capture", "无我代打") == CaptureResult.SUCCESS;
	}

	/**
	 * 神域关押：和代打走完全同一条「无条件关押」通道，只是提示与日志换成神域的说法。
	 */
	public static CaptureResult captureForDomain(ServerPlayerEntity player, LivingEntity target) {
		return capture(player, target,
				"msg.existence_or_nothingness.god.capture", "神域");
	}

	private static CaptureResult capture(ServerPlayerEntity player, LivingEntity target,
										 String messageKey, String source) {
		if (player == null || !(target instanceof GhostEntity ghost) || !ghost.isAlive()) {
			return CaptureResult.FAILED;
		}
		if (!probe()) {
			return CaptureResult.FAILED;
		}
		long now = System.currentTimeMillis();
		Long readyAt = NEXT_READY.get(player.getUuid());
		if (readyAt != null && readyAt > now) {
			return CaptureResult.FAILED;
		}
		ItemStack container = findEmptyContainer(player);
		if (container == null) {
			return CaptureResult.NO_CONTAINER;
		}
		boolean captured;
		try {
			captured = GoldenContainerBridge.capture(container, player, ghost);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] {}关押失败",
					ExistenceOrNothingness.MOD_ID, source, t);
			return CaptureResult.FAILED;
		}
		if (!captured) {
			return CaptureResult.FAILED;
		}
		NEXT_READY.put(player.getUuid(), now + COOLDOWN_MS);
		afterCapture(player, ghost, messageKey, source);
		return CaptureResult.SUCCESS;
	}

	/** 主手 → 副手 → 背包，找第一个空的黄金容器。 */
	private static ItemStack findEmptyContainer(ServerPlayerEntity player) {
		try {
			ItemStack main = player.getMainHandStack();
			if (GoldenContainerBridge.isEmptyContainer(main)) {
				return main;
			}
			ItemStack off = player.getOffHandStack();
			if (GoldenContainerBridge.isEmptyContainer(off)) {
				return off;
			}
			var inventory = player.getInventory();
			for (int i = 0; i < inventory.size(); i++) {
				ItemStack stack = inventory.getStack(i);
				if (GoldenContainerBridge.isEmptyContainer(stack)) {
					return stack;
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 扫描黄金容器失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
		return null;
	}

	private static void afterCapture(ServerPlayerEntity player, GhostEntity ghost,
									 String messageKey, String source) {
		String name = ghost.getName().getString();
		player.sendMessage(Text.translatable(messageKey, name), true);
		if (player.getWorld() instanceof ServerWorld world) {
			world.playSound(null, player.getX(), player.getY(), player.getZ(),
					SoundEvents.BLOCK_CHAIN_PLACE, SoundCategory.PLAYERS, 1.0f, 0.6f);
			world.spawnParticles(ParticleTypes.CRIT,
					ghost.getX(), ghost.getBodyY(0.6), ghost.getZ(),
					24, 0.4, 0.6, 0.4, 0.15);
		}
		ExistenceOrNothingness.LOGGER.info("[{}] {}替 {} 关押了 {}",
				ExistenceOrNothingness.MOD_ID, source, player.getName().getString(), name);
	}

	/** 探测本体有没有黄金容器。 */
	private static boolean probe() {
		if (probed) {
			return available;
		}
		probed = true;
		try {
			Class.forName("com.xie.smfs.item.GoldenContainerItem");
			available = true;
			ExistenceOrNothingness.LOGGER.info("[{}] 自动关押已接入主包黄金容器（无条件关押）",
					ExistenceOrNothingness.MOD_ID);
		} catch (Throwable t) {
			available = false;
			ExistenceOrNothingness.LOGGER.info(
					"[{}] 主包没有黄金容器（旧版本），自动关押不启用",
					ExistenceOrNothingness.MOD_ID);
		}
		return available;
	}

	/** 物品是不是黄金容器（调试 / 命令用）。 */
	public static boolean isContainer(Item item) {
		if (!probe() || item == null) {
			return false;
		}
		try {
			return Class.forName("com.xie.smfs.item.GoldenContainerItem").isInstance(item);
		} catch (Throwable t) {
			return false;
		}
	}

	public static void forget(UUID uuid) {
		if (uuid != null) {
			NEXT_READY.remove(uuid);
		}
	}

	public static void clear() {
		NEXT_READY.clear();
	}
}
